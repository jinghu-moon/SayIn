//! Pane-switch simulation and non-interactive key recorders.
use super::terminal::window_class;
use super::*;
use std::{process::Command, thread, time::Duration};
use windows::Win32::{Foundation::HWND, UI::WindowsAndMessaging::GetWindowTextW};

fn pane(name: &str, action: &str, title: &str) -> Window {
    // A distinct named window, with no interactive shell or startup profile.
    let status = Command::new("wt.exe")
        .args([
            "-w",
            name,
            action,
            "--title",
            title,
            "--suppressApplicationTitle",
            "pwsh.exe",
            "-NoLogo",
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "Start-Sleep",
            "-Seconds",
            "25",
        ])
        .status()
        .unwrap();
    assert!(status.success());
    let limit = Instant::now() + Duration::from_secs(8);
    loop {
        if let Ok(window) = foreground()
            && window_class(window.0) == "CASCADIA_HOSTING_WINDOW_CLASS"
        {
            let mut caption = [0u16; 256];
            // SAFETY: read only the top-level title to match the generated tag.
            let n = unsafe { GetWindowTextW(HWND(window.0 as *mut _), &mut caption) };
            if String::from_utf16_lossy(&caption[..n.max(0) as usize]).contains(title) {
                return window;
            }
        }
        assert!(
            Instant::now() < limit,
            "test pane did not become foreground"
        );
        thread::sleep(Duration::from_millis(50));
    }
}

#[test]
#[ignore = "requires Windows Terminal with pane titles; creates a named, temporary window"]
fn terminal_pane_switch_invalidates_both_keys() {
    use windows::Win32::UI::Input::KeyboardAndMouse::VK_U;
    let name = format!("SayIn-{}", uuid::Uuid::new_v4());
    let first = pane(&name, "new-tab", &format!("Codex - {name}-A"));
    let client = Automation::new().unwrap();
    thread::sleep(Duration::from_millis(900));
    let probe = |expected, default| {
        let action = if expected == Method::Enter {
            InputAction::Submit
        } else {
            InputAction::Clear
        };
        let mut snapshot = Some(FocusedInputSnapshot::Unavailable);
        let mut result = prepare(&client, first, action, &mut snapshot).unwrap();
        if action == InputAction::Clear {
            assert_eq!(result.method(), default);
            if expected != default {
                result.choose_alternate_clear().unwrap();
            }
        } else {
            assert!(result.choose_alternate_clear().is_err());
        }
        assert_eq!(result.method(), expected);
        assert_eq!(result.availability(), Availability::ConfirmRequired);
        assert_eq!(result.surface(), Surface::Terminal);
        assert!(matches!(snapshot, Some(FocusedInputSnapshot::Unavailable)));
        result
    };
    let cases: [(Method, &[u16]); 3] = [
        (Method::TerminalEscape, &[VK_ESCAPE.0]),
        (Method::TerminalLine, &[VK_END.0, VK_U.0]),
        (Method::Enter, &[VK_RETURN.0]),
    ];
    let check = |prepared: Prepared, expected: &[u16]| {
        let dispatched = std::cell::RefCell::new(Vec::new());
        let outcome = prepared.execute_with(
            Instant::now() + Duration::from_secs(2),
            || true,
            |key| {
                dispatched.borrow_mut().push(key);
                Press::Sent
            },
            || {
                dispatched.borrow_mut().push(VK_U.0);
                Press::Sent
            },
        );
        assert_eq!(dispatched.into_inner(), expected);
        if !expected.is_empty() {
            assert!(matches!(outcome, InputOutcome::Action { cleared: false }))
        } else {
            assert!(matches!(
                outcome,
                InputOutcome::Failed {
                    reason: "target_changed"
                }
            ))
        }
    };
    for (method, keys) in cases {
        check(probe(method, Method::TerminalLine), keys);
    }
    let stale = cases.map(|(method, _)| probe(method, Method::TerminalLine));
    let interrupted = probe(Method::TerminalLine, Method::TerminalLine).execute_with(
        Instant::now() + Duration::from_secs(12),
        || true,
        |code| {
            assert_eq!(code, VK_END.0);
            let second = pane(&name, "split-pane", &format!("{name}-B"));
            assert_eq!(first, second, "the pane must change within the same window");
            Press::Sent
        },
        || panic!("Ctrl+U must not reach a different pane"),
    );
    assert!(matches!(
        interrupted,
        InputOutcome::Uncertain {
            reason: "clear_result_unknown"
        }
    ));
    thread::sleep(Duration::from_millis(900));
    for old in stale {
        check(old, &[]);
    }
    for (method, keys) in cases {
        check(probe(method, Method::TerminalEscape), keys);
    }
}

#[test]
#[ignore = "needs an isolated foreground terminal or IDE test profile, never injects into it"]
fn terminal_surface_metadata() {
    let expected = std::env::var("SAYIN_TEST_SURFACE").unwrap();
    let client = Automation::new().unwrap();
    let window = foreground().unwrap();
    for action in [InputAction::Submit, InputAction::Clear] {
        let mut preview = Some(FocusedInputSnapshot::Unavailable);
        let now = Instant::now();
        let result = prepare(&client, window, action, &mut preview);
        eprintln!("class={} probe={:?}", window_class(window.0), now.elapsed());
        if expected == "coarse" && action == InputAction::Clear {
            assert!(matches!(result, Err(Error::Protocol("unsupported"))));
            continue;
        }
        let plan = result.unwrap();
        if expected == "edit" {
            assert!(matches!(
                plan.surface(),
                Surface::EditableText | Surface::RichText
            ));
            assert!(matches!(preview, Some(FocusedInputSnapshot::Empty)));
            continue;
        }
        assert!(matches!(preview, Some(FocusedInputSnapshot::Unavailable)));
        assert_eq!(
            plan.surface(),
            if expected == "coarse" {
                Surface::TerminalWindow
            } else {
                Surface::Terminal
            }
        );
        assert_eq!(plan.availability(), Availability::ConfirmRequired);
        assert!(matches!(
            plan.execute_with(
                Instant::now() + Duration::from_secs(2),
                || true,
                |key| {
                    assert_eq!(
                        key,
                        if action == InputAction::Submit {
                            VK_RETURN.0
                        } else {
                            VK_ESCAPE.0
                        }
                    );
                    Press::Sent
                },
                || panic!("unexpected line shortcut"),
            ),
            InputOutcome::Action { cleared: false }
        ));
    }
}

#[test]
#[ignore = "uses only generated non-interactive console key recorders"]
fn terminal_keys_reach_disposable_recorders_once() {
    let client = Automation::new().unwrap();
    for host in ["wt.exe", "conhost.exe"] {
        let tag = format!("SayIn-{}", uuid::Uuid::new_v4());
        let dir = std::env::temp_dir().join(&tag);
        std::fs::create_dir(&dir).unwrap();
        let file = dir.join("capture.ps1");
        let events = dir.join("events");
        std::fs::write(
            &file,
            include_str!("../../../../../tests/support/terminal_recorder.ps1"),
        )
        .unwrap();
        let mut child = if host == "wt.exe" {
            Command::new(host)
                .args([
                    "-w",
                    &tag,
                    "new-tab",
                    "--title",
                    &tag,
                    "--suppressApplicationTitle",
                    "pwsh.exe",
                    "-NoLogo",
                    "-NonInteractive",
                    "-NoProfile",
                    "-File",
                ])
                .arg(file)
                .spawn()
                .unwrap()
        } else {
            // Directly inheriting the test harness' pipes puts conhost in pseudoconsole mode.
            Command::new("pwsh.exe").env("SAYIN_RECORDER",file).args(["-NoProfile","-NonInteractive","-Command",r#"Start-Process conhost.exe -Wait -ArgumentList ('pwsh.exe -NoProfile -NonInteractive -File "'+$env:SAYIN_RECORDER+'"')"#]).spawn().unwrap()
        };
        let start = Instant::now();
        let named = |window: Window| {
            let mut title = [0u16; 256];
            // SAFETY: Compare the generated identifier on this isolated window.
            let len = unsafe { GetWindowTextW(HWND(window.0 as *mut _), &mut title) };
            String::from_utf16_lossy(&title[..len.max(0) as usize]).contains(&tag)
        };
        let read = || {
            std::fs::read_to_string(&events)
                .unwrap_or_default()
                .replace('\r', "")
        };
        let window = loop {
            if read() == "ready\n"
                && let Ok(window) = foreground()
                && named(window)
            {
                break window;
            }
            assert!(
                start.elapsed() < Duration::from_secs(6),
                "recorder not ready"
            );
            thread::sleep(Duration::from_millis(50));
        };
        thread::sleep(Duration::from_millis(450));
        for (action, expected) in [
            (InputAction::Clear, "ready\nEscape\n"),
            (InputAction::Submit, "ready\nEscape\nEnter\n"),
        ] {
            let mut preview = Some(FocusedInputSnapshot::Unavailable);
            let plan = prepare(&client, window, action, &mut preview).unwrap();
            assert_eq!(plan.surface(), Surface::Terminal);
            assert_eq!(plan.availability(), Availability::ConfirmRequired);
            assert!(matches!(preview, Some(FocusedInputSnapshot::Unavailable)));
            let result = plan.execute(start + Duration::from_secs(9), || named(window));
            assert!(matches!(result, InputOutcome::Action { cleared: false }));
            thread::sleep(Duration::from_millis(550));
            assert_eq!(read(), expected);
        }
        // Exercise the coordinator as well: neither replaying the chosen ID
        // nor trying its sibling may produce any additional keypress.
        futures_lite::future::block_on(async {
            use crate::{protocol::State, windows_input::NativeInput, worker::Receiver};
            use std::sync::{Arc, atomic::AtomicBool};
            let (ledger, session, _, db) = crate::ledger::tests::fixture();
            let receiver = Receiver::start(ledger, NativeInput::default()).unwrap();
            let state = receiver.pause().await.unwrap();
            receiver
                .enable_foreground_input(state.state_rev, false)
                .await
                .unwrap();
            let marked = || foreground().ok() == Some(window) && named(window);
            assert!(marked());
            let inspection = receiver
                .inspect_input(InputAction::Clear, session.clone(), true)
                .await
                .unwrap();
            assert!(matches!(
                inspection.snapshot,
                Some(FocusedInputSnapshot::Unavailable)
            ));
            let plan = inspection.action.unwrap();
            assert_eq!(plan.surface, Surface::Terminal);
            assert_eq!(plan.method, Method::TerminalEscape);
            assert_eq!(plan.availability, Availability::ConfirmRequired);
            let selected = plan.alternate_id.unwrap();
            assert_ne!(selected, plan.id);
            let execute =
                |id| receiver.execute_input(session.clone(), id, Arc::new(AtomicBool::new(false)));
            assert!(marked() && start.elapsed() < Duration::from_secs(9));
            let first = execute(selected.clone()).await.unwrap();
            assert_eq!(first.method.as_deref(), Some("terminal_line"));
            assert!(matches!(
                execute(plan.id).await,
                Err(Error::Protocol("target_changed"))
            ));
            thread::sleep(Duration::from_millis(550));
            let replay = execute(selected).await.unwrap();
            assert_eq!(replay.order, first.order);
            assert_eq!(replay.st, State::Injected);
            assert_eq!(replay.confirmed, Some(false));
            receiver.shutdown().await.unwrap();
            std::fs::remove_dir_all(db).unwrap();
        });
        assert_eq!(read(), "ready\nEscape\nEnter\nEnd\nCtrl+U\n");
        eprintln!("{host} observed Esc × 1, Enter × 1, End × 1, Ctrl+U × 1");
        std::fs::remove_file(&events).unwrap();
        child.wait().unwrap();
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
