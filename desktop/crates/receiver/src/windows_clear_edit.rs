//! Keyboard clearing of the focused text field. UI Automation only reads.
//!
//! Readable fields keep the strict path: the whole value must be selected
//! before deletion and the original provider must read back empty. Fields
//! without a readable provider are bound by focus and caret identity; the
//! receipt then states that the keys were sent, not that the field is empty.
use crate::{
    Error, Result,
    ledger::InputOutcome,
    protocol::CLEAR_UNVERIFIED_METHOD,
    windows_field::{
        Apartment, Field, Fingerprint, Identity, Press, Rejection, Window, automation, press, send,
    },
    windows_input::{focused_control, foreground, keyboard},
};
use std::time::{Duration, Instant};
use windows::Win32::UI::Input::KeyboardAndMouse::{VK_A, VK_BACK, VK_CONTROL};

pub(crate) struct PreparedEdit {
    identity: Identity,
    content: Option<Fingerprint>,
}

fn rejection(reason: Rejection) -> Error {
    Error::Protocol(match reason {
        Rejection::Changed => "CLEAR_CHANGED",
        Rejection::NoInput => "CLEAR_NO_INPUT",
        Rejection::Password => "CLEAR_PASSWORD",
        Rejection::ReadOnly => "CLEAR_READ_ONLY",
        Rejection::Unsupported => "CLEAR_UNSUPPORTED",
    })
}

pub(crate) fn prepare(window: Window) -> Result<PreparedEdit> {
    let unsupported = |_| Error::Protocol("CLEAR_UNSUPPORTED");
    let _apartment = Apartment::enter().map_err(unsupported)?;
    let client = automation().map_err(unsupported)?;
    let field = Field::locate(&client, window).map_err(rejection)?;
    if field.composing() {
        return Err(Error::Protocol("CLEAR_IME_COMPOSING"));
    }
    let content = match field.content() {
        Some(value) => {
            let value = value.map_err(unsupported)?;
            if value.is_empty() {
                return Err(Error::Protocol("CLEAR_ALREADY_EMPTY"));
            }
            Some(Fingerprint::of(&value)?)
        }
        None => None,
    };
    Ok(PreparedEdit {
        identity: field.identity,
        content,
    })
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
        let checked = || -> Option<Field> {
            let field = Field::focused(&client, window).ok()?;
            if field.identity != self.identity {
                return None;
            }
            match (&self.content, field.content()) {
                (Some(expected), Some(Ok(value))) if expected.matches(&value) => Some(field),
                (None, None) => Some(field),
                _ => None,
            }
        };
        let native_still_current = || {
            allowed()
                && foreground().is_ok_and(|current| current == window)
                && focused_control(window).is_ok_and(|focus| focus == self.identity.native_focus)
        };
        let Some(field) = checked().filter(|_| native_still_current()) else {
            return failure("clear_target_changed");
        };
        if field.composing() {
            return failure("clear_ime_composing");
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
        let selected = match &self.content {
            Some(content) if field.selection_verifiable() => {
                let started = Instant::now();
                // Not every editor treats Ctrl+A as select-all (classic EDIT
                // controls without Common Controls 6, pages that intercept it).
                // The provider's own document range is the fallback selection.
                let fallback_at = started + Duration::from_millis(200);
                let deadline = started + Duration::from_millis(700);
                let mut fell_back = false;
                loop {
                    if !native_still_current() {
                        return failure("clear_target_changed");
                    }
                    let Some(current) = checked() else {
                        return failure("clear_target_changed");
                    };
                    if current.fully_selected(content) {
                        break current;
                    }
                    if !fell_back && Instant::now() >= fallback_at {
                        fell_back = true;
                        current.select_all();
                        continue;
                    }
                    if Instant::now() >= deadline {
                        return failure("clear_selection_failed");
                    }
                    std::thread::sleep(Duration::from_millis(25));
                }
            }
            // Without a selection provider the keyboard order is the only
            // binding: Ctrl+A was queued before the deletion to the same focus.
            // A caret may legitimately hide while text is selected, so only
            // the native and automation focus are compared below.
            _ => field,
        };
        if !selected.still_focused(&client) || !native_still_current() {
            return failure("clear_target_changed");
        }
        match press(VK_BACK.0) {
            Press::NotSent => return failure("clear_selection_failed"),
            Press::ReleaseUnconfirmed => {
                return InputOutcome::Uncertain {
                    reason: "clear_delete_key_release_unconfirmed",
                };
            }
            Press::Sent => {}
        }
        if self.content.is_none() {
            return InputOutcome::Injected {
                method: CLEAR_UNVERIFIED_METHOD,
            };
        }
        let deadline = Instant::now() + Duration::from_millis(600);
        loop {
            // Keep reading the validated provider. A focus change after the
            // keystroke says nothing about whether this editor was cleared.
            match selected.content() {
                Some(Ok(value)) if value.is_empty() => {
                    return InputOutcome::Injected {
                        method: "clear_target",
                    };
                }
                _ if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(25)),
                Some(Ok(_)) => {
                    return InputOutcome::Uncertain {
                        reason: "clear_readback_not_empty",
                    };
                }
                _ => {
                    return InputOutcome::Uncertain {
                        reason: "clear_readback_unavailable",
                    };
                }
            }
        }
    }
}
