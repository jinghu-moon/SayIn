//! A preview is a transient reply, never part of an action or a receipt.
use zeroize::Zeroize;

/// Deliberately neither Debug nor Clone. Only explicitly requested inspections
/// may contain a snapshot. Object counts refer to distinct in-range UIA images.
#[derive(serde::Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum FocusedInputSnapshot {
    Readable {
        text: String,
        truncated: bool,
        inline_object_count: u32,
        inline_object_hint: bool,
        inline_objects_complete: bool,
    },
    Empty,
    Password,
    Unavailable,
}

impl Drop for FocusedInputSnapshot {
    fn drop(&mut self) {
        if let Self::Readable { text, .. } = self {
            text.zeroize();
        }
    }
}

/// An authorized inspection can return a card even when the action is blocked.
pub struct Inspection {
    pub snapshot: Option<FocusedInputSnapshot>,
    pub action: crate::Result<ActionPlan>,
}

pub struct ActionPlan {
    pub id: String,
    /// Only a fine-grained terminal clear has a second, mutually exclusive choice.
    pub alternate_id: Option<String>,
    pub application: crate::application_icon::ApplicationDisplay,
    pub surface: Surface,
    pub method: Method,
    pub availability: Availability,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Method {
    NativeReplace,
    SelectionDelete,
    KeyboardClear,
    Enter,
    TerminalEscape,
    TerminalLine,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Surface {
    EditableText,
    RichText,
    Terminal,
    TerminalWindow,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Availability {
    Ready,
    ConfirmRequired,
    ConfirmImeUncertain,
}
impl Method {
    pub(crate) fn key(self) -> &'static str {
        match self {
            Self::NativeReplace => "native_replace",
            Self::SelectionDelete => "selection_delete",
            Self::KeyboardClear => "keyboard_clear",
            Self::Enter => "enter",
            Self::TerminalEscape => "terminal_escape",
            Self::TerminalLine => "terminal_line",
        }
    }
}
