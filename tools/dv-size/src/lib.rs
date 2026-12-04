use dolby_vision::rpu::{dovi_rpu::DoviRpu, ConversionMode};
/// Rewrites a length-prefixed (4-byte) HEVC sample: every DV RPU NAL (type 62) becomes profile 8.1.
/// Returns the new length, or -1 if nothing was converted (caller keeps the original sample).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn dv_convert_sample(inp: *const u8, len: usize, out: *mut u8, cap: usize) -> isize {
    let src = unsafe { std::slice::from_raw_parts(inp, len) };
    let dst = unsafe { std::slice::from_raw_parts_mut(out, cap) };
    let (mut i, mut o, mut done) = (0usize, 0usize, false);
    while i + 4 <= len {
        let n = u32::from_be_bytes([src[i], src[i + 1], src[i + 2], src[i + 3]]) as usize;
        if i + 4 + n > len { return -1; }
        let nal = &src[i + 4..i + 4 + n];
        let mut piece: std::borrow::Cow<[u8]> = nal.into();
        if n > 2 && (nal[0] >> 1) & 0x3f == 62 {
            if let Ok(mut rpu) = DoviRpu::parse_unspec62_nalu(nal) {
                if rpu.convert_with_mode(ConversionMode::To81).is_ok() {
                    if let Ok(w) = rpu.write_hevc_unspec62_nalu() { piece = w.into(); done = true; }
                }
            }
        }
        if o + 4 + piece.len() > cap { return -1; }
        dst[o..o + 4].copy_from_slice(&(piece.len() as u32).to_be_bytes());
        dst[o + 4..o + 4 + piece.len()].copy_from_slice(&piece);
        o += 4 + piece.len();
        i += 4 + n;
    }
    if done { o as isize } else { -1 }
}

/// JNI entry: DoviConvert.convert(ByteBuffer in, int len, ByteBuffer out): int. Both buffers are direct.
/// JNIEnv is a pointer to the JNI function table; slots 230/231 are GetDirectBufferAddress/Capacity (JNI spec).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_com_bchoor_marquee_DoviConvert_convert(
    env: *mut *const *const core::ffi::c_void, _cls: *mut core::ffi::c_void,
    inp: *mut core::ffi::c_void, len: i32, out: *mut core::ffi::c_void) -> i32 {
    type Addr = unsafe extern "C" fn(*mut *const *const core::ffi::c_void, *mut core::ffi::c_void) -> *mut u8;
    type Cap = unsafe extern "C" fn(*mut *const *const core::ffi::c_void, *mut core::ffi::c_void) -> i64;
    unsafe {
        let t = *env;
        let addr: Addr = core::mem::transmute(*t.add(230));
        let cap: Cap = core::mem::transmute(*t.add(231));
        let (i, o, c) = (addr(env, inp), addr(env, out), cap(env, out));
        if i.is_null() || o.is_null() || len < 0 || c <= 0 { return -1; }
        dv_convert_sample(i, len as usize, o, c as usize) as i32
    }
}
