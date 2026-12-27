//! How many seeders torrents have right now, asked of the trackers (BEP 15,
//! "scrape"): the number an addon lists can be weeks old. One small UDP packet
//! per tracker for up to 74 torrents, and nothing is downloaded or announced.
use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};
use tokio::net::UdpSocket;

const PER_PACKET: usize = 74;
const TIMEOUT: Duration = Duration::from_millis(1800);
/// Asked again only after this long.
const KEEP: Duration = Duration::from_secs(5 * 60);
const KEEP_MOST: usize = 2000;

const TRACKERS: [&str; 8] = [
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://explodie.org:6969/announce",
    "udp://tracker.qu.ax:6969/announce",
    "udp://open.tracker.cl:1337/announce",
    "udp://exodus.desync.com:6969/announce",
];

type Counted = HashMap<String, (Instant, Option<u32>)>;
static COUNTED: LazyLock<Mutex<Counted>> = LazyLock::new(Default::default);

/// What one seeder sends at best, in Mbps. A 25 GB film (36 Mbps) with 1 seeder
/// got 0.1 MB/s; the number is generous so that only the hopeless ones go.
const SEEDER_MBPS: f64 = 8.0;
/// The trackers asked may not be the torrent's own: with more than this listed
/// by the addon it stays in the list.
const LISTED_FEW: u32 = 15;

/// Whether `seeders`, counted now, cannot keep up with a file of `mbps`.
pub fn too_few(seeders: u32, listed: u32, mbps: f64) -> bool {
    listed <= LISTED_FEW && f64::from(seeders) * SEEDER_MBPS < mbps
}

/// The seeders of each torrent (lower case hash), counted at most five
/// minutes ago. The ones no tracker knows are left out.
pub async fn now(hashes: &[String]) -> HashMap<String, u32> {
    let hashes: Vec<String> = hashes.iter().map(|hash| hash.to_ascii_lowercase()).collect();
    let asked: Vec<String> = {
        let mut counted = COUNTED.lock().unwrap_or_else(|e| e.into_inner());
        if counted.len() > KEEP_MOST {
            counted.clear();
        }
        hashes.iter().filter(|hash| counted.get(*hash).is_none_or(|(at, _)| at.elapsed() > KEEP)).cloned().collect()
    };
    let found = if asked.is_empty() { HashMap::new() } else { count(&asked, &TRACKERS).await };
    let mut counted = COUNTED.lock().unwrap_or_else(|e| e.into_inner());
    for hash in asked {
        let seeders = found.get(&hash).copied();
        counted.insert(hash, (Instant::now(), seeders));
    }
    hashes.into_iter().filter_map(|hash| counted.get(&hash).and_then(|(_, seeders)| *seeders).map(|seeders| (hash, seeders))).collect()
}

fn parse_hash(hash: &str) -> Option<[u8; 20]> {
    if hash.len() != 40 || !hash.is_ascii() {
        return None;
    }
    let mut bytes = [0; 20];
    for (i, byte) in bytes.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&hash[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(bytes)
}

fn connect_request(id: u32) -> Vec<u8> {
    let mut packet = 0x0417_2710_1980u64.to_be_bytes().to_vec();
    packet.extend(0u32.to_be_bytes());
    packet.extend(id.to_be_bytes());
    packet
}

fn scrape_request(connection: [u8; 8], id: u32, hashes: &[[u8; 20]]) -> Vec<u8> {
    let mut packet = connection.to_vec();
    packet.extend(2u32.to_be_bytes());
    packet.extend(id.to_be_bytes());
    hashes.iter().for_each(|hash| packet.extend(hash));
    packet
}

/// The answer to `action` with our `id`: what follows its header.
fn answer(packet: &[u8], action: u32, id: u32) -> Option<&[u8]> {
    let number = |at: usize| Some(u32::from_be_bytes(packet.get(at..at + 4)?.try_into().ok()?));
    (number(0)? == action && number(4)? == id).then(|| &packet[8..])
}

/// Seeders, downloads and leechers of each torrent, in the order asked.
fn seeders_in(body: &[u8]) -> Vec<u32> {
    body.chunks_exact(12).map(|entry| u32::from_be_bytes([entry[0], entry[1], entry[2], entry[3]])).collect()
}

async fn ask(tracker: &str, hashes: &[[u8; 20]]) -> Option<Vec<u32>> {
    let host = tracker.strip_prefix("udp://")?.split('/').next()?;
    let address = tokio::net::lookup_host(host).await.ok()?.find(|address| address.is_ipv4())?;
    let socket = UdpSocket::bind("0.0.0.0:0").await.ok()?;
    socket.connect(address).await.ok()?;
    let id = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).ok()?.subsec_nanos();
    let mut buffer = [0u8; 2048];
    socket.send(&connect_request(id)).await.ok()?;
    let read = socket.recv(&mut buffer).await.ok()?;
    let connection: [u8; 8] = answer(&buffer[..read], 0, id)?.get(..8)?.try_into().ok()?;
    socket.send(&scrape_request(connection, id, hashes)).await.ok()?;
    let read = socket.recv(&mut buffer).await.ok()?;
    Some(seeders_in(answer(&buffer[..read], 2, id)?))
}

/// The middle of the trackers' counts, without those that do not know the
/// torrent (0). The highest was a lie at times: of one film a tracker counted
/// 274 and four from 5 to 115, and none of the 249 addresses answered.
fn agreed(mut counts: Vec<u32>) -> u32 {
    counts.retain(|count| *count > 0);
    counts.sort_unstable();
    counts.get(counts.len().saturating_sub(1) / 2).copied().unwrap_or(0)
}

/// The seeders the trackers agree on for each torrent. One no tracker
/// answered about is left out: nothing is known of it.
pub async fn count(hashes: &[String], trackers: &[&str]) -> HashMap<String, u32> {
    let known: Vec<(String, [u8; 20])> = hashes.iter().filter_map(|hash| Some((hash.to_ascii_lowercase(), parse_hash(hash)?))).collect();
    let packets: Vec<Vec<[u8; 20]>> = known.chunks(PER_PACKET).map(|part| part.iter().map(|(_, bytes)| *bytes).collect()).collect();
    let asked = packets.iter().enumerate().flat_map(|(part, hashes)| {
        trackers.iter().map(move |tracker| async move { (part, tokio::time::timeout(TIMEOUT, ask(tracker, hashes)).await.ok().flatten()) })
    });
    let mut counts: HashMap<String, Vec<u32>> = HashMap::new();
    for (part, seeders) in futures::future::join_all(asked).await {
        for (i, seeders) in seeders.unwrap_or_default().into_iter().enumerate() {
            let Some((hash, _)) = known.get(part * PER_PACKET + i) else { break };
            counts.entry(hash.clone()).or_default().push(seeders);
        }
    }
    counts.into_iter().map(|(hash, counts)| (hash, agreed(counts))).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hashes() {
        assert_eq!(parse_hash("0102030405060708090a0b0c0d0e0f1011121314").unwrap()[19], 0x14);
        assert_eq!(parse_hash("zz02030405060708090a0b0c0d0e0f1011121314"), None);
        assert_eq!(parse_hash("0102"), None);
    }

    #[test]
    fn few_seeders() {
        assert!(too_few(1, 5, 36.0));
        assert!(!too_few(5, 5, 36.0));
        assert!(!too_few(1, 80, 36.0)); // the trackers asked may not know it
        assert!(too_few(0, 0, 1.5));
    }

    #[tokio::test]
    async fn what_the_trackers_agree_on() {
        // Four trackers: 900, 9, 0 and 7 seeders for the second torrent, 0 for the first.
        let mut trackers = Vec::new();
        for seeders in [900u32, 9, 0, 7] {
            let socket = UdpSocket::bind("127.0.0.1:0").await.unwrap();
            trackers.push(format!("udp://{}/announce", socket.local_addr().unwrap()));
            tokio::spawn(async move {
                let mut buffer = [0u8; 2048];
                let (_, from) = socket.recv_from(&mut buffer).await.unwrap();
                let mut reply = vec![0, 0, 0, 0];
                reply.extend(&buffer[12..16]);
                reply.extend([7; 8]);
                socket.send_to(&reply, from).await.unwrap();
                let (read, from) = socket.recv_from(&mut buffer).await.unwrap();
                assert_eq!((read, &buffer[..8]), (16 + 40, &[7u8; 8][..]));
                let mut reply = vec![0, 0, 0, 2];
                reply.extend(&buffer[12..16]);
                for count in [0, 0, 0, seeders, 0, 0] {
                    reply.extend(count.to_be_bytes());
                }
                socket.send_to(&reply, from).await.unwrap();
            });
        }
        let trackers: Vec<&str> = trackers.iter().map(String::as_str).collect();
        let (first, second) = ("A".repeat(40), "b".repeat(40));
        let counted = count(&[first.clone(), second.clone()], &trackers).await;
        assert_eq!(counted, HashMap::from([(first.to_lowercase(), 0), (second, 9)]));
    }
}
