//! Shared keyboard construction and bounded partial-insertion recovery.
use windows::Win32::UI::Input::KeyboardAndMouse::{
    INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, SendInput,
    VIRTUAL_KEY, VK_A, VK_CONTROL,
};

pub(crate) fn keyboard(code: u16, unicode: bool, up: bool) -> INPUT {
    let flags = if unicode {
        KEYEVENTF_UNICODE
    } else {
        Default::default()
    } | if up {
        KEYEVENTF_KEYUP
    } else {
        Default::default()
    };
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: if unicode {
                    VIRTUAL_KEY(0)
                } else {
                    VIRTUAL_KEY(code)
                },
                wScan: if unicode { code } else { 0 },
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

pub(crate) fn send(events: &[INPUT]) -> usize {
    // SAFETY: Initialized keyboard events with the system INPUT size.
    unsafe { SendInput(events, size_of::<INPUT>() as i32) as usize }
}

pub(crate) fn shortcut(key: u16) -> [INPUT; 4] {
    [
        keyboard(VK_CONTROL.0, false, false),
        keyboard(key, false, false),
        keyboard(key, false, true),
        keyboard(VK_CONTROL.0, false, true),
    ]
}

/// Only the still-down keys in this particular Ctrl+key prefix.
pub(crate) fn releases(events: &[INPUT; 4], inserted: usize) -> &[INPUT] {
    match inserted {
        1 | 3 => &events[3..],
        2 => &events[2..],
        _ => &[],
    }
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Press {
    Sent,
    NotSent,
    ReleaseUnconfirmed,
}

pub(crate) fn press(key: u16) -> Press {
    press_with(key, send)
}

fn press_with(key: u16, mut insert: impl FnMut(&[INPUT]) -> usize) -> Press {
    let events = [keyboard(key, false, false), keyboard(key, false, true)];
    match insert(&events) {
        0 => Press::NotSent,
        2 => Press::Sent,
        _ if insert(&events[1..]) == 1 => Press::Sent,
        _ => Press::ReleaseUnconfirmed,
    }
}

pub(super) fn select_all() -> Press {
    select_with(send)
}

fn select_with(mut insert: impl FnMut(&[INPUT]) -> usize) -> Press {
    let events = shortcut(VK_A.0);
    match insert(&events) {
        4 => Press::Sent,
        0 => Press::NotSent,
        n => {
            let release = releases(&events, n);
            if insert(release) == release.len() {
                Press::NotSent
            } else {
                Press::ReleaseUnconfirmed
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::UI::Input::KeyboardAndMouse::{VK_BACK, VK_RETURN};

    #[test]
    fn incomplete_select_does_not_authorize_delete_or_replay_keydown() {
        for (n, keys) in [
            (0, vec![]),
            (1, vec![VK_CONTROL]),
            (2, vec![VK_A, VK_CONTROL]),
            (3, vec![VK_CONTROL]),
            (4, vec![]),
        ] {
            let mut calls = 0;
            let outcome = select_with(|events| {
                calls += 1;
                if calls == 1 {
                    assert_eq!(events.len(), 4);
                    return n;
                }
                assert_eq!(events.len(), keys.len());
                for (event, key) in events.iter().zip(&keys) {
                    // SAFETY: All test events are keyboard inputs.
                    let input = unsafe { event.Anonymous.ki };
                    assert_eq!(input.wVk, *key);
                    assert_eq!(input.dwFlags, KEYEVENTF_KEYUP);
                }
                events.len()
            });
            assert_eq!(calls, if keys.is_empty() { 1 } else { 2 });
            assert_eq!(outcome, if n == 4 { Press::Sent } else { Press::NotSent });
        }
        assert_eq!(
            select_with(|events| if events.len() == 4 { 2 } else { 1 }),
            Press::ReleaseUnconfirmed
        );
    }

    #[test]
    fn backspace_and_enter_are_never_repeated() {
        for key in [VK_RETURN, VK_BACK] {
            for (initial, release, expected) in [
                (0, 0, Press::NotSent),
                (1, 0, Press::ReleaseUnconfirmed),
                (1, 1, Press::Sent),
                (2, 0, Press::Sent),
            ] {
                let mut attempts = 0;
                let result = press_with(key.0, |events| {
                    attempts += 1;
                    if attempts == 1 {
                        assert_eq!(events.len(), 2);
                        return initial;
                    }
                    assert_eq!(events.len(), 1);
                    // SAFETY: This is a keyboard event produced by press_with.
                    let input = unsafe { events[0].Anonymous.ki };
                    assert_eq!(input.wVk, key);
                    assert_eq!(input.dwFlags, KEYEVENTF_KEYUP);
                    release
                });
                assert_eq!(result, expected);
                assert_eq!(attempts, if initial == 1 { 2 } else { 1 });
            }
        }
    }
}
