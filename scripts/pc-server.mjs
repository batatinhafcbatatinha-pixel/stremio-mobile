// Stremio's streaming server on a PC, for phones and TVs on the network (the
// old desktop shell used to run it; the native desktop app does not need it).
//   node scripts/pc-server.mjs
// Downloads Stremio's official server.js once (checked by SHA-256, the same
// version the Android app bundles) and runs it through server-tuning.js.
// FFMPEG_BIN / FFPROBE_BIN point it to ffmpeg when it is not on PATH.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const VERSION = '4.23.0';
const SHA256 = '0a69dfdac6e08845bac3c33fe89c25f14c8c299d8f2bb2744576495a60dc43e8';
const here = dirname(fileURLToPath(import.meta.url));
const cache = join(process.env.LOCALAPPDATA || process.env.XDG_CACHE_HOME || join(homedir(), '.cache'), 'stremio-pc-server');
const serverJs = join(cache, `server-${VERSION}.js`);
const sha = (bytes) => createHash('sha256').update(bytes).digest('hex');

if (!existsSync(serverJs) || sha(readFileSync(serverJs)) !== SHA256) {
    const url = `https://dl.strem.io/server/v${VERSION}/desktop/server.js`;
    console.log(`Downloading ${url}`);
    const response = await fetch(url);
    if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
    const bytes = Buffer.from(await response.arrayBuffer());
    if (sha(bytes) !== SHA256) throw new Error(`${url}: SHA-256 ${sha(bytes)}, expected ${SHA256}`);
    mkdirSync(cache, { recursive: true });
    writeFileSync(serverJs, bytes);
}
createRequire(import.meta.url)(join(here, '../android/app/src/streaming-server/server-tuning.js')).run(serverJs);
