//! The few file calls the core makes (catalog cache, user data, TMDB cache, device code).
//! Apps: std::fs. Samsung TV (WebAssembly): the page's file store (src/web.rs), which the app's
//! Kotlin side shares, kept in memory and saved to the browser's storage.

#[cfg(not(target_arch = "wasm32"))]
#[allow(unused_imports)] // remove_file: tests only here
pub use std::fs::{read, read_to_string, remove_file, rename, write};

#[cfg(target_arch = "wasm32")]
mod imp {
    use std::io::{Error, ErrorKind, Result};

    pub fn read(path: impl AsRef<str>) -> Result<Vec<u8>> {
        crate::web::vfs_read(path.as_ref()).ok_or_else(|| Error::from(ErrorKind::NotFound))
    }
    pub fn read_to_string(path: impl AsRef<str>) -> Result<String> {
        String::from_utf8(read(path)?).map_err(|e| Error::new(ErrorKind::InvalidData, e))
    }
    pub fn write(path: impl AsRef<str>, bytes: impl AsRef<[u8]>) -> Result<()> {
        crate::web::vfs_write(path.as_ref(), bytes.as_ref());
        Ok(())
    }
    pub fn rename(from: impl AsRef<str>, to: impl AsRef<str>) -> Result<()> {
        let b = read(from.as_ref())?;
        write(to, b)?;
        remove_file(from)
    }
    pub fn remove_file(path: impl AsRef<str>) -> Result<()> {
        crate::web::vfs_remove(path.as_ref());
        Ok(())
    }
}
#[cfg(target_arch = "wasm32")]
pub use imp::*;
