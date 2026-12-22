const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createPreparationRuntime, createLocationCache, createStoreOpener, createSceneFrames, patch, PATCHES } = require('../android/app/src/streaming-server/server-tuning');
const fs = require('node:fs');
const vm = require('node:vm');

function fixture() {
    let clock = 0, pieces = new Set(), free = 100 * 1024 ** 3;
    const events = [], selections = [];
    const file = { offset: 0, length: 100 * 1024 ** 2 };
    const engine = { infoHash: 'a'.repeat(40), torrent: { pieceLength: 1024 ** 2, files: [file] },
        bitfield: { get: i => pieces.has(i) }, options: {},
        select: (from, to) => { const s = { from, to, offset: 0 }; selections.push(s); return s; },
        deselect: s => selections.splice(selections.indexOf(s), 1),
        swarm: { resume() {}, downloadSpeed: () => 1024 ** 2 } };
    const api = createPreparationRuntime({ statfsSync: () => ({ bavail: free, bsize: 1 }) }, () => clock);
    function request(body = {}, index = '0') {
        let status, data;
        api.prepare({ params: { infoHash: engine.infoHash, idx: index }, body: { token: 'test-token', ...body } },
            { writeHead: code => status = code, end: text => data = JSON.parse(text) },
            () => engine, { getCachePath: () => '.', emit: (...args) => events.push(args) }, () => 0);
        return { status, ...data };
    }
    return { api, engine, file, events, selections, request, pieces,
        time: n => clock = n, free: n => free = n, close: () => request({cancel:true}) };
}

test('all bundle patches match once and produce valid JS', () => {
    const output = patch(fs.readFileSync(require('node:path').join(__dirname, '../android/app/build/generated/serverAssets/streaming-server/server.js'), 'utf8'));
    assert.equal(output.applied.length, PATCHES.length);
    new vm.Script(output.source);
});
test('progress counts only contiguous pieces and respects file offsets', () => {
    const f = fixture();
    f.pieces.add(0); f.pieces.add(2);
    assert.equal(f.api.progress(f.engine, f.file), 1024 ** 2);
    f.file.offset = 512 * 1024;
    assert.equal(f.api.progress(f.engine, f.file), 512 * 1024);
});
test('unknown duration waits for full download; same lease does not select twice', () => {
    const f = fixture();
    assert.equal(f.request().fullDownload, true);
    assert.equal(f.request().ready, false);
    assert.equal(f.selections.length, 1);
    for (let i = 0; i < 100; i++) f.pieces.add(i);
    assert.equal(f.request().ready, true);
    f.close();
    assert.equal(f.selections.length, 0);
    assert.deepEqual(f.events.map(e => e[0]), ['stream-open', 'stream-close']);
});
test('known duration waits for safety buffer and measurement window', () => {
    const f = fixture();
    for (let i = 0; i < 50; i++) f.pieces.add(i);
    assert.equal(f.request({durationSeconds:200}).ready, false);
    f.time(9000);
    assert.equal(f.request({durationSeconds:200}).ready, true);
    f.close();
});
test('temporary cache budget reverts after lease expires', () => {
    const f = fixture();
    f.request();
    assert.equal(f.api.budget(1), f.file.length);
    f.time(31000); f.api.expire();
    assert.equal(f.api.budget(1), 1);
    assert.equal(f.api.active(f.engine.infoHash), false);
    assert.equal(f.selections.length, 0);
});
test('rejects low disk space, memory cache and invalid files without selecting', () => {
    const f = fixture();
    f.free(1);
    assert.equal(f.request().error, 'insufficient_disk_space');
    f.engine.buffer = 1;
    assert.equal(f.request().error, 'disk_cache_required');
    assert.equal(f.request({}, '99').error, 'invalid_file');
    assert.equal(f.request({token:'!'}).error, 'invalid_request');
    assert.equal(f.selections.length, 0);
});
test('a stale cancel does not cancel another viewer', () => {
    const f = fixture();
    f.request();
    f.request({token:'other-token',cancel:true});
    assert.equal(f.selections.length, 1);
    f.close();
});

test('packed progress stops at every gap, including invalidated pieces', () => {
    const f = fixture();
    const buffer = Buffer.alloc(16, 255);
    f.engine.bitfield = { buffer, get: i => !!(buffer[i >> 3] & (128 >> (i % 8))) };
    f.file.offset = 3;
    f.file.length = 999;
    f.engine.torrent.pieceLength = 10;
    for (let gap = 101; gap >= 0; gap--) {
        buffer.fill(255);
        buffer[gap >> 3] &= ~(128 >> (gap % 8));
        assert.equal(f.api.progress(f.engine, f.file), Math.max(0, Math.min(999, gap * 10 - 3)));
    }
});

test('drive list is looked up once, shared, and refreshed in the background', () => {
    let clock = 0, lookups = 0, pending = [];
    const cached = createLocationCache(() => clock, 60000);
    const lookup = cb => { lookups++; pending.push(cb); };
    const results = [];
    cached((err, v) => results.push(v), lookup);
    cached((err, v) => results.push(v), lookup);
    assert.equal(lookups, 1);
    pending.shift()(null, ['C:\\']);
    assert.deepEqual(results, [['C:\\'], ['C:\\']]);
    cached((err, v) => results.push(v), lookup);
    assert.equal(lookups, 1);
    clock = 61000;
    cached((err, v) => results.push(v), lookup);
    assert.equal(lookups, 2, 'stale list triggers one refresh');
    assert.equal(results.length, 4, 'stale list still answers at once');
    pending.shift()(null, ['C:\\', 'D:\\']);
    cached((err, v) => results.push(v), lookup);
    assert.deepEqual(results.at(-1), ['C:\\', 'D:\\']);
});

test('closing a file that was never opened does not take the server down', async () => {
    const { guardClose } = require('../android/app/src/streaming-server/server-tuning.js');
    const closed = [];
    const fakeFs = { close(fd, callback) { if (typeof fd !== 'number') throw new TypeError('fd must be a number'); closed.push(fd); callback(null); } };
    guardClose(fakeFs);
    await new Promise((resolve) => fakeFs.close(null, resolve));
    await new Promise((resolve) => fakeFs.close(7, resolve));
    assert.deepStrictEqual(closed, [7]);
});

test('a late block of a critical piece is asked again from another peer', () => {
    const { createBlockRace } = require('../android/app/src/streaming-server/server-tuning.js');
    let clock = 0;
    const blocks = createBlockRace(() => clock, 700);
    // Two blocks; PieceBuffer-like: reserve hands out each block once.
    let next = 0;
    const piece = { parts: 2, buffer: [], reserve: () => (next < 2 ? next++ : -1) };
    const slow = {}, fast = {};
    assert.equal(blocks.reserve(piece, slow), 0);
    assert.equal(blocks.reserve(piece, slow), 1);
    assert.equal(blocks.reserve(piece, fast), -1);
    assert.equal(blocks.race(piece, fast, true), -1, 'not late yet');
    clock = 800;
    assert.equal(blocks.race(piece, fast, false), -1, 'only critical pieces race');
    assert.equal(blocks.race(piece, slow, true), -1, 'never back to the peer that has it');
    piece.buffer[0] = Buffer.alloc(1);
    assert.equal(blocks.race(piece, fast, true), 1, 'the block still missing');
    assert.equal(blocks.race(piece, fast, true), -1, 'raced once per wait');
    clock = 1600;
    assert.equal(blocks.race(piece, slow, true), 1, 'late again: back to another peer');
});

test('the prelude the patched server runs evaluates on its own', () => {
    // Helpers become text in the prelude: one that reaches for a name of this
    // module would only fail when the server starts.
    const context = { require, console, Buffer, setTimeout, clearTimeout, setInterval, clearInterval, process };
    vm.runInNewContext(patch('').source, context);
    assert.equal(typeof context.__stremioTuning.blocks.race, 'function');
    assert.equal(typeof context.__stremioTuning.blocks.reserve, 'function');
    assert.equal(typeof context.__stremioTuning.sceneFrame, 'function');
});

test('bootstrap skips an empty peer and resumes on the first advertised piece', () => {
    const rule = PATCHES.find(p => p.name === 'skip peers without a piece map');
    const scan = new vm.Script(rule.replace + ' i >= 0; i--) visit(i);');
    let visits = 0;
    const state = { wire: { peerPieces: [], requests: [] }, engine: { selection: [{}] }, visit() { visits++; } };
    scan.runInNewContext(state);
    assert.equal(visits, 0);
    state.wire.peerPieces[42] = true;
    scan.runInNewContext(state);
    assert.equal(visits, 1);
    state.wire.requests.push({});
    scan.runInNewContext(state);
    assert.equal(visits, 1);
});

test('only compact timed previews bypass probing and take a keyframe', () => {
    const rule = PATCHES.find(p => p.name === 'compact timed previews');
    const thumbApi = {}, asked = [];
    const common = { handleErr: () => 'no ffmpeg' }, paths = { ffmpeg: 'ffmpeg' };
    const __stremioTuning = { sceneFrame: (ffmpeg, url, at) => asked.push([ffmpeg, url, at]) };
    vm.runInNewContext(rule.replace + 'return "probe"; };', { thumbApi, common, paths, __stremioTuning });
    const run = query => thumbApi.thumbMiddleware({ params: { first: 'a'.repeat(40), second: '0', from: 'media' }, query }, {});
    assert.equal(run({ at: '130' }), 'probe');
    assert.equal(run({ preview: '384', at: '-1' }), 'probe');
    assert.equal(run({ preview: '384' }), 'probe');
    assert.equal(run({ preview: '384', at: '99', from: 'external' }), 'probe');
    run({ preview: '384', at: '130' });
    assert.deepEqual(asked, [['ffmpeg', 'media', 130]]);
    paths.ffmpeg = null;
    assert.equal(run({ preview: '384', at: '130' }), 'no ffmpeg');
});

test('one ffmpeg pass answers the neighbouring scenes, kept for later', async () => {
    const { EventEmitter } = require('node:events');
    const passes = [];
    const spawn = (bin, args) => {
        const child = Object.assign(new EventEmitter(), { stdout: new EventEmitter(), stderr: new EventEmitter(), kill() {} });
        child.stdin = Object.assign(new EventEmitter(), { write() {}, end() {} });
        child.stderr.resume = () => {};
        passes.push({ child, args });
        return child;
    };
    const frame = createSceneFrames(spawn);
    const ask = at => {
        const res = Object.assign(new EventEmitter(), { writeHead: (status, headers) => Object.assign(res, { status, headers }), end: data => res.body = String(data) });
        frame('ffmpeg', 'media', at, res);
        return res;
    };
    const target = ask(100), after = ask(110), before = ask(90);
    // A new file is taken for HEVC (reader and decoder) until ffmpeg says.
    assert.equal(passes.length, 2);
    passes[0].child.stderr.emit('data', '  Duration: 00:10:00.00, start: 0.000000, bitrate: 3000 kb/s\n  Stream #0:0: Video: h264 (High)\n');
    passes.slice(0, 2).forEach(pass => pass.child.emit('close'));
    assert.equal(passes.length, 3);
    const { child, args } = passes[2];
    assert.equal(args[args.indexOf('-ss') + 1], '90');
    assert.ok(args.includes('nokey'));
    for (const time of [89, 99.5, 109, 118, 128]) {
        child.stderr.emit('data', `[Parsed_showinfo_1 @ 0] n: 0 pts: 1 pts_time:${time} fmt\n`);
        child.stdout.emit('data', Buffer.from(`--ffmpeg\r\nContent-type: image/jpeg\r\nContent-length: 4\r\n\r\nf${String(Math.round(time)).padStart(3, '0')}\r\n`));
    }
    assert.deepEqual([before, target, after].map(res => res.body), ['f089', 'f100', 'f109']);
    assert.equal(target.headers['X-Frame-Time'], '99500');
    child.emit('close');
    assert.equal(ask(120).body, 'f118');
    assert.equal(passes.length, 3, 'from memory');
    // Nothing came out: an error, not a wait without end.
    const lost = ask(500);
    passes[3].child.emit('close');
    assert.equal(lost.status, 500);
});

test('a scene in a piece not downloaded yet does not hold the target', t => {
    const { EventEmitter } = require('node:events');
    t.mock.timers.enable({ apis: ['setTimeout'] });
    const passes = [];
    const frame = createSceneFrames((bin, args) => {
        const child = Object.assign(new EventEmitter(), { stdout: new EventEmitter(), stderr: new EventEmitter() });
        child.stdin = Object.assign(new EventEmitter(), { write() {}, end() {} });
        child.kill = () => child.emit('close');
        passes.push(args);
        return child;
    });
    const ask = at => {
        const res = Object.assign(new EventEmitter(), { writeHead: status => res.status = status, end() {} });
        frame('ffmpeg', 'media', at, res);
        return res;
    };
    const first = ask(2000);
    first.emit('close');
    const scenes = [100, 90, 110, 80, 120].map(ask);
    t.mock.timers.tick(1000);
    const from = args => args[args.indexOf('-ss') + 1];
    assert.equal(from(passes[2]), '80');
    t.mock.timers.tick(2600);
    assert.equal(from(passes[4]), '100');
    assert.ok(scenes.every(res => res.status === undefined), 'still waited for');
});

test('a film file takes only what is downloaded', { skip: process.platform !== 'win32' }, () => {
    const os = require('node:os'), path = require('node:path');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'store-')), file = path.join(dir, '0');
    const calls = [];
    const open = createStoreOpener((...args) => { calls.push(args[0]); return require('node:child_process').spawnSync(...args); });
    try {
        fs.closeSync(open(fs, file, 1024));
        assert.equal(calls.length, 0);
        fs.unlinkSync(file);
        const fd = open(fs, file, 4 * 1024 ** 3);
        fs.writeSync(fd, Buffer.alloc(16384, 7), 0, 16384, 200 * 1024 ** 2);
        fs.closeSync(fd);
        const flag = require('node:child_process').spawnSync('fsutil', ['sparse', 'queryrange', file]);
        assert.match(String(flag.stdout), /0xc80\d{4}/i);
        fs.closeSync(open(fs, file, 4 * 1024 ** 3));
        assert.equal(calls.length, 1, 'only when created');
    } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
