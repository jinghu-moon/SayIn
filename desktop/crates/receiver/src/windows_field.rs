//! The focused text field of the foreground window. Read-only probing.
//!
//! Evidence that the focus is a text input comes from UI Automation (an
//! enabled, focused element with a writable Value) or, for applications that
//! expose no usable automation tree, from the Win32 caret owned by the focused
//! control. Content is readable only through a writable Value provider; other
//! fields are located and bound by identity but cannot be read back.
use crate::{
    Error, Result,
    windows_input::{focused_control, foreground},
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
                CUIAutomation8, IUIAutomation2, IUIAutomationElement, IUIAutomationTextEditPattern,
                IUIAutomationTextPattern, IUIAutomationValuePattern, UIA_EditControlTypeId,
                UIA_TextEditPatternId, UIA_TextPatternId, UIA_ValuePatternId,
            },
            Input::KeyboardAndMouse::{INPUT, SendInput},
            WindowsAndMessaging::{
                GA_ROOT, GUITHREADINFO, GetAncestor, GetGUIThreadInfo, GetWindowThreadProcessId,
                IsChild,
            },
        },
    },
    core::BSTR,
};
use zeroize::Zeroizing;

pub(crate) type Window = (usize, u32, u64, u32);
pub(crate) const MAX_TEXT_UNITS: usize = 65_536;

/// Why the focus cannot be used. Callers map this to their own protocol codes.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Rejection {
    Changed,
    NoInput,
    Password,
    ReadOnly,
    Unsupported,
}

pub(crate) struct Apartment;

impl Apartment {
    pub(crate) fn enter() -> Result<Self> {
        // SAFETY: Each caller owns a worker thread and balances COM initialization.
        unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }
            .map_err(|_| Error::Unavailable)?;
        Ok(Self)
    }
}

impl Drop for Apartment {
    fn drop(&mut self) {
        // SAFETY: This is the matching call on the apartment's worker thread.
        unsafe { CoUninitialize() };
    }
}

pub(crate) fn automation() -> Result<IUIAutomation2> {
    // SAFETY: The caller entered an MTA on the current thread.
    unsafe {
        let client: IUIAutomation2 = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)
            .map_err(|_| Error::Unavailable)?;
        client
            .SetConnectionTimeout(250)
            .map_err(|_| Error::Unavailable)?;
        client
            .SetTransactionTimeout(250)
            .map_err(|_| Error::Unavailable)?;
        Ok(client)
    }
}

struct RuntimeArray(*mut SAFEARRAY);

impl Drop for RuntimeArray {
    fn drop(&mut self) {
        // SAFETY: GetRuntimeId transfers ownership of the SAFEARRAY.
        let _ = unsafe { SafeArrayDestroy(self.0) };
    }
}

pub(crate) fn runtime_id(element: &IUIAutomationElement) -> Option<Vec<i32>> {
    // SAFETY: UIA defines RuntimeId as an array of 32-bit integers.
    unsafe {
        let id = RuntimeArray(element.GetRuntimeId().ok()?);
        if id.0.is_null()
            || SafeArrayGetDim(id.0) != 1
            || SafeArrayGetElemsize(id.0) as usize != size_of::<i32>()
        {
            return None;
        }
        let first = SafeArrayGetLBound(id.0, 1).ok()?;
        let last = SafeArrayGetUBound(id.0, 1).ok()?;
        if !(0..32).contains(&(i64::from(last) - i64::from(first))) {
            return None;
        }
        (first..=last)
            .map(|index| {
                let mut part = 0i32;
                SafeArrayGetElement(id.0, &index, (&mut part as *mut i32).cast()).ok()?;
                Some(part)
            })
            .collect()
    }
}

/// Keyed digest of field content. The key lives only as long as one ticket.
pub(crate) fn digest(key: &[u8; 32], value: &BSTR) -> [u8; 32] {
    let mut mac = Hmac::<Sha256>::new_from_slice(key).expect("fixed HMAC key");
    for unit in value.iter() {
        mac.update(&unit.to_le_bytes());
    }
    mac.finalize().into_bytes().into()
}

/// Content fingerprint bound to one prepared action.
pub(crate) struct Fingerprint {
    key: Zeroizing<[u8; 32]>,
    digest: [u8; 32],
}

impl Fingerprint {
    pub(crate) fn of(value: &BSTR) -> Result<Self> {
        let mut key = Zeroizing::new([0; 32]);
        getrandom::fill(key.as_mut()).map_err(|_| Error::Unavailable)?;
        Ok(Self {
            digest: digest(&key, value),
            key,
        })
    }

    pub(crate) fn matches(&self, value: &BSTR) -> bool {
        digest(&self.key, value) == self.digest
    }
}

/// Identity of the focused field. Two probes describe the same field only when
/// the native focus, automation element and readability agree. Caret presence
/// is evidence of a text input, not identity: it may hide during selection.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Identity {
    pub(crate) native_focus: usize,
    element: Option<(i32, Vec<i32>)>,
    readable: bool,
}

pub(crate) struct Field {
    pub(crate) identity: Identity,
    pub(crate) element: Option<IUIAutomationElement>,
    value: Option<IUIAutomationValuePattern>,
    text: Option<IUIAutomationTextPattern>,
    edit: Option<IUIAutomationTextEditPattern>,
}

/// Whether the focused control's GUI thread shows its caret in that control.
fn caret_in((window, ..): Window, focus: usize) -> bool {
    // SAFETY: Query-only. HWNDs are compared as opaque values.
    unsafe {
        let thread = GetWindowThreadProcessId(HWND(window as *mut _), None);
        let mut info = GUITHREADINFO {
            cbSize: size_of::<GUITHREADINFO>() as u32,
            ..Default::default()
        };
        if thread == 0 || GetGUIThreadInfo(thread, &mut info).is_err() {
            return false;
        }
        let caret = info.hwndCaret;
        info.hwndFocus.0 as usize == focus
            && !caret.0.is_null()
            && (caret.0 as usize == focus || IsChild(HWND(focus as *mut _), caret).as_bool())
    }
}

struct Automation {
    element: IUIAutomationElement,
    id: (i32, Vec<i32>),
    edit_type: bool,
    password: bool,
    value: Option<(IUIAutomationValuePattern, bool)>,
}

/// The UIA focus, only if it is enabled, focused and hosted by the window.
/// Inconsistent or unavailable automation is reported as `None`, not trusted.
fn automation_focus(
    client: &IUIAutomation2,
    window: Window,
    native_focus: usize,
) -> Option<Automation> {
    // SAFETY: Query-only UIA and Win32 calls. Native HWNDs are compared as opaque values.
    unsafe {
        let element = client.GetFocusedElement().ok()?;
        if !element.CurrentHasKeyboardFocus().ok()?.as_bool()
            || !element.CurrentIsEnabled().ok()?.as_bool()
            || element.CurrentIsOffscreen().ok()?.as_bool()
        {
            return None;
        }
        let mut host = element.clone();
        let mut hwnd = host.CurrentNativeWindowHandle().ok()?;
        if hwnd.0.is_null() {
            let walker = client.RawViewWalker().ok()?;
            for _ in 0..16 {
                host = walker.GetParentElement(&host).ok()?;
                hwnd = host.CurrentNativeWindowHandle().ok()?;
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
            return None;
        }
        let value = element
            .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
            .ok()
            .and_then(|value| {
                let read_only = value.CurrentIsReadOnly().ok()?.as_bool();
                Some((value, read_only))
            });
        Some(Automation {
            id: (element.CurrentProcessId().ok()?, runtime_id(&element)?),
            edit_type: element.CurrentControlType().ok()? == UIA_EditControlTypeId,
            password: element.CurrentIsPassword().ok()?.as_bool(),
            value,
            element,
        })
    }
}

impl Field {
    /// Probe the field that currently has keyboard focus in `window`.
    pub(crate) fn focused(
        client: &IUIAutomation2,
        window: Window,
    ) -> std::result::Result<Self, Rejection> {
        if foreground().ok() != Some(window) {
            return Err(Rejection::Changed);
        }
        let native_focus = focused_control(window).map_err(|_| Rejection::Changed)?;
        let caret = caret_in(window, native_focus);
        let automation = automation_focus(client, window, native_focus);
        if let Some(found) = &automation {
            if found.password {
                return Err(Rejection::Password);
            }
            if found.edit_type
                && found
                    .value
                    .as_ref()
                    .is_some_and(|(_, read_only)| *read_only)
            {
                return Err(Rejection::ReadOnly);
            }
        }
        let writable = automation
            .as_ref()
            .and_then(|found| found.value.as_ref())
            .is_some_and(|(_, read_only)| !read_only);
        if !writable && !caret {
            return Err(Rejection::NoInput);
        }
        let (element, id, value, text, edit) = match automation {
            Some(found) => {
                // SAFETY: Query-only pattern lookups on the validated element.
                let (text, edit) = unsafe {
                    (
                        found
                            .element
                            .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                            .ok(),
                        found
                            .element
                            .GetCurrentPatternAs::<IUIAutomationTextEditPattern>(
                                UIA_TextEditPatternId,
                            )
                            .ok(),
                    )
                };
                let value = found
                    .value
                    .and_then(|(value, read_only)| (!read_only).then_some(value));
                (Some(found.element), Some(found.id), value, text, edit)
            }
            None => (None, None, None, None, None),
        };
        Ok(Self {
            identity: Identity {
                native_focus,
                element: id,
                readable: value.is_some(),
            },
            element,
            value,
            text,
            edit,
        })
    }

    /// Probe with a short grace period: a browser may build its automation
    /// tree only after the first query, and a caret may appear a moment later.
    pub(crate) fn locate(
        client: &IUIAutomation2,
        window: Window,
    ) -> std::result::Result<Self, Rejection> {
        let deadline = Instant::now() + Duration::from_millis(600);
        loop {
            match Self::focused(client, window) {
                Err(Rejection::NoInput) if Instant::now() < deadline => {
                    std::thread::sleep(Duration::from_millis(40));
                }
                result => return result,
            }
        }
    }

    /// Current content, or `None` when this field has no readable provider.
    pub(crate) fn content(&self) -> Option<Result<BSTR>> {
        let value = self.value.as_ref()?;
        // SAFETY: Read from a writable, non-password Value provider.
        Some(match unsafe { value.CurrentValue() } {
            Ok(value) if value.len() <= MAX_TEXT_UNITS => Ok(value),
            _ => Err(Error::Unavailable),
        })
    }

    /// True only when the provider reports an active IME composition.
    /// Providers without a TextEdit pattern cannot be checked.
    pub(crate) fn composing(&self) -> bool {
        let Some(edit) = &self.edit else {
            return false;
        };
        // SAFETY: Read-only composition query on the validated element.
        unsafe {
            edit.GetActiveComposition()
                .and_then(|range| range.GetText(1))
                .is_ok_and(|text| !text.is_empty())
        }
    }

    /// Whether a selection can be compared with the readable content.
    pub(crate) fn selection_verifiable(&self) -> bool {
        self.text.is_some() && self.value.is_some()
    }

    /// Ask the provider to select its whole document range. This changes only
    /// the selection; callers still verify it against the content.
    pub(crate) fn select_all(&self) -> bool {
        let Some(text) = &self.text else {
            return false;
        };
        // SAFETY: Selection request on the validated element's own text provider.
        unsafe {
            text.DocumentRange()
                .and_then(|range| range.Select())
                .is_ok()
        }
    }

    /// The single selection equals the whole content identified by `content`.
    pub(crate) fn fully_selected(&self, content: &Fingerprint) -> bool {
        let Some(text) = &self.text else {
            return false;
        };
        // SAFETY: The selection is obtained from the validated element's text provider.
        unsafe {
            (|| -> windows::core::Result<bool> {
                let selection = text.GetSelection()?;
                if selection.Length()? != 1 {
                    return Ok(false);
                }
                // Chromium can expose a document endpoint past the editable value.
                // Comparing the selected text with the whole validated value also
                // detects a partial selection without reading the surrounding page.
                let selected = selection
                    .GetElement(0)?
                    .GetText((MAX_TEXT_UNITS + 1) as i32)?;
                Ok(content.matches(&selected))
            })()
            .unwrap_or(false)
        }
    }

    /// The automation focus is still this field's element.
    pub(crate) fn still_focused(&self, client: &IUIAutomation2) -> bool {
        let Some(element) = &self.element else {
            return true;
        };
        // SAFETY: Both elements belong to this thread's UIA client.
        unsafe {
            client
                .GetFocusedElement()
                .and_then(|focus| client.CompareElements(element, &focus))
                .is_ok_and(|same| same.as_bool())
        }
    }
}

/// Display name of the foreground application, sampled for this window only.
pub(crate) fn application_name(window: Window) -> std::result::Result<String, Rejection> {
    let display = crate::windows_input::ForegroundApplication::default()
        .sample()
        .ok_or(Rejection::Unsupported)?;
    if foreground().ok() != Some(window) {
        return Err(Rejection::Changed);
    }
    Ok(display.name)
}

/// Send an initialized keyboard sequence without changing focus.
pub(crate) fn send(events: &[INPUT]) -> usize {
    // SAFETY: Initialized fixed-size keyboard input slice.
    unsafe { SendInput(events, size_of::<INPUT>() as i32) as usize }
}

/// Result of pressing one key. A press without a confirmed release leaves the
/// key state, and therefore the target's interpretation, unknown.
pub(crate) enum Press {
    Sent,
    NotSent,
    ReleaseUnconfirmed,
}

pub(crate) fn press(key: u16) -> Press {
    use crate::windows_input::keyboard;
    let events = [keyboard(key, false, false), keyboard(key, false, true)];
    match send(&events) {
        0 => Press::NotSent,
        2 => Press::Sent,
        _ if send(&events[1..]) == 1 => Press::Sent,
        _ => Press::ReleaseUnconfirmed,
    }
}
