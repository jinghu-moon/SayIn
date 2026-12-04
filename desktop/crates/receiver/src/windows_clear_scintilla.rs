//! Address the focused Scintilla control directly, using only scalar messages.
use crate::{
    Error, Result,
    ledger::InputOutcome,
    windows_clear::window_class,
    windows_input::{focused_control, foreground, window_process_matches},
};
use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use std::time::{Duration, Instant};
use windows::Win32::{
    Foundation::{HWND, LPARAM, WPARAM},
    UI::{
        Input::KeyboardAndMouse::IsWindowEnabled,
        WindowsAndMessaging::{
            GA_ROOT, GetAncestor, IsWindowVisible, SMTO_ABORTIFHUNG, SMTO_BLOCK, SMTO_ERRORONEXIT,
            SendMessageTimeoutW,
        },
    },
};
use zeroize::Zeroizing;

type Window = (usize, u32, u64, u32);

// Scintilla.iface. Positions and lengths are bytes in the document's encoding.
const SCI_GETLENGTH: u32 = 2006;
const SCI_GETCHARAT: u32 = 2007;
const SCI_GETUNDOCOLLECTION: u32 = 2019;
const SCI_GETREADONLY: u32 = 2140;
const SCI_GETDOCPOINTER: u32 = 2357;
const SCI_DELETERANGE: u32 = 2645;
const MAX_BYTES: usize = 65_536;
const UNSUPPORTED: Error = Error::Protocol("CLEAR_UNSUPPORTED");
const CHANGED: Error = Error::Protocol("CLEAR_CHANGED");

#[derive(PartialEq, Eq)]
struct Document {
    focus: usize,
    id: usize,
}

pub(crate) struct PreparedScintilla {
    document: Document,
    key: Zeroizing<[u8; 32]>,
    digest: [u8; 32],
    length: usize,
}

fn message(focus: usize, code: u32, argument: usize, length: isize) -> Result<usize> {
    let mut result = 0;
    // SAFETY: The target HWND and all message arguments are scalar values. Only
    // the system output parameter points to local memory.
    let sent = unsafe {
        SendMessageTimeoutW(
            HWND(focus as *mut _),
            code,
            WPARAM(argument),
            LPARAM(length),
            SMTO_ABORTIFHUNG | SMTO_BLOCK | SMTO_ERRORONEXIT,
            250,
            Some(&mut result),
        )
    };
    if sent.0 == 0 {
        return Err(UNSUPPORTED);
    }
    Ok(result)
}

fn document(window: Window) -> Result<Document> {
    if foreground()? != window {
        return Err(CHANGED);
    }
    let focus = focused_control(window)?;
    let control = HWND(focus as *mut _);
    // SAFETY: These calls only query a HWND and never dereference it.
    let valid = unsafe {
        GetAncestor(control, GA_ROOT) == HWND(window.0 as *mut _)
            && IsWindowVisible(control).as_bool()
            && IsWindowEnabled(control).as_bool()
    };
    if !valid || window_class(focus) != "Scintilla" {
        return Err(UNSUPPORTED);
    }
    let id = message(focus, SCI_GETDOCPOINTER, 0, 0)?;
    if id == 0 {
        return Err(UNSUPPORTED);
    }
    if message(focus, SCI_GETREADONLY, 0, 0)? != 0 {
        return Err(Error::Protocol("CLEAR_READ_ONLY"));
    }
    if message(focus, SCI_GETUNDOCOLLECTION, 0, 0)? != 1 {
        return Err(UNSUPPORTED);
    }
    Ok(Document { focus, id })
}

impl Document {
    fn matches(&self, window: Window) -> bool {
        let control = HWND(self.focus as *mut _);
        // SAFETY: GetAncestor only queries this opaque HWND.
        window_process_matches(control, window.1, window.2)
            && unsafe { GetAncestor(control, GA_ROOT) } == HWND(window.0 as *mut _)
            && window_class(self.focus) == "Scintilla"
            && message(self.focus, SCI_GETDOCPOINTER, 0, 0).ok() == Some(self.id)
    }

    fn length(&self) -> Result<usize> {
        let length = message(self.focus, SCI_GETLENGTH, 0, 0)?;
        if length > MAX_BYTES {
            return Err(UNSUPPORTED);
        }
        Ok(length)
    }

    fn digest(&self, key: &[u8; 32], length: usize) -> Result<[u8; 32]> {
        let deadline = Instant::now() + Duration::from_millis(700);
        let mut mac = Hmac::<Sha256>::new_from_slice(key).expect("fixed HMAC key");
        for index in 0..length {
            if Instant::now() >= deadline {
                return Err(UNSUPPORTED);
            }
            let byte = message(self.focus, SCI_GETCHARAT, index, 0)?;
            mac.update(&[byte as u8]);
        }
        Ok(mac.finalize().into_bytes().into())
    }
}

pub(crate) fn prepare(window: Window) -> Result<PreparedScintilla> {
    let target = document(window)?;
    let length = target.length()?;
    if length == 0 {
        return Err(Error::Protocol("CLEAR_ALREADY_EMPTY"));
    }
    let mut key = Zeroizing::new([0; 32]);
    getrandom::fill(key.as_mut()).map_err(|_| Error::Unavailable)?;
    let digest = target.digest(&key, length)?;
    if document(window)? != target || target.length()? != length {
        return Err(CHANGED);
    }
    Ok(PreparedScintilla {
        document: target,
        key,
        digest,
        length,
    })
}

impl PreparedScintilla {
    pub(crate) fn execute(self, window: Window, allowed: impl Fn() -> bool) -> InputOutcome {
        let verify = || -> Result<()> {
            if document(window)? != self.document
                || self.document.length()? != self.length
                || self.document.digest(&self.key, self.length)? != self.digest
                || document(window)? != self.document
                || self.document.length()? != self.length
            {
                return Err(CHANGED);
            }
            Ok(())
        };
        if !allowed()
            || verify().is_err()
            || !allowed()
            || foreground().ok() != Some(window)
            || focused_control(window).ok() != Some(self.document.focus)
        {
            return InputOutcome::Failed {
                reason: "clear_target_changed",
            };
        }
        let unknown = |reason| InputOutcome::Uncertain { reason };
        let delete_confirmed = message(
            self.document.focus,
            SCI_DELETERANGE,
            0,
            self.length as isize,
        )
        .is_ok();
        if !self.document.matches(window) {
            return unknown("clear_readback_target_lost");
        }
        let length = self.document.length();
        if !self.document.matches(window) {
            return unknown("clear_readback_target_lost");
        }
        match length {
            Ok(0) => InputOutcome::Injected {
                method: "clear_target",
            },
            _ if !delete_confirmed => unknown("clear_native_delete_unconfirmed"),
            Ok(length)
                if length == self.length
                    && self.document.digest(&self.key, length).ok() == Some(self.digest)
                    && self.document.matches(window) =>
            {
                InputOutcome::Failed {
                    reason: "clear_failed",
                }
            }
            Ok(_) => unknown("clear_readback_not_empty"),
            Err(_) => unknown("clear_readback_unavailable"),
        }
    }
}
