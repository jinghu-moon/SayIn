//! Disposable foreground window for desktop input-action tests.
//!
//! `canvas` is a custom-drawn input: it owns a Win32 caret and handles
//! Ctrl+A, Backspace and Enter itself, but exposes no readable automation
//! value, like many chat clients. `line` and `notes` are standard EDIT
//! controls; `button` is focusable but not a text input. The window publishes
//! its contents to files so the test can observe every effect.
use std::{
    cell::RefCell,
    fs,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use windows::{
    Win32::{
        Foundation::{HWND, LPARAM, LRESULT, WPARAM},
        System::LibraryLoader::GetModuleHandleW,
        UI::{
            Input::KeyboardAndMouse::{
                GetFocus, GetKeyState, SetFocus, VK_BACK, VK_CONTROL, VK_RETURN,
            },
            WindowsAndMessaging::{
                CreateCaret, CreateWindowExW, DLGC_WANTALLKEYS, DefWindowProcW, DestroyCaret,
                DispatchMessageW, ES_AUTOVSCROLL, ES_MULTILINE, ES_WANTRETURN, GetForegroundWindow,
                GetWindowTextW, MSG, PM_REMOVE, PeekMessageW, RegisterClassW, SetForegroundWindow,
                SetWindowTextW, ShowCaret, TranslateMessage, WINDOW_STYLE, WM_CHAR, WM_GETDLGCODE,
                WM_KEYDOWN, WM_KILLFOCUS, WM_SETFOCUS, WNDCLASSW, WS_BORDER, WS_CHILD,
                WS_OVERLAPPEDWINDOW, WS_TABSTOP, WS_VISIBLE,
            },
        },
    },
    core::{HSTRING, w},
};

pub const TARGET_VARIABLE: &str = "SAYIN_INPUT_FIELD_TARGET";

struct Canvas {
    text: String,
    selected: bool,
    directory: PathBuf,
}

thread_local! {
    static CANVAS: RefCell<Option<Canvas>> = const { RefCell::new(None) };
}

fn publish(path: &Path, value: impl AsRef<[u8]>) {
    let pending = path.with_extension("pending");
    if fs::write(&pending, value).is_ok() {
        let _ = fs::rename(pending, path);
    }
}

fn with_canvas(change: impl FnOnce(&mut Canvas)) {
    CANVAS.with(|canvas| {
        if let Some(canvas) = canvas.borrow_mut().as_mut() {
            change(canvas);
            publish(&canvas.directory.join("canvas.txt"), &canvas.text);
        }
    });
}

unsafe extern "system" fn canvas_proc(
    hwnd: HWND,
    message: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    // SAFETY: Messages for the fixture's own window on its creating thread.
    unsafe {
        match message {
            WM_SETFOCUS => {
                let _ = CreateCaret(hwnd, None, 2, 16);
                let _ = ShowCaret(Some(hwnd));
                LRESULT(0)
            }
            WM_KILLFOCUS => {
                let _ = DestroyCaret();
                LRESULT(0)
            }
            WM_GETDLGCODE => LRESULT(DLGC_WANTALLKEYS as isize),
            WM_KEYDOWN => {
                let key = wparam.0 as u16;
                let control = GetKeyState(i32::from(VK_CONTROL.0)) < 0;
                with_canvas(|canvas| {
                    if key == VK_RETURN.0 {
                        let line = format!("submit:{}\n", canvas.text);
                        let events = canvas.directory.join("events.txt");
                        let mut all = fs::read_to_string(&events).unwrap_or_default();
                        all.push_str(&line);
                        publish(&events, all);
                        canvas.text.clear();
                        canvas.selected = false;
                    } else if key == VK_BACK.0 {
                        if canvas.selected {
                            canvas.text.clear();
                        } else {
                            canvas.text.pop();
                        }
                        canvas.selected = false;
                    } else if key == u16::from(b'A') && control {
                        canvas.selected = true;
                    }
                });
                LRESULT(0)
            }
            WM_CHAR => {
                if let Some(character) = char::from_u32(wparam.0 as u32).filter(|c| !c.is_control())
                {
                    with_canvas(|canvas| {
                        if canvas.selected {
                            canvas.text.clear();
                        }
                        canvas.text.push(character);
                        canvas.selected = false;
                    });
                }
                LRESULT(0)
            }
            _ => DefWindowProcW(hwnd, message, wparam, lparam),
        }
    }
}

fn text(window: HWND) -> String {
    let mut buffer = [0u16; 512];
    // SAFETY: The fixture owns the window and the buffer is writable.
    let length = unsafe { GetWindowTextW(window, &mut buffer) };
    String::from_utf16_lossy(&buffer[..length.max(0) as usize])
}

/// Runs until `stop` appears. Each `step-N` file holds `<control> [text]` or
/// `set-line <text>`; the window answers with `ack-N` once the named control
/// has keyboard focus in the foreground window.
pub fn run(directory: PathBuf) {
    // SAFETY: The fixture thread owns every window it creates.
    unsafe {
        let instance = GetModuleHandleW(None).unwrap();
        let class = WNDCLASSW {
            lpfnWndProc: Some(canvas_proc),
            hInstance: instance.into(),
            lpszClassName: w!("SayInCaretCanvas"),
            ..Default::default()
        };
        assert_ne!(RegisterClassW(&class), 0);
        let root = CreateWindowExW(
            Default::default(),
            w!("STATIC"),
            w!("SayIn disposable input-action fixture"),
            WS_OVERLAPPEDWINDOW | WS_VISIBLE,
            120,
            120,
            520,
            250,
            None,
            None,
            None,
            None,
        )
        .unwrap();
        let child = |class, y, height, style: u32| {
            CreateWindowExW(
                Default::default(),
                class,
                w!(""),
                WS_CHILD | WS_VISIBLE | WS_BORDER | WS_TABSTOP | WINDOW_STYLE(style),
                20,
                y,
                460,
                height,
                Some(root),
                None,
                None,
                None,
            )
            .unwrap()
        };
        let canvas = child(w!("SayInCaretCanvas"), 15, 30, 0);
        let line = child(w!("EDIT"), 55, 26, 0);
        let notes = child(
            w!("EDIT"),
            90,
            60,
            (ES_MULTILINE | ES_WANTRETURN | ES_AUTOVSCROLL) as u32,
        );
        let button = child(w!("BUTTON"), 160, 30, 0);
        let _ = SetWindowTextW(button, w!("Fixture button"));
        CANVAS.with(|slot| {
            *slot.borrow_mut() = Some(Canvas {
                text: String::new(),
                selected: false,
                directory: directory.clone(),
            })
        });
        with_canvas(|_| {});
        publish(&directory.join("root"), (root.0 as usize).to_string());
        let deadline = Instant::now() + Duration::from_secs(180);
        let mut step = 0;
        let mut focus = None;
        let mut published = (String::from("\0"), String::from("\0"));
        while Instant::now() < deadline && !directory.join("stop").exists() {
            let mut message = MSG::default();
            while PeekMessageW(&mut message, None, 0, 0, PM_REMOVE).as_bool() {
                let _ = TranslateMessage(&message);
                DispatchMessageW(&message);
            }
            let current = (text(line), text(notes));
            if current != published {
                publish(&directory.join("line.txt"), &current.0);
                publish(&directory.join("notes.txt"), &current.1);
                published = current;
            }
            if let Ok(command) = fs::read_to_string(directory.join(format!("step-{step}"))) {
                let (name, value) = command.split_once(' ').unwrap_or((&command, ""));
                match name {
                    "canvas" => {
                        with_canvas(|canvas| {
                            canvas.text = value.into();
                            canvas.selected = false;
                        });
                        focus = Some(canvas);
                    }
                    "line" | "notes" => {
                        let target = if name == "line" { line } else { notes };
                        let _ = SetWindowTextW(target, &HSTRING::from(value));
                        focus = Some(target);
                    }
                    "button" => focus = Some(button),
                    "set-line" => {
                        let _ = SetWindowTextW(line, &HSTRING::from(value));
                    }
                    other => panic!("Unknown fixture step {other}"),
                }
                if let Some(target) = focus {
                    if GetForegroundWindow() != root {
                        let _ = SetForegroundWindow(root);
                    }
                    if GetFocus() != target {
                        let _ = SetFocus(Some(target));
                    }
                    if GetForegroundWindow() == root && GetFocus() == target {
                        publish(&directory.join(format!("ack-{step}")), []);
                        step += 1;
                    }
                }
            }
            std::thread::sleep(Duration::from_millis(10));
        }
    }
}
