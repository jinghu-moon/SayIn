//! UI Automation only reads. Keyboard deletion requires a verified selection
//! in the original focused edit control and an unchanged value.
use crate::{
    Error, Result,
    ledger::InputOutcome,
    windows_input::{focused_control, foreground, keyboard},
};
use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use std::time::{Duration, Instant};
use windows::{
    Win32::{
        Foundation::HWND,
        System::{
            Com::{
                CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
                CoUninitialize, SAFEARRAY,
            },
            Ole::{
                SafeArrayDestroy, SafeArrayGetDim, SafeArrayGetElement, SafeArrayGetElemsize,
                SafeArrayGetLBound, SafeArrayGetUBound,
            },
        },
        UI::{
            Accessibility::{
                CUIAutomation8, IUIAutomation2, IUIAutomationElement, IUIAutomationTextPattern,
                IUIAutomationValuePattern, UIA_EditControlTypeId, UIA_TextPatternId,
                UIA_ValuePatternId,
            },
            Input::KeyboardAndMouse::{INPUT, SendInput, VK_A, VK_BACK, VK_CONTROL},
            WindowsAndMessaging::{GA_ROOT, GetAncestor},
        },
    },
    core::BSTR,
};
use zeroize::Zeroizing;

type Window = (usize, u32, u64, u32);
const MAX_TEXT_UNITS: usize = 65_536;
const UNSUPPORTED: Error = Error::Protocol("CLEAR_UNSUPPORTED");
const CHANGED: Error = Error::Protocol("CLEAR_CHANGED");

struct Apartment;

impl Apartment {
    fn enter() -> Result<Self> {
        // SAFETY: Each caller owns a worker thread and balances COM initialization.
        unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|_| UNSUPPORTED)?;
        Ok(Self)
    }
}

impl Drop for Apartment {
    fn drop(&mut self) {
        // SAFETY: This is the matching call on the apartment's worker thread.
        unsafe { CoUninitialize() };
    }
}

struct RuntimeArray(*mut SAFEARRAY);

impl Drop for RuntimeArray {
    fn drop(&mut self) {
        // SAFETY: GetRuntimeId transfers ownership of the SAFEARRAY.
        let _ = unsafe { SafeArrayDestroy(self.0) };
    }
}

#[derive(PartialEq, Eq)]
struct Identity {
    native_focus: usize,
    provider_pid: i32,
    runtime_id: Vec<i32>,
}

pub(crate) struct PreparedEdit {
    identity: Identity,
    key: Zeroizing<[u8; 32]>,
    digest: [u8; 32],
}

struct Edit {
    element: IUIAutomationElement,
    identity: Identity,
    value: IUIAutomationValuePattern,
    text: IUIAutomationTextPattern,
}

fn automation() -> Result<IUIAutomation2> {
    // SAFETY: The caller entered an MTA on the current thread.
    unsafe {
        let client: IUIAutomation2 = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)
            .map_err(|_| UNSUPPORTED)?;
        client.SetConnectionTimeout(250).map_err(|_| UNSUPPORTED)?;
        client.SetTransactionTimeout(250).map_err(|_| UNSUPPORTED)?;
        Ok(client)
    }
}

fn runtime_id(element: &IUIAutomationElement) -> Result<Vec<i32>> {
    // SAFETY: UIA defines RuntimeId as an array of 32-bit integers.
    unsafe {
        let id = RuntimeArray(element.GetRuntimeId().map_err(|_| UNSUPPORTED)?);
        if id.0.is_null()
            || SafeArrayGetDim(id.0) != 1
            || SafeArrayGetElemsize(id.0) as usize != size_of::<i32>()
        {
            return Err(UNSUPPORTED);
        }
        let first = SafeArrayGetLBound(id.0, 1).map_err(|_| UNSUPPORTED)?;
        let last = SafeArrayGetUBound(id.0, 1).map_err(|_| UNSUPPORTED)?;
        if (i64::from(last) - i64::from(first)) < 0 || i64::from(last) - i64::from(first) >= 32 {
            return Err(UNSUPPORTED);
        }
        (first..=last)
            .map(|index| {
                let mut part = 0i32;
                SafeArrayGetElement(id.0, &index, (&mut part as *mut i32).cast())
                    .map_err(|_| UNSUPPORTED)?;
                Ok(part)
            })
            .collect()
    }
}

fn focused_edit(client: &IUIAutomation2, window: Window) -> Result<Edit> {
    if foreground()? != window {
        return Err(CHANGED);
    }
    let native_focus = focused_control(window)?;
    // SAFETY: Query-only UIA and Win32 calls. Native HWNDs are compared as opaque values.
    unsafe {
        let element = client.GetFocusedElement().map_err(|_| UNSUPPORTED)?;
        if element.CurrentControlType().map_err(|_| UNSUPPORTED)? != UIA_EditControlTypeId
            || !element
                .CurrentHasKeyboardFocus()
                .map_err(|_| UNSUPPORTED)?
                .as_bool()
            || !element
                .CurrentIsEnabled()
                .map_err(|_| UNSUPPORTED)?
                .as_bool()
            || element
                .CurrentIsOffscreen()
                .map_err(|_| UNSUPPORTED)?
                .as_bool()
        {
            return Err(UNSUPPORTED);
        }
        if element
            .CurrentIsPassword()
            .map_err(|_| UNSUPPORTED)?
            .as_bool()
        {
            return Err(Error::Protocol("CLEAR_PASSWORD"));
        }
        let mut host = element.clone();
        let mut hwnd = host.CurrentNativeWindowHandle().map_err(|_| UNSUPPORTED)?;
        if hwnd.0.is_null() {
            let walker = client.RawViewWalker().map_err(|_| UNSUPPORTED)?;
            for _ in 0..16 {
                host = walker.GetParentElement(&host).map_err(|_| UNSUPPORTED)?;
                hwnd = host.CurrentNativeWindowHandle().map_err(|_| UNSUPPORTED)?;
                if !hwnd.0.is_null() {
                    break;
                }
            }
        }
        if hwnd.0.is_null()
            || (hwnd.0 as usize != native_focus
                && hwnd.0 as usize != window.0
                && GetAncestor(hwnd, GA_ROOT) != HWND(window.0 as *mut _))
        {
            return Err(UNSUPPORTED);
        }
        let value: IUIAutomationValuePattern = element
            .GetCurrentPatternAs(UIA_ValuePatternId)
            .map_err(|_| UNSUPPORTED)?;
        if value
            .CurrentIsReadOnly()
            .map_err(|_| UNSUPPORTED)?
            .as_bool()
        {
            return Err(Error::Protocol("CLEAR_READ_ONLY"));
        }
        let text: IUIAutomationTextPattern = element
            .GetCurrentPatternAs(UIA_TextPatternId)
            .map_err(|_| UNSUPPORTED)?;
        Ok(Edit {
            identity: Identity {
                native_focus,
                provider_pid: element.CurrentProcessId().map_err(|_| UNSUPPORTED)?,
                runtime_id: runtime_id(&element)?,
            },
            element,
            value,
            text,
        })
    }
}

impl Edit {
    fn value(&self) -> Result<BSTR> {
        // SAFETY: Read from the validated, non-password Value provider.
        let value = unsafe { self.value.CurrentValue() }.map_err(|_| UNSUPPORTED)?;
        if value.len() > MAX_TEXT_UNITS {
            return Err(UNSUPPORTED);
        }
        Ok(value)
    }

    fn fully_selected(&self, key: &[u8; 32], expected: [u8; 32]) -> Result<bool> {
        // SAFETY: The selection is obtained from the validated editor's text provider.
        unsafe {
            let selection = self.text.GetSelection().map_err(|_| UNSUPPORTED)?;
            if selection.Length().map_err(|_| UNSUPPORTED)? != 1 {
                return Ok(false);
            }
            let selected = selection.GetElement(0).map_err(|_| UNSUPPORTED)?;
            // Chromium can expose a document endpoint past the editable value.
            // Comparing the editor's selected text to the whole validated value
            // also detects a partial selection without reading the surrounding page.
            let selected = selected
                .GetText((MAX_TEXT_UNITS + 1) as i32)
                .map_err(|_| UNSUPPORTED)?;
            Ok(digest(key, &selected) == expected)
        }
    }
}

fn digest(key: &[u8; 32], value: &BSTR) -> [u8; 32] {
    let mut mac = Hmac::<Sha256>::new_from_slice(key).expect("fixed HMAC key");
    for unit in value.iter() {
        mac.update(&unit.to_le_bytes());
    }
    mac.finalize().into_bytes().into()
}

pub(crate) fn prepare(window: Window) -> Result<PreparedEdit> {
    let _apartment = Apartment::enter()?;
    let client = automation()?;
    let deadline = Instant::now() + Duration::from_millis(600);
    let edit = loop {
        match focused_edit(&client, window) {
            Err(Error::Protocol("CLEAR_UNSUPPORTED")) if Instant::now() < deadline => {
                // A browser may enable its accessibility tree on the first query.
                std::thread::sleep(Duration::from_millis(40));
            }
            result => break result?,
        }
    };
    let value = edit.value()?;
    if value.is_empty() {
        return Err(Error::Protocol("CLEAR_ALREADY_EMPTY"));
    }
    let mut key = Zeroizing::new([0; 32]);
    getrandom::fill(key.as_mut()).map_err(|_| Error::Unavailable)?;
    Ok(PreparedEdit {
        identity: edit.identity,
        digest: digest(&key, &value),
        key,
    })
}

fn send(events: &[INPUT]) -> usize {
    // SAFETY: Initialized fixed-size keyboard input slice, sent without changing focus.
    unsafe { SendInput(events, size_of::<INPUT>() as i32) as usize }
}

impl PreparedEdit {
    pub(crate) fn execute(self, window: Window, allowed: impl Fn() -> bool) -> InputOutcome {
        let failure = |reason| InputOutcome::Failed { reason };
        let Ok(_apartment) = Apartment::enter() else {
            return failure("clear_target_changed");
        };
        let Ok(client) = automation() else {
            return failure("clear_target_changed");
        };
        let checked = || -> Result<Edit> {
            let edit = focused_edit(&client, window)?;
            if edit.identity != self.identity || digest(&self.key, &edit.value()?) != self.digest {
                return Err(CHANGED);
            }
            Ok(edit)
        };
        let native_still_current = || {
            allowed()
                && foreground().is_ok_and(|current| current == window)
                && focused_control(window).is_ok_and(|focus| focus == self.identity.native_focus)
        };
        if checked().is_err() || !native_still_current() {
            return failure("clear_target_changed");
        }
        let selection = [
            keyboard(VK_CONTROL.0, false, false),
            keyboard(VK_A.0, false, false),
            keyboard(VK_A.0, false, true),
            keyboard(VK_CONTROL.0, false, true),
        ];
        match send(&selection) {
            0 => return failure("clear_selection_failed"),
            4 => {}
            count => {
                // Release only keys whose downs may have reached Windows.
                let releases = if count == 2 {
                    &selection[2..4]
                } else {
                    &selection[3..4]
                };
                return if send(releases) == releases.len() {
                    failure("clear_selection_failed")
                } else {
                    InputOutcome::Uncertain {
                        reason: "clear_modifier_release_unconfirmed",
                    }
                };
            }
        }
        let deadline = Instant::now() + Duration::from_millis(450);
        let selected = loop {
            if !native_still_current() {
                return failure("clear_target_changed");
            }
            let Ok(current) = checked() else {
                return failure("clear_target_changed");
            };
            if current
                .fully_selected(&self.key, self.digest)
                .unwrap_or(false)
            {
                break current;
            }
            if Instant::now() >= deadline {
                return failure("clear_selection_failed");
            }
            std::thread::sleep(Duration::from_millis(25));
        };
        // SAFETY: Both elements belong to this thread's UIA client.
        let same_element = unsafe {
            client
                .GetFocusedElement()
                .and_then(|focus| client.CompareElements(&selected.element, &focus))
        };
        if !same_element.is_ok_and(|same| same.as_bool()) || !native_still_current() {
            return failure("clear_target_changed");
        }
        let deletion = [
            keyboard(VK_BACK.0, false, false),
            keyboard(VK_BACK.0, false, true),
        ];
        match send(&deletion) {
            0 => return failure("clear_selection_failed"),
            1 if send(&deletion[1..]) != 1 => {
                return InputOutcome::Uncertain {
                    reason: "clear_delete_key_release_unconfirmed",
                };
            }
            _ => {}
        }
        let deadline = Instant::now() + Duration::from_millis(600);
        loop {
            // Keep reading the validated provider. A focus change after the
            // keystroke says nothing about whether this editor was cleared.
            match selected.value() {
                Ok(value) if value.is_empty() => {
                    return InputOutcome::Injected {
                        method: "clear_target",
                    };
                }
                _ if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(25)),
                Ok(_) => {
                    return InputOutcome::Uncertain {
                        reason: "clear_readback_not_empty",
                    };
                }
                Err(_) => {
                    return InputOutcome::Uncertain {
                        reason: "clear_readback_unavailable",
                    };
                }
            }
        }
    }
}
