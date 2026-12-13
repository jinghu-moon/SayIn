//! Bind the foreground, native child and UIA element independently. A caret
//! alone never authorizes a read, nor does a whole browser window.
use super::{
    edit::Edit,
    snapshot::{Fingerprint, Reading},
    uia::{Automation, Composition, Element, Patterns},
};
use crate::input_action::FocusedInputSnapshot;
use crate::windows_input::{focus_owner, foreground, input_process};
use windows::Win32::{
    Foundation::HWND,
    UI::{
        Accessibility::{
            UIA_CONTROLTYPE_ID, UIA_CustomControlTypeId, UIA_DocumentControlTypeId,
            UIA_EditControlTypeId, UIA_PaneControlTypeId,
        },
        Controls::EM_GETPASSWORDCHAR,
        WindowsAndMessaging::{
            DLGC_WANTALLKEYS, DLGC_WANTCHARS, ES_PASSWORD, ES_READONLY, GA_ROOT, GUITHREADINFO,
            GWL_STYLE, GetAncestor, GetClassNameW, GetGUIThreadInfo, GetWindowLongW,
            GetWindowThreadProcessId, IsChild, WM_GETDLGCODE,
        },
    },
};

pub(crate) type Window = (usize, u32, u64, u32);

/// Take only non-blocking window identifiers on the caller. The MTA must
/// still validate process lifetime, session, desktop, integrity and modifiers.
pub(crate) fn foreground_hint() -> (usize, Option<(usize, u32)>) {
    // SAFETY: These are opaque handles. No messages are sent to the target.
    let root = unsafe { windows::Win32::UI::WindowsAndMessaging::GetForegroundWindow() }.0 as usize;
    (root, (root != 0).then(|| focus_owner(root).ok()).flatten())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Rejection {
    Changed,
    NoInput,
    Composing,
    Password,
    ReadOnly,
    Unsupported,
}

pub(super) type ProbeResult<T> = std::result::Result<T, Rejection>;

impl From<windows::core::Error> for Rejection {
    fn from(_: windows::core::Error) -> Self {
        Self::Unsupported
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Native {
    pub(crate) hwnd: usize,
    owner: u32,
    created: u64,
}

pub(super) fn process_birth(window: Window, pid: u32) -> ProbeResult<u64> {
    if pid == window.1 {
        return Ok(window.2);
    }
    input_process(pid, window.3).map_err(|_| Rejection::Changed)
}

impl Native {
    pub(crate) fn capture(window: Window) -> ProbeResult<Self> {
        let (hwnd, owner) = focus_owner(window.0).map_err(|_| Rejection::Changed)?;
        // SAFETY: Only an actual child of this root can cross a PID boundary.
        let root = unsafe { GetAncestor(HWND(hwnd as *mut _), GA_ROOT) };
        Self::bind(window, hwnd, owner, root.0 as usize, process_birth)
    }

    /// Some traditional console hosts report neither an active nor a
    /// focused HWND. This only establishes an anchor for a subsequent
    /// verified UIA console Document focus check, never an editable field.
    pub(super) fn console_anchor(window: Window) -> ProbeResult<Self> {
        // SAFETY: Read-only GUI thread query for the authenticated foreground.
        unsafe {
            let thread = GetWindowThreadProcessId(HWND(window.0 as *mut _), None);
            let mut info = GUITHREADINFO {
                cbSize: size_of::<GUITHREADINFO>() as u32,
                ..Default::default()
            };
            if thread == 0 {
                return Err(Rejection::Changed);
            }
            GetGUIThreadInfo(thread, &mut info)?;
            if info.hwndActive.0.is_null()
                && info.hwndFocus.0.is_null()
                && foreground().ok() == Some(window)
            {
                return Self::bind(window, window.0, window.1, window.0, process_birth);
            }
        }
        Self::capture(window)
    }

    fn bind(
        window: Window,
        hwnd: usize,
        owner: u32,
        root: usize,
        verify: impl FnOnce(Window, u32) -> ProbeResult<u64>,
    ) -> ProbeResult<Self> {
        if root != window.0 || hwnd == 0 || owner == 0 || owner == std::process::id() {
            return Err(Rejection::Changed);
        }
        let created = verify(window, owner)?;
        Ok(Self {
            hwnd,
            owner,
            created,
        })
    }

    pub(super) fn owns_host(&self, host: HWND) -> bool {
        let focus = HWND(self.hwnd as *mut _);
        // SAFETY: No sibling relationship is sufficient, even inside one process.
        unsafe { host == focus || IsChild(host, focus).as_bool() || IsChild(focus, host).as_bool() }
    }

    #[cfg(test)]
    pub(crate) fn guard(self, client: &Automation) -> ProbeResult<()> {
        self.check()?;
        client.focused(self)?.check_password()
    }

    pub(super) fn check(self) -> ProbeResult<Option<Edit>> {
        let hwnd = HWND(self.hwnd as *mut _);
        let mut name = [0u16; 128];
        // SAFETY: Inspect the validated native control, never its text.
        let n = unsafe { GetClassNameW(hwnd, &mut name) };
        if n <= 0 {
            return Err(Rejection::Changed);
        }
        let name = String::from_utf16_lossy(&name[..n as usize]).to_ascii_lowercase();
        if name == "scintilla" {
            return self.scintilla().map(Some);
        }
        if !matches!(
            name.as_str(),
            "edit"
                | "richedit"
                | "richedit20w"
                | "richedit20a"
                | "richedit50w"
                | "richedit60w"
                | "richeditd2dpt"
                | "richeditd2d"
        ) {
            return Ok(None);
        }
        // SAFETY: A visible, focused edit must have a nonzero window style.
        let style = unsafe { GetWindowLongW(hwnd, GWL_STYLE) };
        check_edit(style, || self.scalar(EM_GETPASSWORDCHAR))?;
        Ok(Some(if name == "edit" {
            Edit::Plain
        } else {
            Edit::Rich
        }))
    }
}

fn check_edit(style: i32, password_char: impl FnOnce() -> ProbeResult<usize>) -> ProbeResult<()> {
    if style == 0 {
        return Err(Rejection::Unsupported);
    }
    if style & ES_PASSWORD != 0 || password_char()? != 0 {
        return Err(Rejection::Password);
    }
    if style & ES_READONLY != 0 {
        return Err(Rejection::ReadOnly);
    }
    Ok(())
}

/// Whether the focused control's GUI thread shows its caret in that control.
pub(super) fn caret_in((window, ..): Window, focus: usize) -> bool {
    // SAFETY: Query-only. HWNDs are compared as opaque values.
    unsafe {
        let thread = GetWindowThreadProcessId(HWND(window as *mut _), None);
        let mut info = GUITHREADINFO {
            cbSize: size_of::<GUITHREADINFO>() as u32,
            ..Default::default()
        };
        if thread == 0 || GetGUIThreadInfo(thread, &mut info).is_err() {
            return false;
        }
        let caret = info.hwndCaret;
        info.hwndFocus.0 as usize == focus
            && !caret.0.is_null()
            && (caret.0 as usize == focus || IsChild(HWND(focus as *mut _), caret).as_bool())
    }
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Identity {
    pub(crate) native: Native,
    pub(super) edit: Option<Edit>,
    owner: (u32, u64),
    runtime_id: Vec<i32>,
    kind: UIA_CONTROLTYPE_ID,
    source: Source,
}

impl Identity {
    pub(super) fn rich_editor(&self) -> bool {
        self.edit == Some(Edit::Rich) || self.kind == UIA_DocumentControlTypeId
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Source {
    Native,
    Value,
    Text,
    Unreadable,
}

#[derive(Clone, Copy, Default)]
pub(super) struct Evidence {
    pub native_edit: bool,
    pub bounded_document: bool,
    pub custom_input: bool,
    pub value_read_only: Option<bool>,
    pub text_read_only: Option<bool>,
    pub has_text: bool,
}

impl Evidence {
    fn source(self, kind: UIA_CONTROLTYPE_ID) -> ProbeResult<Source> {
        let edit = kind == UIA_EditControlTypeId;
        let document = kind == UIA_DocumentControlTypeId;
        let custom = kind == UIA_CustomControlTypeId || kind == UIA_PaneControlTypeId;
        if !(edit
            || self.native_edit
            || document && self.bounded_document
            || custom && self.custom_input)
        {
            return Err(Rejection::NoInput);
        }
        if self.value_read_only == Some(true) || self.text_read_only == Some(true) {
            return Err(Rejection::ReadOnly);
        }
        // A web document must be an actual focused editor with an explicitly
        // writable range. Its ancestors are only used for ownership checks.
        if document && !self.native_edit {
            return (self.text_read_only == Some(false))
                .then_some(Source::Text)
                .ok_or(Rejection::NoInput);
        }
        if self.value_read_only == Some(false) {
            return Ok(Source::Value);
        }
        if self.text_read_only == Some(false) || self.native_edit && self.has_text {
            return Ok(Source::Text);
        }
        if self.native_edit || self.custom_input && !self.has_text {
            return Ok(Source::Unreadable);
        }
        Err(Rejection::NoInput)
    }
}

pub(crate) struct Field<'a> {
    pub(crate) identity: Identity,
    element: Element<'a>,
    patterns: Patterns,
}

impl<'a> Field<'a> {
    /// A cold Chromium tree can initially expose only its host. Retry
    /// missing edit evidence inside the preview budget, never a protection
    /// error. Execution always uses the one-shot focused() path.
    fn locate(client: &'a Automation, window: Window) -> ProbeResult<Self> {
        use std::time::{Duration, Instant};
        let native = Native::capture(window)?;
        let until = Instant::now() + Duration::from_millis(85);
        loop {
            let result = Self::focused(client, window);
            if !matches!(result, Err(Rejection::NoInput)) || Instant::now() >= until {
                return result;
            }
            std::thread::sleep(Duration::from_millis(15));
            if Native::capture(window)? != native {
                return Err(Rejection::Changed);
            }
        }
    }

    pub(crate) fn focused(client: &'a Automation, window: Window) -> ProbeResult<Self> {
        if foreground().ok() != Some(window) {
            return Err(Rejection::Changed);
        }
        let native = Native::capture(window)?;
        let edit = native.check()?;
        let native_edit = edit.is_some();
        let element = client.focused(native)?;
        if super::terminal::terminal_class(&element.class) {
            return Err(Rejection::NoInput);
        }
        let owner = (element.pid, process_birth(window, element.pid)?);
        let runtime_id = element.id()?;
        let kind = element.kind;
        let mut evidence = Evidence {
            native_edit,
            bounded_document: element.bounded_document,
            ..Default::default()
        };
        if !native_edit
            && kind != UIA_EditControlTypeId
            && kind != UIA_DocumentControlTypeId
            && kind != UIA_CustomControlTypeId
            && kind != UIA_PaneControlTypeId
        {
            return Err(Rejection::NoInput);
        }
        if !native_edit && kind == UIA_DocumentControlTypeId && !element.bounded_document {
            return Err(Rejection::NoInput);
        }
        let patterns = element.patterns(&mut evidence)?;
        // Authorize only a keyboard request (never a read) for a custom
        // caret owner that explicitly handles text/dialog input.
        if !native_edit
            && native.hwnd != window.0
            && caret_in(window, native.hwnd)
            && (kind == UIA_CustomControlTypeId
                || kind == UIA_PaneControlTypeId
                || kind == UIA_EditControlTypeId
                    && evidence.value_read_only.is_none()
                    && !evidence.has_text)
        {
            evidence.custom_input =
                native.scalar(WM_GETDLGCODE)? & (DLGC_WANTALLKEYS | DLGC_WANTCHARS) as usize != 0;
        }
        let source = match (edit, evidence.source(kind)?) {
            (Some(Edit::Scintilla(_)), _) => Source::Native,
            (_, source) => source,
        };
        let identity = Identity {
            native,
            edit,
            owner,
            runtime_id,
            kind,
            source,
        };
        let field = Self {
            identity,
            element,
            patterns,
        };
        if foreground().ok() != Some(window)
            || Native::capture(window)? != native
            || !field.still_focused()
        {
            return Err(Rejection::Changed);
        }
        Ok(field)
    }

    /// Both actions use the same guarded read. Recheck the field after
    /// potentially slow UIA calls before materializing a preview.
    pub(crate) fn inspect(
        client: &'a Automation,
        window: Window,
        preview: &mut Option<FocusedInputSnapshot>,
    ) -> ProbeResult<(Self, Option<Reading>)> {
        let result = Self::locate(client, window).and_then(|field| {
            if field.composing() {
                return Err(Rejection::Composing);
            }
            let content = field.content().transpose()?;
            if !field.still_focused()
                || foreground().ok() != Some(window)
                || Native::capture(window)? != field.identity.native
            {
                return Err(Rejection::Changed);
            }
            Ok((field, content))
        });
        if let Some(slot) = preview {
            *slot = match &result {
                Ok((_, Some(reading))) => reading.snapshot(),
                Err(Rejection::Password) => FocusedInputSnapshot::Password,
                _ => FocusedInputSnapshot::Unavailable,
            };
        }
        result
    }

    pub(crate) fn content(&self) -> Option<ProbeResult<Reading>> {
        if self.identity.source == Source::Unreadable {
            return None;
        }
        Some(self.read(None))
    }

    pub(super) fn readback(&self, original: &Fingerprint) -> ProbeResult<Reading> {
        self.read(Some(original.source))
    }

    fn read(&self, pinned: Option<Source>) -> ProbeResult<Reading> {
        self.element.check_password()?;
        if self.identity.native.check()? != self.identity.edit {
            return Err(Rejection::Changed);
        }
        if self.identity.source == Source::Native {
            return self.identity.native.read_document();
        }
        self.patterns
            .read(self.identity.source, &self.element, pinned)
    }

    pub(crate) fn composing(&self) -> bool {
        self.patterns.composition() == Composition::Active
    }

    pub(super) fn valid_target(&self) -> bool {
        self.element.id().as_ref() == Ok(&self.identity.runtime_id)
            && crate::windows_input::window_process_matches(
                HWND(self.identity.native.hwnd as *mut _),
                self.identity.native.owner,
                self.identity.native.created,
            )
            && self.identity.native.check() == Ok(self.identity.edit)
    }

    pub(crate) fn still_focused(&self) -> bool {
        self.element.still_focused()
            && self.element.check_password().is_ok()
            && self.identity.native.check() == Ok(self.identity.edit)
    }

    pub(super) fn selection_verifiable(&self) -> bool {
        self.identity.source != Source::Unreadable && self.patterns.can_select()
    }

    pub(super) fn select_all(&self) -> ProbeResult<bool> {
        self.patterns.select_all()
    }

    pub(super) fn fully_selected(&self, reading: &Reading) -> ProbeResult<bool> {
        self.patterns.fully_selected(reading)
    }
}

/// Capture only the application name. A preflight needs no window title or icon.
pub(crate) fn application_name(window: Window) -> std::result::Result<String, Rejection> {
    let executable =
        crate::windows_input::executable_path(window.1).map_err(|_| Rejection::Unsupported)?;
    let name = crate::application_icon::ApplicationDisplay::capture_name(std::path::Path::new(
        &executable,
    ))
    .ok_or(Rejection::Unsupported)?;
    if foreground().ok() != Some(window) {
        return Err(Rejection::Changed);
    }
    Ok(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_password_style_char_and_query_failure_all_stop_access() {
        let visible = windows::Win32::UI::WindowsAndMessaging::WS_VISIBLE.0 as i32;
        assert_eq!(
            check_edit(ES_PASSWORD, || panic!("style already protected")),
            Err(Rejection::Password)
        );
        assert_eq!(check_edit(visible, || Ok(0x25cf)), Err(Rejection::Password));
        assert_eq!(
            check_edit(visible, || Err(Rejection::Unsupported)),
            Err(Rejection::Unsupported)
        );
        assert_eq!(check_edit(ES_READONLY, || Ok(0)), Err(Rejection::ReadOnly));
        assert_eq!(check_edit(visible, || Ok(0)), Ok(()));
    }

    #[test]
    fn writable_fields_do_not_depend_on_caret_or_a_second_pattern() {
        let mut evidence = Evidence {
            value_read_only: Some(false),
            ..Default::default()
        };
        assert_eq!(evidence.source(UIA_EditControlTypeId), Ok(Source::Value));
        evidence.has_text = true;
        evidence.text_read_only = Some(false);
        assert_eq!(evidence.source(UIA_EditControlTypeId), Ok(Source::Value));
        evidence.value_read_only = None;
        assert_eq!(evidence.source(UIA_EditControlTypeId), Ok(Source::Text));
        evidence.text_read_only = None;
        assert_eq!(
            evidence.source(UIA_EditControlTypeId),
            Err(Rejection::NoInput)
        );
        evidence.native_edit = true;
        assert_eq!(evidence.source(UIA_EditControlTypeId), Ok(Source::Text));
    }

    #[test]
    fn an_unscoped_or_indeterminate_document_cannot_grant_read_access() {
        let mut evidence = Evidence {
            value_read_only: Some(false),
            has_text: true,
            text_read_only: Some(false),
            ..Default::default()
        };
        assert_eq!(
            evidence.source(UIA_DocumentControlTypeId),
            Err(Rejection::NoInput)
        );
        evidence.bounded_document = true;
        assert_eq!(evidence.source(UIA_DocumentControlTypeId), Ok(Source::Text));
        evidence.text_read_only = None;
        assert_eq!(
            evidence.source(UIA_DocumentControlTypeId),
            Err(Rejection::NoInput)
        );
        evidence.text_read_only = Some(true);
        assert_eq!(
            evidence.source(UIA_EditControlTypeId),
            Err(Rejection::ReadOnly)
        );
        evidence.text_read_only = Some(false);
        evidence.value_read_only = Some(true);
        assert_eq!(
            evidence.source(UIA_EditControlTypeId),
            Err(Rejection::ReadOnly)
        );
    }

    #[test]
    fn caret_alone_and_non_editable_targets_cannot_authorize_input() {
        use windows::Win32::UI::Accessibility::UIA_ButtonControlTypeId;
        let mut evidence = Evidence::default();
        assert_eq!(
            evidence.source(UIA_PaneControlTypeId),
            Err(Rejection::NoInput)
        );
        evidence.custom_input = true;
        assert_eq!(
            evidence.source(UIA_PaneControlTypeId),
            Ok(Source::Unreadable)
        );
        assert_eq!(
            evidence.source(UIA_ButtonControlTypeId),
            Err(Rejection::NoInput)
        );
    }

    #[test]
    fn cross_process_child_needs_both_correct_root_and_verified_owner() {
        let root = (1, 2, 3, 4);
        assert_eq!(
            Native::bind(root, 5, 6, 7, |_, _| panic!("wrong root")),
            Err(Rejection::Changed)
        );
        assert_eq!(
            Native::bind(root, 5, 6, 1, |_, _| Err(Rejection::Changed)),
            Err(Rejection::Changed)
        );
        assert_eq!(
            Native::bind(root, 5, 6, 1, |window, pid| {
                assert_eq!((window, pid), (root, 6));
                Ok(7)
            }),
            Ok(Native {
                hwnd: 5,
                owner: 6,
                created: 7
            })
        );
    }

    #[test]
    fn identity_includes_runtime_id_and_hosted_process_birth() {
        let target = |created, id| Identity {
            edit: None,
            native: Native {
                hwnd: 3,
                owner: 5,
                created,
            },
            owner: (6, 12),
            runtime_id: vec![2, id],
            kind: UIA_EditControlTypeId,
            source: Source::Value,
        };
        assert_ne!(target(10, 1), target(11, 1));
        assert_ne!(target(10, 1), target(10, 2));
    }
}
