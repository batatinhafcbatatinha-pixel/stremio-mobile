//! A second, hidden libmpv: sound for the subtitles and the intros, pictures
//! for the scenes. The film itself plays in the interface's own (Player.swift).

use std::ffi::{c_char, c_double, c_int, c_void, CString};

#[repr(C)]
struct Handle(c_void);
#[repr(C)]
struct RenderContext(c_void);

#[repr(C)]
struct RenderParam {
    kind: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct Event {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

const PARAM_END: c_int = 0;
const PARAM_API_TYPE: c_int = 1;
const PARAM_SW_SIZE: c_int = 17;
const PARAM_SW_FORMAT: c_int = 18;
const PARAM_SW_STRIDE: c_int = 19;
const PARAM_SW_POINTER: c_int = 20;
const UPDATE_FRAME: u64 = 1;
const FORMAT_FLAG: c_int = 3;
const FORMAT_DOUBLE: c_int = 5;
const EVENT_NONE: c_int = 0;

extern "C" {
    fn mpv_create() -> *mut Handle;
    fn mpv_initialize(handle: *mut Handle) -> c_int;
    fn mpv_set_option_string(handle: *mut Handle, name: *const c_char, value: *const c_char) -> c_int;
    fn mpv_command(handle: *mut Handle, args: *mut *const c_char) -> c_int;
    fn mpv_get_property(handle: *mut Handle, name: *const c_char, format: c_int, data: *mut c_void) -> c_int;
    fn mpv_set_property_string(handle: *mut Handle, name: *const c_char, value: *const c_char) -> c_int;
    fn mpv_wait_event(handle: *mut Handle, timeout: c_double) -> *mut Event;
    fn mpv_terminate_destroy(handle: *mut Handle);
    fn mpv_render_context_create(context: *mut *mut RenderContext, handle: *mut Handle, params: *mut RenderParam) -> c_int;
    fn mpv_render_context_update(context: *mut RenderContext) -> u64;
    fn mpv_render_context_render(context: *mut RenderContext, params: *mut RenderParam) -> c_int;
    fn mpv_render_context_free(context: *mut RenderContext);
}

fn c(text: &str) -> CString {
    CString::new(text.replace('\0', "")).unwrap_or_default()
}

pub struct Mpv {
    handle: *mut Handle,
}

// libmpv's functions may be called from any thread.
unsafe impl Send for Mpv {}
unsafe impl Sync for Mpv {}

impl Mpv {
    pub fn new(options: &[(&str, &str)]) -> Result<Mpv, String> {
        // SAFETY: the calls of libmpv's client.h, on a handle checked first.
        unsafe {
            let handle = mpv_create();
            if handle.is_null() {
                return Err("mpv_create failed".into());
            }
            for (name, value) in options {
                mpv_set_option_string(handle, c(name).as_ptr(), c(value).as_ptr());
            }
            if mpv_initialize(handle) < 0 {
                mpv_terminate_destroy(handle);
                return Err("mpv_initialize failed".into());
            }
            Ok(Mpv { handle })
        }
    }

    pub fn command(&self, args: &[&str]) {
        let owned: Vec<CString> = args.iter().map(|a| c(a)).collect();
        let mut pointers: Vec<*const c_char> = owned.iter().map(|a| a.as_ptr()).chain([std::ptr::null()]).collect();
        unsafe { mpv_command(self.handle, pointers.as_mut_ptr()) };
        self.drain();
    }

    /// Nobody reads the events; left alone they fill the queue.
    fn drain(&self) {
        unsafe {
            while let Some(event) = mpv_wait_event(self.handle, 0.0).as_ref() {
                if event.event_id == EVENT_NONE {
                    break;
                }
            }
        }
    }

    pub fn get_f64(&self, name: &str) -> Option<f64> {
        let mut value: c_double = 0.0;
        let status = unsafe { mpv_get_property(self.handle, c(name).as_ptr(), FORMAT_DOUBLE, (&raw mut value).cast()) };
        (status >= 0).then_some(value)
    }

    pub fn get_flag(&self, name: &str) -> Option<bool> {
        let mut value: c_int = 0;
        let status = unsafe { mpv_get_property(self.handle, c(name).as_ptr(), FORMAT_FLAG, (&raw mut value).cast()) };
        (status >= 0).then_some(value != 0)
    }

    pub fn set_string(&self, name: &str, value: &str) {
        unsafe { mpv_set_property_string(self.handle, c(name).as_ptr(), c(value).as_ptr()) };
    }
}

impl Drop for Mpv {
    fn drop(&mut self) {
        unsafe { mpv_terminate_destroy(self.handle) };
    }
}

/// mpv drawing into memory: no window, no encoder. Dropped before its `Mpv`.
pub struct Canvas {
    context: *mut RenderContext,
}

unsafe impl Send for Canvas {}

impl Canvas {
    /// `player` has to have been made with vo=libmpv.
    pub fn new(player: &Mpv) -> Result<Canvas, String> {
        let kind = c("sw");
        let mut params = [
            RenderParam { kind: PARAM_API_TYPE, data: kind.as_ptr() as *mut c_void },
            RenderParam { kind: PARAM_END, data: std::ptr::null_mut() },
        ];
        let mut context = std::ptr::null_mut();
        let status = unsafe { mpv_render_context_create(&mut context, player.handle, params.as_mut_ptr()) };
        if status < 0 || context.is_null() {
            return Err(format!("mpv_render_context_create: {status}"));
        }
        Ok(Canvas { context })
    }

    /// Whether mpv has a new picture to draw.
    pub fn fresh(&self) -> bool {
        unsafe { mpv_render_context_update(self.context) & UPDATE_FRAME != 0 }
    }

    /// The picture, `width` a multiple of 16.
    pub fn draw(&self, width: u32, height: u32) -> Option<image::RgbImage> {
        let mut size = [width as c_int, height as c_int];
        let mut stride = width as usize * 4;
        let format = c("rgb0");
        // mpv wants rows aligned to 64 bytes.
        let mut pixels = vec![0u128; (stride * height as usize).div_ceil(16) + 4];
        let start = pixels.as_mut_ptr().cast::<u8>();
        let offset = start.align_offset(64);
        let mut params = [
            RenderParam { kind: PARAM_SW_SIZE, data: size.as_mut_ptr().cast() },
            RenderParam { kind: PARAM_SW_FORMAT, data: format.as_ptr() as *mut c_void },
            RenderParam { kind: PARAM_SW_STRIDE, data: (&raw mut stride).cast() },
            // SAFETY: the 64 bytes over leave room for the offset.
            RenderParam { kind: PARAM_SW_POINTER, data: unsafe { start.add(offset) }.cast() },
            RenderParam { kind: PARAM_END, data: std::ptr::null_mut() },
        ];
        if unsafe { mpv_render_context_render(self.context, params.as_mut_ptr()) } < 0 {
            return None;
        }
        let bytes = unsafe { std::slice::from_raw_parts(start.add(offset), stride * height as usize) };
        let rgb: Vec<u8> = bytes.chunks_exact(4).flat_map(|p| [p[0], p[1], p[2]]).collect();
        image::RgbImage::from_raw(width, height, rgb)
    }
}

impl Drop for Canvas {
    fn drop(&mut self) {
        unsafe { mpv_render_context_free(self.context) };
    }
}
