//! Operations on the exact Win32 child bound by focus::Identity.
//! Only system messages below WM_USER carry buffers across process boundaries.
use super::{
    focus::{Native, ProbeResult, Rejection, Source},
    snapshot::{MAX_TEXT_UNITS, Reading},
};
use windows::{
    Win32::{
        Foundation::{HWND, LPARAM, WPARAM},
        UI::{
            Controls::{EM_GETLIMITTEXT, EM_GETSEL, EM_REPLACESEL, EM_SETSEL},
            WindowsAndMessaging::{
                SMTO_ABORTIFHUNG, SMTO_BLOCK, SMTO_ERRORONEXIT, SendMessageTimeoutW, WM_GETTEXT,
                WM_GETTEXTLENGTH,
            },
        },
    },
    core::{BSTR, w},
};
use zeroize::Zeroizing;

// Scintilla exposes a Pane, without UIA text or read-only state on Notepad3.
// These are scalar queries only. Never send a remote pointer or read byte by byte.
const SCI_GETLENGTH: u32 = 2006;
const SCI_GETUNDOCOLLECTION: u32 = 2019;
const SCI_GETREADONLY: u32 = 2140;
const SCI_GETDOCPOINTER: u32 = 2357;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Edit {
    Plain,
    Rich,
    Scintilla(usize),
}

impl Native {
    // SAFETY: For pointer parameters callers must supply the documented buffers
    // for a system-marshalled message to a verified foreign process.
    unsafe fn message(self, code: u32, wparam: usize, lparam: isize) -> ProbeResult<usize> {
        let mut result = 0;
        // SAFETY: See caller contract. Never wait indefinitely on a target.
        let sent = unsafe {
            SendMessageTimeoutW(
                HWND(self.hwnd as *mut _),
                code,
                WPARAM(wparam),
                LPARAM(lparam),
                SMTO_ABORTIFHUNG | SMTO_BLOCK | SMTO_ERRORONEXIT,
                80,
                Some(&mut result),
            )
        };
        if sent.0 == 0 {
            return Err(Rejection::Unsupported);
        }
        Ok(result)
    }

    pub(super) fn scalar(self, message: u32) -> ProbeResult<usize> {
        // SAFETY: Zero-argument scalar control queries only.
        unsafe { self.message(message, 0, 0) }
    }

    pub(super) fn scintilla(self) -> ProbeResult<Edit> {
        if self.scalar(SCI_GETREADONLY)? != 0 {
            return Err(Rejection::ReadOnly);
        }
        let id = self.scalar(SCI_GETDOCPOINTER)?;
        if id == 0 {
            return Err(Rejection::Unsupported);
        }
        Ok(Edit::Scintilla(id))
    }

    fn text(self) -> ProbeResult<BSTR> {
        let capacity = self.scalar(WM_GETTEXTLENGTH)?.min(MAX_TEXT_UNITS + 1) + 2;
        let mut buffer = Zeroizing::new(vec![0xffffu16; capacity]);
        // SAFETY: WM_GETTEXT is system marshalled. Capacity is in UTF-16 units
        // and includes a terminator. Some controls include NUL in the result.
        unsafe { self.message(WM_GETTEXT, capacity, buffer.as_mut_ptr() as isize)? };
        let end = buffer
            .iter()
            .position(|unit| *unit == 0)
            .ok_or(Rejection::Unsupported)?;
        Ok(BSTR::from_wide(&buffer[..end]))
    }

    pub(super) fn read_document(self) -> ProbeResult<Reading> {
        let raw = self.text()?;
        if raw.len() <= MAX_TEXT_UNITS {
            // Scintilla selection positions count bytes. Check that WM_GETTEXT
            // did not silently truncate the UTF-8 document (including at NUL).
            let bytes = char::decode_utf16(raw.iter().copied()).try_fold(0, |n, ch| {
                ch.map(|ch| n + ch.len_utf8())
                    .map_err(|_| Rejection::Unsupported)
            })?;
            if self.scalar(SCI_GETLENGTH)? != bytes {
                return Err(Rejection::Unsupported);
            }
        }
        Ok(Reading::new(Source::Native, raw))
    }

    pub(super) fn extent(self, edit: Edit) -> ProbeResult<usize> {
        match edit {
            Edit::Plain => {
                let length = self.scalar(WM_GETTEXTLENGTH)?;
                (length <= MAX_TEXT_UNITS && length <= self.scalar(EM_GETLIMITTEXT)?)
                    .then_some(length)
                    .ok_or(Rejection::Unsupported)
            }
            Edit::Rich => {
                // WM_GETTEXT emits CRLF, but RichEdit uses one character
                // position per paragraph break and per inline object.
                let text = self.text()?;
                if text.len() > MAX_TEXT_UNITS {
                    return Err(Rejection::Unsupported);
                }
                Ok(text.len() - text.windows(2).filter(|pair| *pair == [13, 10]).count())
            }
            Edit::Scintilla(_) => {
                if self.scalar(SCI_GETUNDOCOLLECTION)? != 1 {
                    return Err(Rejection::Unsupported);
                }
                self.scalar(SCI_GETLENGTH)
            }
        }
    }

    pub(super) fn select_all(self, length: usize) -> ProbeResult<()> {
        // SAFETY: Scalar parameters only, bound to the original editor.
        // RichEdit includes a synthetic final paragraph in the -1 sentinel.
        unsafe { self.message(EM_SETSEL, 0, length as isize)? };
        Ok(())
    }

    pub(super) fn selection_covers(self, length: usize) -> bool {
        let (mut start, mut end) = (u32::MAX, u32::MAX);
        // SAFETY: EM_GETSEL marshals these two DWORD output parameters.
        // The packed LRESULT alone cannot represent a 65,536-unit selection.
        let result = unsafe {
            self.message(
                EM_GETSEL,
                (&raw mut start) as usize,
                (&raw mut end) as isize,
            )
        };
        result.is_ok() && length != 0 && start == 0 && end as usize == length
    }

    pub(super) fn replace_selection(self) -> ProbeResult<()> {
        // SAFETY: EM_REPLACESEL is system marshalled. A static NUL-terminated
        // string replaces the verified selection and TRUE preserves Undo.
        unsafe { self.message(EM_REPLACESEL, 1, w!("").as_ptr() as isize)? };
        Ok(())
    }
}
