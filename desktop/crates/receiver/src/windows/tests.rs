use super::{
    focus::{Field, Native, Rejection, Window, caret_in},
    probe::{PREVIEW_BUDGET, Probe},
    uia::Automation,
};
use crate::{
    Error,
    windows_input::{focused_control, foreground},
};
use std::time::{Duration, Instant};
use std::{fs, path::PathBuf, process::Command, thread};
use windows::Win32::UI::{
    Accessibility::{UIA_IsPasswordPropertyId, UIA_IsReadOnlyAttributeId},
    WindowsAndMessaging::{
        GW_HWNDNEXT, GetTopWindow, GetWindow, GetWindowTextW, GetWindowThreadProcessId,
        PostMessageW, SetForegroundWindow, WM_CLOSE,
    },
};
use windows::Win32::{
    Foundation::HWND,
    UI::Accessibility::{
        IUIAutomation2, IUIAutomationElement, IUIAutomationTextEditPattern,
        IUIAutomationTextPattern, IUIAutomationValuePattern, UIA_TextEditPatternId,
        UIA_TextPatternId, UIA_ValuePatternId,
    },
};

struct Browser {
    process: std::process::Child,
    path: PathBuf,
    tag: String,
}

impl Browser {
    fn start(executable: PathBuf, chromium_app: bool) -> Self {
        let tag = format!("SayIn-{}", uuid::Uuid::new_v4());
        let path = std::env::temp_dir().join(&tag);
        fs::create_dir(&path).unwrap();
        let page = path.join("sample.html");
        fs::write(
            &page,
            include_str!("sample.html").replace("FIXTURE_TITLE", &tag),
        )
        .unwrap();
        fs::write(path.join("step.js"), "show('plain')").unwrap();
        let mut command = Command::new(executable);
        command.arg(format!(
            "--user-data-dir={}",
            path.join("profile").display()
        ));
        if chromium_app {
            command.args([
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-background-networking",
            ]);
            command.arg(format!(
                "--app=file:///{}",
                page.display().to_string().replace('\\', "/")
            ));
        } else {
            command.arg(page);
        }
        let process = command
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .spawn()
            .unwrap();
        Self { process, path, tag }
    }

    fn window(&self, case: &str) -> Option<HWND> {
        // SAFETY: Only inspect captions belonging to this dedicated child.
        unsafe {
            let mut window = GetTopWindow(None).ok()?;
            for _ in 0..1024 {
                let mut pid = 0;
                GetWindowThreadProcessId(window, Some(&mut pid));
                if pid == self.process.id() {
                    let mut caption = [0u16; 256];
                    let n = GetWindowTextW(window, &mut caption);
                    if String::from_utf16_lossy(&caption[..n.max(0) as usize])
                        .starts_with(&format!("{}-{case}", self.tag))
                    {
                        return Some(window);
                    }
                }
                window = GetWindow(window, GW_HWNDNEXT).ok()?;
            }
            None
        }
    }

    fn show(&self, case: &str, client: &IUIAutomation2) -> (Window, IUIAutomationElement) {
        fs::write(self.path.join("step.js"), format!("show('{case}')")).unwrap();
        let limit = Instant::now() + Duration::from_secs(12);
        let label = format!("{}-{case}", self.tag);
        let mut activated = false;
        loop {
            if let Some(hwnd) = self.window(case) {
                if let Ok(window) = foreground()
                    && window.0 == hwnd.0 as usize
                    && window.1 == self.process.id()
                {
                    // Edge can change HWND while starting its accessibility tree.
                    // Bind only once the window and the synthetic edit agree.
                    // SAFETY: Read-only queries from the test's MTA.
                    if let Ok(element) = unsafe { client.GetFocusedElement() }
                        && foreground().ok() == Some(window)
                        && unsafe { element.CurrentName() }.is_ok_and(|name| name == label.as_str())
                        && unsafe { element.CurrentHasKeyboardFocus() }.is_ok_and(|v| v.as_bool())
                        && foreground().ok() == Some(window)
                    {
                        return (window, element);
                    }
                } else if case == "plain" && !activated {
                    // SAFETY: Only bring our own initial synthetic test page forward.
                    let _ = unsafe { SetForegroundWindow(hwnd) };
                    activated = true;
                }
            }
            assert!(
                Instant::now() < limit,
                "focus the disposable browser on {case}"
            );
            thread::sleep(Duration::from_millis(40));
        }
    }
}

impl Drop for Browser {
    fn drop(&mut self) {
        // Never close an unrelated window, even if a test lost focus.
        if let Some(hwnd) = self.window("") {
            // SAFETY: The HWND belongs to our independent profile and launch tag.
            let _ = unsafe {
                PostMessageW(Some(hwnd), WM_CLOSE, Default::default(), Default::default())
            };
        }
        for _ in 0..60 {
            if matches!(self.process.try_wait(), Ok(Some(_))) {
                let _ = fs::remove_dir_all(&self.path);
                return;
            }
            thread::sleep(Duration::from_millis(50));
        }
    }
}

fn test_browser() -> Browser {
    let electron = std::env::var_os("SAYIN_P2_ELECTRON");
    let chromium_app = electron.is_none();
    let exe = electron
        .or_else(|| std::env::var_os("SAYIN_TEST_CHROMIUM"))
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            PathBuf::from(std::env::var_os("ProgramFiles(x86)").unwrap())
                .join("Microsoft/Edge/Application/msedge.exe")
        });
    Browser::start(exe, chromium_app)
}

#[test]
#[ignore = "foreground Chromium or Electron synthetic page; preflight only"]
fn p3_modern_fields() {
    let browser = test_browser();
    let automation = Automation::new().unwrap();
    let client = &automation.raw;
    let probe = Probe::start().unwrap();
    let mut original = None;
    let mut previous: Option<(_, super::snapshot::Fingerprint, serde_json::Value)> = None;
    for case in [
        "plain", "rebuilt", "rich", "document", "inline", "named", "external", "secret", "mixed",
        "pair", "swapped", "suffix", "edited", "long",
    ] {
        let (window, element) = browser.show(case, client);
        let native = focused_control(window).unwrap();
        let caret = caret_in(window, native);

        // SAFETY: Only metadata, including the non-default password property.
        let (password, value, text, ime) = unsafe {
            println!(
                "{case}: virtual={} hosted_pid={}",
                element.CurrentNativeWindowHandle().unwrap().0.is_null(),
                element.CurrentProcessId().unwrap() as u32 != window.1
            );
            let flag = element
                .GetCurrentPropertyValueEx(UIA_IsPasswordPropertyId, true)
                .unwrap();
            let password = automation.flag(&flag).unwrap();
            (
                password,
                element
                    .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
                    .is_ok(),
                element
                    .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                    .is_ok(),
                element
                    .GetCurrentPatternAs::<IUIAutomationTextEditPattern>(UIA_TextEditPatternId)
                    .is_ok(),
            )
        };
        assert_eq!(foreground().unwrap(), window);
        let start = Instant::now();
        let (clear, card) =
            futures_lite::future::block_on(probe.run(start + PREVIEW_BUDGET, move |uia| {
                let mut card = Some(crate::input_action::FocusedInputSnapshot::Unavailable);
                let status = super::actions::prepare(
                    uia,
                    window,
                    crate::protocol::InputAction::Clear,
                    &mut card,
                )
                .map(|_| ());
                (status, serde_json::to_value(card).unwrap())
            }))
            .expect("clear probe timed out");
        let clear_ms = start.elapsed().as_millis();
        assert_eq!(foreground().unwrap(), window);
        let start = Instant::now();
        let (submit, second) =
            futures_lite::future::block_on(probe.run(start + PREVIEW_BUDGET, move |uia| {
                let mut card = Some(crate::input_action::FocusedInputSnapshot::Unavailable);
                let status = super::actions::prepare(
                    uia,
                    window,
                    crate::protocol::InputAction::Submit,
                    &mut card,
                )
                .map(|_| ());
                (status, serde_json::to_value(card).unwrap())
            }))
            .expect("submit probe timed out");
        println!(
            "{case}: clear_ms={clear_ms} submit_ms={}",
            start.elapsed().as_millis()
        );
        assert_eq!(foreground().unwrap(), window);
        println!(
            "{case}: caret={caret} password={password:?} Value={value} Text={text} TextEdit={ime} clear={clear:?} submit={submit:?}"
        );
        // Even a failed assertion must not log text typed into a foreground fixture.
        assert!(card == second, "{case}: clear and submit previews differ");
        if matches!(case, "pair" | "swapped" | "suffix" | "edited") {
            let field = Field::focused(&automation, window).unwrap();
            let reading = field.content().unwrap().unwrap();
            let current = super::snapshot::Fingerprint::of(&reading).unwrap();
            assert!(current.matches(&field.content().unwrap().unwrap()));
            if let Some((old_id, old, old_card)) = previous.take() {
                assert_eq!(field.identity, old_id);
                assert!(card == old_card, "{case}: expected identical previews");
                assert!(
                    !old.matches(&reading),
                    "unchanged preview must not hide a replacement"
                );
            } else {
                previous = Some((field.identity, current, card.clone()));
            }
        }
        println!(
            "{case}: kind={} count={} hint={} complete={} truncated={} text_units={}",
            card["kind"],
            card["inline_object_count"],
            card["inline_object_hint"],
            card["inline_objects_complete"],
            card["truncated"],
            card["text"].as_str().unwrap_or_default().chars().count()
        );
        match case {
            "suffix" | "edited" => {
                assert!(clear.is_ok() && submit.is_ok());
                assert!(
                    card["text"] == "文".repeat(300),
                    "{case}: unexpected preview text"
                );
                assert_eq!(card["truncated"], true);
            }
            "long" => {
                // SAFETY: Only compare provider lengths on the synthetic textarea.
                unsafe {
                    let v = element
                        .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
                        .unwrap()
                        .CurrentValue()
                        .unwrap();
                    let r = element
                        .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                        .unwrap()
                        .DocumentRange()
                        .unwrap();
                    let t = r.GetText(65537).unwrap();
                    assert_eq!(t.len(), 65537);
                    println!("long observed v={} t={}", v.len(), t.len());
                }
                assert!(
                    card["text"] == "字".repeat(300),
                    "{case}: unexpected preview text"
                );
                assert_eq!(card["truncated"], true);
                assert!(matches!(clear, Err(Error::Protocol("unsupported"))));
                assert!(matches!(submit, Err(Error::Protocol("unsupported"))));
            }
            "plain" | "rebuilt" => {
                assert!(clear.is_ok() && submit.is_ok());
                assert_ne!(password, Some(true));
                assert!(card["text"] == "sample", "{case}: unexpected preview text");
                assert!(text);
                let field = Field::focused(&automation, window).unwrap();
                assert!(
                    field.content().unwrap().unwrap().raw == "sample",
                    "{case}: unexpected provider text"
                );
                if case == "plain" {
                    original = Some(field.identity);
                } else {
                    let old = original.take().unwrap();
                    assert_eq!(old.native, field.identity.native);
                    assert_ne!(
                        old, field.identity,
                        "rebuilt DOM node reused the old identity"
                    );
                }
            }
            "rich" => assert!(clear.is_ok() && submit.is_ok()),
            "document" => {
                assert!(text);
                assert_eq!(password, Some(false));
                // SAFETY: A bounded read from the labelled synthetic document.
                let range = unsafe {
                    element
                        .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                        .unwrap()
                        .DocumentRange()
                        .unwrap()
                };
                let preview = unsafe { range.GetText(64) }.unwrap();
                let readonly =
                    unsafe { range.GetAttributeValue(UIA_IsReadOnlyAttributeId) }.unwrap();
                assert!(
                    preview.to_string().trim() == "document text",
                    "{case}: unexpected document text"
                );
                let read_only = automation.flag(&readonly).unwrap();
                println!("document: read-only={read_only:?}");
                assert_eq!(read_only, Some(false));
                assert!(clear.is_ok() && submit.is_ok());
                let field = Field::focused(&automation, window).unwrap();
                assert!(
                    field.content().unwrap().unwrap().raw.to_string().trim() == "document text",
                    "{case}: unexpected provider text"
                );
                assert!(field.selection_verifiable());
            }
            "inline" | "named" | "external" | "mixed" | "pair" | "swapped" => {
                assert_eq!(password, Some(false));
                // SAFETY: Only the focused synthetic document is queried.
                // The two inline pictures differ solely in accessible name.
                let range = unsafe {
                    element
                        .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                        .unwrap()
                        .DocumentRange()
                        .unwrap()
                };
                let sample = unsafe { range.GetText(64) }.unwrap();
                let label = unsafe { element.CurrentName() }.unwrap();
                println!("{case}: text_matches_label={}", sample == label);
                let children = unsafe { range.GetChildren().and_then(|items| items.Length()) };
                println!(
                    "{case}: marker={} children={children:?} units={}",
                    sample.contains(&0xfffc),
                    sample.len()
                );
                if case == "named" {
                    assert!(sample.contains(&0xfffc) || children.is_ok_and(|count| count > 0));
                }
                let actual = Field::focused(&automation, window)
                    .unwrap()
                    .content()
                    .unwrap()
                    .unwrap()
                    .raw;
                if matches!(case, "mixed" | "pair" | "swapped") {
                    assert!(submit.is_ok() && clear.is_ok());
                    assert_eq!(card["inline_object_count"], 2);
                    assert_eq!(card["inline_object_hint"], false);
                    let text = card["text"].as_str().unwrap().replace('\n', "");
                    assert!(
                        text == if case == "mixed" { "leftmidright" } else { "" },
                        "{case}: unexpected object text"
                    );
                    continue;
                }
                if case == "named" {
                    assert_eq!(card["kind"], "readable");
                    assert!(card["text"] == "", "{case}: unexpected preview text");
                    assert!(card["inline_object_count"] == 1 || card["inline_object_hint"] == true);
                } else {
                    assert_eq!(card["kind"], "empty");
                }
                if sample == label || sample.is_empty() {
                    assert!(actual.is_empty());
                    assert!(clear.is_ok());
                } else {
                    assert!(actual == sample, "{case}: inconsistent provider text");
                    assert!(clear.is_ok());
                }
                assert!(submit.is_ok());
            }
            "secret" => {
                assert!(
                    card == serde_json::json!({"kind":"password"}),
                    "{case}: protected card included extra data"
                );
                assert_eq!(password, Some(true));
                assert!(matches!(clear, Err(Error::Protocol("protected_field"))));
                assert!(matches!(submit, Err(Error::Protocol("protected_field"))));
                assert!(matches!(
                    Field::focused(&automation, window),
                    Err(Rejection::Password)
                ));
                let native = Native::capture(window).unwrap();
                assert_eq!(native.guard(&automation), Err(Rejection::Password));
            }
            _ => unreachable!(),
        }
    }
}

/// Keys are dispatched only to a labelled, disposable browser editor.
#[test]
#[ignore = "uses real Enter and Backspace on the disposable local page"]
fn p5_browser_actions() {
    use crate::{
        input_action::Method,
        ledger::InputOutcome,
        protocol::InputAction::{Clear, Submit},
    };
    let browser = test_browser();
    let automation = Automation::new().unwrap();
    let client = &automation.raw;
    let mut outcomes = Vec::new();
    for (case, action, expected) in [
        ("plain", Clear, "0-0-0-1-0-1"),
        ("external", Clear, "0-0-0-0-0-1"),
        ("external", Submit, "0-0-1-0-0-1"),
        ("named", Submit, "0-1-1-0-0-1"),
        ("rich", Clear, "0-0-0-1-0-1"),
        ("pair", Clear, "0-0-0-1-1-1"),
        ("mixed", Clear, "0-0-0-1-1-1"),
        ("partial", Clear, "4-1-0-0-1-1"),
    ] {
        let (window, _) = browser.show(case, client);
        let mut card = Some(crate::input_action::FocusedInputSnapshot::Unavailable);
        let prepared = super::actions::prepare(&automation, window, action, &mut card).unwrap();
        assert_eq!(
            prepared.method(),
            if action == Clear {
                Method::SelectionDelete
            } else {
                Method::Enter
            }
        );
        assert_eq!(foreground().unwrap(), window);
        let result = prepared.execute(Instant::now() + Duration::from_secs(3), || {
            foreground().ok() == Some(window)
                && browser
                    .window(case)
                    .is_some_and(|hwnd| hwnd.0 as usize == window.0)
        });
        println!("{case} {action:?}: {result:?}");
        if action == Clear {
            let field = Field::focused(&automation, window).unwrap();
            if let Some(Ok(data)) = field.content() {
                println!(
                    "{case} after raw={} newline={} second={:?} objects={} weak={}",
                    data.raw.len(),
                    data.raw.iter().all(|u| *u == 10 || *u == 13),
                    data.document.as_ref().map(|v| v.len()),
                    data.objects.images.len(),
                    data.objects.hint
                );
            }
        }
        fs::write(browser.path.join("step.js"), format!("check('{case}')")).unwrap();
        let deadline = Instant::now() + Duration::from_secs(3);
        let observed = format!("{case}-observed-{expected}");
        while browser.window(&observed).is_none() {
            assert!(
                Instant::now() < deadline,
                "{case}: unexpected document or keyboard counters"
            );
            thread::sleep(Duration::from_millis(20));
        }
        outcomes.push((case, action, result));
    }
    for (case, action, result) in outcomes {
        if case == "partial" {
            assert!(matches!(
                result,
                InputOutcome::Failed {
                    reason: "clear_selection_failed"
                }
            ));
        } else if case == "external" && action == Clear {
            assert!(matches!(
                result,
                InputOutcome::Failed {
                    reason: "clear_no_content"
                }
            ));
        } else if action == Submit || matches!(case, "rich" | "mixed") {
            assert!(matches!(result, InputOutcome::Action { cleared: false }));
        } else {
            assert!(matches!(result, InputOutcome::Action { cleared: true }));
        }
    }
}
