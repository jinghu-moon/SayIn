//! Bind a terminal using focus metadata. Never sample the terminal buffer.
use super::{
    focus::{Native, ProbeResult, Rejection, Window, process_birth},
    uia::{Automation, Element},
};
use crate::{input_action::Surface, protocol::InputAction, windows_input::executable_path};
use windows::Win32::{
    Foundation::HWND,
    UI::{
        Accessibility::{
            IUIAutomationTextEditPattern, UIA_DocumentControlTypeId, UIA_EditControlTypeId,
            UIA_TextControlTypeId, UIA_TextEditPatternId, UIA_WindowControlTypeId,
        },
        WindowsAndMessaging::{GW_OWNER, GetClassNameW, GetWindow, GetWindowTextW},
    },
};

pub(super) fn window_class(window: usize) -> String {
    let mut class = [0u16; 128];
    // SAFETY: Class metadata only, no title or command line.
    let size = unsafe { GetClassNameW(HWND(window as *mut _), &mut class) };
    String::from_utf16_lossy(&class[..size.max(0) as usize])
}

pub(super) fn terminal_class(class: &str) -> bool {
    class.split_ascii_whitespace().any(|part| {
        matches!(
            part,
            "TermControl" | "WPFTermControl" | "xterm-helper-textarea"
        )
    })
}

#[derive(Debug, PartialEq, Eq)]
pub(super) struct Binding {
    pub surface: Surface,
    pub prefer_line: bool,
    native: Native,
    owner: (u32, u64),
    id: Vec<i32>,
    class: String,
}

#[derive(PartialEq, Eq)]
enum Host {
    WindowsTerminal,
    Console,
    Embedded,
    Standalone,
}

fn host(exe: &str, class: &str) -> Option<Host> {
    match (exe, class) {
        ("windowsterminal.exe" | "windowsterminalpreview.exe", "CASCADIA_HOSTING_WINDOW_CLASS") => {
            Some(Host::WindowsTerminal)
        }
        (_, "ConsoleWindowClass") => Some(Host::Console),
        (
            "code.exe" | "code - insiders.exe" | "cursor.exe" | "windsurf.exe",
            "Chrome_WidgetWin_1",
        )
        | ("devenv.exe", _) => Some(Host::Embedded),
        ("wezterm-gui.exe", "org.wezfurlong.wezterm")
        | ("putty.exe", "PuTTY")
        | ("alacritty.exe", "Alacritty") => Some(Host::Standalone),
        _ => None,
    }
}

// A title is only a suggestion for the confirmation sheet. It never grants
// access to a terminal. Do not search paths or arbitrary substrings.
fn codex_label(prefix: &str) -> bool {
    let label = prefix.split_once(" - ").map_or(prefix, |(label, _)| label);
    ["codex", "codex.exe", "codex cli"]
        .iter()
        .any(|name| label.eq_ignore_ascii_case(name))
}

fn prefer_line(host: &Host, exe: &str, window: Window, el: &Element<'_>) -> bool {
    let matches = |title: &[u16]| {
        let prefix =
            zeroize::Zeroizing::new(String::from_utf16_lossy(&title[..title.len().min(19)]));
        codex_label(&prefix)
    };
    match host {
        Host::WindowsTerminal => {
            // TermControlAutomationPeer::GetHelpTextCore returns this pane's
            // title. The window caption or profile may describe a different pane.
            // SAFETY: Only queried for a focused, password-checked TermControl.
            unsafe { el.raw.CurrentHelpText() }.is_ok_and(|title| matches(&title))
        }
        Host::Console if exe == "codex.exe" => true,
        Host::Console => {
            let mut prefix = zeroize::Zeroizing::new([0u16; 20]);
            // SAFETY: Foreign console root and bounded UTF-16 output buffer.
            let n = unsafe { GetWindowTextW(HWND(window.0 as *mut _), &mut prefix[..]) };
            matches(&prefix[..n.max(0) as usize])
        }
        Host::Embedded | Host::Standalone => false,
    }
}

pub(super) fn focused(
    client: &Automation,
    window: Window,
    action: InputAction,
) -> ProbeResult<Option<Binding>> {
    let root = window_class(window.0);
    let path = executable_path(window.1).map_err(|_| Rejection::Changed)?;
    let exe = path
        .rsplit(['\\', '/'])
        .next()
        .unwrap_or_default()
        .to_ascii_lowercase();
    let Some(host) = host(&exe, &root) else {
        return Ok(None);
    };
    let capture = || {
        if host == Host::Console {
            Native::console_anchor(window)
        } else {
            Native::capture(window)
        }
    };
    let native = capture()?;
    if native.check()?.is_some() {
        return Ok(None);
    }
    let el = client.focused(native)?;
    let owner = (el.pid, process_birth(window, el.pid)?);
    let id = el.id()?;
    let is_edit = el.kind == UIA_EditControlTypeId;
    let surface = match host {
        Host::WindowsTerminal if el.class == "TermControl" && el.kind == UIA_TextControlTypeId => {
            Surface::Terminal
        }
        Host::Console
            if el.kind == UIA_DocumentControlTypeId
                && native.hwnd == window.0
                && matches!(
                    executable_path(el.pid)
                        .map_err(|_| Rejection::Changed)?
                        .rsplit(['\\', '/'])
                        .next()
                        .unwrap_or_default()
                        .to_ascii_lowercase()
                        .as_str(),
                    "conhost.exe" | "openconsole.exe"
                ) =>
        {
            Surface::Terminal
        }
        Host::Embedded if el.class == "WPFTermControl" && exe == "devenv.exe" => Surface::Terminal,
        Host::Embedded if is_edit && el.class == "xterm-helper-textarea" => {
            // SAFETY: Inspect structural class names, never accessible names or text.
            unsafe {
                let walker = client.raw.RawViewWalker()?;
                let helpers = walker.GetParentElement(&el.raw)?;
                let screen = walker.GetParentElement(&helpers)?;
                if helpers.CurrentClassName()? != "xterm-helpers"
                    || screen.CurrentClassName()? != "xterm-screen"
                {
                    return Err(Rejection::NoInput);
                }
            }
            Surface::Terminal
        }
        Host::Standalone
            if native.hwnd == window.0
                && el.pid == window.1
                && el.kind == UIA_WindowControlTypeId
                && el.class == root =>
        {
            // SAFETY: Only an unowned top-level main window can use this exception.
            unsafe {
                if el.raw.CurrentNativeWindowHandle()?.0 as usize != window.0
                    || GetWindow(HWND(window.0 as *mut _), GW_OWNER).is_ok()
                    || client.flag(&el.raw.GetCurrentPropertyValueEx(
                        windows::Win32::UI::Accessibility::UIA_IsDialogPropertyId,
                        true,
                    )?)? == Some(true)
                {
                    return Err(Rejection::NoInput);
                }
            }
            Surface::TerminalWindow
        }
        Host::Embedded => return Ok(None),
        _ if is_edit && !terminal_class(&el.class) => return Ok(None),
        _ => return Err(Rejection::NoInput),
    };
    // SAFETY: The presence of an active composition range is sufficient;
    // never request text from the terminal's document or scrollback.
    unsafe {
        if let Ok(edit) = el
            .raw
            .GetCurrentPatternAs::<IUIAutomationTextEditPattern>(UIA_TextEditPatternId)
            && edit.GetActiveComposition().is_ok()
        {
            return Err(Rejection::Composing);
        }
    }
    el.check_password()?;
    let prefer_line = action == InputAction::Clear
        && surface == Surface::Terminal
        && prefer_line(&host, &exe, window, &el);
    if !el.still_focused() || capture()? != native {
        return Err(Rejection::Changed);
    }
    Ok(Some(Binding {
        prefer_line,
        native,
        owner,
        id,
        surface,
        class: el.class,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn line_hint_requires_an_explicit_app_label() {
        for caption in ["Codex", "codex.exe", "CODEX CLI - test", "codex - project"] {
            assert!(codex_label(caption));
        }
        for caption in [
            "",
            "pwsh",
            "cmd.exe",
            "codex-project",
            "C:\\src\\codex",
            "file - Codex",
            "⠋ test",
        ] {
            assert!(!codex_label(caption));
        }
    }

    #[test]
    fn standalone_requires_both_class_and_executable() {
        assert!(host("wezterm-gui.exe", "org.wezfurlong.wezterm") == Some(Host::Standalone));
        assert!(host("other.exe", "PuTTY").is_none());
        assert!(host("putty.exe", "#32770").is_none());
        assert!(host("code.exe", "Chrome_WidgetWin_1") == Some(Host::Embedded));
        assert!(!terminal_class("input empty"));
        assert!(terminal_class("xterm-helper-textarea"));
    }
}
