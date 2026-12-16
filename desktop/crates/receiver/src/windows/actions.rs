//! One plan per inspection. Selection may fail, but deletion is never retried.
use super::{
    focus::{Field, Identity, Native, Rejection, Window},
    keyboard::{Press, ctrl_u, press, select_all},
    snapshot::Fingerprint,
    terminal,
    uia::{Automation, Composition},
};
use crate::{
    Error, Result,
    input_action::{Availability, FocusedInputSnapshot, Method, Surface},
    ledger::InputOutcome,
    protocol::InputAction,
    windows_input::foreground,
};
use std::time::{Duration, Instant};
use windows::Win32::UI::Input::KeyboardAndMouse::{VK_BACK, VK_END, VK_ESCAPE, VK_RETURN};

pub(crate) struct Prepared {
    window: Window,
    target: Target,
}

enum Target {
    Field {
        identity: Identity,
        content: Option<Fingerprint>,
        method: Method,
        availability: Availability,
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

// A cached Chromium range needs explicit review. Enter never selects text,
// so selection verification is only a requirement for the delete path.
fn field_availability(method: Method, composition: Composition) -> Result<Availability> {
    if composition.blocks(matches!(method, Method::Enter | Method::SelectionDelete)) {
        return Err(rejection(Rejection::Composing));
    }
    Ok(match (composition, method) {
        (Composition::Ambiguous, _) => Availability::ConfirmImeUncertain,
        (_, Method::KeyboardClear) => Availability::ConfirmRequired,
        _ => Availability::Ready,
    })
}

pub(crate) fn prepare(
    client: &Automation,
    window: Window,
    action: InputAction,
    preview: &mut Option<FocusedInputSnapshot>,
) -> Result<Prepared> {
    let mut reject = |error| {
        if let Some(slot) = preview {
            *slot = if error == Rejection::Password {
                FocusedInputSnapshot::Password
            } else {
                FocusedInputSnapshot::Unavailable
            };
        }
        rejection(error)
    };
    let binding = terminal::focused(client, window, action).map_err(&mut reject)?;
    let target = if let Some(binding) = binding {
        let method = match action {
            InputAction::Submit => Method::Enter,
            InputAction::Clear if binding.surface == Surface::Terminal => {
                if binding.prefer_line {
                    Method::TerminalLine
                } else {
                    Method::TerminalEscape
                }
            }
            _ => return Err(reject(Rejection::Unsupported)),
        };
        Target::Terminal(binding, method)
    } else {
        let (field, reading, composition) = Field::inspect(client, window).map_err(reject)?;
        let method = match action {
            InputAction::Submit => Method::Enter,
            InputAction::Clear if field.identity.edit.is_some() && reading.is_some() => {
                Method::NativeReplace
            }
            InputAction::Clear if field.selection_verifiable() => Method::SelectionDelete,
            InputAction::Clear => Method::KeyboardClear,
        };
        let availability = field_availability(method, composition)?;
        if let (Some(slot), Some(value)) = (preview.as_mut(), reading.as_ref()) {
            *slot = value.snapshot();
        }
        // A bounded preview is still useful when the full input is too large
        // to fingerprint. Such an inspection cannot issue an execution ID.
        let content = reading
            .as_ref()
            .map(Fingerprint::of)
            .transpose()
            .map_err(|_| rejection(Rejection::Unsupported))?;
        Target::Field {
            identity: field.identity,
            content,
            method,
            availability,
        }
    };
    Ok(Prepared { window, target })
}

impl Prepared {
    pub(crate) fn choose_alternate_clear(&mut self) -> Result<()> {
        let Target::Terminal(binding, method) = &mut self.target else {
            return Err(Error::Protocol("unsupported"));
        };
        if binding.surface != Surface::Terminal {
            return Err(Error::Protocol("unsupported"));
        }
        *method = match *method {
            Method::TerminalEscape => Method::TerminalLine,
            Method::TerminalLine => Method::TerminalEscape,
            _ => return Err(Error::Protocol("unsupported")),
        };
        Ok(())
    }

    #[cfg(test)]
    pub(crate) fn panic_fixture() -> Self {
        Self {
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
            Target::Field { availability, .. } => availability,
            Target::Terminal(..) => Availability::ConfirmRequired,
            #[cfg(test)]
            Target::Panic => panic!("synthetic input action"),
        }
    }

    /// Called only for a consumed, explicitly committed inspection.
    pub(crate) fn execute(self, expires: Instant, allowed: impl Fn() -> bool) -> InputOutcome {
        self.execute_with(expires, allowed, press, ctrl_u)
    }

    fn execute_with(
        self,
        expires: Instant,
        allowed: impl Fn() -> bool,
        key: impl Fn(u16) -> Press,
        line_shortcut: impl FnOnce() -> Press,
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
            availability,
        } = self.target
        else {
            let (binding, method) = match self.target {
                Target::Terminal(binding, method) => (binding, method),
                _ => return changed(),
            };
            let action = if submit {
                InputAction::Submit
            } else {
                InputAction::Clear
            };
            let bound = || {
                active()
                    && terminal::focused(&client, window, action)
                        .ok()
                        .flatten()
                        .as_ref()
                        == Some(&binding)
                    && active()
            };
            if !bound() {
                return changed();
            }
            if method == Method::Enter {
                return enter(key, active);
            }
            return clear_terminal(method, key, line_shortcut, bound, active);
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
        let composition_blocks = |field: &Field<'_>| {
            field
                .composition()
                .blocks(availability == Availability::ConfirmImeUncertain)
        };
        if composition_blocks(&field) {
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
                    if !field.still_focused() || composition_blocks(&field) || !current() {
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
        if composition_blocks(&selected) || !selected.still_focused() || !current() {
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

fn clear_terminal(
    method: Method,
    key: impl FnOnce(u16) -> Press,
    line_shortcut: impl FnOnce() -> Press,
    bound: impl FnOnce() -> bool,
    active: impl FnOnce() -> bool,
) -> InputOutcome {
    let (result, release_error) = match method {
        Method::TerminalEscape => (key(VK_ESCAPE.0), "clear_escape_release_unconfirmed"),
        Method::TerminalLine => {
            // The same top-level HWND can host a different pane after End.
            match key(VK_END.0) {
                Press::NotSent => return rejected("clear_key_failed"),
                Press::ReleaseUnconfirmed => return unknown("clear_end_release_unconfirmed"),
                Press::Sent if !bound() => return unknown("clear_result_unknown"),
                Press::Sent => {}
            }
            (line_shortcut(), "clear_modifier_release_unconfirmed")
        }
        _ => return rejected("unsupported"),
    };
    match result {
        Press::NotSent => rejected("clear_key_failed"),
        Press::ReleaseUnconfirmed => unknown(release_error),
        Press::Sent if !active() => unknown("clear_result_unknown"),
        Press::Sent => InputOutcome::Action { cleared: false },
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
    fn composition_policy_is_shared_by_enter_and_verified_delete() {
        use Method::{Enter, KeyboardClear, NativeReplace, SelectionDelete};
        for method in [Enter, SelectionDelete, NativeReplace, KeyboardClear] {
            assert!(matches!(
                field_availability(method, Composition::Active),
                Err(Error::Protocol("ime_composing"))
            ));
            for state in [Composition::Inactive, Composition::Unknown] {
                let expected = if method == KeyboardClear {
                    Availability::ConfirmRequired
                } else {
                    Availability::Ready
                };
                assert_eq!(field_availability(method, state).unwrap(), expected);
                assert!(
                    Composition::Ambiguous.blocks(expected == Availability::ConfirmImeUncertain)
                );
            }
            let review = field_availability(method, Composition::Ambiguous);
            if matches!(method, Enter | SelectionDelete) {
                assert_eq!(review.unwrap(), Availability::ConfirmImeUncertain);
            } else {
                assert!(matches!(review, Err(Error::Protocol("ime_composing"))));
            }
        }
    }

    fn assert_terminal_result(outcome: InputOutcome, expected: &str) {
        match (outcome, expected) {
            (InputOutcome::Action { cleared: false }, "requested")
            | (
                InputOutcome::Failed {
                    reason: "clear_key_failed",
                },
                "clear_key_failed",
            ) => {}
            (
                InputOutcome::Uncertain { reason },
                "clear_end_release_unconfirmed"
                | "clear_modifier_release_unconfirmed"
                | "clear_result_unknown",
            ) => assert_eq!(reason, expected),
            (other, _) => panic!("expected {expected}, got {other:?}"),
        }
    }

    #[test]
    fn terminal_line_stops_before_ctrl_u_if_end_or_the_pane_check_fails() {
        for (end, still_bound, expected) in [
            (Press::NotSent, true, "clear_key_failed"),
            (
                Press::ReleaseUnconfirmed,
                true,
                "clear_end_release_unconfirmed",
            ),
            (Press::Sent, false, "clear_result_unknown"),
        ] {
            let result = clear_terminal(
                Method::TerminalLine,
                |code| {
                    assert_eq!(code, VK_END.0);
                    end
                },
                || panic!("must not delete"),
                || still_bound,
                || true,
            );
            assert_terminal_result(result, expected);
        }
    }

    #[test]
    fn terminal_line_never_repeats_or_falls_back_after_ctrl_u() {
        for (shortcut, active) in [
            (Press::NotSent, true),
            (Press::ReleaseUnconfirmed, true),
            (Press::Sent, false),
            (Press::Sent, true),
        ] {
            let expected = match shortcut {
                Press::NotSent => "clear_key_failed",
                Press::ReleaseUnconfirmed => "clear_modifier_release_unconfirmed",
                Press::Sent if !active => "clear_result_unknown",
                Press::Sent => "requested",
            };
            let outcome = clear_terminal(
                Method::TerminalLine,
                |code| {
                    assert_eq!(code, VK_END.0);
                    Press::Sent
                },
                || shortcut,
                || true,
                || active,
            );
            assert_terminal_result(outcome, expected);
        }
    }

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
