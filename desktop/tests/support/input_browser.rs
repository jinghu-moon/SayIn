//! Shared by receiver tests and the phone-to-browser transport test.
use std::{
    fs,
    path::PathBuf,
    process::Command,
    thread,
    time::{Duration, Instant},
};
use windows::Win32::{
    Foundation::HWND,
    UI::{
        Accessibility::{IUIAutomation2, IUIAutomationElement},
        Input::KeyboardAndMouse::{
            INPUT, INPUT_0, INPUT_KEYBOARD, KEYBDINPUT, KEYEVENTF_KEYUP, SendInput, VK_I, VK_N,
            VK_SPACE,
        },
        WindowsAndMessaging::{
            GW_HWNDNEXT, GetForegroundWindow, GetTopWindow, GetWindow, GetWindowTextW,
            GetWindowThreadProcessId, PostMessageW, SetForegroundWindow, WM_CLOSE,
        },
    },
};

pub struct Browser {
    process: std::process::Child,
    pub path: PathBuf,
    pub tag: String,
}

impl Browser {
    fn start(executable: PathBuf, chromium_app: bool) -> Self {
        let tag = format!("SayIn-{}", uuid::Uuid::new_v4());
        let path = std::env::temp_dir().join(&tag);
        fs::create_dir(&path).unwrap();
        let page = path.join("sample.html");
        fs::write(
            &page,
            include_str!("../../crates/receiver/src/windows/sample.html")
                .replace("FIXTURE_TITLE", &tag),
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

    pub fn window(&self, case: &str) -> Option<HWND> {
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

    pub fn labelled(&self, case: &str, client: &IUIAutomation2) -> (HWND, IUIAutomationElement) {
        fs::write(self.path.join("step.js"), format!("show('{case}')")).unwrap();
        let limit = Instant::now() + Duration::from_secs(12);
        let label = format!("{}-{case}", self.tag);
        let mut activated = false;
        loop {
            if let Some(hwnd) = self.window(case) {
                // SAFETY: window() already matched both the process and the random title.
                if unsafe { GetForegroundWindow() } == hwnd {
                    // Edge can change HWND while starting its accessibility tree.
                    // Bind only once the window and the synthetic edit agree.
                    // SAFETY: Read-only queries from the test's MTA.
                    if let Ok(element) = unsafe { client.GetFocusedElement() }
                        && unsafe { GetForegroundWindow() } == hwnd
                        && unsafe { element.CurrentName() }.is_ok_and(|name| name == label.as_str())
                        && unsafe { element.CurrentHasKeyboardFocus() }.is_ok_and(|v| v.as_bool())
                        && unsafe { GetForegroundWindow() } == hwnd
                    {
                        return (hwnd, element);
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

pub fn test_browser() -> Browser {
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

impl Browser {
    pub fn current(&self, hwnd: HWND, element: &IUIAutomationElement) -> bool {
        // SAFETY: Require the original labelled field and the disposable process.
        self.window("plain") == Some(hwnd)
            && unsafe { element.CurrentHasKeyboardFocus() }.is_ok_and(|v| v.as_bool())
            && unsafe { GetForegroundWindow() } == hwnd
    }

    pub fn wait_for(&self, state: &str) {
        let deadline = Instant::now() + Duration::from_secs(3);
        while self.window(&format!("plain-{state}")).is_none() {
            assert!(Instant::now() < deadline, "missing DOM IME state: {state}");
            thread::sleep(Duration::from_millis(25));
        }
    }

    pub fn compose<T>(&self, current: impl Fn() -> bool, during: impl FnOnce() -> T) -> T {
        assert!(current());
        fs::write(self.path.join("step.js"), "observeIme()").unwrap();
        self.wait_for("ready-0-0-1");
        let press = |key| {
            let event = |up: bool| INPUT {
                r#type: INPUT_KEYBOARD,
                Anonymous: INPUT_0 {
                    ki: KEYBDINPUT {
                        wVk: key,
                        dwFlags: if up {
                            KEYEVENTF_KEYUP
                        } else {
                            Default::default()
                        },
                        ..Default::default()
                    },
                },
            };
            let events = [event(false), event(true)];
            assert!(current());
            // SAFETY: Only type the test syllable into the labelled temporary editor.
            let sent = unsafe { SendInput(&events, size_of::<INPUT>() as i32) };
            if sent == 1 {
                // SAFETY: Complete a partially inserted pair without another key-down.
                unsafe { SendInput(&events[1..], size_of::<INPUT>() as i32) };
            }
            assert_eq!(sent, 2);
        };
        for key in [VK_N, VK_I] {
            press(key);
            thread::sleep(Duration::from_millis(160));
        }
        self.wait_for("typing-0-0-1");
        let result = during();
        press(VK_SPACE);
        self.wait_for("committed-0-0-1");
        thread::sleep(Duration::from_millis(250));
        assert!(current());
        result
    }
}
