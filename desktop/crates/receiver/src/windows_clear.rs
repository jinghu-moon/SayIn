//! Cooperative PSReadLine bridge. The host publishes one short-lived request.
//! The editor claims and finishes it under the same lock used for cancellation.
use crate::{Error, Result, gate::InputGate, ledger::InputOutcome};
use serde_json::{Value, json};
use std::{
    fs::{self, File, OpenOptions},
    os::windows::fs::OpenOptionsExt,
    path::PathBuf,
    sync::atomic::{AtomicBool, Ordering},
    thread,
    time::{Duration, Instant},
};
use uuid::Uuid;
use windows::Win32::System::SystemInformation::GetTickCount64;

const EXCHANGE_MS: u64 = 1_500;
const IO_ERROR: Error = Error::Protocol("CLEAR_BRIDGE_UNAVAILABLE");
type Window = (usize, u32, u64, u32);

pub(crate) struct PreparedClear {
    window: Window,
    target: Target,
    pub(crate) application: String,
    expires: Instant,
}

enum Target {
    Shell(String),
    Edit(crate::windows_clear_edit::PreparedEdit),
    Scintilla(crate::windows_clear_scintilla::PreparedScintilla),
}

struct Mailbox {
    directory: PathBuf,
    _lock: File,
}

fn directory() -> Result<PathBuf> {
    let base = std::env::var_os("LOCALAPPDATA").ok_or(IO_ERROR)?;
    let directory = PathBuf::from(base).join("SayIn").join("ClearTarget");
    fs::create_dir_all(&directory)?;
    Ok(directory)
}

impl Mailbox {
    fn lock(directory: &std::path::Path) -> Result<Self> {
        let lock = OpenOptions::new()
            .create(true)
            .truncate(false)
            .write(true)
            .share_mode(0)
            .open(directory.join("lock"))?;
        Ok(Self {
            directory: directory.to_owned(),
            _lock: lock,
        })
    }

    fn request(&self) -> PathBuf {
        self.directory.join("request.json")
    }

    fn response(&self) -> PathBuf {
        self.directory.join("response.json")
    }

    fn remove(path: PathBuf) -> Result<()> {
        match fs::remove_file(path) {
            Ok(()) => Ok(()),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(error) => Err(error.into()),
        }
    }

    fn read(path: PathBuf) -> Result<Option<Value>> {
        use std::io::Read as _;
        let file = match File::open(path) {
            Ok(file) => file,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(error.into()),
        };
        let mut bytes = Vec::new();
        file.take(4097).read_to_end(&mut bytes)?;
        if bytes.len() > 4096 {
            return Err(IO_ERROR);
        }
        Ok(Some(serde_json::from_slice(&bytes).map_err(|_| IO_ERROR)?))
    }
}

fn ticks() -> u64 {
    // SAFETY: GetTickCount64 reads a system counter shared across local processes.
    unsafe { GetTickCount64() }
}

pub(crate) fn window_class(window: usize) -> String {
    use windows::Win32::{Foundation::HWND, UI::WindowsAndMessaging::GetClassNameW};
    let mut class = [0u16; 64];
    // SAFETY: Foreground HWND is a value (never dereferenced) and the buffer is writable.
    let size = unsafe { GetClassNameW(HWND(window as *mut _), &mut class) };
    String::from_utf16_lossy(&class[..size.max(0) as usize])
}

enum Exchange {
    Reply(Value),
    Cancelled,
    Uncertain,
}

fn exchange(
    window: Window,
    token: Option<&str>,
    id: &str,
    until: u64,
    still_allowed: impl Fn() -> bool,
) -> Result<Exchange> {
    let directory = directory()?;
    if !still_allowed() || ticks() >= until || crate::windows_input::foreground()? != window {
        return Ok(Exchange::Cancelled);
    }
    let mailbox = Mailbox::lock(&directory)?;
    if Mailbox::read(mailbox.request())?
        .and_then(|r| r["until"].as_u64())
        .is_some_and(|deadline| deadline > ticks())
    {
        return Err(Error::Protocol("CLEAR_BUSY"));
    }
    Mailbox::remove(mailbox.response())?;
    if !still_allowed() || ticks() >= until {
        return Ok(Exchange::Cancelled);
    }
    let request = json!({
        "id": id, "window": window.0, "until": until, "token": token,
    });
    // Windows removes the lease when the receiver exits, even after a crash.
    const FILE_FLAG_DELETE_ON_CLOSE: u32 = 0x0400_0000;
    let _lease = OpenOptions::new()
        .create_new(true)
        .write(true)
        .share_mode(0x1 | 0x2 | 0x4)
        .custom_flags(FILE_FLAG_DELETE_ON_CLOSE)
        .open(directory.join(format!("{id}.lease")))?;
    // Once publication is attempted, a partial error cannot establish that
    // the editor has not claimed the request. Resolve via the shared lock.
    let published = fs::write(mailbox.request(), request.to_string()).is_ok();
    drop(mailbox);
    let mut stop = !published;
    loop {
        stop |= !still_allowed() || ticks() >= until;
        if let Ok(mailbox) = Mailbox::lock(&directory) {
            if let Ok(Some(reply)) = Mailbox::read(mailbox.response())
                && reply["id"] == id
            {
                let _ = Mailbox::remove(mailbox.response());
                return Ok(Exchange::Reply(reply));
            }
            if stop {
                return Ok(match Mailbox::read(mailbox.request()) {
                    Ok(Some(request)) if request["id"] == id => {
                        if Mailbox::remove(mailbox.request()).is_ok() {
                            Exchange::Cancelled
                        } else {
                            Exchange::Uncertain
                        }
                    }
                    _ => Exchange::Uncertain,
                });
            }
        } else if stop {
            // The editor can still be finishing a claimed mutation. The review
            // path also takes the lock before permitting an acknowledgement.
            return Ok(Exchange::Uncertain);
        }
        thread::sleep(Duration::from_millis(20));
    }
}

pub(crate) fn prepare() -> Result<PreparedClear> {
    let window = crate::windows_input::foreground()?;
    let (target, application) = match window_class(window.0).as_str() {
        "ConsoleWindowClass" => (Target::Shell(prepare_shell(window)?), "PowerShell".into()),
        "CASCADIA_HOSTING_WINDOW_CLASS" => return Err(Error::Protocol("CLEAR_WINDOWS_TERMINAL")),
        _ => {
            let focus = crate::windows_input::focused_control(window)?;
            let target = if window_class(focus) == "Scintilla" {
                Target::Scintilla(crate::windows_clear_scintilla::prepare(window)?)
            } else {
                Target::Edit(crate::windows_clear_edit::prepare(window)?)
            };
            let display = crate::windows_input::ForegroundApplication::default()
                .sample()
                .ok_or(Error::Protocol("CLEAR_UNSUPPORTED"))?;
            if crate::windows_input::foreground()? != window {
                return Err(Error::Protocol("CLEAR_CHANGED"));
            }
            (target, display.name)
        }
    };
    Ok(PreparedClear {
        window,
        target,
        application,
        expires: Instant::now() + Duration::from_secs(15),
    })
}

fn prepare_shell(window: Window) -> Result<String> {
    let id = Uuid::new_v4().to_string();
    let Exchange::Reply(reply) = exchange(window, None, &id, ticks() + EXCHANGE_MS, || true)?
    else {
        return Err(Error::Protocol("CLEAR_UNSUPPORTED_TERMINAL"));
    };
    match reply["status"].as_str() {
        Some("ready") => {
            let editor_token = reply["token"].as_str().ok_or(IO_ERROR)?;
            crate::protocol::validate_uuid(editor_token)?;
            Ok(editor_token.to_owned())
        }
        Some("already_empty") => Err(Error::Protocol("CLEAR_ALREADY_EMPTY")),
        _ => Err(Error::Protocol("CLEAR_UNSUPPORTED_TERMINAL")),
    }
}

impl PreparedClear {
    pub(crate) fn expired(&self) -> bool {
        Instant::now() >= self.expires
    }

    pub(crate) fn execute(
        self,
        id: &str,
        gate: &InputGate,
        generation: u64,
        ended: &[std::sync::Arc<AtomicBool>; 2],
    ) -> InputOutcome {
        let allowed = || {
            Instant::now() < self.expires
                && gate.snapshot() == generation
                && ended.iter().all(|flag| !flag.load(Ordering::Acquire))
        };
        let editor_token = match self.target {
            Target::Shell(token) => token,
            Target::Edit(edit) => return edit.execute(self.window, allowed),
            Target::Scintilla(edit) => return edit.execute(self.window, allowed),
        };
        let remaining = self.expires.saturating_duration_since(Instant::now());
        let until = ticks() + EXCHANGE_MS.min(remaining.as_millis() as u64);
        let result = exchange(self.window, Some(&editor_token), id, until, allowed);
        match result {
            Ok(Exchange::Reply(reply)) => match reply["status"].as_str() {
                Some("cleared") => InputOutcome::Injected {
                    method: "clear_target",
                },
                Some("changed") => InputOutcome::Failed {
                    reason: "clear_target_changed",
                },
                Some("expired") => InputOutcome::Failed {
                    reason: "clear_expired",
                },
                _ => InputOutcome::Uncertain {
                    reason: "clear_result_unknown",
                },
            },
            Ok(Exchange::Cancelled) => InputOutcome::Failed {
                reason: "clear_expired",
            },
            Ok(Exchange::Uncertain) => InputOutcome::Uncertain {
                reason: "clear_result_unknown",
            },
            Err(Error::Protocol(
                "FOCUS_CHANGED"
                | "CLEAR_UNSUPPORTED"
                | "CLEAR_WINDOWS_TERMINAL"
                | "NO_FOREGROUND_TARGET",
            )) => InputOutcome::Failed {
                reason: "clear_target_changed",
            },
            Err(_) => InputOutcome::Failed {
                reason: "clear_bridge_unavailable",
            },
        }
    }
}
