//! Submit what the focused input already contains.
//!
//! A recognised application control is preferred: AstraGram's chat composer
//! is submitted through its own Send button. Every other focused text field
//! or terminal receives one Enter key press, which is what the application
//! itself defines as submission from the keyboard. Neither path observes an
//! application-level result, so success is reported as "requested".
use crate::{
    Error, Result,
    ledger::InputOutcome,
    windows_clear::window_class,
    windows_field::{
        Apartment, Field, Fingerprint, Identity, Press, Rejection, Window, application_name,
        automation, press, runtime_id,
    },
    windows_input::{application_at, focused_control, foreground},
};
use std::{path::Path, time::Instant};
use windows::{
    Win32::UI::{
        Accessibility::{
            IUIAutomation2, IUIAutomationElement, IUIAutomationInvokePattern,
            IUIAutomationValuePattern, TreeScope_Children, UIA_ButtonControlTypeId,
            UIA_EditControlTypeId, UIA_InvokePatternId, UIA_ValuePatternId,
        },
        Input::KeyboardAndMouse::VK_RETURN,
    },
    core::BSTR,
};

const UNSUPPORTED: Error = Error::Protocol("SUBMIT_UNSUPPORTED");
const COMPOSER_SUFFIX: &str = ".class HistoryView::ChatWidget.chatBar.compose";
const TERMINAL_CLASSES: [&str; 2] = ["ConsoleWindowClass", "CASCADIA_HOSTING_WINDOW_CLASS"];

pub(crate) struct PreparedSubmit {
    window: Window,
    strategy: Strategy,
    pub(crate) application: String,
}

enum Strategy {
    Button(PreparedButton),
    /// Enter to a text field bound by identity and, when readable, content.
    Field {
        identity: Identity,
        content: Option<Fingerprint>,
    },
    /// Enter to a terminal window. Its line buffer belongs to the program
    /// running inside and is not readable here; the window is the binding.
    Terminal,
}

fn rejection(reason: Rejection) -> Error {
    Error::Protocol(match reason {
        Rejection::Changed => "CLEAR_CHANGED",
        Rejection::NoInput => "SUBMIT_NO_INPUT",
        Rejection::Password => "SUBMIT_PASSWORD",
        Rejection::ReadOnly => "SUBMIT_READ_ONLY",
        Rejection::Unsupported => "SUBMIT_UNSUPPORTED",
    })
}

pub(crate) fn prepare() -> Result<PreparedSubmit> {
    let window = foreground()?;
    let _apartment = Apartment::enter().map_err(|_| UNSUPPORTED)?;
    let client = automation().map_err(|_| UNSUPPORTED)?;
    let strategy = if TERMINAL_CLASSES.contains(&window_class(window.0).as_str()) {
        Strategy::Terminal
    } else if is_astragram(window)
        && let Some(button) = PreparedButton::prepare(&client, window)?
    {
        Strategy::Button(button)
    } else {
        let field = Field::locate(&client, window).map_err(rejection)?;
        if field.composing() {
            return Err(Error::Protocol("SUBMIT_IME_COMPOSING"));
        }
        let content = match field.content() {
            Some(value) => Some(Fingerprint::of(&value.map_err(|_| UNSUPPORTED)?)?),
            None => None,
        };
        Strategy::Field {
            identity: field.identity,
            content,
        }
    };
    let application = application_name(window).map_err(rejection)?;
    Ok(PreparedSubmit {
        window,
        strategy,
        application,
    })
}

impl PreparedSubmit {
    pub(crate) fn execute(self, expires: Instant, allowed: impl Fn() -> bool) -> InputOutcome {
        let failure = InputOutcome::Failed {
            reason: "submit_target_changed",
        };
        let window = self.window;
        let (identity, content) = match self.strategy {
            Strategy::Button(button) => return button.execute(window, expires, allowed),
            Strategy::Field { identity, content } => (Some(identity), content),
            Strategy::Terminal => (None, None),
        };
        let current = || {
            allowed()
                && Instant::now() < expires
                && foreground().is_ok_and(|current| current == window)
                && identity.as_ref().is_none_or(|identity| {
                    focused_control(window).is_ok_and(|focus| focus == identity.native_focus)
                })
        };
        if !current() {
            return failure;
        }
        let Ok(_apartment) = Apartment::enter() else {
            return failure;
        };
        let Ok(client) = automation() else {
            return failure;
        };
        if let Some(identity) = &identity {
            let Ok(field) = Field::focused(&client, window) else {
                return failure;
            };
            let same_content = match (&content, field.content()) {
                (Some(expected), Some(Ok(value))) => expected.matches(&value),
                (None, None) => true,
                _ => false,
            };
            if field.identity != *identity || !same_content || !field.still_focused(&client) {
                return failure;
            }
            if field.composing() {
                return InputOutcome::Failed {
                    reason: "submit_ime_composing",
                };
            }
        }
        if !current() {
            return failure;
        }
        match press(VK_RETURN.0) {
            Press::NotSent => InputOutcome::Failed {
                reason: "submit_key_failed",
            },
            Press::ReleaseUnconfirmed => InputOutcome::Uncertain {
                reason: "submit_key_release_unconfirmed",
            },
            // The keystroke is delivered to whichever window is in front when
            // Windows dispatches it. A change right after sending leaves the
            // recipient unknown.
            Press::Sent if !current() => InputOutcome::Uncertain {
                reason: "submit_result_unknown",
            },
            Press::Sent => InputOutcome::Injected {
                method: "submit_target",
            },
        }
    }
}

fn is_astragram(window: Window) -> bool {
    application_at(window).is_ok_and(|app| {
        Path::new(&app.executable)
            .file_name()
            .and_then(|name| name.to_str())
            .is_some_and(|name| name.eq_ignore_ascii_case("AstraGram.exe"))
    })
}

#[derive(PartialEq, Eq)]
struct ButtonIdentity {
    native_focus: usize,
    editor: Vec<i32>,
    composer: Vec<i32>,
    button: Vec<i32>,
}

struct Composer {
    identity: ButtonIdentity,
    value: IUIAutomationValuePattern,
    invoke: IUIAutomationInvokePattern,
}

struct PreparedButton {
    identity: ButtonIdentity,
    content: Fingerprint,
}

/// AstraGram's focused chat composer and its unique Send button, or `None`
/// when the focus is elsewhere in the application.
fn composer(client: &IUIAutomation2, window: Window) -> Option<Composer> {
    let native_focus = focused_control(window).ok()?;
    // SAFETY: The current thread owns the client apartment. This function only reads UIA.
    unsafe {
        let checked = |element: &IUIAutomationElement| -> windows::core::Result<bool> {
            Ok(element.CurrentProcessId()? == window.1 as i32
                && element.CurrentIsEnabled()?.as_bool()
                && !element.CurrentIsOffscreen()?.as_bool())
        };
        (|| -> windows::core::Result<Option<Composer>> {
            let editor = client.GetFocusedElement()?;
            if !checked(&editor)?
                || editor.CurrentControlType()? != UIA_EditControlTypeId
                || !editor.CurrentHasKeyboardFocus()?.as_bool()
                || editor.CurrentIsPassword()?.as_bool()
            {
                return Ok(None);
            }
            let walker = client.RawViewWalker()?;
            let field = walker.GetParentElement(&editor)?;
            let composer = walker.GetParentElement(&field)?;
            let id = composer.CurrentAutomationId()?.to_string();
            if !checked(&composer)?
                || !id.ends_with(COMPOSER_SUFFIX)
                || field.CurrentAutomationId()? != format!("{id}.messageInput")
                || editor.CurrentAutomationId()?
                    != format!("{id}.messageInput.class Ui::InputField::Inner")
            {
                return Ok(None);
            }
            let value: IUIAutomationValuePattern =
                editor.GetCurrentPatternAs(UIA_ValuePatternId)?;
            if value.CurrentIsReadOnly()?.as_bool() {
                return Ok(None);
            }
            let send_id = format!("{id}.sendButton");
            let mut button = None;
            let children = composer.FindAll(TreeScope_Children, &client.RawViewCondition()?)?;
            let count = children.Length()?;
            if !(1..=64).contains(&count) {
                return Ok(None);
            }
            for index in 0..count {
                let element = children.GetElement(index)?;
                if element.CurrentAutomationId()? == send_id {
                    if button.is_some()
                        || !checked(&element)?
                        || element.CurrentControlType()? != UIA_ButtonControlTypeId
                        || element.CurrentClassName()? != "class Ui::SendButton"
                    {
                        return Ok(None);
                    }
                    button = Some(element);
                }
            }
            let Some(button) = button else {
                return Ok(None);
            };
            let invoke = button.GetCurrentPatternAs(UIA_InvokePatternId)?;
            let (Some(editor), Some(composer), Some(button)) = (
                runtime_id(&editor),
                runtime_id(&composer),
                runtime_id(&button),
            ) else {
                return Ok(None);
            };
            Ok(Some(Composer {
                identity: ButtonIdentity {
                    native_focus,
                    editor,
                    composer,
                    button,
                },
                value,
                invoke,
            }))
        })()
        .ok()
        .flatten()
    }
}

impl Composer {
    fn content(&self) -> Result<BSTR> {
        // SAFETY: The composer checked the provider and excluded protected editors.
        let value = unsafe { self.value.CurrentValue() }.map_err(|_| UNSUPPORTED)?;
        if value.len() > crate::windows_field::MAX_TEXT_UNITS {
            return Err(UNSUPPORTED);
        }
        if char::decode_utf16(value.iter().copied()).all(|unit| unit.is_ok_and(char::is_whitespace))
        {
            return Err(Error::Protocol("SUBMIT_EMPTY"));
        }
        Ok(value)
    }
}

impl PreparedButton {
    fn prepare(client: &IUIAutomation2, window: Window) -> Result<Option<Self>> {
        let Some(composer) = composer(client, window) else {
            return Ok(None);
        };
        let content = Fingerprint::of(&composer.content()?)?;
        if foreground()? != window || focused_control(window)? != composer.identity.native_focus {
            return Err(Error::Protocol("CLEAR_CHANGED"));
        }
        Ok(Some(Self {
            identity: composer.identity,
            content,
        }))
    }

    fn execute(self, window: Window, expires: Instant, allowed: impl Fn() -> bool) -> InputOutcome {
        let failure = InputOutcome::Failed {
            reason: "submit_target_changed",
        };
        let current = || {
            allowed()
                && Instant::now() < expires
                && foreground().is_ok_and(|current| current == window)
                && focused_control(window).is_ok_and(|focus| focus == self.identity.native_focus)
        };
        if !current() {
            return failure;
        }
        let Ok(_apartment) = Apartment::enter() else {
            return failure;
        };
        let Ok(client) = automation() else {
            return failure;
        };
        let Some(target) = composer(&client, window) else {
            return failure;
        };
        let same_editor = || {
            // SAFETY: This apartment owns the client and reads only the current identity.
            unsafe { client.GetFocusedElement() }
                .ok()
                .and_then(|element| runtime_id(&element))
                .is_some_and(|id| id == self.identity.editor)
        };
        if target.identity != self.identity
            || !target
                .content()
                .is_ok_and(|value| self.content.matches(&value))
            || !same_editor()
            || !current()
        {
            return failure;
        }
        // SAFETY: Exactly one invocation on the verified composer, after the durable begin marker.
        if unsafe { target.invoke.Invoke() }.is_err() || !same_editor() || !current() {
            return InputOutcome::Uncertain {
                reason: "submit_result_unknown",
            };
        }
        InputOutcome::Injected {
            method: "submit_target",
        }
    }
}
