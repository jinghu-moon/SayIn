//! Independent foreground observations for the input.actions.v1 contract.
use super::*;
use sayin_receiver::{protocol::InputAction, windows_input::NativeInput};
use windows::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};

#[path = "../../../../tests/support/input_browser.rs"]
mod input_browser;

struct Apartment;
impl Drop for Apartment {
    fn drop(&mut self) {
        // SAFETY: Bound to the thread running this test.
        unsafe { windows::Win32::System::Com::CoUninitialize() };
    }
}

fn automation() -> (Apartment, windows::Win32::UI::Accessibility::IUIAutomation2) {
    use windows::Win32::{
        System::Com::{
            CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
        },
        UI::Accessibility::{CUIAutomation8, IUIAutomation2},
    };
    // SAFETY: Synchronous test setup. Drop the client before the apartment.
    unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED).ok().unwrap();
        let apartment = Apartment;
        let client: IUIAutomation2 =
            CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER).unwrap();
        client.SetConnectionTimeout(250).unwrap();
        client.SetTransactionTimeout(250).unwrap();
        (apartment, client)
    }
}

impl FieldFixture {
    // B07: observe the same client and focused element as the receiver.
    // Only compare text for the synthetic RichEdit picture after selection.
    fn observe_provider(&mut self, case: &str) {
        use windows::Win32::UI::Accessibility::{
            IUIAutomationTextEditPattern, IUIAutomationTextPattern, IUIAutomationValuePattern,
            UIA_IsPasswordPropertyId, UIA_TextEditPatternId, UIA_TextPatternId, UIA_ValuePatternId,
        };
        self.assert_foreground();
        let (_apartment, client) = automation();
        // SAFETY: No apartment or interface crosses an await. The child owns all controls.
        unsafe {
            let element = client.GetFocusedElement().unwrap();
            assert_eq!(element.CurrentProcessId().unwrap() as u32, self.child.id());
            let flag = element
                .GetCurrentPropertyValueEx(UIA_IsPasswordPropertyId, true)
                .unwrap();
            let password = (!client.CheckNotSupported(&flag).unwrap().as_bool())
                .then(|| bool::try_from(&flag).unwrap());
            let current = element.CurrentIsPassword().unwrap().as_bool();
            let ime = element
                .GetCurrentPatternAs::<IUIAutomationTextEditPattern>(UIA_TextEditPatternId)
                .is_ok();
            println!(
                "{case}: explicit password={password:?} CurrentIsPassword={current} TextEdit={ime}"
            );
            assert_eq!(current, case == "password");
            if let Some(explicit) = password {
                assert_eq!(explicit, current);
            }
            if case == "picture" {
                assert!(
                    element
                        .CurrentClassName()
                        .unwrap()
                        .to_string()
                        .eq_ignore_ascii_case("RichEdit50W")
                );
                assert_eq!(password, Some(false));
                let value = element
                    .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
                    .unwrap()
                    .CurrentValue()
                    .unwrap();
                let selection = element
                    .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                    .unwrap()
                    .GetSelection()
                    .unwrap();
                assert_eq!(selection.Length().unwrap(), 1);
                let selected = selection.GetElement(0).unwrap().GetText(64).unwrap();
                println!(
                    "picture: Value units={} selected units={} equal={}",
                    value.len(),
                    selected.len(),
                    selected == value
                );
                assert!(
                    selected != value,
                    "full RichEdit selection unexpectedly matches Value"
                );
            }
        }
    }

    fn assert_foreground(&mut self) {
        assert!(self.child.try_wait().unwrap().is_none());
        let mut pid = 0;
        // SAFETY: Read-only check of the exact window created by our child.
        let current = unsafe {
            let window = GetForegroundWindow();
            GetWindowThreadProcessId(window, Some(&mut pid));
            window.0 as usize
        };
        assert_eq!(pid, self.child.id(), "disposable fixture lost foreground");
        assert_eq!(current.to_string(), self.read("root"));
    }

    pub(super) async fn snapshot(&mut self) -> Value {
        self.assert_foreground();
        let file = format!("snapshot-{}", self.step);
        self.step("snapshot").await;
        serde_json::from_str(&self.read(&file)).unwrap()
    }

    async fn perform(
        &mut self,
        client: &mut Socket,
        session: &str,
        action: &str,
    ) -> (String, Value) {
        self.assert_foreground();
        let (id, ready) = prepare_action(client, session, action).await;
        assert_eq!(
            ready["availability"],
            if ready["method"] == "keyboard_clear" {
                "confirm_required"
            } else {
                "ready"
            },
            "{ready}"
        );
        self.assert_foreground();
        let result = commit_action(client, session, action, &id).await;
        assert_eq!(result["id"], id);
        (id, result)
    }
}

#[tokio::test]
#[ignore = "real keys to the disposable input_action_fixture only; run foreground tests serially"]
async fn p2_input_action_fixture() {
    let directory = Directory::new();
    let receiver =
        Receiver::start(open_ledger(&directory.0).unwrap(), NativeInput::default()).unwrap();
    let service = start_verification_service(
        receiver.clone(),
        HostIdentity::open(&directory.0, 0).unwrap(),
    );
    let invitation = invitation(&service).await;
    let paired = pair(&service, &invitation).await;
    let other = Uuid::new_v4().to_string();
    let token = zeroize::Zeroizing::new(vec![7; 32]);
    receiver
        .provision_device(other.clone(), token.clone(), "Second fixture".into())
        .await
        .unwrap();
    let inactive = receiver.authenticate(other, token).await.unwrap();
    let state = receiver.state().await.unwrap();
    receiver
        .enable_foreground_input(state.state_rev, false)
        .await
        .unwrap();
    let mut client = socket(&invitation).await;
    send(&mut client, json!({"v":3,"t":"hello","name":"P2 fixture","pair_id":paired["pair_id"],"token":paired["token"]})).await;
    let welcome = next(&mut client, "welcome").await;
    let session = welcome["session_id"].as_str().unwrap();
    query_ready(&mut client, session).await;
    let mut target = FieldFixture::start().await;

    for (name, reason) in [("password", "protected_field"), ("readonly", "read_only")] {
        target.step(name).await;
        target.step("reset-counts").await;
        for kind in ["clear", "submit"] {
            target.assert_foreground();
            let (_, refused) = prepare_action(&mut client, session, kind).await;
            assert_eq!(refused["availability"], "blocked", "{refused}");
            assert_eq!(refused["reason"], reason);
            assert!(refused.get("id").is_none());
        }
        let snapshot = target.snapshot().await;
        assert_eq!(
            snapshot["keys"],
            json!({"select_all":0,"backspace":0,"enter":0,"password_gettext":0})
        );
        assert_eq!(snapshot["readonly"], "immutable");
        target.observe_provider(name);
    }

    // A change of focus inside the same top-level window must not clear either edit.
    target.step("line first").await;
    target.observe_provider("line");
    target.assert_foreground();
    let (id, ready) = prepare_action(&mut client, session, "clear").await;
    assert_eq!(ready["availability"], "ready", "{ready}");
    target.step("notes sibling").await;
    target.assert_foreground();
    let result = commit_action(&mut client, session, "clear", &id).await;
    assert_eq!(result["reason"], "target_changed");
    let pair = target.snapshot().await;
    assert_eq!(pair["line"], "first");
    assert_eq!(pair["notes"], "sibling");
    assert_eq!(pair["keys"]["backspace"], 0);

    // B10: an inactive device cannot inspect or invalidate the active action.
    target.step("line retained").await;
    target.assert_foreground();
    let (id, ready) = inspect_action(&mut client, session, "clear", true).await;
    assert_eq!(ready["snapshot"]["text"], "retained");
    assert_eq!(ready["availability"], "ready");
    assert!(matches!(
        receiver
            .inspect_input(InputAction::Clear, inactive, true)
            .await,
        Err(sayin_receiver::Error::Protocol("inactive_device"))
    ));
    target.assert_foreground();
    assert_eq!(target.snapshot().await["line"], "retained");
    let cleared = commit_action(&mut client, session, "clear", &id).await;
    assert_eq!(cleared["id"], id);
    assert_eq!(cleared["status"], "cleared");
    let empty = target.snapshot().await;
    assert_eq!(empty["line"], "");
    assert_eq!(empty["keys"]["backspace"], 0);
    assert_eq!(empty["keys"]["select_all"], 0);
    assert_eq!(empty["replacements"], 1);
    target.step("undo").await;
    let restored = target.snapshot().await;
    assert_eq!(restored["line"], "retained");
    assert_eq!(restored["notes"], "sibling");
    let (_, submitted) = target.perform(&mut client, session, "submit").await;
    assert_eq!(submitted["status"], "requested");
    let line = target.snapshot().await;
    assert_eq!(line["keys"]["enter"], 1);
    assert_eq!(line["line"], "retained");

    // B12: a generic query must preserve the action identity, method and result.
    let reference = Uuid::new_v4().to_string();
    send(
        &mut client,
        json!({"v":3,"t":"query","session_id":session,"ref":reference,"ids":[id]}),
    )
    .await;
    let status = next(&mut client, "input.result").await;
    assert_eq!(status, cleared);
    assert_eq!(status["method"], "native_replace");
    assert_eq!(status["action"], "clear");
    assert_eq!(next(&mut client, "queried").await["ref"], reference);
    assert_eq!(target.snapshot().await["line"], "retained");

    target.step("partial preserved").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "clear").await;
    assert_eq!(result["status"], "rejected", "{result}");
    assert_eq!(result["reason"], "clear_selection_failed");
    let partial = target.snapshot().await;
    assert_eq!(partial["blocked"], "preserved");
    assert_eq!(partial["replacements"], 0);
    assert_eq!(partial["keys"]["backspace"], 0);
    target.step("blocked preserved").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "clear").await;
    assert_eq!(result["status"], "uncertain");
    assert_eq!(result["reason"], "clear_readback_not_empty");
    let blocked = target.snapshot().await;
    assert_eq!(blocked["blocked"], "preserved");
    assert_eq!(blocked["replacements"], 1);
    assert_eq!(blocked["keys"]["backspace"], 0);

    // B06: a custom control swallows Ctrl+A. The old fallback deletes just
    // the last character and cannot tell the phone how much was removed.
    target.step("swallow-all abc").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "clear").await;
    assert_eq!(result["status"], "requested");
    target.expect("canvas.txt", |v| v == "ab").await;
    let partial = target.snapshot().await;
    assert_eq!(partial["canvas"], "ab");
    assert_eq!(partial["keys"]["select_all"], 1);
    assert_eq!(partial["keys"]["backspace"], 1);
    target.observe_provider("canvas");

    target.step("notes body").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "submit").await;
    assert_eq!(result["status"], "requested");
    target.expect("notes.txt", |s| s.contains("\r\n")).await;
    let notes = target.snapshot().await;
    assert_eq!(notes["keys"]["enter"], 1);
    assert_eq!(notes["notes"].as_str().unwrap().matches("\r\n").count(), 1);

    // A directed replace must preserve both the text and formatting on Undo.
    target.step("formatted").await;
    let formatted = target.snapshot().await;
    assert_eq!(formatted["rich"], "Bold\r\nBody");
    target.step("verify-bold").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "clear").await;
    println!(
        "formatted range={} result={}",
        target.snapshot().await["rich_selection"],
        result["status"]
    );
    assert_eq!(result["status"], "cleared", "{result}");
    assert_eq!(target.snapshot().await["replacements"], 1);
    assert_eq!(target.snapshot().await["rich"], "");
    target.step("undo").await;
    assert_eq!(target.snapshot().await["rich"], formatted["rich"]);
    target.step("verify-bold").await;

    target.step("picture").await;
    target.step("reset-counts").await;
    let picture = target.snapshot().await;
    assert_eq!(picture["objects"], 1);
    assert_eq!(picture["rich"], " ");
    let (_, response) = prepare_action(&mut client, session, "submit").await;
    assert_eq!(response["availability"], "ready", "{response}");
    let after = target.snapshot().await;
    assert_eq!(after, picture);
    let (_, result) = target.perform(&mut client, session, "clear").await;
    // B03: one native position, even when the UIA description is longer.
    let observed = target.snapshot().await;
    println!(
        "RichEdit picture clear: status={} reason={} selection={}",
        result["status"], result["reason"], observed["rich_selection"]
    );
    assert_eq!(result["status"], "cleared", "{result}");
    assert_eq!(observed["objects"], 0);
    assert_eq!(observed["rich"], "");
    assert_eq!(observed["rich_selection"], json!([0, 0]));
    assert_eq!(observed["keys"]["select_all"], 0);
    assert_eq!(observed["replacements"], 1);
    assert_eq!(observed["keys"]["backspace"], 0);
    target.step("undo").await;
    let restored = target.snapshot().await;
    assert_eq!(restored["objects"], 1);
    assert_eq!(restored["line"], "retained");
    assert_eq!(restored["notes"], notes["notes"]);
    target.step("select-picture").await;
    target.observe_provider("picture");
    target.step("picture").await;
    target.step("reset-counts").await;
    let (_, result) = target.perform(&mut client, session, "submit").await;
    assert_eq!(result["status"], "requested");
    let picture = target.snapshot().await;
    assert_eq!(picture["keys"]["enter"], 1);
    assert_eq!(picture["objects"], 1);
    for text in ["line", "line   "] {
        target.step(text).await;
        target.step("reset-counts").await;
        let (_, result) = target.perform(&mut client, session, "submit").await;
        assert_eq!(result["status"], "requested");
        assert_eq!(target.snapshot().await["keys"]["enter"], 1);
    }
    for content in ["第一行\r\nSecond 🌈".to_owned(), "x".repeat(65_536)] {
        target.step(&format!("notes {content}")).await;
        target.step("reset-counts").await;
        assert!(target.snapshot().await["notes"] == content);
        let (_, result) = target.perform(&mut client, session, "clear").await;
        assert_eq!(result["status"], "cleared", "{result}");
        let cleared = target.snapshot().await;
        assert!(cleared["notes"] == "");
        assert_eq!(cleared["replacements"], 1);
        assert_eq!(cleared["keys"]["backspace"], 0);
        target.step("undo").await;
        let restored = target.snapshot().await;
        println!(
            "native expected={} restored={}",
            content.encode_utf16().count(),
            restored["notes"].as_str().unwrap().encode_utf16().count()
        );
        assert!(restored["notes"] == content);
    }
    assert!(!receiver.snapshot().await.unwrap().control.paused);
    drop(target);
    drop(client);
    service.shutdown().await.unwrap();
    receiver.shutdown().await.unwrap();
}

// No key injection. Observe the public receiver boundary with an isolated
// ledger, two successive sessions and a disposable native foreground window.
#[tokio::test]
#[ignore = "foreground snapshot test, run serially with input_action_fixture"]
async fn p4_preview_fixture() {
    use sayin_receiver::Error;
    let directory = Directory::new();
    let receiver =
        Receiver::start(open_ledger(&directory.0).unwrap(), NativeInput::default()).unwrap();
    let device = Uuid::new_v4().to_string();
    let token = zeroize::Zeroizing::new(vec![5; 32]);
    receiver
        .provision_device(device.clone(), token.clone(), "Preview fixture".into())
        .await
        .unwrap();
    let stale = receiver
        .authenticate(device.clone(), token.clone())
        .await
        .unwrap();
    let session = receiver.authenticate(device, token).await.unwrap();
    let state = receiver.state().await.unwrap();
    receiver
        .enable_foreground_input(state.state_rev, false)
        .await
        .unwrap();
    let inspect = |action, session, preview| receiver.inspect_input(action, session, preview);
    assert!(matches!(
        inspect(InputAction::Clear, stale, true).await,
        Err(Error::Protocol("STALE_SESSION"))
    ));
    let mut target = FieldFixture::start().await;
    let long = format!("line {}👨‍👩‍👧‍👦suffix", "字".repeat(299));
    for (case, kind) in [
        ("line Preview-A", "readable"),
        ("notes Preview-B", "readable"),
        ("line Image", "readable"),
        ("line", "empty"),
        ("password", "password"),
        ("readonly", "unavailable"),
        ("canvas private", "unavailable"),
        ("picture", "readable"),
        ("formatted", "readable"),
        (long.as_str(), "readable"),
    ] {
        target.step(case).await;
        target.step("reset-counts").await;
        target.assert_foreground();
        let before = target.snapshot().await;
        for action in [InputAction::Clear, InputAction::Submit] {
            target.assert_foreground();
            let private = inspect(action, session.clone(), false).await.unwrap();
            assert!(private.snapshot.is_none());
            let inspection = inspect(action, session.clone(), true).await.unwrap();
            let card = serde_json::to_value(inspection.snapshot.unwrap()).unwrap();
            let field = case.split_whitespace().next().unwrap();
            assert_eq!(card["kind"], kind, "field={field} action={action:?}");
            assert_eq!(private.action.is_ok(), inspection.action.is_ok());
            match case {
                "password" | "readonly" => {
                    assert!(
                        card == json!({"kind": kind}),
                        "{field}: blocked card included extra data"
                    );
                    assert!(inspection.action.is_err());
                }
                "canvas private" | "line" => assert!(
                    card == json!({"kind": kind}),
                    "{field}: unexpected card fields"
                ),
                "picture" => {
                    assert_eq!(card["inline_object_count"], 1);
                    assert_eq!(card["inline_object_hint"], false);
                    assert_eq!(card["inline_objects_complete"], true);
                    assert!(card["text"] == "", "{field}: unexpected object text");
                }
                "formatted" => assert!(
                    card["text"].as_str().unwrap().trim_end() == "Bold\nBody",
                    "{field}: unexpected rich text"
                ),
                _ if case == long => {
                    assert!(
                        card["text"] == "字".repeat(299),
                        "{field}: invalid truncation"
                    );
                    assert_eq!(card["truncated"], true);
                }
                _ => {
                    assert!(
                        card["text"] == case.split_once(' ').unwrap().1,
                        "{field}: unexpected preview text"
                    );
                    assert_eq!(card["inline_object_count"], 0);
                    assert_eq!(card["truncated"], false);
                    assert!(inspection.action.is_ok());
                }
            }
        }
        let after = target.snapshot().await;
        assert!(after == before, "preflight changed a fixture field");
        assert_eq!(
            after["keys"],
            json!({"select_all":0,"backspace":0,"enter":0,"password_gettext":0})
        );
    }
    // Measure real reads of the same foreground EDIT, excluding fixture commands.
    target.step("line Sample 😀").await;
    let mut samples = Vec::with_capacity(100);
    for _ in 0..100 {
        target.assert_foreground();
        let start = std::time::Instant::now();
        let inspection = inspect(InputAction::Clear, session.clone(), true)
            .await
            .unwrap();
        samples.push(start.elapsed().as_micros());
        assert!(inspection.action.is_ok());
        let card = serde_json::to_value(inspection.snapshot.unwrap()).unwrap();
        assert!(card["text"] == "Sample 😀");
    }
    samples.sort_unstable();
    println!(
        "EDIT preview n=100 p50={}us p95={}us p99={}us max={}us",
        samples[49], samples[94], samples[98], samples[99]
    );
    assert!(target.snapshot().await["line"] == "Sample 😀");
    receiver.pause().await.unwrap();
    assert!(matches!(
        inspect(InputAction::Submit, session, true).await,
        Err(Error::Protocol("input_paused"))
    ));
    assert!(
        receiver
            .history(Default::default())
            .await
            .unwrap()
            .entries
            .is_empty()
    );
    drop(target);
    receiver.shutdown().await.unwrap();
}

#[tokio::test]
#[ignore = "needs an unlocked phone with the isolated test APK, and the disposable Windows EDIT"]
async fn android_to_foreground_edit() {
    let directory = Directory::new();
    let mut target = FieldFixture::start().await;
    let marker = Uuid::new_v4().to_string();
    target.step(&format!("line SayIn 测试 😀 {marker}")).await;
    target.step("reset-counts").await;
    target.assert_foreground();
    phone_actions(&directory, &marker, "edit", || target.assert_foreground()).await;
    let end = target.snapshot().await;
    assert_eq!(end["keys"]["enter"], 1);
    assert_eq!(end["keys"]["backspace"], 0);
    assert_eq!(end["replacements"], 1);
    assert_eq!(end["line"], "");
}

#[tokio::test(flavor = "current_thread")]
#[ignore = "requires the isolated phone APK and Chinese IME in the disposable browser"]
async fn android_to_foreground_ime() {
    let directory = Directory::new();
    let browser = input_browser::test_browser();
    let (_apartment, client) = automation();
    let (hwnd, element) = browser.labelled("plain", &client);
    let current = || browser.current(hwnd, &element);
    browser.compose(current, || ());
    let marker = browser.tag.strip_prefix("SayIn-").unwrap();
    phone_actions(&directory, marker, "browserIme", || assert!(current())).await;
    browser.wait_for("committed-1-1-0");
}

#[tokio::test]
#[ignore = "needs an unlocked isolated phone and a disposable Windows Terminal key recorder"]
async fn android_to_foreground_terminal() {
    use windows::Win32::UI::WindowsAndMessaging::GetWindowTextW;
    let directory = Directory::new();
    let marker = Uuid::new_v4().to_string();
    let events = directory.0.join("events");
    let script = directory.0.join("record.ps1");
    fs::write(
        &script,
        include_str!("../../../../tests/support/terminal_recorder.ps1"),
    )
    .unwrap();
    assert!(
        std::process::Command::new("wt.exe")
            .args([
                "-w",
                &marker,
                "new-tab",
                "--title",
                &marker,
                "--suppressApplicationTitle",
                "pwsh.exe",
                "-NoProfile",
                "-NonInteractive",
                "-File"
            ])
            .arg(script)
            .arg("65")
            .status()
            .unwrap()
            .success()
    );
    let marked = || {
        let mut caption = [0u16; 128];
        // SAFETY: Match only the generated foreground recorder tag.
        let n = unsafe { GetWindowTextW(GetForegroundWindow(), &mut caption) };
        String::from_utf16_lossy(&caption[..n.max(0) as usize]).contains(&marker)
    };
    let deadline = std::time::Instant::now() + Duration::from_secs(8);
    while !marked() || !events.exists() {
        assert!(
            std::time::Instant::now() < deadline,
            "terminal recorder not ready"
        );
        tokio::time::sleep(Duration::from_millis(30)).await;
    }
    phone_actions(&directory, &marker, "terminal", || {
        assert!(marked(), "recorder lost focus")
    })
    .await;
    assert_eq!(
        fs::read_to_string(&events).unwrap().replace('\r', ""),
        "ready\nEnd\nCtrl+U\nEscape\nEnter\n"
    );
}

async fn phone_actions(
    directory: &Directory,
    marker: &str,
    surface: &str,
    mut assert_foreground: impl FnMut(),
) {
    use std::process::{Command, Stdio};
    let device = std::env::var("SAYIN_TEST_DEVICE").expect("set SAYIN_TEST_DEVICE");
    let receiver =
        Receiver::start(open_ledger(&directory.0).unwrap(), NativeInput::default()).unwrap();
    let service = start_verification_service(
        receiver.clone(),
        HostIdentity::open(&directory.0, 0).unwrap(),
    );
    service.open_pairing().await.unwrap();
    let config = service.snapshot().unwrap();
    let port = config.address.port().to_string();
    let tcp = format!("tcp:{port}");
    let local = config.address.ip().is_loopback();
    let adb = || {
        let mut command = Command::new("adb.exe");
        command.args(["-s", &device]);
        command
    };
    if local {
        assert!(
            adb()
                .args(["reverse", "--no-rebind", &tcp, &tcp])
                .status()
                .unwrap()
                .success()
        );
    }
    let mut phone = adb()
        .args([
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "class",
            "seeyuer.sayin.data.InputActionTransportTest",
            "-e",
            "inputFixture",
            marker,
            "-e",
            "inputSurface",
            surface,
            "-e",
            "captureSheet",
            if std::env::var_os("SAYIN_CAPTURE_INPUT_SHEET").is_some() {
                "true"
            } else {
                "false"
            },
            "-e",
            "fixtureAddress",
            &config.address.ip().to_string(),
            "-e",
            "fixturePort",
            &port,
            "-e",
            "fixtureCode",
            &config.window.unwrap().code,
            "seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner",
        ])
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut ready = false;
    let until = std::time::Instant::now() + Duration::from_secs(55);
    while phone.try_wait().unwrap().is_none() {
        if std::time::Instant::now() > until {
            let _ = phone.kill();
            break;
        }
        assert_foreground();
        if !ready {
            if let Some(approval) = service.snapshot().unwrap().approval {
                service.decide(&approval.id, true).await.unwrap();
            }
            if receiver.snapshot().await.unwrap().paired_devices == 1 {
                let state = receiver.state().await.unwrap();
                receiver
                    .enable_foreground_input(state.state_rev, false)
                    .await
                    .unwrap();
                ready = true;
            }
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    if local {
        assert!(
            adb()
                .args(["reverse", "--remove", &tcp])
                .status()
                .unwrap()
                .success()
        );
    }
    let output = phone.wait_with_output().unwrap();
    let report = String::from_utf8_lossy(&output.stdout);
    for line in report.lines().filter(|s| {
        s.contains("actionTiming")
            || s.contains("at seeyuer.sayin.data.InputActionTransportTest")
            || s.contains("Tests run:")
            || s.contains("OK (")
    }) {
        println!("{line}");
    }
    assert!(output.status.success() && report.contains("OK (1 test)"));
    assert!(
        receiver
            .history(Default::default())
            .await
            .unwrap()
            .entries
            .is_empty()
    );
    service.shutdown().await.unwrap();
    receiver.shutdown().await.unwrap();
}
