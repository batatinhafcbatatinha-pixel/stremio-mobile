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

// Helper the patched code calls (one global name, unlikely to clash).
const PRELUDE = `var __stremioPreparation = (${createPreparationRuntime.toString()})(require("fs"));
var __stremioTuning = {
    blocks: (${createBlockRace.toString()})(Date.now, ${CRITICAL_BLOCK_RETRY_MS}),
    cacheLocations: (${createLocationCache.toString()})(),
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
        // Seek-strip requests already specify an exact timestamp. Keep
        // regular thumbnails and the default mid-file probe untouched.
        name: 'compact timed previews',
        find: 'thumbApi.thumbMiddleware = function(req, res) {',
        replace: `thumbApi.thumbMiddleware = function(req, res) {
        if (req.query.preview === "384" && typeof req.query.at === "string" &&
                /^[0-9]{1,7}$/.test(req.query.at) && !req.query.from &&
                /^[a-f0-9]{40}$/i.test(req.params.first) && /^[0-9]+$/.test(req.params.second) && req.params.from) {
            return common.serveFfmpeg(["-ss", req.query.at, "-threads", "2", "-filter_threads", "1",
                "-i", req.params.from, "-vf", "scale=384:-2:flags=fast_bilinear", "-vframes", "1",
                "-f", "image2", "-vcodec", "mjpeg", "pipe:1"], "image/jpg", res);
        }`,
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

module.exports = { run, guardClose, patch, PATCHES, STARVING_AHEAD_BYTES, CRITICAL_BLOCK_RETRY_MS, createPreparationRuntime, createLocationCache, createBlockRace };

if (require.main === module) {
    run(process.env.STREMIO_SERVER_JS || path.join(__dirname, 'server.js'));
}
