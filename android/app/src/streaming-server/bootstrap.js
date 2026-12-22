// Starts Stremio's server.js on the phone (core/src/node.rs runs this file).
'use strict';

const os = require('os');

// Android 11+ does not let apps read the network interfaces this way: Node
// throws, and the server calls it to list its addresses. No list is better
// than no server.
const networkInterfaces = os.networkInterfaces;
os.networkInterfaces = function () {
    try {
        return networkInterfaces.call(os);
    } catch (error) {
        return {};
    }
};

// A bug in one request must not take the server down: there is nobody to
// restart it.
process.on('uncaughtException', (error) => {
    console.error('[streaming-server] uncaught:', error && error.stack ? error.stack : error);
});

// The official app's server takes 11470 (and 12470) and moves up to 11474
// when they are busy: on a phone with both apps, the two servers used to
// answer each other's requests. This one keeps to 11490-11494 and 12490,
// and writes the port it got where the app reads it.
const http = require('http');
const net = require('net');
const fs = require('fs');
const path = require('path');
const portFile = path.join(process.env.APP_PATH || '.', 'port');
function ours(port) {
    if (port >= 11470 && port <= 11474) return port + 20;
    if (port === 12470) return 12490;
    return port;
}
// On net.Server, which every server inherits listen from: server.js's HTTPS
// endpoint comes from its own wrapper module, not from Node's https.
{
    const listen = net.Server.prototype.listen;
    net.Server.prototype.listen = function (port, ...rest) {
        if (typeof port === 'number') port = ours(port);
        else if (port && typeof port === 'object' && typeof port.port === 'number') port = { ...port, port: ours(port.port) };
        return listen.call(this, port, ...rest);
    };
}
const listenHttp = http.Server.prototype.listen;
let engineFound = false;
http.Server.prototype.listen = function (...args) {
    if (!engineFound && typeof args[0] === 'number' && args[0] >= 11470 && args[0] <= 11474) {
        this.once('listening', () => {
            if (engineFound) return;
            engineFound = true;
            try { fs.writeFileSync(portFile, String(this.address().port)); } catch (error) { console.error(error); }
        });
    }
    return listenHttp.apply(this, args);
};

// The official default on Android is no disk cache (server-tuning.js tells
// why that stalls slow connections). Installs from before that change have
// cacheSize 0 saved: move them to 1 GiB once; choosing "no cache" in the
// settings afterwards sticks.
{
    const settingsFile = path.join(process.env.APP_PATH || '.', 'server-settings.json');
    const marker = path.join(process.env.APP_PATH || '.', 'cache-default-v1');
    try {
        if (!fs.existsSync(marker)) {
            if (fs.existsSync(settingsFile)) {
                const settings = JSON.parse(fs.readFileSync(settingsFile, 'utf8'));
                if (settings.cacheSize === 0) {
                    settings.cacheSize = 1073741824;
                    fs.writeFileSync(settingsFile, JSON.stringify(settings, null, 4));
                }
            }
            fs.writeFileSync(marker, '');
        }
    } catch (error) {
        console.error('[streaming-server] cache default:', error);
    }
}

// Extras of whoever built the app (local/index.js), not in the repository.
if (fs.existsSync(path.join(__dirname, 'local.js'))) require('./local.js');

console.log(`[streaming-server] node ${process.version}, home ${process.env.APP_PATH}`);
require('./server-tuning.js').run(path.join(__dirname, 'server.js'));
