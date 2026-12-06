//! The streaming server on the phone itself: Node.js for Android
//! (nodejs-mobile's `libnode.so`, loaded by the app with
//! `System.loadLibrary("node")`) running Stremio's `server.js`, the same
//! script the desktop app runs. It listens on port 11470 like on a PC, and
//! the proxy in [`crate::server`] points at it.
//!
//! `node::Start` never returns and can run once per process: it gets its own
//! thread and the first call wins.

use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::atomic::{AtomicBool, Ordering};

const RTLD_NOW: c_int = 2;
/// V8 needs a deep stack for server.js (big webpack bundle).
const NODE_STACK: usize = 16 * 1024 * 1024;

extern "C" {
    fn dlopen(name: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn dlerror() -> *const c_char;
    fn dup2(old: c_int, new: c_int) -> c_int;
}

static STARTED: AtomicBool = AtomicBool::new(false);

fn last_dl_error() -> String {
    // SAFETY: dlerror returns null or a NUL-terminated string owned by libdl.
    unsafe {
        let error = dlerror();
        if error.is_null() {
            "unknown error".into()
        } else {
            CStr::from_ptr(error).to_string_lossy().into_owned()
        }
    }
}

/// Starts `node <script>` with `home` as HOME/APP_PATH (the server keeps its
/// settings and torrent cache there) and stdout/stderr appended to `log`.
/// Returns Ok if it is running (also when it already was).
pub fn start(script: &str, home: &str, log: &str) -> Result<(), String> {
    if STARTED.swap(true, Ordering::SeqCst) {
        return Ok(());
    }
    let result = launch(script, home, log);
    if result.is_err() {
        STARTED.store(false, Ordering::SeqCst);
    }
    result
}

pub fn running() -> bool {
    STARTED.load(Ordering::SeqCst)
}

type NodeStart = unsafe extern "C" fn(c_int, *mut *mut c_char) -> c_int;

fn launch(script: &str, home: &str, log: &str) -> Result<(), String> {
    let library = CString::new("libnode.so").unwrap();
    // SAFETY: plain libdl calls; the library is already loaded by the JVM.
    let start: NodeStart = unsafe {
        let handle = dlopen(library.as_ptr(), RTLD_NOW);
        if handle.is_null() {
            return Err(format!("libnode.so: {}", last_dl_error()));
        }
        let symbol = CString::new("_ZN4node5StartEiPPc").unwrap(); // node::Start(int, char**)
        let address = dlsym(handle, symbol.as_ptr());
        if address.is_null() {
            return Err(format!("node::Start: {}", last_dl_error()));
        }
        std::mem::transmute::<*mut c_void, NodeStart>(address)
    };

    std::env::set_var("HOME", home);
    std::env::set_var("APP_PATH", home);
    std::env::set_var("TMPDIR", home);

    // The server's log, for diagnosis (the app has no console).
    if let Ok(file) = std::fs::OpenOptions::new().create(true).append(true).open(log) {
        use std::os::fd::IntoRawFd;
        let fd = file.into_raw_fd(); // kept open for the life of the process
        // SAFETY: dup2 on descriptors this process owns.
        unsafe {
            dup2(fd, 1);
            dup2(fd, 2);
        }
    }

    // Node wants its arguments in one contiguous block (libuv rewrites it
    // for the process title).
    let args = ["node", script];
    let mut block: Vec<u8> = Vec::new();
    let mut offsets = Vec::new();
    for arg in args {
        offsets.push(block.len());
        block.extend_from_slice(arg.as_bytes());
        block.push(0);
    }
    std::thread::Builder::new()
        .name("streaming-server".into())
        .stack_size(NODE_STACK)
        .spawn(move || {
            let mut block = block; // lives as long as node (forever)
            let base = block.as_mut_ptr() as *mut c_char;
            // SAFETY: each offset points at a NUL-terminated string inside `block`.
            let mut argv: Vec<*mut c_char> = offsets.iter().map(|&offset| unsafe { base.add(offset) }).collect();
            argv.push(std::ptr::null_mut());
            // SAFETY: node::Start(argc, argv) with a valid, NULL-terminated argv.
            let code = unsafe { start(offsets.len() as c_int, argv.as_mut_ptr()) };
            eprintln!("streaming server stopped ({code})");
            STARTED.store(false, Ordering::SeqCst);
            std::mem::forget(block);
        })
        .map_err(|error| error.to_string())?;
    Ok(())
}
