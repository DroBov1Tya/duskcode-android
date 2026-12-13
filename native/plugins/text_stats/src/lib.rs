//! ABI v1. Each packaged plugin exports a single function.
/// Count Unicode scalar values in a UTF-8 string.
///
/// # Safety
/// The caller must provide a readable buffer of `len` bytes for the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn dusk_run_v1(data: *const u8, len: usize) -> i64 {
    std::str::from_utf8(std::slice::from_raw_parts(data, len))
        .map(|text| text.chars().count() as i64)
        .unwrap_or(-1)
}

#[test]
fn counts_characters() {
    let text = "Я🧑";
    assert_eq!(unsafe { dusk_run_v1(text.as_ptr(), text.len()) }, 2);
}
