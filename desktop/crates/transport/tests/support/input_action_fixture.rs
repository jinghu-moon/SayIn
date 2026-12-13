//! Disposable foreground window for desktop input-action tests.
//!
//! `canvas` is a custom-drawn input: it owns a Win32 caret and handles
//! Ctrl+A, Backspace and Enter itself, but exposes no readable automation
//! value, like many chat clients. `line` and `notes` are standard EDIT
//! controls; `button` is focusable but not a text input. RichEdit uses in-memory
//! RTF so the object cases never read or replace the user's clipboard.
use serde::Serialize;
use std::{
    cell::RefCell,
    fs,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use windows::{
    Win32::{
        Foundation::{HWND, LPARAM, LRESULT, WPARAM},
        System::{
            LibraryLoader::{GetModuleHandleW, LoadLibraryW},
            Ole::{OleInitialize, OleUninitialize},
        },
        UI::{
            Controls::{
                EM_GETSEL, EM_REPLACESEL, EM_SETLIMITTEXT, EM_SETSEL, EM_UNDO,
                RichEdit::{
                    CFE_BOLD, CFM_BOLD, CHARFORMATW, EDITSTREAM, EM_GETCHARFORMAT, EM_GETTEXTEX,
                    EM_STREAMIN, GETTEXTEX, GT_RAWTEXT, SCF_SELECTION, SF_RTF,
                },
            },
            Input::KeyboardAndMouse::{
                GetFocus, GetKeyState, SetFocus, VK_BACK, VK_CONTROL, VK_RETURN,
            },
            Shell::{DefSubclassProc, SetWindowSubclass},
            WindowsAndMessaging::{
                CreateCaret, CreateWindowExW, DLGC_WANTALLKEYS, DefWindowProcW, DestroyCaret,
                DestroyWindow, DispatchMessageW, ES_AUTOVSCROLL, ES_MULTILINE, ES_PASSWORD,
                ES_READONLY, ES_WANTRETURN, GetForegroundWindow, GetWindowTextW, MSG, PM_REMOVE,
                PeekMessageW, RegisterClassW, SendMessageW, SetForegroundWindow, SetWindowTextW,
                ShowCaret, TranslateMessage, WINDOW_STYLE, WM_CHAR, WM_GETDLGCODE, WM_GETTEXT,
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
    block_all: bool,
    directory: PathBuf,
}

#[derive(Default, Serialize)]
struct Counters {
    select_all: usize,
    backspace: usize,
    enter: usize,
    password_gettext: usize,
}

thread_local! {
    static CANVAS: RefCell<Option<Canvas>> = const { RefCell::new(None) };
    static COUNTERS: RefCell<Counters> = RefCell::default();
    static REPLACEMENTS: std::cell::Cell<usize> = const {std::cell::Cell::new(0)};
    static PARTIAL: std::cell::Cell<bool> = const {std::cell::Cell::new(false)};
}

fn record_key(key: u16, control: bool) {
    COUNTERS.with_borrow_mut(|counts| match key {
        k if k == VK_BACK.0 => counts.backspace += 1,
        k if k == VK_RETURN.0 => counts.enter += 1,
        k if k == u16::from(b'A') && control => counts.select_all += 1,
        _ => {}
    });
}

const PASSWORD: usize = 1;
const BLOCK_DELETE: usize = 2;

unsafe extern "system" fn observe_edit(
    hwnd: HWND,
    message: u32,
    wp: WPARAM,
    lp: LPARAM,
    _: usize,
    kind: usize,
) -> LRESULT {
    // SAFETY: Installed on this thread's disposable controls only.
    unsafe {
        if message == WM_GETTEXT && kind == PASSWORD {
            COUNTERS.with_borrow_mut(|c| c.password_gettext += 1);
        }
        if message == EM_REPLACESEL {
            REPLACEMENTS.set(REPLACEMENTS.get() + 1);
            if kind == BLOCK_DELETE {
                return LRESULT(0);
            }
        }
        if message == EM_SETSEL && kind == BLOCK_DELETE && PARTIAL.get() && lp.0 > 1 {
            return DefSubclassProc(hwnd, message, wp, LPARAM(1));
        }
        if message == WM_KEYDOWN {
            record_key(wp.0 as u16, GetKeyState(i32::from(VK_CONTROL.0)) < 0);
        }
        if kind == BLOCK_DELETE
            && matches!(message, WM_KEYDOWN | WM_CHAR)
            && wp.0 == VK_BACK.0 as usize
        {
            return LRESULT(0);
        }
        DefSubclassProc(hwnd, message, wp, lp)
    }
}

unsafe extern "system" fn read_rtf(
    cookie: usize,
    dst: *mut u8,
    size: i32,
    written: *mut i32,
) -> u32 {
    if size < 0 || dst.is_null() || written.is_null() {
        return 1;
    }
    // SAFETY: EM_STREAMIN is synchronous. The cookie points to the caller's
    // remaining input slice and RichEdit supplies a writable size-byte buffer.
    unsafe {
        let input = &mut *(cookie as *mut &[u8]);
        let count = input.len().min(size as usize);
        std::ptr::copy_nonoverlapping(input.as_ptr(), dst, count);
        *input = &input[count..];
        *written = count as i32;
    }
    0
}

fn load_picture(rich: HWND) {
    use std::fmt::Write;
    let mut rtf = String::from(r"{\rtf1\ansi{\pict\pngblip\picw1\pich1\picwgoal300\pichgoal300 ");
    for byte in super::test_png() {
        write!(&mut rtf, "{byte:02x}").unwrap();
    }
    rtf.push_str("}}");
    stream_rtf(rich, &rtf);
    assert_eq!(objects(rich), 1, "RichEdit did not materialize the PNG");
}

fn stream_rtf(rich: HWND, rtf: &str) {
    let mut bytes = rtf.as_bytes();
    let mut stream = EDITSTREAM {
        dwCookie: (&mut bytes as *mut &[u8]) as usize,
        dwError: 0,
        pfnCallback: Some(read_rtf),
    };
    // SAFETY: All pointers remain valid throughout this synchronous message.
    unsafe {
        SendMessageW(
            rich,
            EM_STREAMIN,
            Some(WPARAM(SF_RTF as usize)),
            Some(LPARAM((&mut stream as *mut EDITSTREAM) as isize)),
        );
    }
    assert!(stream.dwError == 0 && bytes.is_empty());
}

fn objects(rich: HWND) -> usize {
    // RichEdit exposes inline PNGs as U+FFFC in GT_RAWTEXT. The synthetic
    // RTF contains no literal replacement characters.
    let mut raw = [0u16; 512];
    let request = GETTEXTEX {
        cb: size_of_val(&raw) as u32,
        flags: GT_RAWTEXT,
        codepage: 1200,
        ..Default::default()
    };
    // SAFETY: Both buffers live for the synchronous call in the owner thread.
    let count = unsafe {
        SendMessageW(
            rich,
            EM_GETTEXTEX,
            Some(WPARAM((&raw const request) as usize)),
            Some(LPARAM(raw.as_mut_ptr() as isize)),
        )
    };
    raw[..count.0 as usize]
        .iter()
        .filter(|&&u| u == 0xfffc)
        .count()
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
                record_key(key, control);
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
                        canvas.selected = !canvas.block_all;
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
    let mut buffer = vec![0u16; 65_538];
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
        OleInitialize(None).unwrap();
        LoadLibraryW(w!("Msftedit.dll")).unwrap();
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
            495,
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
        // WM_SETTEXT bypasses the default typed-input limit, Undo does not.
        SendMessageW(notes, EM_SETLIMITTEXT, Some(WPARAM(65_536)), None);
        let rich = child(
            w!("RICHEDIT50W"),
            200,
            75,
            (ES_MULTILINE | ES_WANTRETURN) as u32,
        );
        let password = child(w!("EDIT"), 285, 26, ES_PASSWORD as u32);
        let readonly = child(w!("EDIT"), 320, 26, ES_READONLY as u32);
        let blocked = child(w!("EDIT"), 355, 26, 0);
        for (control, kind) in [
            (line, 0),
            (notes, 0),
            (rich, 0),
            (password, PASSWORD),
            (readonly, 0),
            (blocked, BLOCK_DELETE),
        ] {
            assert!(SetWindowSubclass(control, Some(observe_edit), 1, kind).as_bool());
        }
        SetWindowTextW(password, w!("synthetic")).unwrap();
        SetWindowTextW(readonly, w!("immutable")).unwrap();
        let _ = SetWindowTextW(button, w!("Fixture button"));
        CANVAS.with(|slot| {
            *slot.borrow_mut() = Some(Canvas {
                text: String::new(),
                selected: false,
                block_all: false,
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
                    "canvas" | "swallow-all" => {
                        with_canvas(|canvas| {
                            canvas.text = value.into();
                            canvas.selected = false;
                            canvas.block_all = name == "swallow-all";
                        });
                        focus = Some(canvas);
                    }
                    "line" | "notes" | "blocked" | "partial" => {
                        PARTIAL.set(name == "partial");
                        let target = match name {
                            "line" => line,
                            "notes" => notes,
                            _ => blocked,
                        };
                        let _ = SetWindowTextW(target, &HSTRING::from(value));
                        focus = Some(target);
                    }
                    "picture" => {
                        load_picture(rich);
                        focus = Some(rich);
                    }
                    "formatted" => {
                        stream_rtf(rich, r"{\rtf1\ansi\b Bold\b0\par Body}");
                        focus = Some(rich);
                    }
                    "verify-bold" => {
                        assert_eq!(focus, Some(rich));
                        SendMessageW(rich, EM_SETSEL, Some(WPARAM(0)), Some(LPARAM(4)));
                        let mut format = CHARFORMATW {
                            cbSize: size_of::<CHARFORMATW>() as u32,
                            ..Default::default()
                        };
                        SendMessageW(
                            rich,
                            EM_GETCHARFORMAT,
                            Some(WPARAM(SCF_SELECTION as usize)),
                            Some(LPARAM((&raw mut format) as isize)),
                        );
                        assert!(format.dwMask.contains(CFM_BOLD));
                        assert!(format.dwEffects.contains(CFE_BOLD));
                    }
                    "select-picture" => {
                        assert_eq!(focus, Some(rich));
                        SendMessageW(rich, EM_SETSEL, Some(WPARAM(0)), Some(LPARAM(-1)));
                    }
                    "password" => focus = Some(password),
                    "readonly" => focus = Some(readonly),
                    "reset-counts" => {
                        REPLACEMENTS.set(0);
                        COUNTERS.with_borrow_mut(|c| *c = Counters::default());
                    }
                    "undo" => {
                        let target = focus.unwrap();
                        assert!(target == line || target == rich || target == notes);
                        assert_ne!(SendMessageW(target, EM_UNDO, None, None).0, 0);
                    }
                    "snapshot" => {
                        let sel = SendMessageW(rich, EM_GETSEL, None, None).0 as u32;
                        let state = serde_json::json!({
                            "replacements": REPLACEMENTS.get(),
                            "rich_selection": [sel & 0xffff, sel >> 16],
                            "keys": COUNTERS.with_borrow(|c| serde_json::to_value(c).unwrap()),
                            "line": text(line), "notes": text(notes), "rich": text(rich),
                            "objects": objects(rich), "readonly": text(readonly), "blocked": text(blocked),
                            "canvas": CANVAS.with_borrow(|c| c.as_ref().unwrap().text.clone()),
                        });
                        publish(
                            &directory.join(format!("snapshot-{step}")),
                            state.to_string(),
                        );
                    }
                    "button" => focus = Some(button),
                    "set-line" => {
                        let _ = SetWindowTextW(line, &HSTRING::from(value));
                    }
                    other => panic!("Unknown fixture step {other}"),
                }
                if let Some(target) = focus {
                    if step == 0 && GetForegroundWindow() != root {
                        let _ = SetForegroundWindow(root);
                    }
                    if step > 0 {
                        assert_eq!(GetForegroundWindow(), root, "fixture lost foreground");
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
            // Poll fixture commands at 10ms, but dispatch synchronous UIA and
            // Win32 requests as soon as the GUI thread has a message.
            use windows::Win32::UI::WindowsAndMessaging::{
                MWMO_INPUTAVAILABLE, MsgWaitForMultipleObjectsEx, QS_ALLINPUT,
            };
            let _ = MsgWaitForMultipleObjectsEx(None, 10, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
        }
        DestroyWindow(root).unwrap();
        OleUninitialize();
    }
}
