//! UI locale never changes the language or contents of a message payload.
use fluent_bundle::{FluentArgs, FluentResource, concurrent::FluentBundle};
use serde::{Deserialize, Serialize};
use unic_langid::LanguageIdentifier;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum LanguagePreference {
    #[default]
    #[serde(rename = "system")]
    System,
    #[serde(rename = "zh-Hans")]
    Chinese,
    #[serde(rename = "en")]
    English,
}

impl LanguagePreference {
    pub fn key(self) -> &'static str {
        match self {
            Self::System => "system",
            Self::Chinese => "zh-Hans",
            Self::English => "en",
        }
    }

    pub fn resolve(self, preferred_languages: &[String]) -> Locale {
        match self {
            Self::Chinese => Locale::Chinese,
            Self::English => Locale::English,
            Self::System => preferred_languages
                .iter()
                .find_map(|tag| supported_locale(tag))
                .unwrap_or(Locale::English),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Locale {
    Chinese,
    English,
}

fn supported_locale(tag: &str) -> Option<Locale> {
    let language = tag.parse::<LanguageIdentifier>().ok()?;
    match language.language.as_str() {
        "en" => Some(Locale::English),
        "zh" => {
            let script = language.script.map(|script| script.to_string());
            let region = language.region.map(|region| region.to_string());
            match (script.as_deref(), region.as_deref()) {
                (Some("Hans"), _) => Some(Locale::Chinese),
                (Some(_), _) => None,
                (None, Some("TW" | "HK" | "MO")) => None,
                _ => Some(Locale::Chinese),
            }
        }
        _ => None,
    }
}

// IDs are stable domain intent, never translated text or visual positions.
macro_rules! messages {
    ($($variant:ident => $key:literal),+ $(,)?) => {
        #[derive(Clone, Copy, Debug)]
        pub enum Message { $($variant),+ }
        impl Message {
            pub const ALL: &'static [Self] = &[$(Self::$variant),+];
            pub const fn key(self) -> &'static str {
                match self { $(Self::$variant => $key),+ }
            }
        }
    };
}
messages! {
    ReceiveHelp => "receive-help",
    ReceiveHelpTitle => "receive-help-title",
    ReceiveApproval => "receive-approval",
    ReceiveVerifyPhone => "receive-verify-phone",
    ReceiveCodeTitle => "receive-code-title",
    ReceiveScanTitle => "receive-scan-title",
    ReceiveBackQr => "receive-back-qr",
    ReceiveUseCode => "receive-use-code",
    ReceiveInviteExpired => "receive-invite-expired",
    ReceiveRefreshInvite => "receive-refresh-invite",
    ReceiveFirstTitle => "receive-first-title",
    ReceiveFirstHelp => "receive-first-help",
    ReceiveScanStep => "receive-scan-step",
    ReceiveScanHelp => "receive-scan-help",
    ReceiveApproveStep => "receive-approve-step",
    ReceiveApproveHelp => "receive-approve-help",
    ReceiveSameNetwork => "receive-same-network",
    OnlinePhones => "online-phones",
    ReceivePaired => "receive-paired",
    ReceiveReviewTitle => "receive-review-title",
    ReceiveHeldTitle => "receive-held-title",
    ReceiveHeldHelp => "receive-held-help",
    ReceiveStorageHelp => "receive-storage-help",
    ReceiveReconnectTitle => "receive-reconnect-title",
    ReceiveReconnectHelp => "receive-reconnect-help",
    ReceiveNetworkTitle => "receive-network-title",
    ReceiveNetworkHelp => "receive-network-help",
    ReceiveReviewRetained => "receive-review-retained",
    ReceivePauseRetained => "receive-pause-retained",
    ReceiveRetryNetwork => "receive-retry-network",
    DiscoveryPublishing => "discovery-publishing",
    DiscoveryPublished => "discovery-published",
    DiscoveryUnavailable => "discovery-unavailable",
    ReceiveNetworkDetails => "receive-network-details",
    ReceiveNoAddress => "receive-no-address",
    ReceiveNetworkPolicy => "receive-network-policy",
    ReceiveOtherNetwork => "receive-other-network",
    ReceiveCursorTip => "receive-cursor-tip",
    ReceiveAllHistory => "receive-all-history",
    ReceiveEmptyHelp => "receive-empty-help",
    HistoryMoreStates => "history-more-states",
    HistorySelectedFilter => "history-selected-filter",
    HistoryReceived => "history-received",
    HistoryExecuted => "history-executed",
    HistoryToday => "history-today",
    HistoryYesterday => "history-yesterday",
    HistoryUnknownDate => "history-unknown-date",
    HistoryDetails => "history-details",
    HistoryHideDetails => "history-hide-details",
    HistoryMore => "history-more",
    HistoryDelete => "history-delete",
    HistoryDeleted => "history-deleted",
    HistoryUndo => "history-undo",
    HistoryExpand => "history-expand",
    HistoryCollapse => "history-collapse",
    HistorySubmitted => "history-submitted",
    HistoryNotEntered => "history-not-entered",
    HistoryCheck => "history-check",
    HistorySearchEmpty => "history-search-empty",
    HistorySearchEmptyHelp => "history-search-empty-help",
    HistoryFilterEmpty => "history-filter-empty",
    HistoryFilterEmptyHelp => "history-filter-empty-help",
    HistoryClear => "history-clear",
    HistoryPrivacyEntry => "history-privacy-entry",
    HistoryPrivacyTitle => "history-privacy-title",
    HistorySave => "history-save",
    HistorySaveHelp => "history-save-help",
    HistoryRetention => "history-retention",
    HistoryRetentionHelp => "history-retention-help",
    HistoryKeep7 => "history-keep-7",
    HistoryKeep30 => "history-keep-30",
    HistoryKeepForever => "history-keep-forever",
    HistoryPaused => "history-paused",
    HistoryLocal => "history-local",
    HistoryLocalHelp => "history-local-help",
    HistoryCommandFailed => "history-command-failed",
    HistorySource => "history-source",
    HistoryTarget => "history-target",
    HistoryWindow => "history-window",
    HistoryDeviceId => "history-device-id",
    HistoryOrder => "history-order",
    HistoryNoAttempt => "history-no-attempt",
    HistoryClose => "history-close",
    HistoryRecordCount => "history-record-count",
    Devices => "devices",
    DevicesDescription => "devices-description",


    LatestMessage => "latest-message",
    LatestEmpty => "latest-empty",
    KeyOperation => "key-operation",
    ImageLabel => "image-label",
    ImageCopy => "image-copy",
    ImageView => "image-view",
    ImageSave => "image-save",
    ImageCopied => "image-copied",
    ImageSaved => "image-saved",
    ImageActionFailed => "image-action-failed",
    ImageClipboardChanged => "image-clipboard-changed",
    ImagePreviewFailed => "image-preview-failed",
    ImagePasteSubmitted => "image-paste-submitted",
    ImageDirectory => "image-directory",
    ImageDirectoryHelp => "image-directory-help",
    ChooseImageDirectory => "choose-image-directory",
    ImageDirectorySelectionFailed => "image-directory-selection-failed",
    ImagePathCopied => "image-path-copied",
    ImageExportFailed => "image-export-failed",
    ImageSavedPathUnavailable => "image-saved-path-unavailable",
    ImageSavedPasteUnavailable => "image-saved-paste-unavailable",
    FastPaste => "fast-paste",
    FastPasteHelp => "fast-paste-help",
    FastPasteAdd => "fast-paste-add",
    FastPasteRemove => "fast-paste-remove",
    ImageApplicationRules => "image-application-rules",
    ImageApplicationDefaults => "image-application-defaults",
    ImageAddApplication => "image-add-application",
    ImageChooseApplication => "image-choose-application",
    ImageChooseExecutable => "image-choose-executable",
    ImageApplicationSelectionFailed => "image-application-selection-failed",
    ImageModePaste => "image-mode-paste",
    ImageModeCopyPath => "image-mode-copy-path",
    ImageModePasteForApp => "image-mode-paste-for-app",
    ImageModeCopyPathForApp => "image-mode-copy-path-for-app",
    ImageUseDefault => "image-use-default",
    BodyUnavailable => "body-unavailable",
    TargetUnavailable => "target-unavailable",
    TimeUnavailable => "time-unavailable",


    CopyOriginal => "copy-original",
    SearchHistory => "search-history",
    HistoryFilter => "history-filter",
    AllMessages => "all-messages",
    HistoryReadFailed => "history-read-failed",
    HistoryLoading => "history-loading",
    LatestPage => "latest-page",
    OlderPage => "older-page",
    ReviewInput => "review-input",
    ReviewTitle => "review-title",
    ReviewCheckbox => "review-checkbox",
    OpenWindow => "open-window",
    QuitApp => "quit-app",
    TrayHint => "tray-hint",
    TrayFailed => "tray-failed",
    CloseBehavior => "close-behavior",
    CloseAsk => "close-ask",
    CloseTray => "close-tray",
    CloseQuit => "close-quit",
    CloseBehaviorHelp => "close-behavior-help",
    CloseTitle => "close-title",
    CloseDialog => "close-dialog",
    CloseHelp => "close-help",
    ContinueBackground => "continue-background",
    CloseAskStatus => "close-ask-status", CloseQuitStatus => "close-quit-status",
    AppName => "app-name", AppTagline => "app-tagline", Navigation => "navigation",
    Connection => "connection", History => "history", Settings => "settings",
    NotConnected => "not-connected",
    ConnectionDescription => "connection-description", PairPhone => "pair-phone",
    ConnectionEmpty => "connection-empty",
    ConnectionEmptyDescription => "connection-empty-description",
    HistoryDescription => "history-description", HistoryEmpty => "history-empty",
    HistoryEmptyDescription => "history-empty-description",
    SettingsDescription => "settings-description", Language => "language",
    LanguageDescription => "language-description", FollowSystem => "follow-system",
    LanguageChinese => "language-chinese", LanguageEnglish => "language-english",
    Appearance => "appearance", AppearanceDescription => "appearance-description",
    ThemeLight => "theme-light", ThemeDark => "theme-dark", About => "about",
    Version => "version", FoundationNote => "foundation-note",
    SettingsReadFailed => "settings-read-failed", SettingsSaveFailed => "settings-save-failed",
    Retry => "retry", Saving => "saving",
    ReceiverLoading => "receiver-loading", ReceiverFailed => "receiver-failed",
    ReceiverStopping => "receiver-stopping", ReceiverStopped => "receiver-stopped",
    ReceiverPaused => "receiver-paused", ReceiverRunning => "receiver-running",
    ReceiverCommandFailed => "receiver-command-failed", ReceiverStorageFailed => "receiver-storage-failed",
    CursorReady => "cursor-ready",
    ReadyToEnable => "ready-to-enable", ConnectedPhoneCount => "connected-phone-count", PhoneOffline => "phone-offline",
    DeviceOnline => "device-online", DeviceOffline => "device-offline", PhoneDevice => "phone-device",

    Cancel => "cancel", PauseInput => "pause-input",
    ResumeInput => "resume-input", ReviewedResume => "reviewed-resume", ReviewHelp => "review-help",
    ReceiverHelp => "receiver-help", ReceiptSummary => "receipt-summary",
    ReceiptInputHelp => "receipt-input-help", ReceiptHeldHelp => "receipt-held-help", ReceiptOtherHelp => "receipt-other-help",
    ExecutionTime => "execution-time", ReceivedTime => "received-time",
    ReceiptAcceptedHelp => "receipt-accepted-help", ReceiptExpiredHelp => "receipt-expired-help",
    ReceiptReceiverFocused => "receipt-receiver-focused", ReceiptTargetMissing => "receipt-target-missing",
    ReceiptElevatedTarget => "receipt-elevated-target", ReceiptModifierHeld => "receipt-modifier-held",
    ReceiptSessionUnavailable => "receipt-session-unavailable",
    ReceiptHeldCauseHelp => "receipt-held-cause-help", ReceiptExpiredCauseHelp => "receipt-expired-cause-help",
    ReceiptAccepted => "receipt-accepted", ReceiptHeld => "receipt-held", ReceiptExecuting => "receipt-executing",
    ReceiptInjected => "receipt-injected", ReceiptCancelled => "receipt-cancelled", ReceiptExpired => "receipt-expired",
    ReceiptFailed => "receipt-failed", ReceiptUncertain => "receipt-uncertain",
    ReceiptUncertainAcknowledged => "receipt-uncertain-acknowledged",

    NetworkPublic => "network-public", NetworkPrivate => "network-private", NetworkDomain => "network-domain",
    NetworkFirewallHelp => "network-firewall-help",
    ClosePairing => "close-pairing",
    PairingCode => "pairing-code", PairingAddress => "pairing-address", PairingExpiry => "pairing-expiry",
    PairingQr => "pairing-qr",
    Approve => "approve", Reject => "reject",

    DeviceActions => "device-actions", PairingId => "pairing-id", RevokeDevice => "revoke-device", RevokeHelp => "revoke-help",
    ReplacePairing => "replace-pairing", ReplacingPairing => "replacing-pairing",
    ConfirmRevoke => "confirm-revoke",
}

pub struct Catalogs {
    english: FluentBundle<FluentResource>,
    chinese: FluentBundle<FluentResource>,
}

impl Default for Catalogs {
    fn default() -> Self {
        Self {
            english: bundle("en", include_str!("../locales/en.ftl")),
            chinese: bundle("zh-Hans", include_str!("../locales/zh-Hans.ftl")),
        }
    }
}

fn bundle(locale: &str, source: &str) -> FluentBundle<FluentResource> {
    let mut bundle = FluentBundle::new_concurrent(vec![locale.parse().expect("built-in locale")]);
    let resource = FluentResource::try_new(source.to_owned()).expect("valid built-in FTL");
    bundle
        .add_resource(resource)
        .expect("unique built-in FTL keys");
    bundle
}

impl Catalogs {
    pub fn text(&self, locale: Locale, message: Message) -> String {
        self.format(locale, message, None)
    }

    pub(crate) fn connected_phone_count(&self, locale: Locale, count: usize) -> String {
        let mut args = FluentArgs::new();
        args.set("count", count as i64);
        self.format(locale, Message::ConnectedPhoneCount, Some(&args))
    }
    pub(crate) fn pairing_id(&self, locale: Locale, id: &str) -> String {
        let mut args = FluentArgs::new();
        args.set("id", id);
        self.format(locale, Message::PairingId, Some(&args))
    }
    pub fn history_count(&self, locale: Locale, count: usize) -> String {
        let mut args = FluentArgs::new();
        args.set("count", count as i64);
        self.format(locale, Message::HistoryRecordCount, Some(&args))
    }

    pub fn version(&self, locale: Locale) -> String {
        let mut args = FluentArgs::new();
        args.set("version", env!("CARGO_PKG_VERSION"));
        self.format(locale, Message::Version, Some(&args))
    }

    pub fn history_time(&self, locale: Locale, executed: bool, timestamp: &str) -> String {
        let mut args = FluentArgs::new();
        args.set("time", timestamp);
        self.format(
            locale,
            if executed {
                Message::ExecutionTime
            } else {
                Message::ReceivedTime
            },
            Some(&args),
        )
    }

    pub fn receipt_summary(
        &self,
        locale: Locale,
        receipt: &sayin_receiver::protocol::Receipt,
    ) -> String {
        use sayin_receiver::protocol::State;
        let message = match receipt.st {
            State::Accepted => Message::ReceiptAccepted,
            State::Held => Message::ReceiptHeld,
            State::Executing => Message::ReceiptExecuting,
            State::Injected if receipt.method.as_deref() == Some("clipboard_image_path") => {
                Message::ImagePathCopied
            }
            State::Injected if receipt.method.as_deref() == Some("image_file") => {
                Message::ImageSaved
            }
            State::Injected => Message::ReceiptInjected,
            State::Cancelled => Message::ReceiptCancelled,
            State::Expired => Message::ReceiptExpired,
            State::Failed => Message::ReceiptFailed,
            State::Uncertain => Message::ReceiptUncertain,
            State::UncertainAcknowledged => Message::ReceiptUncertainAcknowledged,
        };
        let mut args = FluentArgs::new();
        args.set("order", receipt.order.as_str());
        args.set("state", self.text(locale, message));
        self.format(locale, Message::ReceiptSummary, Some(&args))
    }

    pub fn receipt_help(
        &self,
        locale: Locale,
        receipt: &sayin_receiver::protocol::Receipt,
    ) -> String {
        use sayin_receiver::protocol::State;
        if receipt.st == State::Injected {
            match receipt.method.as_deref() {
                Some("clipboard_image_path") => return self.text(locale, Message::ImagePathCopied),
                Some("clipboard_image") => return self.text(locale, Message::ImagePasteSubmitted),
                Some("image_file") => return self.text(locale, Message::ImageSaved),
                _ => {}
            }
        }
        match receipt.reason.as_deref() {
            Some("image_export_failed") => return self.text(locale, Message::ImageExportFailed),
            Some("image_saved_path_unavailable") => {
                return self.text(locale, Message::ImageSavedPathUnavailable);
            }
            Some("image_saved_paste_unavailable") => {
                return self.text(locale, Message::ImageSavedPasteUnavailable);
            }
            Some("clipboard_changed_not_pasted") => {
                return self.text(locale, Message::ImageClipboardChanged);
            }
            _ => {}
        }
        if matches!(receipt.st, State::Held | State::Expired) {
            let cause = match receipt.reason.as_deref() {
                Some("receiver_focused") => Some(Message::ReceiptReceiverFocused),
                Some("target_missing") => Some(Message::ReceiptTargetMissing),
                Some("elevated_target") => Some(Message::ReceiptElevatedTarget),
                Some("modifier_held") => Some(Message::ReceiptModifierHeld),
                Some("session_unavailable") => Some(Message::ReceiptSessionUnavailable),
                _ => None,
            };
            if let Some(cause) = cause {
                let mut args = FluentArgs::new();
                args.set("cause", self.text(locale, cause));
                return self.format(
                    locale,
                    if receipt.st == State::Expired {
                        Message::ReceiptExpiredCauseHelp
                    } else {
                        Message::ReceiptHeldCauseHelp
                    },
                    Some(&args),
                );
            }
        }
        let message = match receipt.st {
            State::Accepted => Message::ReceiptAcceptedHelp,
            State::Expired => Message::ReceiptExpiredHelp,
            State::Injected => Message::ReceiptInputHelp,
            State::Uncertain => Message::ReviewHelp,
            State::Held => Message::ReceiptHeldHelp,
            _ => Message::ReceiptOtherHelp,
        };
        self.text(locale, message)
    }

    fn format(&self, locale: Locale, message: Message, args: Option<&FluentArgs>) -> String {
        let preferred = match locale {
            Locale::Chinese => &self.chinese,
            Locale::English => &self.english,
        };
        let render = |bundle: &FluentBundle<FluentResource>| {
            let message = bundle.get_message(message.key())?;
            let pattern = message.value()?;
            let mut errors = Vec::new();
            let value = bundle
                .format_pattern(pattern, args, &mut errors)
                .into_owned();
            errors.is_empty().then_some(value)
        };
        render(preferred)
            .or_else(|| render(&self.english))
            .unwrap_or_else(|| message.key().to_owned())
    }
}

/// Windows' ordered UI language list, refreshed whenever the window activates.
#[cfg(windows)]
pub fn system_languages() -> Vec<String> {
    use windows::Win32::Globalization::{GetUserPreferredUILanguages, MUI_LANGUAGE_NAME};
    use windows::core::PWSTR;
    let mut count = 0;
    let mut length = 0;
    // SAFETY: The first call only queries size. The second writes into a buffer
    // of that exact UTF-16 capacity; MULTI_SZ entries are decoded within it.
    unsafe {
        if GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &mut count, None, &mut length).is_err()
            || length == 0
            || length > 65536
        {
            return Vec::new();
        }
        let mut buffer = vec![0_u16; length as usize];
        if GetUserPreferredUILanguages(
            MUI_LANGUAGE_NAME,
            &mut count,
            Some(PWSTR(buffer.as_mut_ptr())),
            &mut length,
        )
        .is_err()
        {
            return Vec::new();
        }
        buffer
            .split(|unit| *unit == 0)
            .filter(|part| !part.is_empty())
            .map(String::from_utf16_lossy)
            .collect()
    }
}

#[cfg(not(windows))]
pub fn system_languages() -> Vec<String> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receipt_help_uses_state_and_known_reason_without_exposing_raw_codes() {
        let catalogs = Catalogs::default();
        for locale in [Locale::Chinese, Locale::English] {
            for (state, reason, message) in [
                ("accepted", "", Message::ReceiptAcceptedHelp),
                (
                    "expired",
                    "expired_before_input",
                    Message::ReceiptExpiredHelp,
                ),
                ("held", "receiver_focused", Message::ReceiptReceiverFocused),
                ("expired", "elevated_target", Message::ReceiptElevatedTarget),
                (
                    "expired",
                    "private_platform_detail",
                    Message::ReceiptExpiredHelp,
                ),
                ("held", "target_missing", Message::ReceiptTargetMissing),
                ("held", "elevated_target", Message::ReceiptElevatedTarget),
                ("held", "modifier_held", Message::ReceiptModifierHeld),
                (
                    "held",
                    "session_unavailable",
                    Message::ReceiptSessionUnavailable,
                ),
                ("held", "private_platform_detail", Message::ReceiptHeldHelp),
                ("injected", "receiver_focused", Message::ReceiptInputHelp),
                ("uncertain", "", Message::ReviewHelp),
            ] {
                let receipt = serde_json::from_value(serde_json::json!({
                    "id":"test", "order":"1", "st":state, "reason":reason,
                }))
                .unwrap();
                let help = catalogs.receipt_help(locale, &receipt);
                assert!(help.contains(&catalogs.text(locale, message)));
                if state == "expired" {
                    assert!(help.contains(if locale == Locale::Chinese {
                        "已过期"
                    } else {
                        "expired"
                    }));
                }
                assert!(
                    !catalogs
                        .receipt_help(locale, &receipt)
                        .contains("private_platform_detail")
                );
            }
        }
    }

    #[test]
    fn follows_ordered_supported_languages_and_preserves_explicit_choice() {
        let tags = |values: &[&str]| {
            values
                .iter()
                .map(|value| (*value).to_owned())
                .collect::<Vec<_>>()
        };
        assert_eq!(
            LanguagePreference::System.resolve(&tags(&["fr-FR", "zh-CN", "en-US"])),
            Locale::Chinese
        );
        assert_eq!(
            LanguagePreference::System.resolve(&tags(&["en-GB", "zh-Hans"])),
            Locale::English
        );
        assert_eq!(
            LanguagePreference::System.resolve(&tags(&["zh-TW"])),
            Locale::English
        );
        assert_eq!(
            LanguagePreference::System.resolve(&tags(&["zh-Hant-CN"])),
            Locale::English
        );
        assert_eq!(
            LanguagePreference::System.resolve(&tags(&["zh-Hans-HK"])),
            Locale::Chinese
        );
        assert_eq!(LanguagePreference::System.resolve(&[]), Locale::English);
        assert_eq!(
            LanguagePreference::English.resolve(&tags(&["zh-CN"])),
            Locale::English
        );
    }

    #[test]
    fn every_product_message_renders_in_both_languages_without_resolver_errors() {
        let catalogs = Catalogs::default();
        for locale in [Locale::English, Locale::Chinese] {
            for message in Message::ALL {
                if matches!(
                    message,
                    Message::Version
                        | Message::HistoryRecordCount
                        | Message::ConnectedPhoneCount
                        | Message::PairingId
                        | Message::ReceiptHeldCauseHelp
                        | Message::ReceiptExpiredCauseHelp
                        | Message::ReceiptSummary
                        | Message::ReceivedTime
                        | Message::ExecutionTime
                ) {
                    continue;
                }
                assert_ne!(catalogs.text(locale, *message), message.key());
            }
            assert!(catalogs.version(locale).contains(env!("CARGO_PKG_VERSION")));
            for count in [0, 1, 2, 30] {
                let label = catalogs.history_count(locale, count);
                assert!(label.contains(&count.to_string()));
                assert!(!label.contains('{'));
            }
            for count in [1, 2, 8] {
                let label = catalogs.connected_phone_count(locale, count);
                assert!(label.contains(&count.to_string()));
                assert!(!label.contains('{'));
            }
            let id = catalogs.pairing_id(locale, "01234567");
            assert!(id.contains("01234567"));
            assert!(!id.contains('{'));
            for executed in [false, true] {
                let label = catalogs.history_time(locale, executed, "2026-11-13 10:00:00");
                assert!(label.contains("2026-11-13 10:00:00"));
                assert!(label.contains(if executed {
                    if locale == Locale::English {
                        "Execution"
                    } else {
                        "执行"
                    }
                } else if locale == Locale::English {
                    "Received"
                } else {
                    "收到"
                }));
            }
            let receipt = serde_json::from_str(
                r#"{"id":"x","order":"9223372036854775807","st":"uncertain"}"#,
            )
            .unwrap();
            let label = catalogs.receipt_summary(locale, &receipt);
            assert!(label.contains("9223372036854775807"));
            assert!(label.contains(&catalogs.text(locale, Message::ReceiptUncertain)));
        }
        let keys = |source: &str| {
            source
                .lines()
                .filter_map(|line| line.split_once(" = ").map(|(key, _)| key.to_owned()))
                .collect::<std::collections::BTreeSet<_>>()
        };
        let expected = Message::ALL
            .iter()
            .map(|message| message.key().to_owned())
            .collect();
        assert_eq!(keys(include_str!("../locales/en.ftl")), expected);
        assert_eq!(keys(include_str!("../locales/zh-Hans.ftl")), expected);
    }
}
