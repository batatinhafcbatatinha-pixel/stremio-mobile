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

console.log(`[streaming-server] node ${process.version}, home ${process.env.APP_PATH}`);
require('./server.js');
