use anyhow::Result;
use libloading::{Library, Symbol};
use std::path::PathBuf;

pub struct Plugins(pub PathBuf);
impl Plugins {
    pub fn text_stats(&self, text: &str) -> Result<i64> {
        // Only resolve the APK's own library. Both ABI and filename are fixed here.
        unsafe {
            let lib = Library::new(self.0.join("libtext_stats.so"))?;
            let run: Symbol<unsafe extern "C" fn(*const u8, usize) -> i64> =
                lib.get(b"dusk_run_v1")?;
            Ok(run(text.as_ptr(), text.len()))
        }
    }
}
