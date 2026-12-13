//! One plan per inspection. Selection may fail, but deletion is never retried.
use super::{
    focus::{Field, Identity, Native, Rejection, Window, application_name},
    keyboard::{Press, press, select_all},
    snapshot::Fingerprint,
    terminal,
    uia::Automation,
};
use crate::{
    Error, Result,
    input_action::{Availability, FocusedInputSnapshot, Method, Surface},
    ledger::InputOutcome,
    protocol::InputAction,
    windows_input::foreground,
};
use std::time::{Duration, Instant};
use windows::Win32::UI::Input::KeyboardAndMouse::{VK_BACK, VK_ESCAPE, VK_RETURN};

pub(crate) struct Prepared {
    pub(crate) application: String,
    window: Window,
    target: Target,
}

enum Target {
    Field {
        identity: Identity,
        content: Option<Fingerprint>,
        method: Method,
    },
    Terminal(terminal::Binding, Method),
    #[cfg(test)]
    Panic,
}

fn rejected(reason: &'static str) -> InputOutcome {
    InputOutcome::Failed { reason }
}

fn unknown(reason: &'static str) -> InputOutcome {
    InputOutcome::Uncertain { reason }
}

fn rejection(reason: Rejection) -> Error {
    Error::Protocol(match reason {
        Rejection::Changed => "target_changed",
        Rejection::NoInput => "no_input",
        Rejection::Password => "protected_field",
        Rejection::ReadOnly => "read_only",
        Rejection::Composing => "ime_composing",
        Rejection::Unsupported => "unsupported",
    })
}

pub(crate) fn prepare(
    client: &Automation,
    window: Window,
    action: InputAction,
    preview: &mut Option<FocusedInputSnapshot>,
) -> Result<Prepared> {
    let reject = rejection;
    let binding = terminal::focused(client, window).map_err(|error| {
        if error == Rejection::Password && preview.is_some() {
            *preview = Some(FocusedInputSnapshot::Password);
        }
        reject(error)
    })?;
    let target = if let Some(binding) = binding {
        let method = match action {
            InputAction::Submit => Method::Enter,
            InputAction::Clear if binding.surface == Surface::Terminal => Method::TerminalEscape,
            _ => return Err(reject(Rejection::Unsupported)),
        };
        Target::Terminal(binding, method)
    } else {
        let (field, reading) = Field::inspect(client, window, preview).map_err(reject)?;
        let content = reading
            .as_ref()
            .map(Fingerprint::of)
            .transpose()
            .map_err(|_| reject(Rejection::Unsupported))?;
        let method = match action {
            InputAction::Submit => Method::Enter,
            InputAction::Clear if field.identity.edit.is_some() && content.is_some() => {
                Method::NativeReplace
            }
            InputAction::Clear if field.selection_verifiable() => Method::SelectionDelete,
            InputAction::Clear => Method::KeyboardClear,
        };
        Target::Field {
            identity: field.identity,
            content,
            method,
        }
    };
    Ok(Prepared {
        window,
        target,
        application: application_name(window).map_err(reject)?,
    })
}

impl Prepared {
    #[cfg(test)]
    pub(crate) fn panic_fixture() -> Self {
        Self {
            application: String::new(),
            window: (0, 0, 0, 0),
            target: Target::Panic,
        }
    }
    pub(crate) fn method(&self) -> Method {
        match self.target {
            Target::Field { method, .. } => method,
            Target::Terminal(_, method) => method,
            #[cfg(test)]
            Target::Panic => panic!("synthetic input action"),
        }
    }

    pub(crate) fn surface(&self) -> Surface {
        match &self.target {
            Target::Terminal(binding, _) => binding.surface,
            Target::Field {
                identity, content, ..
            } if identity.rich_editor()
                || content.as_ref().is_some_and(|value| value.has_objects) =>
            {
                Surface::RichText
            }
            _ => Surface::EditableText,
        }
    }

    pub(crate) fn availability(&self) -> Availability {
        match self.target {
            Target::Field {
                method: Method::KeyboardClear,
                ..
            }
            | Target::Terminal(..) => Availability::ConfirmRequired,
            _ => Availability::Ready,
        }
    }

    /// Called only for a consumed, explicitly committed inspection.
    pub(crate) fn execute(self, expires: Instant, allowed: impl Fn() -> bool) -> InputOutcome {
        self.execute_with(expires, allowed, press)
    }

    fn execute_with(
        self,
        expires: Instant,
        allowed: impl Fn() -> bool,
        key: impl Fn(u16) -> Press,
    ) -> InputOutcome {
        let window = self.window;
        let submit = self.method() == Method::Enter;
        let changed = || rejected("target_changed");
        let active = || allowed() && Instant::now() < expires && foreground().ok() == Some(window);
        if !active() {
            return changed();
        }
        let Ok(client) = Automation::new() else {
            return changed();
        };
        let Target::Field {
            identity,
            content,
            method,
        } = self.target
        else {
            let (binding, method) = match self.target {
                Target::Terminal(binding, method) => (binding, method),
                _ => return changed(),
            };
            if terminal::focused(&client, window).ok().flatten().as_ref() != Some(&binding)
                || !active()
            {
                return changed();
            }
            if method == Method::Enter {
                return enter(key, active);
            }
            return match key(VK_ESCAPE.0) {
                Press::NotSent => rejected("clear_key_failed"),
                Press::ReleaseUnconfirmed => unknown("clear_escape_release_unconfirmed"),
                Press::Sent if !active() => unknown("clear_result_unknown"),
                Press::Sent => InputOutcome::Action { cleared: false },
            };
        };

        let current = || active() && Native::capture(window).ok() == Some(identity.native);
        let checked = || {
            if !current() {
                return None;
            }
            let field = Field::focused(&client, window).ok()?;
            if field.identity != identity {
                return None;
            }
            let reading = field.content().transpose().ok()?;
            if !match (&content, &reading) {
                (Some(expected), Some(value)) => expected.matches(value),
                (None, None) => true,
                _ => false,
            } {
                return None;
            }
            Some((field, reading))
        };
        let Some((field, reading)) = checked() else {
            return changed();
        };
        if field.composing() {
            return rejected(if submit {
                "submit_ime_composing"
            } else {
                "clear_ime_composing"
            });
        }
        if !field.still_focused() || !current() {
            return changed();
        }
        if submit {
            return enter(key, current);
        }
        if reading.as_ref().is_some_and(|r| !r.has_content()) {
            return rejected("clear_no_content");
        }
        let selection_failed = || rejected("clear_selection_failed");
        let native = identity.native;
        let extent = match method {
            Method::NativeReplace => {
                let Some(edit) = identity.edit else {
                    return changed();
                };
                let Ok(length) = native.extent(edit) else {
                    return selection_failed();
                };
                if length == 0 {
                    return rejected("clear_no_content");
                }
                if !current() || native.select_all(length).is_err() {
                    return selection_failed();
                }
                Some((edit, length))
            }
            Method::SelectionDelete | Method::KeyboardClear => {
                // Select() can stop before the final inline image. Choose
                // exactly one selection method before mutating the selection.
                let shortcut = if method == Method::SelectionDelete
                    && reading.as_ref().is_some_and(|value| value.has_objects())
                {
                    true
                } else if method == Method::SelectionDelete {
                    match field.select_all() {
                        Ok(selected) => !selected,
                        Err(_) => return selection_failed(),
                    }
                } else {
                    if field.selection_verifiable() {
                        return changed();
                    }
                    true
                };
                if shortcut {
                    if !field.still_focused() || field.composing() || !current() {
                        return changed();
                    }
                    match select_all() {
                        Press::Sent => {}
                        Press::NotSent => return selection_failed(),
                        Press::ReleaseUnconfirmed => {
                            return unknown("clear_modifier_release_unconfirmed");
                        }
                    }
                }
                None
            }
            _ => return changed(),
        };
        // Rebind after selection, even if the HWND did not change.
        let Some((mut selected, _)) = checked() else {
            return changed();
        };
        if let Some((edit, length)) = extent {
            if native.extent(edit) != Ok(length) || !native.selection_covers(length) {
                return selection_failed();
            }
        } else if method == Method::SelectionDelete {
            let deadline = Instant::now() + Duration::from_millis(150);
            let Some(value) = reading.as_ref() else {
                return selection_failed();
            };
            loop {
                match selected.fully_selected(value) {
                    Ok(true) => break,
                    Ok(false) => {}
                    Err(_) => return selection_failed(),
                }
                if Instant::now() >= deadline {
                    return selection_failed();
                }
                std::thread::sleep(Duration::from_millis(15));
                let Some((next, _)) = checked() else {
                    return changed();
                };
                selected = next;
            }
        } else if selected.selection_verifiable() {
            return changed();
        }
        if selected.composing() || !selected.still_focused() || !current() {
            return changed();
        }
        if extent.is_some() {
            if native.replace_selection().is_err() {
                return unknown("clear_native_delete_unconfirmed");
            }
        } else {
            match key(VK_BACK.0) {
                Press::NotSent => return selection_failed(),
                Press::ReleaseUnconfirmed => {
                    return unknown("clear_delete_key_release_unconfirmed");
                }
                Press::Sent => {}
            }
            if method == Method::KeyboardClear {
                return if current() {
                    InputOutcome::Action { cleared: false }
                } else {
                    unknown("clear_result_unknown")
                };
            }
        }
        let Some(original) = content else {
            return unknown("clear_result_unknown");
        };
        readback(|| {
            if !selected.valid_target() {
                return None;
            }
            let value = selected.readback(&original).ok()?;
            let state = if let Some((edit, _)) = extent {
                if native.extent(edit).ok()? == 0 && value.no_remaining_objects(&original) {
                    Readback::Empty
                } else {
                    Readback::Remaining
                }
            } else if value.verified_empty(&original) {
                Readback::Empty
            } else if value.no_remaining_objects(&original)
                && matches!(&value.raw[..], [10] | [13] | [13, 10])
                && reading
                    .as_ref()
                    .is_some_and(|old| old.raw != value.raw || old.has_objects())
            {
                // A contenteditable may retain a synthetic line break. Do
                // not call that proof of emptiness or send a second delete.
                Readback::Unverified
            } else {
                Readback::Remaining
            };
            selected.valid_target().then_some(state)
        })
    }
}

fn enter(key: impl FnOnce(u16) -> Press, current: impl Fn() -> bool) -> InputOutcome {
    match key(VK_RETURN.0) {
        Press::NotSent => rejected("submit_key_failed"),
        Press::ReleaseUnconfirmed => unknown("submit_key_release_unconfirmed"),
        Press::Sent if !current() => unknown("submit_result_unknown"),
        Press::Sent => InputOutcome::Action { cleared: false },
    }
}

enum Readback {
    Empty,
    Remaining,
    Unverified,
}

fn readback(mut empty: impl FnMut() -> Option<Readback>) -> InputOutcome {
    let deadline = Instant::now() + Duration::from_millis(300);
    loop {
        match empty() {
            Some(Readback::Empty) => {
                return InputOutcome::Action { cleared: true };
            }
            _ if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(20)),
            Some(Readback::Unverified) => {
                return InputOutcome::Action { cleared: false };
            }
            Some(Readback::Remaining) => return unknown("clear_readback_not_empty"),
            None => return unknown("clear_readback_unavailable"),
        }
    }
}

#[cfg(test)]
mod terminal_test;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enter_is_one_request_even_if_the_recipient_changes_or_release_fails() {
        let mut count = 0;
        let result = enter(
            |code| {
                assert_eq!(code, VK_RETURN.0);
                count += 1;
                Press::Sent
            },
            || false,
        );
        assert_eq!(count, 1);
        assert!(matches!(
            result,
            InputOutcome::Uncertain {
                reason: "submit_result_unknown"
            }
        ));
        assert!(matches!(
            enter(|_| Press::ReleaseUnconfirmed, || true),
            InputOutcome::Uncertain {
                reason: "submit_key_release_unconfirmed"
            }
        ));
        assert!(matches!(
            enter(|_| Press::NotSent, || true),
            InputOutcome::Failed {
                reason: "submit_key_failed"
            }
        ));
    }

    #[test]
    fn delayed_readback_only_retries_observation() {
        let mut replies = [None, Some(Readback::Remaining), Some(Readback::Empty)].into_iter();
        let result = readback(|| replies.next().unwrap());
        assert!(matches!(result, InputOutcome::Action { cleared: true }));
        assert!(replies.next().is_none());
        assert!(matches!(
            readback(|| None),
            InputOutcome::Uncertain {
                reason: "clear_readback_unavailable"
            }
        ));
    }
}
