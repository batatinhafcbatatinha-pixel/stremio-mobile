//! Serves the Web UI (copied from the APK to the app's files) on a fixed
//! loopback port and forwards everything else to the streaming server on the
//! PC. The streaming server only sends CORS headers to Stremio's own origins;
//! through this proxy the Web UI reaches it from its own origin.
//!
//! `index.html` gets the shell bridge (`/__shell.js`): a `chrome.webview`
//! object, the same transport the Windows shell gives the Web UI, on top of
//! the app's JavaScript interface.

use std::{
    fs,
    io::{self, BufRead, BufReader, Read, Write},
    net::{Shutdown, TcpListener, TcpStream},
    path::{Component, Path, PathBuf},
    sync::Mutex,
    thread,
};

pub const PORT: u16 = 11480;
const BRIDGE_PATH: &str = "/__shell.js";

#[derive(Default, Clone)]
struct Config {
    /// host:port of the streaming server.
    backend: Option<String>,
    /// Companion service (stremio-subgen) URL, on the same PC.
    companion: Option<String>,
    tv: bool,
}

static CONFIG: Mutex<Config> = Mutex::new(Config {
    backend: None,
    companion: None,
    tv: false,
});

/// Points the proxy at the streaming server (`http://192.168.0.10:11470`).
/// The companion service is looked for on the same PC (port 7861).
pub fn set_backend(server_url: &str) -> bool {
    let parsed = url::Url::parse(server_url.trim()).ok().and_then(|url| {
        if !matches!(url.scheme(), "http" | "https") {
            return None;
        }
        let host = url.host_str()?.to_string();
        let port = url.port_or_known_default()?;
        Some((format!("{host}:{port}"), format!("http://{host}:7861")))
    });
    let mut config = CONFIG.lock().unwrap();
    match parsed {
        Some((backend, companion)) => {
            config.backend = Some(backend);
            config.companion = Some(companion);
            true
        }
        None => false,
    }
}

pub fn set_tv(tv: bool) {
    CONFIG.lock().unwrap().tv = tv;
}

/// Starts serving `root`; returns the Web UI URL.
pub fn start(root: PathBuf) -> io::Result<String> {
    let listener = TcpListener::bind(("127.0.0.1", PORT)).or_else(|_| TcpListener::bind(("127.0.0.1", 0)))?;
    let port = listener.local_addr()?.port();
    thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let root = root.clone();
            thread::spawn(move || {
                handle(stream, &root).ok();
            });
        }
    });
    Ok(format!("http://127.0.0.1:{port}/"))
}

/// Formats the system's player (iOS picture-in-picture) plays as they are.
const SYSTEM_PLAYER_FORMATS: [&str; 5] = [".mp4", ".m4v", ".mov", ".m3u8", ".mp3"];

/// The address the system's player (AVPlayer, for iOS picture-in-picture)
/// plays the video mpv has open at `path` from. MP4 and HLS as they are;
/// anything else (MKV...) as HLS made by the streaming server
/// (`/hlsv2/.../master.m3u8`, the same conversion the Web UI asks for in a
/// browser), remuxed or transcoded to what the iPhone decodes. Videos that
/// mpv reads through this proxy go to the server as its own loopback address,
/// which only the server's machine can open. `proxy_origin` is this proxy
/// (`http://127.0.0.1:11480/`); `id` names the conversion. None: a local file,
/// or no streaming server to convert with.
pub fn system_player_url(path: &str, proxy_origin: &str, id: &str) -> Option<String> {
    let proxy_origin = proxy_origin.trim_end_matches('/');
    let lower = path.split(['?', '#']).next().unwrap_or_default().to_ascii_lowercase();
    if !(lower.starts_with("http://") || lower.starts_with("https://")) {
        return None;
    }
    if SYSTEM_PLAYER_FORMATS.iter().any(|ext| lower.ends_with(ext)) {
        return Some(path.to_string());
    }
    let backend = CONFIG.lock().unwrap().backend.clone()?;
    let port = backend.rsplit(':').next().unwrap_or("11470");
    let media = match path.strip_prefix(proxy_origin) {
        Some(rest) if !proxy_origin.is_empty() => format!("http://127.0.0.1:{port}{rest}"),
        _ => path.to_string(),
    };
    let mut query = url::form_urlencoded::Serializer::new(String::new());
    query.append_pair("mediaURL", &media);
    for codec in ["h264", "h265", "hevc"] {
        query.append_pair("videoCodecs", codec);
    }
    for codec in ["aac", "mp3", "ac3", "eac3"] {
        query.append_pair("audioCodecs", codec);
    }
    query.append_pair("maxAudioChannels", "6");
    Some(format!("{proxy_origin}/hlsv2/{id}/master.m3u8?{}", query.finish()))
}

/// The Web UI address with the streaming server set to this same origin.
pub fn webui_entry(webui_url: &str) -> String {
    let encoded = url::form_urlencoded::byte_serialize(webui_url.as_bytes()).collect::<String>();
    format!("{}/#/?streamingServerUrl={encoded}", webui_url.trim_end_matches('/'))
}

fn handle(mut stream: TcpStream, root: &Path) -> io::Result<()> {
    let mut reader = BufReader::new(stream.try_clone()?);
    let mut request_line = String::new();
    reader.read_line(&mut request_line)?;
    let mut headers = Vec::new();
    loop {
        let mut line = String::new();
        if reader.read_line(&mut line)? == 0 || line.trim_end().is_empty() {
            break;
        }
        headers.push(line.trim_end().to_string());
    }

    let mut parts = request_line.split_whitespace();
    let method = parts.next().unwrap_or_default().to_string();
    let target = parts.next().unwrap_or("/").to_string();
    let head_only = method == "HEAD";

    if method == "GET" || head_only {
        let path = target.split(['?', '#']).next().unwrap_or("/");
        if path == BRIDGE_PATH {
            let script = bridge_script(&CONFIG.lock().unwrap().clone());
            return respond(&mut stream, "200 OK", "text/javascript; charset=utf-8", script.as_bytes(), head_only);
        }
        if let Some(file) = resolve(root, &target) {
            let mut body = fs::read(&file)?;
            if file.file_name().is_some_and(|name| name == "index.html") {
                body = inject_bridge(&body);
            }
            return respond(&mut stream, "200 OK", content_type(&file), &body, head_only);
        }
    }

    let backend = CONFIG.lock().unwrap().backend.clone();
    match backend {
        Some(backend) => proxy(stream, reader, &backend, &request_line, &headers),
        None => respond(&mut stream, "502 Bad Gateway", "text/plain", b"No streaming server", head_only),
    }
}

/// Loads the bridge before any of the Web UI's scripts.
fn inject_bridge(html: &[u8]) -> Vec<u8> {
    let html = String::from_utf8_lossy(html);
    let tag = format!("<script src=\"{BRIDGE_PATH}\"></script>");
    match html.find("<head>") {
        Some(index) => {
            let at = index + "<head>".len();
            format!("{}{}{}", &html[..at], tag, &html[at..]).into_bytes()
        }
        None => format!("{tag}{html}").into_bytes(),
    }
}

fn bridge_script(config: &Config) -> String {
    let mut settings = String::new();
    if config.tv {
        settings.push_str("localStorage.setItem('ui.tv','1');");
    }
    if let Some(companion) = &config.companion {
        let value = serde_json::to_string(companion).unwrap_or_default();
        settings.push_str(&format!("localStorage.setItem('subgen.url',{value});"));
    }
    format!(
        r#"(function () {{
    var listeners = [];
    window.__shellDeliver = function (data) {{
        listeners.slice().forEach(function (listener) {{
            try {{ listener({{ data: data }}); }} catch (e) {{ console.error('shell', e); }}
        }});
    }};
    window.chrome = window.chrome || {{}};
    window.chrome.webview = {{
        postMessage: function (message) {{
            StremioAndroid.postMessage(typeof message === 'string' ? message : JSON.stringify(message));
        }},
        addEventListener: function (type, listener) {{
            if (type === 'message') listeners.push(listener);
        }},
        removeEventListener: function (type, listener) {{
            listeners = listeners.filter(function (l) {{ return l !== listener; }});
        }}
    }};
    try {{ {settings} }} catch (e) {{}}
}})();
"#
    )
}

/// Forwards one request to the streaming server and streams the answer back.
fn proxy(
    mut client: TcpStream,
    mut client_reader: BufReader<TcpStream>,
    backend: &str,
    request_line: &str,
    headers: &[String],
) -> io::Result<()> {
    let mut server = match TcpStream::connect(backend) {
        Ok(server) => server,
        Err(_) => return respond(&mut client, "502 Bad Gateway", "text/plain", b"", false),
    };
    let mut head = request_line.trim_end().to_string();
    head.push_str("\r\n");
    for header in headers {
        let name = header.split(':').next().unwrap_or_default().trim().to_ascii_lowercase();
        match name.as_str() {
            "connection" | "origin" | "keep-alive" => continue,
            "host" => head.push_str(&format!("Host: {backend}\r\n")),
            _ => {
                head.push_str(header);
                head.push_str("\r\n");
            }
        }
    }
    head.push_str("Connection: close\r\n\r\n");
    server.write_all(head.as_bytes())?;

    let length = headers
        .iter()
        .find_map(|header| {
            let (name, value) = header.split_once(':')?;
            if name.trim().eq_ignore_ascii_case("content-length") {
                value.trim().parse::<u64>().ok()
            } else {
                None
            }
        })
        .unwrap_or(0);
    if length > 0 {
        io::copy(&mut (&mut client_reader).take(length), &mut server)?;
    }

    let mut buffer = vec![0u8; 256 * 1024];
    loop {
        let read = server.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        client.write_all(&buffer[..read])?;
    }
    client.flush()?;
    client.shutdown(Shutdown::Write).ok();
    Ok(())
}

fn respond(stream: &mut TcpStream, status: &str, content_type: &str, body: &[u8], head_only: bool) -> io::Result<()> {
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n",
        body.len()
    )?;
    if !head_only {
        stream.write_all(body)?;
    }
    stream.flush()
}

/// Maps a request target to a file under `root` (`/` is `index.html`).
fn resolve(root: &Path, target: &str) -> Option<PathBuf> {
    let path = target.split(['?', '#']).next().unwrap_or("/");
    let path = urlencoding::decode(path).ok()?;
    let mut file = root.to_path_buf();
    for component in Path::new(path.trim_start_matches('/')).components() {
        match component {
            Component::Normal(part) => file.push(part),
            Component::CurDir => {}
            _ => return None,
        }
    }
    if file.is_dir() {
        file.push("index.html");
    }
    file.is_file().then_some(file)
}

fn content_type(path: &Path) -> &'static str {
    match path.extension().and_then(|ext| ext.to_str()).map(str::to_ascii_lowercase).as_deref() {
        Some("html") => "text/html; charset=utf-8",
        Some("js" | "mjs") => "text/javascript; charset=utf-8",
        Some("css") => "text/css; charset=utf-8",
        Some("json" | "map") => "application/json",
        Some("webmanifest") => "application/manifest+json",
        Some("wasm") => "application/wasm",
        Some("svg") => "image/svg+xml",
        Some("png") => "image/png",
        Some("jpg" | "jpeg") => "image/jpeg",
        Some("webp") => "image/webp",
        Some("gif") => "image/gif",
        Some("ico") => "image/x-icon",
        Some("woff") => "font/woff",
        Some("woff2") => "font/woff2",
        Some("ttf") => "font/ttf",
        Some("txt") => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // set_backend changes the one global configuration.
    static SERIAL: Mutex<()> = Mutex::new(());

    fn site() -> PathBuf {
        let dir = std::env::temp_dir().join(format!("android-web-test-{}", std::process::id()));
        fs::create_dir_all(dir.join("assets")).unwrap();
        fs::write(dir.join("index.html"), "<html><head><title>x</title></head></html>").unwrap();
        fs::write(dir.join("assets").join("app.wasm"), [0, 97, 115, 109]).unwrap();
        dir
    }

    fn get(address: &str, request: &[u8]) -> String {
        let mut stream = TcpStream::connect(address).unwrap();
        stream.write_all(request).unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).unwrap();
        response
    }

    #[test]
    fn index_loads_the_bridge_first() {
        let html = String::from_utf8(inject_bridge(b"<html><head><title>x</title></head></html>")).unwrap();
        assert!(html.starts_with("<html><head><script src=\"/__shell.js\"></script><title>"));
    }

    #[test]
    fn bridge_carries_tv_mode_and_companion() {
        let script = bridge_script(&Config {
            backend: None,
            companion: Some("http://192.168.0.10:7861".into()),
            tv: true,
        });
        assert!(script.contains("chrome.webview"));
        assert!(script.contains("localStorage.setItem('ui.tv','1')"));
        assert!(script.contains("\"http://192.168.0.10:7861\""));
        assert!(!bridge_script(&Config::default()).contains("ui.tv"));
    }

    #[test]
    fn backend_and_entry_urls() {
        let _serial = SERIAL.lock().unwrap();
        assert!(set_backend("http://192.168.0.10:11470/"));
        assert_eq!(CONFIG.lock().unwrap().backend.as_deref(), Some("192.168.0.10:11470"));
        assert_eq!(CONFIG.lock().unwrap().companion.as_deref(), Some("http://192.168.0.10:7861"));
        assert!(!set_backend("not a url"));
        assert_eq!(
            webui_entry("http://127.0.0.1:11480/"),
            "http://127.0.0.1:11480/#/?streamingServerUrl=http%3A%2F%2F127.0.0.1%3A11480%2F"
        );
    }

    #[test]
    fn system_player_urls() {
        let _serial = SERIAL.lock().unwrap();
        let proxy = "http://127.0.0.1:11480/";
        // Formats AVPlayer opens as they are.
        let direct = "https://debrid.example/file/Movie.MP4?token=1";
        assert_eq!(system_player_url(direct, proxy, "a").as_deref(), Some(direct));
        // Local files and other schemes: nothing.
        assert_eq!(system_player_url("file:///video.mkv", proxy, "a"), None);

        set_backend("http://192.168.0.10:11470");
        // A torrent through this proxy: the server reads it from itself.
        let torrent = system_player_url("http://127.0.0.1:11480/0123abcd/2", proxy, "pip1").unwrap();
        assert!(torrent.starts_with("http://127.0.0.1:11480/hlsv2/pip1/master.m3u8?mediaURL=http%3A%2F%2F127.0.0.1%3A11470%2F0123abcd%2F2&"), "{torrent}");
        assert!(torrent.contains("videoCodecs=h264") && torrent.contains("audioCodecs=aac"), "{torrent}");
        // A debrid MKV: converted from where it is.
        let mkv = system_player_url("https://debrid.example/Movie.mkv", proxy, "pip2").unwrap();
        assert!(mkv.contains("mediaURL=https%3A%2F%2Fdebrid.example%2FMovie.mkv"), "{mkv}");
    }

    #[test]
    fn refuses_paths_outside_the_folder() {
        let root = site();
        assert_eq!(resolve(&root, "/../secret.txt"), None);
        assert_eq!(resolve(&root, "/assets/..%2F..%2Fsecret.txt"), None);
        assert_eq!(resolve(&root, "/"), Some(root.join("index.html")));
    }

    #[test]
    fn serves_files_and_forwards_the_rest() {
        let _serial = SERIAL.lock().unwrap();
        let backend = TcpListener::bind("127.0.0.1:0").unwrap();
        let backend_address = backend.local_addr().unwrap().to_string();
        thread::spawn(move || {
            let (mut socket, _) = backend.accept().unwrap();
            let mut request = Vec::new();
            let mut buffer = [0u8; 1024];
            while !String::from_utf8_lossy(&request).contains("\r\n\r\n") {
                let read = socket.read(&mut buffer).unwrap();
                request.extend_from_slice(&buffer[..read]);
            }
            let request = String::from_utf8_lossy(&request).to_string();
            assert!(request.starts_with("GET /settings HTTP/1.1\r\n"), "{request}");
            assert!(request.contains(&format!("Host: {}\r\n", socket.local_addr().unwrap())), "{request}");
            socket.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok").unwrap();
        });
        assert!(set_backend(&format!("http://{backend_address}")));
        let url = start(site()).unwrap();
        let address = url.trim_start_matches("http://").trim_end_matches('/').to_string();

        let index = get(&address, b"GET / HTTP/1.1\r\nHost: x\r\n\r\n");
        assert!(index.contains("<script src=\"/__shell.js\"></script>"), "{index}");
        let wasm = get(&address, b"GET /assets/app.wasm HTTP/1.1\r\nHost: x\r\n\r\n");
        assert!(wasm.contains("Content-Type: application/wasm"));
        let bridge = get(&address, b"GET /__shell.js HTTP/1.1\r\nHost: x\r\n\r\n");
        assert!(bridge.contains("__shellDeliver"));
        let proxied = get(&address, b"GET /settings HTTP/1.1\r\nHost: x\r\nOrigin: http://127.0.0.1:11480\r\n\r\n");
        assert!(proxied.starts_with("HTTP/1.1 200 OK") && proxied.ends_with("ok"), "{proxied}");
    }
}
