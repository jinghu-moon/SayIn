use std::{
    error::Error,
    fs,
    path::{Path, PathBuf},
    process::{Child, Command},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

use windows::{
    Win32::{
        Foundation::{HWND, LPARAM, LRESULT, WPARAM},
        System::Com::{
            CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
            CoUninitialize,
        },
        UI::{
            Accessibility::{
                CUIAutomation8, IUIAutomation2, IUIAutomationElement, IUIAutomationValuePattern,
                UIA_EditControlTypeId, UIA_ValuePatternId,
            },
            Controls::{EM_CANUNDO, EM_REPLACESEL, EM_SETSEL},
            Input::KeyboardAndMouse::{GetFocus, SetFocus},
            Shell::{DefSubclassProc, SetWindowSubclass},
            WindowsAndMessaging::{
                CreateWindowExW, DestroyWindow, DispatchMessageW, ES_PASSWORD, ES_READONLY,
                GA_ROOT, GetAncestor, GetForegroundWindow, GetWindowThreadProcessId, MSG,
                PM_REMOVE, PeekMessageW, SendMessageW, SetForegroundWindow, TranslateMessage,
                WINDOW_STYLE, WM_SETTEXT, WS_BORDER, WS_CHILD, WS_OVERLAPPEDWINDOW, WS_VISIBLE,
            },
        },
    },
    core::{BSTR, w},
};

type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;
const INTERVAL: Duration = Duration::from_millis(10);
const WAIT: Duration = Duration::from_secs(8);

struct Fixture {
    child: Child,
    directory: PathBuf,
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::write(self.directory.join("stop"), []);
        let deadline = Instant::now() + WAIT;
        while matches!(self.child.try_wait(), Ok(None)) && Instant::now() < deadline {
            thread::sleep(INTERVAL);
        }
        if matches!(self.child.try_wait(), Ok(None)) {
            let _ = self.child.kill();
            let _ = self.child.wait();
        }
        let _ = fs::remove_dir_all(&self.directory);
    }
}

struct Com;

impl Com {
    fn init() -> Result<Self> {
        // SAFETY: This client thread owns no windows and releases its interfaces before COM.
        unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok()? };
        Ok(Self)
    }
}

impl Drop for Com {
    fn drop(&mut self) {
        unsafe { CoUninitialize() };
    }
}

fn wait_for(path: &Path) -> Result<()> {
    let deadline = Instant::now() + WAIT;
    while !path.is_file() {
        if Instant::now() >= deadline {
            return Err(format!("Fixture timed out waiting for {}", path.display()).into());
        }
        thread::sleep(INTERVAL);
    }
    Ok(())
}

fn publish(path: &Path, value: impl AsRef<[u8]>) -> Result<()> {
    let pending = path.with_extension("pending");
    fs::write(&pending, value)?;
    fs::rename(pending, path)?;
    Ok(())
}

unsafe extern "system" fn delay_write(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
    _: usize,
    reference: usize,
) -> LRESULT {
    // SAFETY: The target holds this directory until it destroys the subclassed window.
    let directory = unsafe { &*(reference as *const PathBuf) };
    if msg == WM_SETTEXT
        && directory.join("arm-delay").is_file()
        && !directory.join("write-entered").is_file()
    {
        let _ = fs::write(directory.join("write-entered"), []);
        if wait_for(&directory.join("release-write")).is_err() {
            return LRESULT(0);
        }
        let result = unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) };
        let _ = fs::write(directory.join("write-applied"), []);
        return result;
    }
    unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) }
}

fn run_target(directory: PathBuf) -> Result<()> {
    // SAFETY: The target owns the window and every child it creates or sets up.
    unsafe {
        let root = CreateWindowExW(
            Default::default(),
            w!("STATIC"),
            w!("SayIn disposable clear fixture"),
            WS_OVERLAPPEDWINDOW | WS_VISIBLE,
            100,
            100,
            530,
            230,
            None,
            None,
            None,
            None,
        )?;
        let edit = |value, y, style| {
            CreateWindowExW(
                Default::default(),
                w!("EDIT"),
                value,
                WS_CHILD | WS_VISIBLE | WS_BORDER | WINDOW_STYLE(style as u32),
                20,
                y,
                470,
                26,
                Some(root),
                None,
                None,
                None,
            )
        };
        let a = edit(w!("first draft"), 20, 0)?;
        let b = edit(w!("second draft"), 55, 0)?;
        let password = edit(w!("synthetic secret"), 90, ES_PASSWORD)?;
        let read_only = edit(w!("read only"), 125, ES_READONLY)?;
        let delay = edit(w!("delayed draft"), 160, 0)?;
        if !SetWindowSubclass(
            delay,
            Some(delay_write),
            1,
            &directory as *const PathBuf as usize,
        )
        .as_bool()
        {
            return Err("Unable to install delayed-write fixture".into());
        }
        publish(&directory.join("root"), (root.0 as usize).to_string())?;
        let deadline = Instant::now() + Duration::from_secs(120);
        let mut step = 0;
        while Instant::now() < deadline && !directory.join("stop").exists() {
            let mut message = MSG::default();
            while PeekMessageW(&mut message, None, 0, 0, PM_REMOVE).as_bool() {
                let _ = TranslateMessage(&message);
                DispatchMessageW(&message);
            }
            let command = directory.join(format!("step-{step}"));
            if let Ok(action) = fs::read_to_string(&command) {
                let focus = match action.as_str() {
                    "A" | "edit A" => a,
                    "B" => b,
                    "password" => password,
                    "read-only" => read_only,
                    "delay" => delay,
                    _ => return Err("Unknown fixture step".into()),
                };
                if GetForegroundWindow() != root {
                    let _ = SetForegroundWindow(root);
                }
                let _ = SetFocus(Some(focus));
                if GetForegroundWindow() == root && GetFocus() == focus {
                    if action == "edit A" {
                        SendMessageW(a, EM_SETSEL, Some(WPARAM(0)), Some(LPARAM(-1)));
                        SendMessageW(
                            a,
                            EM_REPLACESEL,
                            Some(WPARAM(1)),
                            Some(LPARAM(w!("locally edited draft").0 as isize)),
                        );
                    }
                    let can_undo = SendMessageW(focus, EM_CANUNDO, None, None).0 != 0;
                    publish(
                        &directory.join(format!("ready-{step}")),
                        if can_undo { "1" } else { "0" },
                    )?;
                    step += 1;
                }
            }
            thread::sleep(INTERVAL);
        }
        DestroyWindow(root)?;
        Ok(())
    }
}

struct Client<'a> {
    directory: &'a Path,
    root: HWND,
    automation: IUIAutomation2,
    step: usize,
}

impl Client<'_> {
    fn focus(&mut self, action: &str) -> Result<bool> {
        publish(&self.directory.join(format!("step-{}", self.step)), action)?;
        let ready = self.directory.join(format!("ready-{}", self.step));
        wait_for(&ready)?;
        self.step += 1;
        Ok(fs::read_to_string(ready)? == "1")
    }

    fn target(&self) -> Result<(IUIAutomationElement, IUIAutomationValuePattern)> {
        // SAFETY: Only the disposable fixture can pass the HWND and ancestry checks.
        unsafe {
            let element = self.automation.GetFocusedElement()?;
            let hwnd = element.CurrentNativeWindowHandle()?;
            if GetForegroundWindow() != self.root
                || GetAncestor(hwnd, GA_ROOT) != self.root
                || !element.CurrentHasKeyboardFocus()?.as_bool()
                || !element.CurrentIsEnabled()?.as_bool()
                || element.CurrentControlType()? != UIA_EditControlTypeId
            {
                return Err("No supported focus in fixture".into());
            }
            if element.CurrentIsPassword()?.as_bool() {
                return Err("Password".into());
            }
            let value: IUIAutomationValuePattern =
                element.GetCurrentPatternAs(UIA_ValuePatternId)?;
            if value.CurrentIsReadOnly()?.as_bool() {
                return Err("Read-only".into());
            }
            Ok((element, value))
        }
    }
}

fn verify(fixture: &Fixture) -> Result<()> {
    let directory = &fixture.directory;
    wait_for(&directory.join("root"))?;
    let root = fs::read_to_string(directory.join("root"))?.parse::<usize>()?;
    let _com = Com::init()?;
    // SAFETY: COM is initialized on this client thread. All writes target only this fixture.
    unsafe {
        let mut owner = 0;
        GetWindowThreadProcessId(HWND(root as *mut _), Some(&mut owner));
        assert_eq!(owner, fixture.child.id());
        let automation = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)?;
        let mut client = Client {
            directory,
            root: HWND(root as *mut _),
            automation,
            step: 0,
        };
        client.focus("A")?;
        let (a, a_value) = client.target()?;
        let original = a_value.CurrentValue()?;
        assert_eq!(original.to_string(), "first draft");
        client.focus("B")?;
        let (b, b_value) = client.target()?;
        assert!(!client.automation.CompareElements(&a, &b)?.as_bool());
        assert_eq!(a_value.CurrentValue()?, original);
        assert_eq!(b_value.CurrentValue()?.to_string(), "second draft");
        println!("Same window, other input: rejected by element identity");

        assert!(client.focus("edit A")?);
        let (current, current_value) = client.target()?;
        assert!(client.automation.CompareElements(&a, &current)?.as_bool());
        let edited = current_value.CurrentValue()?;
        assert_ne!(edited, original);
        println!("Same input, changed text: rejected by value comparison");
        let (confirmed, confirmed_value) = client.target()?;
        assert!(
            client
                .automation
                .CompareElements(&current, &confirmed)?
                .as_bool()
        );
        assert_eq!(confirmed_value.CurrentValue()?, edited);
        current_value.SetValue(&BSTR::new())?;
        let (cleared, cleared_value) = client.target()?;
        assert!(
            client
                .automation
                .CompareElements(&confirmed, &cleared)?
                .as_bool()
        );
        assert!(cleared_value.CurrentValue()?.is_empty());
        assert_eq!(b_value.CurrentValue()?.to_string(), "second draft");
        println!("Clear: same input read back empty and sibling preserved");
        assert!(!client.focus("A")?);
        println!("Undo: EDIT had an undo record before SetValue and none after it");

        client.focus("password")?;
        assert_eq!(
            client
                .target()
                .err()
                .ok_or("Password accepted")?
                .to_string(),
            "Password"
        );
        client.focus("read-only")?;
        assert_eq!(
            client
                .target()
                .err()
                .ok_or("Read-only accepted")?
                .to_string(),
            "Read-only"
        );
        println!("Password and read-only: rejected before value read");

        client.focus("delay")?;
        fs::write(directory.join("arm-delay"), [])?;
        let (send, receive) = mpsc::sync_channel(1);
        let worker = thread::spawn(move || -> Result<()> {
            let _com = Com::init()?;
            let automation: IUIAutomation2 =
                CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)?;
            let client = Client {
                directory: Path::new(""),
                root: HWND(root as *mut _),
                automation,
                step: 0,
            };
            let (_, value) = client.target()?;
            client.automation.SetTransactionTimeout(250)?;
            let outcome = value.SetValue(&BSTR::new());
            let _ = send.send(outcome);
            Ok(())
        });
        wait_for(&directory.join("write-entered"))?;
        assert!(matches!(
            receive.recv_timeout(Duration::from_millis(150)),
            Err(mpsc::RecvTimeoutError::Timeout)
        ));
        assert!(!directory.join("write-applied").is_file());
        println!("Client deadline: write started and outcome remains unknown");
        let returned_while_blocked = match receive.recv_timeout(Duration::from_millis(600)) {
            Ok(outcome) => Some(outcome),
            Err(mpsc::RecvTimeoutError::Timeout) => None,
            Err(error) => return Err(error.into()),
        };
        assert!(!directory.join("write-applied").is_file());
        match &returned_while_blocked {
            Some(Err(error)) => {
                println!("UIA returned {error} before the target applied the write")
            }
            Some(Ok(())) => println!("UIA reported success before the target applied the write"),
            None => println!(
                "UIA had not returned 750 ms after write entry despite a 250 ms transaction timeout"
            ),
        }
        fs::write(directory.join("release-write"), [])?;
        wait_for(&directory.join("write-applied"))?;
        if returned_while_blocked.is_none() {
            let outcome = receive.recv_timeout(WAIT)?;
            println!("UIA return after release: {outcome:?}");
        }
        worker.join().map_err(|_| "Write worker panicked")??;
        assert!(client.target()?.1.CurrentValue()?.is_empty());
        println!("After deadline: original call cleared the input; no second call sent");
    }
    Ok(())
}

fn main() -> Result<()> {
    let mut arguments = std::env::args_os().skip(1);
    if arguments.next().as_deref() == Some(std::ffi::OsStr::new("--target")) {
        return run_target(arguments.next().ok_or("Missing fixture directory")?.into());
    }
    let directory = std::env::temp_dir().join(format!("sayin-clear-{}", uuid::Uuid::new_v4()));
    fs::create_dir(&directory)?;
    let child = Command::new(std::env::current_exe()?)
        .arg("--target")
        .arg(&directory)
        .spawn()?;
    verify(&Fixture { child, directory })
}
