// Runs Stremio's server.js with a few changes to its torrent engine, made in
// memory when it loads: the downloaded server.js stays byte for byte the
// official one (its SHA-256 is checked when the app is packaged).
//
//   node server-tuning.js            runs ./server.js (next to this file)
//   STREMIO_SERVER_JS=/path/server.js node server-tuning.js
//   require('./server-tuning.js').run('/path/server.js')   (Android bootstrap)
//
// Each change looks for one exact piece of the official code. When a new
// server version changes that piece, the change is left out (and logged) and
// the server runs as it is: never worse than without this file.
//
// The phone runs it (bootstrap.js); on a PC it serves phones and TVs on the
// network (README: Servidor de streaming no PC).
'use strict';

const fs = require('fs');
const path = require('path');
const Module = require('module');

// Opt-in, disk-only preparation. Polling renews a lease; leaving expires it.
function createPreparationRuntime(fs, now = Date.now) {
    const leases = new Map(), GiB = 1024 ** 3;
    let timer;
    function release(key) {
        const lease = leases.get(key);
        if (lease) {
            lease.engine.deselect(lease.selection);
            leases.delete(key);
            lease.engineFS.emit('stream-close', lease.engine.infoHash, lease.index);
        }
        if (!leases.size && timer) { clearInterval(timer); timer = null; }
    }
    function expire() {
        for (const [key, lease] of leases) if (lease.expires <= now()) release(key);
    }
    function active(hash) {
        expire();
        return [...leases.values()].some(lease => lease.engine.infoHash === hash);
    }
    function budget(base) {
        expire();
        const files = new Map();
        for (const lease of leases.values()) files.set(lease.engine.infoHash + '/' + lease.index, lease.file.length);
        return Math.max(base, [...files.values()].reduce((sum, size) => sum + size, 0));
    }
    function progress(engine, file) {
        const piece = engine.torrent.pieceLength;
        const end = Math.floor((file.offset + file.length - 1) / piece);
        let next = Math.floor(file.offset / piece);
        // The bundled bitfield packs eight pieces per byte. Read fresh bytes
        // on every poll because the engine can invalidate earlier pieces.
        const bits = engine.bitfield.buffer;
        if (Buffer.isBuffer(bits)) {
            while (next <= end && next % 8) {
                if (!engine.bitfield.get(next)) break;
                next++;
            }
            if (next % 8 === 0) {
                while (next + 7 <= end && bits[next >> 3] === 255) next += 8;
            }
        }
        while (next <= end && engine.bitfield.get(next)) next++;
        return Math.min(file.length, Math.max(0, next * piece - file.offset));
    }
    function prepare(req, res, getEngine, engineFS, guessFileIdx) {
        const reply = (code, body) => {
            res.writeHead(code, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
            res.end(JSON.stringify(body));
        };
        expire();
        const body = req.body || {}, token = body.token;
        const hash = String(req.params.infoHash).toLowerCase();
        if (!/^[a-f0-9]{40}$/.test(hash) || typeof token !== 'string' || !/^[a-zA-Z0-9-]{8,80}$/.test(token))
            return reply(400, { error: 'invalid_request' });
        const key = hash + ':' + token;
        if (body.cancel === true) { release(key); return reply(200, { cancelled: true }); }
        const engine = getEngine(hash);
        if (!engine || !engine.torrent) return reply(409, { error: 'torrent_not_ready' });
        let index = Number(req.params.idx);
        if (index === -1) index = guessFileIdx(engine.torrent.files, {});
        const file = engine.torrent.files[index];
        if (!Number.isInteger(index) || !file || !(file.length > 0)) return reply(400, { error: 'invalid_file' });
        if (engine.buffer || engine.options?.circularBuffer) return reply(409, { error: 'disk_cache_required' });
        let lease = leases.get(key);
        if (lease && (lease.engine !== engine || lease.index !== index)) { release(key); lease = null; }
        const prefix = progress(engine, file);
        if (!lease) {
            if (leases.size >= 8) return reply(429, { error: 'too_many_preparations' });
            const limit = process.platform === 'android' ? 8 * GiB : 64 * GiB;
            if (file.length > limit) return reply(409, { error: 'file_exceeds_preparation_limit' });
            let free;
            try {
                const disk = fs.statfsSync(engineFS.getCachePath(hash));
                free = Number(disk.bavail) * Number(disk.bsize);
            } catch (_) { return reply(409, { error: 'disk_space_unavailable' }); }
            const reserved = [...leases.values()].reduce((sum, item) =>
                sum + Math.max(0, item.file.length - progress(item.engine, item.file)), 0);
            if (!Number.isFinite(free) || file.length - prefix + reserved + GiB / 2 > free)
                return reply(409, { error: 'insufficient_disk_space' });
            const piece = engine.torrent.pieceLength;
            const selection = engine.select(Math.floor(file.offset / piece), Math.floor((file.offset + file.length - 1) / piece), false);
            selection.readAt = Math.floor(file.offset / piece);
            lease = { engine, engineFS, file, index, selection, expires: 0, started: now(), speed: 0 };
            leases.set(key, lease);
            engineFS.emit('stream-open', hash, index);
            if (!timer) { timer = setInterval(expire, 5000); timer.unref?.(); }
        }
        lease.expires = now() + 30000;
        engine.swarm.resume();
        const measured = Math.max(0, Number(engine.swarm.downloadSpeed()) || 0);
        lease.speed = lease.speed ? lease.speed * 0.8 + measured * 0.2 : measured;
        const speed = Math.min(measured, lease.speed) * 0.75;
        const seconds = Number(body.durationSeconds);
        const duration = Number.isFinite(seconds) && seconds > 0 && seconds <= 7 * 86400 ? seconds : null;
        const target = duration ? Math.min(file.length, Math.max(32 * 1024 ** 2,
            file.length - speed * duration + file.length / duration * 30)) : file.length;
        const ready = prefix >= file.length || (now() - lease.started >= 8000 && prefix >= target);
        return reply(200, { ready, fileIdx: index, downloaded: prefix, total: file.length, target,
            waitSeconds: ready ? 0 : speed > 0 ? Math.ceil(Math.max(0, target - prefix) / speed) : null,
            downloadSpeed: measured, fullDownload: duration === null });
    }
    return { prepare, active, budget, progress, release, expire };
}

// Below this much video already downloaded ahead of what the player reads, the
// torrent profile's speed limits are lifted: the limits are there to leave
// bandwidth for other things, not to starve the film. 256 MiB is ~30 s of a
// 4K remux (70 Mbit/s) or ~2 min of a 4K WEB-DL.
const STARVING_AHEAD_BYTES = 256 * 1024 * 1024;

// Windows lists the cache drives by starting PowerShell on every GET /settings
// (about 5 s here), which apps call on start and on every "Reload". Drives
// rarely change: answer from the last list, refresh it in the background once
// it is a minute old, and share one lookup between concurrent requests.
function createLocationCache(now = Date.now, maxAgeMs = 60000) {
    let value = null, at = 0, waiting = null;
    function refresh(lookup) {
        if (waiting) return;
        waiting = [];
        lookup(function(err, locations) {
            const callbacks = waiting;
            waiting = null;
            if (!err) { value = locations; at = now(); }
            callbacks.forEach(function(cb) { cb(err && !value ? err : null, value || []); });
        });
    }
    return function cached(callback, lookup) {
        if (value) {
            if (now() - at > maxAgeMs) refresh(lookup);
            return callback(null, value);
        }
        refresh(lookup);
        if (waiting) waiting.push(callback); else callback(null, value || []);
    };
}

// A block of the piece the player waits on that a peer has had for this long
// without sending it is asked again from the next peer that has room: the
// first copy to arrive is kept. Same rule as the TV's own torrent server
// (stremio-tv, CHUNK_RETRY_BLOCKING), where it took seeks from 33 s to ~5 s.
const CRITICAL_BLOCK_RETRY_MS = 700;

// Block reservations get a time, so a late one can be raced.
function createBlockRace(now = Date.now, retryMs = CRITICAL_BLOCK_RETRY_MS) {
    function reserve(piece, wire) {
        const block = piece.reserve();
        if (block !== -1) {
            if (!piece.__since) { piece.__since = []; piece.__by = []; }
            piece.__since[block] = now();
            piece.__by[block] = wire;
        }
        return block;
    }
    // A late block of a critical piece for `wire`, or -1.
    function race(piece, wire, critical) {
        if (!critical || !piece.buffer || !piece.__since) return -1;
        const at = now();
        for (let block = 0; block < piece.parts; block++) {
            const since = piece.__since[block];
            if (piece.buffer[block] || since === undefined || piece.__by[block] === wire || at - since < retryMs) continue;
            piece.__since[block] = at;
            piece.__by[block] = wire;
            return block;
        }
        return -1;
    }
    return { reserve, race };
}

// A film's file in the disk cache. Windows gives a file the whole size up to
// the farthest place written: one scene in the middle of a film never opened
// before took 2.1 GB and filled the disk. A sparse file takes only what was
// downloaded, as on Linux and Android.
const SPARSE_BYTES = 64 * 1024 * 1024;
function createStoreOpener(spawnSync, platform = process.platform) {
    return function (fs, path, length) {
        if (fs.existsSync(path)) return fs.openSync(path, 'r+');
        const fd = fs.openSync(path, 'w+');
        if (platform === 'win32' && length > SPARSE_BYTES) {
            // Without it (exFAT, no fsutil) the file works as before.
            try { spawnSync('fsutil', ['sparse', 'setflag', path], { windowsHide: true, timeout: 5000 }); } catch (_) { /* as before */ }
        }
        return fd;
    };
}

// Frames for the seek strip (thumb.jpg?preview=384&at=<s>): keyframes only, one
// ffmpeg pass for the minute and a half ahead of the first scene asked for,
// each frame sent as it comes out and kept. The strip asks for scenes 10 s
// apart: one ffmpeg per scene, decoding up to the exact time, took 3-10 s each
// on a PC with two cores. Only one pass runs at a time.
function createSceneFrames(spawn) {
    const WINDOW_S = 90, WINDOW_BYTES = 48 * 1024 * 1024, BACK_S = 30;
    const MAX_RUN_MS = 45000, QUICK_MS = 4000, MAX_FRAMES = 900, MAX_FILES = 3;
    // A pass nobody waits for any more goes on this long (its frames are kept).
    const IDLE_MS = 3000, IDLE_BUSY_MS = 700;
    // The scenes before the target may be in a piece the torrent does not
    // have yet: with no frame by then, the target goes first.
    const STALL_MS = 2500, BACK_REACH_S = 120, NEAR_S = 12;
    const files = new Map(), waiting = [];
    const input = ['-nostdin', '-hide_banner', '-copyts', '-noaccurate_seek', '-analyzeduration', '0', '-probesize', '1000000'];
    const jpeg = ['-fps_mode', 'passthrough', '-c:v', 'mjpeg', '-q:v', '5', '-flush_packets', '1', '-f', 'mpjpeg', 'pipe:1'];
    const filter = 'scale=384:-2:flags=fast_bilinear,showinfo,setpts=N/TB';
    let run = null;

    function fileOf(url) {
        let file = files.get(url);
        if (!file) file = { frames: [], ranges: [], codec: null, bitrate: 0, start: 0, quick: false };
        files.delete(url);
        files.set(url, file);
        if (files.size > MAX_FILES) files.delete(files.keys().next().value);
        return file;
    }
    const inside = (range, at) => at >= range[0] && at <= range[1];
    function nearest(file, at) {
        let best = null;
        for (const frame of file.frames) if (!best || Math.abs(frame.time - at) < Math.abs(best.time - at)) best = frame;
        return best;
    }
    function answer(waiter, frame) {
        const i = waiting.indexOf(waiter);
        if (i !== -1) waiting.splice(i, 1);
        const res = waiter.res;
        if (res.destroyed || res.writableEnded) return;
        if (!frame) {
            res.writeHead(500, { 'Cache-Control': 'no-cache' });
            res.end('no frame');
            return;
        }
        res.writeHead(200, {
            'Content-Type': 'image/jpeg',
            'Content-Length': frame.data.length,
            // The keyframe's own time (ms): two scenes can get the same one.
            'X-Frame-Time': String(Math.max(0, Math.round(frame.time * 1000))),
            'Access-Control-Expose-Headers': 'X-Frame-Time',
        });
        res.end(frame.data);
    }
    // One JPEG per part of ffmpeg's mpjpeg output.
    function jpegs(stream, onFrame) {
        let buffer = Buffer.alloc(0);
        stream.on('data', (chunk) => {
            buffer = Buffer.concat([buffer, chunk]);
            for (;;) {
                const end = buffer.indexOf('\r\n\r\n');
                const head = end === -1 ? null : /Content-length: *(\d+)/i.exec(buffer.toString('latin1', 0, end));
                if (!head || buffer.length < end + 4 + Number(head[1])) return;
                onFrame(Buffer.from(buffer.subarray(end + 4, end + 4 + Number(head[1]))));
                buffer = buffer.subarray(end + 4 + Number(head[1]));
            }
        });
    }
    // Reads (and writes) bits of an HEVC unit, past the two bytes of its header.
    function bitsOf(nal, start) {
        const bytes = [];
        for (let i = start + 2; i < nal.length && bytes.length < 200; i++) {
            if (!(nal[i] === 3 && nal[i - 1] === 0 && nal[i - 2] === 0)) bytes.push(i);
        }
        let at = 0;
        const bit = () => (nal[bytes[at >> 3]] >> (7 - (at++ & 7))) & 1;
        const u = (n) => {
            let value = 0;
            while (n--) value = value * 2 + bit();
            return value;
        };
        const ue = () => {
            let zeros = 0;
            while (!bit()) if (++zeros > 31) throw new Error('bad unit');
            return 2 ** zeros - 1 + u(zeros);
        };
        const write = (n, value) => {
            while (n--) {
                const mask = 1 << (7 - (at & 7)), i = bytes[at++ >> 3];
                nal[i] = (value >> n) & 1 ? nal[i] | mask : nal[i] & ~mask;
            }
        };
        return { u, ue, write };
    }
    // Keyframes as pictures the decoder takes one after the other. Most HEVC
    // ones are CRA: they name frames that were left out by their order number,
    // and one with the number of a frame the last one named was dropped (3 of
    // 9 on a 4K film). They become BLA (same bits, another type) with numbers
    // far apart. They go on as IVF, which keeps each picture whole and its
    // time; from a bare stream ffmpeg joined some in pairs.
    function standalone(onPicture) {
        const pps = new Map();
        let buffer = Buffer.alloc(0), units = [], picture = false, orderBits = 0, turn = 0;
        const flush = () => {
            if (picture) onPicture(Buffer.concat(units));
            units = [];
            picture = false;
        };
        const orderBitsOf = (bits) => {
            bits.u(4);
            const layers = bits.u(3);
            bits.u(1);
            for (let i = 0; i < 12; i++) bits.u(8);
            if (layers) {
                const flags = [];
                for (let i = 0; i < 8; i++) flags.push(bits.u(2));
                flags.slice(0, layers).forEach((flag) => {
                    for (let i = (flag & 2 ? 11 : 0) + (flag & 1); i > 0; i--) bits.u(8);
                });
            }
            bits.ue();
            if (bits.ue() === 3) bits.u(1);
            bits.ue();
            bits.ue();
            if (bits.u(1)) for (let i = 0; i < 4; i++) bits.ue();
            bits.ue();
            bits.ue();
            return bits.ue() + 4;
        };
        const renumber = (bits) => {
            if (!bits.u(1)) return;
            bits.u(1);
            const [output, extra] = pps.get(bits.ue());
            bits.u(extra);
            bits.ue();
            if (output) bits.u(1);
            const quarter = 2 ** (orderBits - 2);
            // Never a run of zeros: no start code can appear.
            bits.write(orderBits, (turn++ % 4) * quarter + quarter / 2 + 1);
        };
        const unit = (nal) => {
            const at = nal[2] === 1 ? 3 : 4;
            if (nal.length <= at) return;
            const type = (nal[at] >> 1) & 63;
            if (picture && type >= 32 && type <= 39) flush();
            try {
                if (type === 33) orderBits = orderBitsOf(bitsOf(nal, at));
                if (type === 34) {
                    const bits = bitsOf(nal, at), id = bits.ue();
                    bits.ue();
                    bits.u(1);
                    pps.set(id, [bits.u(1), bits.u(3)]);
                }
                if (type >= 16 && type <= 21 && type !== 19 && type !== 20) {
                    nal[at] = (nal[at] & 0x81) | (16 << 1);
                    if (!picture && orderBits >= 4) renumber(bitsOf(nal, at));
                }
            } catch (_) { /* as it came */ }
            if (type < 32) picture = true;
            units.push(nal);
        };
        return {
            push(chunk) {
                buffer = Buffer.concat([buffer, chunk]);
                for (;;) {
                    let next = buffer.indexOf('\0\0\x01', 4, 'latin1');
                    if (next === -1) return;
                    if (buffer[next - 1] === 0) next--;
                    unit(Buffer.from(buffer.subarray(0, next)));
                    buffer = buffer.subarray(next);
                }
            },
            end() {
                unit(Buffer.from(buffer));
                flush();
            },
        };
    }
    function ivfHeader() {
        const header = Buffer.alloc(32);
        header.write('DKIF', 0, 'latin1');
        header.writeUInt16LE(32, 6);
        header.write('H265', 8, 'latin1');
        header.writeUInt16LE(16, 12);
        header.writeUInt16LE(16, 14);
        header.writeUInt32LE(1000, 16);
        header.writeUInt32LE(1, 20);
        return header;
    }
    function ivfPacket(ms, data) {
        const header = Buffer.alloc(12);
        header.writeUInt32LE(data.length, 0);
        header.writeUInt32LE(ms >>> 0, 4);
        return Buffer.concat([header, data]);
    }

    function settle() {
        const now = run;
        if (now && now.frames.length) {
            const first = Math.min(...now.frames);
            waiting.filter((w) => w.url === now.url && w.at >= first).forEach((w) => {
                // ffmpeg may give two of them in the wrong order: wait for one more.
                if (now.frames.filter((time) => time >= w.at).length >= 2) answer(w, nearest(now.file, w.at));
            });
        }
        if (!now) return;
        const wanted = waiting.some((w) => w.url === now.url && inside([now.from, now.to], w.at));
        if (wanted) {
            clearTimeout(now.idle);
            now.idle = null;
        } else if (!now.idle || (waiting.length && !now.idleBusy)) {
            clearTimeout(now.idle);
            now.idleBusy = waiting.length > 0;
            now.idle = setTimeout(() => stop(now), now.idleBusy ? IDLE_BUSY_MS : IDLE_MS);
        }
    }
    function stop(now) {
        now.stopped = true;
        now.children.forEach((child) => child.kill('SIGKILL'));
    }
    function log(now, text) {
        const file = now.file;
        const video = /Stream #0:\d+.*?: Video: (\w+)/.exec(text);
        const length = /Duration: [^\n]*?start: (-?[\d.]+)/.exec(text);
        const rate = /Duration: [^\n]*?bitrate: (\d+) kb\/s/.exec(text);
        if (length) file.start = Number(length[1]);
        if (rate && !file.bitrate) {
            file.bitrate = Number(rate[1]) * 1000;
            now.to = Math.min(now.to, Math.max(now.at, now.from + spanOf(file)));
        }
        if (video && !file.codec) file.codec = video[1];
        if (file.codec && (file.codec === 'hevc') !== now.hevc) {
            now.again = true;
            stop(now);
        }
    }
    const spanOf = (file) => Math.min(WINDOW_S, file.bitrate ? WINDOW_BYTES * 8 / file.bitrate : WINDOW_S);

    function next() {
        if (run || !waiting.length) return;
        // The newest question first, with the ones before it that fit.
        const { url, at, ffmpeg } = waiting[waiting.length - 1];
        const file = fileOf(url), span = spanOf(file);
        const mine = waiting.filter((w) => w.url === url).map((w) => w.at);
        let from = Math.min(...mine.filter((time) => time <= at && at - time < span - 10), at);
        // The first one asked for: the strip's target.
        const target = mine.find((time) => time >= from && time < from + span);
        const direct = file.direct;
        file.direct = false;
        if (direct) from = target;
        const back = file.last !== undefined && at < file.last && file.last - at < BACK_REACH_S;
        file.last = at;
        // The arrows going back: a little before, when it costs little. Not
        // for a jump: that part may not be downloaded (0 of 5 scenes in 10 s).
        if (file.quick && back && !direct) from = Math.max(0, from - Math.max(0, Math.min(BACK_S, span - (at - from) - 30)));
        // The part before this one may be there already.
        file.ranges.forEach((range) => { if (range[1] < at && range[1] > from) from = range[1]; });
        let to = from + span;
        file.ranges.forEach((range) => { if (range[0] > at && range[0] < to) to = range[0]; });
        to = Math.max(to, at);
        const now = run = { url, file, at, from, to, hevc: file.codec === null || file.codec === 'hevc', frames: [], children: [], left: 0 };
        // On to the keyframe after the last scene, often the nearest to it.
        const tail = span >= 40 ? 11 : 0;
        const started = Date.now(), times = [], images = [];
        const pair = () => {
            while (times.length && images.length) {
                const frame = { time: times.shift(), data: images.shift() };
                if (!now.frames.length) file.quick = Date.now() - started < QUICK_MS;
                now.frames.push(frame.time);
                if (!file.frames.some((other) => other.time === frame.time)) file.frames.push(frame);
            }
            settle();
        };
        const shown = (line, start) => {
            const time = /showinfo.* pts_time:(-?[\d.]+)/.exec(line);
            if (!time) return false;
            times.push(Number(time[1]) - start);
            pair();
            return true;
        };
        const image = (data) => { images.push(data); pair(); };
        const lines = (stream, onLine) => {
            let rest = '';
            stream.on('data', (chunk) => {
                const all = (rest + chunk).split('\n');
                rest = all.pop();
                all.forEach(onLine);
            });
        };
        const child = (args, stdin) => {
            const p = spawn(ffmpeg, args, { stdio: [stdin, 'pipe', 'pipe'], windowsHide: true });
            now.children.push(p);
            now.left++;
            let closed = false;
            const done = () => {
                if (closed) return;
                closed = true;
                if (--now.left === 0) finish(now);
            };
            p.on('error', done);
            p.on('close', done);
            return p;
        };
        const source = input.concat(now.hevc ? [] : ['-skip_frame', 'nokey', '-threads', '2', '-thread_type', 'slice'],
            ['-ss', String(from), '-t', String(Math.max(1, to - from) + tail), '-i', url, '-map', '0:v:0']);
        now.limit = setTimeout(() => stop(now), MAX_RUN_MS);
        if (target - from > 1) now.stall = setTimeout(() => {
            if (now.frames.length || now.stopped) return;
            now.again = file.direct = true;
            stop(now);
        }, STALL_MS);
        if (now.hevc) {
            const keys = ['-c', 'copy', '-bsf:v', 'noise=drop=not(key)', '-flush_packets', '1'];
            const reader = child(source.concat(keys, ['-f', 'hevc', 'pipe:1', '-map', '0:v:0'], keys, ['-f', 'framecrc', 'pipe:2']), 'ignore');
            const decoder = child(['-nostdin', '-hide_banner', '-copyts', '-probesize', '32', '-analyzeduration', '0', '-threads', '2', '-thread_type', 'slice',
                '-c:v', 'hevc', '-f', 'ivf', '-i', 'pipe:0', '-vf', filter].concat(jpeg), 'pipe');
            decoder.stdin.on('error', () => {});
            decoder.stdin.write(ivfHeader());
            // Pictures and their times come from two outputs of the reader.
            const pictures = [], stamps = [];
            let base = 0.001, ended = false;
            const feed = () => {
                while (pictures.length && stamps.length) decoder.stdin.write(ivfPacket(stamps.shift(), pictures.shift()));
                if (ended) decoder.stdin.end();
            };
            const units = standalone((data) => {
                pictures.push(data);
                feed();
            });
            reader.stdout.on('data', units.push);
            reader.stdout.on('end', () => units.end());
            reader.on('close', () => {
                ended = true;
                feed();
            });
            lines(reader.stderr, (line) => {
                const tb = /^#tb 0: (\d+)\/(\d+)/.exec(line);
                const packet = /^0, *-?\d+, *(-?\d+),/.exec(line);
                if (tb) base = tb[1] / tb[2];
                if (!packet) return log(now, line);
                const time = packet[1] * base - file.start;
                stamps.push(Math.max(0, Math.round(time * 1000)));
                feed();
                // Read enough: what came out is still decoded.
                if (time >= now.to && !now.enough) {
                    now.enough = true;
                    reader.kill('SIGKILL');
                }
            });
            lines(decoder.stderr, (line) => shown(line, 0));
            jpegs(decoder.stdout, image);
        } else {
            const reader = child(source.concat(['-vf', filter], jpeg), 'ignore');
            lines(reader.stderr, (line) => {
                if (!shown(line, file.start)) log(now, line);
            });
            jpegs(reader.stdout, image);
        }
    }
    function finish(now) {
        clearTimeout(now.idle);
        clearTimeout(now.limit);
        clearTimeout(now.stall);
        run = null;
        const { file, url } = now;
        if (now.frames.length) {
            const last = Math.max(...now.frames);
            const range = [Math.min(...now.frames), now.stopped ? last : Math.max(last, now.to)];
            file.ranges.push(range);
            waiting.filter((w) => w.url === url && inside(range, w.at)).forEach((w) => answer(w, nearest(file, w.at)));
        }
        if (!now.again) waiting.filter((w) => w.url === url && w.at === now.at).forEach((w) => {
            // Just before the first keyframe of the pass: that one.
            const near = nearest(file, w.at);
            answer(w, near && Math.abs(near.time - w.at) <= NEAR_S ? near : null);
        });
        if (file.frames.length > MAX_FRAMES) files.delete(url);
        next();
    }

    return function (ffmpeg, url, at, res) {
        const file = fileOf(url);
        const waiter = { ffmpeg, url, at, res };
        if (file.ranges.some((range) => inside(range, at))) return answer(waiter, nearest(file, at));
        waiting.push(waiter);
        res.on('close', () => {
            const i = waiting.indexOf(waiter);
            if (i === -1) return;
            waiting.splice(i, 1);
            settle();
        });
        settle();
        next();
    };
}

// Helper the patched code calls (one global name, unlikely to clash).
const PRELUDE = `var __stremioPreparation = (${createPreparationRuntime.toString()})(require("fs"));
var __stremioTuning = {
    blocks: (${createBlockRace.toString()})(Date.now, ${CRITICAL_BLOCK_RETRY_MS}),
    cacheLocations: (${createLocationCache.toString()})(),
    openStore: (function() { var SPARSE_BYTES = ${SPARSE_BYTES}; return (${createStoreOpener.toString()})(require("child_process").spawnSync); })(),
    sceneFrame: (${createSceneFrames.toString()})(require("child_process").spawn),
    starving: function(engine) {
        if (engine && __stremioPreparation.active(engine.infoHash)) return true;
        var torrent = engine && engine.torrent;
        if (!torrent || !torrent.pieceLength || !Array.isArray(engine.selection)) return false;
        var aheadPieces = Math.ceil(${STARVING_AHEAD_BYTES} / torrent.pieceLength);
        return engine.selection.some(function(sel) {
            if (typeof sel.readAt !== 'number') return false;
            var next = sel.from + sel.offset;
            return next <= sel.to && next - sel.readAt < aheadPieces;
        });
    }
};
`;

const PATCHES = [
    {
        // Seek-strip requests: the keyframe nearest the time (above). Keep
        // regular thumbnails and the default mid-file probe untouched.
        name: 'compact timed previews',
        find: 'thumbApi.thumbMiddleware = function(req, res) {',
        replace: `thumbApi.thumbMiddleware = function(req, res) {
        if (req.query.preview === "384" && typeof req.query.at === "string" &&
                /^[0-9]{1,7}$/.test(req.query.at) && !req.query.from &&
                /^[a-f0-9]{40}$/i.test(req.params.first) && /^[0-9]+$/.test(req.params.second) && req.params.from) {
            if (!paths.ffmpeg) return common.handleErr(new Error("no ffmpeg found"), res);
            return __stremioTuning.sceneFrame(paths.ffmpeg, req.params.from, Number(req.query.at), res);
        }`,
    },
    {
        name: 'sparse film files',
        find: 'fd = fd || fs.openSync(destPath, fs.existsSync(destPath) ? "r+" : "w+");',
        replace: 'fd = fd || __stremioTuning.openStore(fs, destPath, file.length);',
    },
    {
        // No advertised pieces yet. HAVE and BITFIELD both schedule a new
        // update, so there is no need to scan every selection on each block.
        name: 'skip peers without a piece map',
        find: 'if (!wire.requests.length) for (var i = engine.selection.length - 1;',
        replace: 'if (wire.peerPieces.length && !wire.requests.length) for (var i = engine.selection.length - 1;',
    },
    {
        // Each file stream remembers the piece the player reads now.
        name: 'read position',
        find: 'if (debug("read piece " + this._piece), this._missing) {',
        replace: 'if (debug("read piece " + this._piece), this.selection.readAt = this._piece, this._missing) {',
    },
    {
        // Hard speed limit (the profile's "pulse"): not while the player is
        // short of video.
        name: 'hard limit yields to playback',
        find: 'if (engine.emit("update"), swarm.downloaded >= engine._flood && swarm.downloadSpeed() > engine.pulse) return delayupdatetick();',
        replace: 'if (engine.emit("update"), swarm.downloaded >= engine._flood && swarm.downloadSpeed() > engine.pulse && !__stremioTuning.starving(engine)) return delayupdatetick();',
        needs: 'read position',
    },
    {
        // Soft limit (stop looking for more peers once fast enough): keep
        // looking while the player is short of video.
        name: 'soft limit yields to playback',
        find: 'primaryCond && minPeerCond ? e.swarm.pause() : e.swarm.resume();',
        replace: 'primaryCond && minPeerCond && !__stremioTuning.starving(e) ? e.swarm.pause() : e.swarm.resume();',
        needs: 'read position',
    },
    {
        // On Android the official default is no disk cache: only 15 MB ahead of
        // the player is downloaded, so any dip of a slow connection stops the
        // film. A 1 GiB cache lets it download ahead. (New installs; the
        // Android bootstrap moves existing ones once.)
        name: 'android disk cache',
        find: '"android" === process.platform ? 0 : 2147483648',
        replace: '"android" === process.platform ? 1073741824 : 2147483648',
    },
    {
        // The pieces the player reads next are "critical": a faster peer may
        // take their blocks from a slow one, and late blocks are raced (below).
        // The official rule marks 1 MiB worth of pieces, at least one: with
        // the 4-16 MiB pieces of big 4K files only the piece being read is,
        // so the next one, needed seconds later, waits on its slowest peer.
        // At least two.
        name: 'two critical pieces',
        find: 'this._critical = 0 | Math.min(1048576 / pieceLength, 4)',
        replace: 'this._critical = Math.max(2, 0 | Math.min(1048576 / pieceLength, 4))',
    },
    {
        // Block reservations remember when and to which peer they went.
        name: 'timed block reservations',
        find: 'var p = pieces[index], reservation = p.reserve();',
        replace: 'var p = pieces[index], reservation = __stremioTuning.blocks.reserve(p, wire);',
    },
    {
        // A piece the player waits on with every block already asked for:
        // a peer with room asks again for the block that is late.
        name: 'late critical blocks raced',
        find: '-1 === reservation) return !1;',
        replace: '-1 === reservation && (reservation = __stremioTuning.blocks.race(p, wire, critical[index])), -1 === reservation) return !1;',
        needs: 'timed block reservations',
    },
    {
        name: 'cached drive list',
        find: 'function getCacheLocations(callback) {',
        // Also looked up once when the server starts, so the first app to
        // connect does not wait for PowerShell either.
        replace: ';setTimeout(function() { getCacheLocations(function() {}); }, 0); function getCacheLocations(callback) { __stremioTuning.cacheLocations(callback, __lookupCacheLocations); } function __lookupCacheLocations(callback) {',
    },
    {
        name: 'preparation endpoint',
        find: 'router.use(sendCORSHeaders), router.get("/favicon.ico"',
        replace: 'router.use(sendCORSHeaders), router.post("/:infoHash/:idx/prepare", function(req, res) { __stremioPreparation.prepare(req, res, getEngine, EngineFS, GuessFileIdx); }), router.get("/favicon.ico"',
    },
    {
        name: 'temporary preparation cache budget',
        find: 'function clearCache(cachePath, toSize, requiredSize, callback) {',
        replace: 'function clearCache(cachePath, toSize, requiredSize, callback) { toSize = __stremioPreparation.budget(toSize);',
        needs: 'preparation endpoint',
    },

];

function count(source, text) {
    let n = 0;
    for (let i = source.indexOf(text); i !== -1; i = source.indexOf(text, i + text.length)) n++;
    return n;
}

/** The patched source and the names of the changes applied. */
function patch(source) {
    const applied = new Set();
    for (const p of PATCHES) {
        if (p.needs && !applied.has(p.needs)) {
            console.warn(`[server-tuning] skipped "${p.name}" (needs "${p.needs}")`);
            continue;
        }
        const n = count(source, p.find);
        if (n !== 1) {
            console.warn(`[server-tuning] skipped "${p.name}": found ${n} times`);
            continue;
        }
        source = source.replace(p.find, () => p.replace);
        applied.add(p.name);
    }
    return { source: PRELUDE + source, applied: [...applied] };
}

/**
 * The official server closes a torrent's file even when it was never opened
 * (a torrent removed right after it was added, as when switching sources
 * fast): fs.close(null) throws and takes the whole server down. Closing
 * nothing is nothing.
 */
function guardClose(fs) {
    const close = fs.close;
    if (close.guarded) return;
    fs.close = function (fd, callback) {
        if (typeof fd !== 'number') {
            if (typeof callback === 'function') process.nextTick(callback, null);
            return undefined;
        }
        return close.apply(this, arguments);
    };
    fs.close.guarded = true;
}

/** Loads and runs server.js (patched) as if `node server.js` had run it. */
function run(serverPath) {
    guardClose(fs);
    serverPath = path.resolve(serverPath);
    const original = fs.readFileSync(serverPath, 'utf8');
    let source = original;
    try {
        const result = patch(original);
        source = result.source;
        console.log(`[server-tuning] ${result.applied.length}/${PATCHES.length}: ${result.applied.join(', ') || 'none'}`);
    } catch (error) {
        console.error('[server-tuning] not applied:', error);
    }
    const server = new Module(serverPath, module);
    server.filename = serverPath;
    server.paths = Module._nodeModulePaths(path.dirname(serverPath));
    server._compile(source, serverPath);
    return server.exports;
}

module.exports = { run, guardClose, patch, PATCHES, STARVING_AHEAD_BYTES, CRITICAL_BLOCK_RETRY_MS, createPreparationRuntime, createLocationCache, createBlockRace, createStoreOpener, createSceneFrames };

if (require.main === module) {
    run(process.env.STREMIO_SERVER_JS || path.join(__dirname, 'server.js'));
}
