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
    let name = format!("SayIn-{}", uuid::Uuid::new_v4());
    let first = pane(&name, "new-tab", &format!("{name}-A"));
    let client = Automation::new().unwrap();
    thread::sleep(Duration::from_millis(900));
    let probe = |action| {
        let mut snapshot = Some(FocusedInputSnapshot::Unavailable);
        let result = prepare(&client, first, action, &mut snapshot).unwrap();
        assert_eq!(result.availability(), Availability::ConfirmRequired);
        assert_eq!(result.surface(), Surface::Terminal);
        assert!(matches!(snapshot, Some(FocusedInputSnapshot::Unavailable)));
        result
    };
    let cases = [
        (InputAction::Clear, VK_ESCAPE.0),
        (InputAction::Submit, VK_RETURN.0),
    ];
    let check = |prepared: Prepared, expected: Option<u16>| {
        let dispatched = std::cell::RefCell::new(Vec::new());
        let outcome = prepared.execute_with(
            Instant::now() + Duration::from_secs(2),
            || true,
            |key| {
                dispatched.borrow_mut().push(key);
                Press::Sent
            },
        );
        assert_eq!(
            dispatched.into_inner(),
            expected.into_iter().collect::<Vec<_>>()
        );
        if expected.is_some() {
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
    for (action, key) in cases {
        check(probe(action), Some(key));
    }
    let stale = cases.map(|(action, _)| probe(action));
    let second = pane(&name, "split-pane", &format!("{name}-B"));
    assert_eq!(first, second, "the pane must change within the same window");
    thread::sleep(Duration::from_millis(900));
    for old in stale {
        check(old, None);
    }
    for (action, key) in cases {
        check(probe(action), Some(key));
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
                }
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
        std::fs::write(&file,r#"
$ErrorActionPreference="Stop"
[Console]::Title=Split-Path -Leaf $PSScriptRoot
$path=Join-Path $PSScriptRoot 'events'
'ready'|Set-Content $path
$timer=[Diagnostics.Stopwatch]::StartNew()
while ($timer.Elapsed.TotalSeconds -lt 12) {
  if([Console]::KeyAvailable) {
    $k=[Console]::ReadKey($true).Key
    if($k -in 'Enter','Escape') { $k.ToString()|Add-Content $path } else { 'unexpected'|Add-Content $path }
  }
  Start-Sleep -Milliseconds 10
}
"#).unwrap();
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
        eprintln!("{host} observed Esc × 1, Enter × 1");
        child.wait().unwrap();
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
