//! Thread-local MTA client. Only focus metadata is cached. Pattern reads
//! require a validated host and an explicit protection check first.
use super::{
    focus::{Evidence, Native, ProbeResult, Rejection, Source},
    snapshot::{Child, Image, MAX_TEXT_UNITS, Objects, Reading},
};
use crate::{Error, Result};
use windows::{
    Win32::{
        System::{
            Com::{
                CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
                CoUninitialize, SAFEARRAY,
            },
            Ole::{
                SafeArrayDestroy, SafeArrayGetDim, SafeArrayGetElement, SafeArrayGetElemsize,
                SafeArrayGetLBound, SafeArrayGetUBound,
            },
            Variant::{VARIANT, VT_BOOL},
        },
        UI::Accessibility::{
            CUIAutomation8, IUIAutomation2, IUIAutomationCacheRequest, IUIAutomationElement,
            IUIAutomationTextEditPattern, IUIAutomationTextPattern, IUIAutomationTextRange,
            IUIAutomationValuePattern, SupportedTextSelection_None,
            TextPatternRangeEndpoint_End as END, TextPatternRangeEndpoint_Start as START,
            UIA_CONTROLTYPE_ID, UIA_ControlTypePropertyId, UIA_DocumentControlTypeId,
            UIA_HasKeyboardFocusPropertyId, UIA_ImageControlTypeId, UIA_IsEnabledPropertyId,
            UIA_IsKeyboardFocusablePropertyId, UIA_IsOffscreenPropertyId, UIA_IsPasswordPropertyId,
            UIA_IsReadOnlyAttributeId, UIA_NativeWindowHandlePropertyId, UIA_ProcessIdPropertyId,
            UIA_TextEditPatternId, UIA_TextPatternId, UIA_ValuePatternId,
        },
    },
    core::BSTR,
};

struct Apartment(std::marker::PhantomData<std::rc::Rc<()>>);

impl Drop for Apartment {
    fn drop(&mut self) {
        // SAFETY: The guard cannot move to another thread.
        unsafe { CoUninitialize() };
    }
}

pub(crate) struct Automation {
    pub(crate) raw: IUIAutomation2,
    cache: IUIAutomationCacheRequest,
    // Last field so that all interface releases precede CoUninitialize.
    _apartment: Apartment,
}

impl Automation {
    pub(crate) fn new() -> Result<Self> {
        // SAFETY: Initialize and release all interfaces inside this MTA.
        unsafe {
            CoInitializeEx(None, COINIT_MULTITHREADED)
                .ok()
                .map_err(|_| Error::Unavailable)?;
            let apartment = Apartment(Default::default());
            let (raw, cache) = (|| -> windows::core::Result<_> {
                let client: IUIAutomation2 =
                    CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)?;
                client.SetConnectionTimeout(120)?;
                client.SetTransactionTimeout(120)?;
                // Concurrent cold CreateCacheRequest calls can fail with E_FAIL.
                // Serialize only creation of the local cache, never a provider call.
                static CACHE_INIT: std::sync::Mutex<()> = std::sync::Mutex::new(());
                let cache = {
                    let _guard = CACHE_INIT.lock().unwrap_or_else(|e| e.into_inner());
                    client.CreateCacheRequest()?
                };
                for property in [
                    windows::Win32::UI::Accessibility::UIA_ClassNamePropertyId,
                    UIA_ControlTypePropertyId,
                    UIA_ProcessIdPropertyId,
                    UIA_HasKeyboardFocusPropertyId,
                    UIA_IsEnabledPropertyId,
                    UIA_IsKeyboardFocusablePropertyId,
                    UIA_IsOffscreenPropertyId,
                    UIA_IsPasswordPropertyId,
                    UIA_NativeWindowHandlePropertyId,
                ] {
                    cache.AddProperty(property)?;
                }
                Ok((client, cache))
            })()
            .map_err(|_| Error::Unavailable)?;
            Ok(Self {
                raw,
                cache,
                _apartment: apartment,
            })
        }
    }

    pub(super) fn flag(&self, value: &VARIANT) -> ProbeResult<Option<bool>> {
        // SAFETY: UIA's own NotSupported sentinel is not the default false.
        if unsafe { self.raw.CheckNotSupported(value)? }.as_bool() {
            return Ok(None);
        }
        if value.vt() != VT_BOOL {
            return Err(Rejection::Unsupported);
        }
        Ok(Some(bool::try_from(value)?))
    }

    pub(super) fn focused(&self, native: Native) -> ProbeResult<Element<'_>> {
        // SAFETY: This request contains no name, text, selection or Value.
        unsafe {
            let raw = self.raw.GetFocusedElementBuildCache(&self.cache)?;
            self.password(raw.GetCachedPropertyValueEx(UIA_IsPasswordPropertyId, true))?;
            if !raw.CachedHasKeyboardFocus()?.as_bool()
                || !raw.CachedIsEnabled()?.as_bool()
                || raw.CachedIsOffscreen()?.as_bool()
            {
                return Err(Rejection::NoInput);
            }
            let kind = raw.CachedControlType()?;
            let pid = u32::try_from(raw.CachedProcessId()?).map_err(|_| Rejection::Changed)?;
            let mut host = raw.CachedNativeWindowHandle()?;
            let mut bounded_document = false;
            if host.0.is_null() {
                let walker = self.raw.RawViewWalker()?;
                let mut ancestor = raw.clone();
                // Deep Electron layouts (including embedded editors) can have
                // several nested split views before the native renderer host.
                for _ in 0..48 {
                    ancestor = walker.GetParentElement(&ancestor)?;
                    if kind == UIA_DocumentControlTypeId
                        && ancestor.CurrentControlType()? == UIA_DocumentControlTypeId
                    {
                        bounded_document = true;
                    }
                    host = ancestor.CurrentNativeWindowHandle()?;
                    if !host.0.is_null() {
                        break;
                    }
                }
            }
            if host.0.is_null() || !native.owns_host(host) {
                return Err(Rejection::Changed);
            }
            if kind == UIA_DocumentControlTypeId {
                bounded_document &= raw.CachedIsKeyboardFocusable()?.as_bool();
            }
            Ok(Element {
                class: raw.CachedClassName()?.to_string(),
                client: self,
                raw,
                kind,
                pid,
                bounded_document,
            })
        }
    }

    pub(super) fn password(&self, result: windows::core::Result<VARIANT>) -> ProbeResult<()> {
        if self.flag(&result?)? == Some(true) {
            return Err(Rejection::Password);
        }
        Ok(())
    }
}

pub(super) struct Element<'a> {
    pub class: String,
    client: &'a Automation,
    pub raw: IUIAutomationElement,
    pub pid: u32,
    pub kind: UIA_CONTROLTYPE_ID,
    pub bounded_document: bool,
}

impl Element<'_> {
    pub fn id(&self) -> ProbeResult<Vec<i32>> {
        runtime_id(&self.raw).ok_or(Rejection::Changed)
    }

    pub fn check_password(&self) -> ProbeResult<()> {
        // SAFETY: Recheck live protection on the same element before every read.
        self.client.password(unsafe {
            self.raw
                .GetCurrentPropertyValueEx(UIA_IsPasswordPropertyId, true)
        })
    }

    pub fn still_focused(&self) -> bool {
        // SAFETY: Both elements live in the client's apartment.
        unsafe {
            self.client
                .raw
                .GetFocusedElement()
                .and_then(|focus| self.client.raw.CompareElements(&self.raw, &focus))
                .is_ok_and(|same| same.as_bool())
        }
    }

    pub fn uses_chromium_ui(&self) -> bool {
        // SAFETY: Framework metadata from the validated focused element.
        unsafe { self.raw.CurrentFrameworkId() }.is_ok_and(|id| id == "Chrome")
    }

    pub fn patterns(&self, evidence: &mut Evidence) -> ProbeResult<Patterns> {
        self.check_password()?;
        // SAFETY: Pattern metadata only. No text or selection is retrieved.
        unsafe {
            let value = self
                .raw
                .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
                .ok();
            if let Some(v) = &value {
                evidence.value_read_only = Some(v.CurrentIsReadOnly()?.as_bool());
                if evidence.value_read_only == Some(true) {
                    return Err(Rejection::ReadOnly);
                }
            }
            let text = self
                .raw
                .GetCurrentPatternAs::<IUIAutomationTextPattern>(UIA_TextPatternId)
                .ok();
            evidence.has_text = text.is_some();
            if let Some(t) = &text {
                let readonly = t
                    .DocumentRange()?
                    .GetAttributeValue(UIA_IsReadOnlyAttributeId)?;
                evidence.text_read_only = self.client.flag(&readonly)?;
            }
            let edit = self.raw.GetCurrentPatternAs(UIA_TextEditPatternId).ok();
            Ok(Patterns { value, text, edit })
        }
    }
}

struct RuntimeArray(*mut SAFEARRAY);

impl Drop for RuntimeArray {
    fn drop(&mut self) {
        // SAFETY: GetRuntimeId transfers ownership of the SAFEARRAY.
        let _ = unsafe { SafeArrayDestroy(self.0) };
    }
}

pub(crate) fn runtime_id(element: &IUIAutomationElement) -> Option<Vec<i32>> {
    // SAFETY: UIA defines RuntimeId as an array of 32-bit integers.
    unsafe {
        let id = RuntimeArray(element.GetRuntimeId().ok()?);
        if id.0.is_null()
            || SafeArrayGetDim(id.0) != 1
            || SafeArrayGetElemsize(id.0) as usize != size_of::<i32>()
        {
            return None;
        }
        let first = SafeArrayGetLBound(id.0, 1).ok()?;
        let last = SafeArrayGetUBound(id.0, 1).ok()?;
        if !(0..32).contains(&(i64::from(last) - i64::from(first))) {
            return None;
        }
        (first..=last)
            .map(|index| {
                let mut part = 0i32;
                SafeArrayGetElement(id.0, &index, (&mut part as *mut i32).cast()).ok()?;
                Some(part)
            })
            .collect()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Composition {
    Active,
    Ambiguous,
    Inactive,
    Unknown,
}

impl Composition {
    pub fn blocks(self, review_allowed: bool) -> bool {
        self == Self::Active || self == Self::Ambiguous && !review_allowed
    }
}

pub(super) struct Patterns {
    value: Option<IUIAutomationValuePattern>,
    text: Option<IUIAutomationTextPattern>,
    edit: Option<IUIAutomationTextEditPattern>,
}

// UIA child names and image data are deliberately never requested. Verify
// ownership with the provider's own ranges before using an image identity.
fn images(
    pattern: &IUIAutomationTextPattern,
    range: &IUIAutomationTextRange,
    reading: &Reading,
) -> Option<Objects> {
    // SAFETY: All ranges belong to the focused, password-checked editor.
    unsafe {
        let children = range.GetChildren().ok()?;
        let count = usize::try_from(children.Length().ok()?).ok()?;
        Some(Objects::scan(count, |index| {
            let child = children.GetElement(index as i32).ok()?;
            if child.CurrentControlType().ok()? != UIA_ImageControlTypeId {
                return Some(Child::Other);
            }
            let result = (|| {
                let image = pattern.RangeFromChild(&child).ok()?;
                if range.CompareEndpoints(START, &image, START).ok()? > 0
                    || range.CompareEndpoints(END, &image, END).ok()? < 0
                {
                    return None;
                }
                let id = runtime_id(&child)?;
                let whole = reading.document.as_ref().unwrap_or(&reading.raw);
                let prefix = range.Clone().ok()?;
                prefix.MoveEndpointByRange(END, &image, START).ok()?;
                let before = prefix.GetText((MAX_TEXT_UNITS + 1) as i32).ok()?;
                let label = image.GetText((MAX_TEXT_UNITS + 1) as i32).ok()?;
                let span = before.len()..before.len().checked_add(label.len())?;
                if !whole.starts_with(&before) || whole.get(span.clone())? != &label[..] {
                    return None;
                }
                Some(Image { id, span })
            })();
            Some(result.map_or(Child::UnverifiedImage, Child::Image))
        }))
    }
}

impl Patterns {
    pub fn read(
        &self,
        source: Source,
        element: &Element<'_>,
        pinned: Option<Source>,
    ) -> ProbeResult<Reading> {
        // SAFETY: The caller has checked this field's protection and ownership.
        // Never request an unbounded text range. ValuePattern only exposes a BSTR.
        unsafe {
            let value = || self.value.as_ref()?.CurrentValue().ok();
            let range = std::cell::LazyCell::new(|| self.text.as_ref()?.DocumentRange().ok());
            let text = || {
                let sample = range.as_ref()?.GetText((MAX_TEXT_UNITS + 1) as i32).ok()?;
                // Edge can substitute an accessible name for empty text.
                if !sample.is_empty()
                    && sample.len() <= MAX_TEXT_UNITS
                    && sample == element.raw.CurrentName().ok()?
                {
                    return None;
                }
                Some(sample)
            };
            // Pinned readback does not fall through to a phantom U+FFFC
            // from a different provider after deletion.
            let mut reading = if let Some(pinned) = pinned {
                let raw = match pinned {
                    Source::Value => value(),
                    Source::Text => text(),
                    Source::Unreadable | Source::Native => None,
                };
                Reading::new(pinned, raw.ok_or(Rejection::Unsupported)?)
            } else {
                read_with(source, value, text)?
            };
            if let (Some(pattern), Some(range)) = (&self.text, range.as_ref()) {
                reading.objects = images(pattern, range, &reading).unwrap_or_default();
            }
            Ok(reading)
        }
    }

    pub fn composition(&self) -> Composition {
        let Some(edit) = &self.edit else {
            return Composition::Unknown;
        };
        // SAFETY: Only examine the active composition on a verified editor.
        let result = unsafe {
            edit.GetActiveComposition()
                .and_then(|range| range.GetText(1))
        };
        composition_state(result.ok().map(|text| !text.is_empty()))
    }

    pub fn can_select(&self) -> bool {
        // SAFETY: A broken selection provider must fail verification rather
        // than silently switching to unverified deletion.
        self.text.as_ref().is_some_and(|text| unsafe {
            text.SupportedTextSelection() != Ok(SupportedTextSelection_None)
        })
    }

    /// Only an explicitly unsupported Select permits trying Ctrl+A.
    /// A failed verification must never downgrade to unchecked deletion.
    pub fn select_all(&self) -> ProbeResult<bool> {
        use windows::Win32::{Foundation::E_NOTIMPL, UI::Accessibility::UIA_E_NOTSUPPORTED};
        let text = self.text.as_ref().ok_or(Rejection::Unsupported)?;
        // SAFETY: Only the validated field's own document.
        match unsafe { text.DocumentRange()?.Select() } {
            Ok(()) => Ok(true),
            Err(error)
                if error.code() == E_NOTIMPL || error.code().0 as u32 == UIA_E_NOTSUPPORTED =>
            {
                Ok(false)
            }
            Err(_) => Err(Rejection::Unsupported),
        }
    }

    pub fn fully_selected(&self, reading: &Reading) -> ProbeResult<bool> {
        let text = self.text.as_ref().ok_or(Rejection::Unsupported)?;
        // SAFETY: Verify both endpoints on the same provider. Identical strings
        // at different positions and a collapsed selection are insufficient.
        unsafe {
            (|| -> windows::core::Result<bool> {
                let document = text.DocumentRange()?;
                let selection = text.GetSelection()?;
                if selection.Length()? != 1 {
                    return Ok(false);
                }
                let range = selection.GetElement(0)?;
                let width = range.CompareEndpoints(START, &range, END)?;
                let start = range.CompareEndpoints(START, &document, START)?;
                let end = range.CompareEndpoints(END, &document, END)?;
                if width >= 0 || start != 0 {
                    return Ok(false);
                }
                // Images may occupy zero text units. Require all previously
                // observed Image identities to be inside the selected range.
                if !reading.objects.images.is_empty() {
                    let children = range.GetChildren()?;
                    let n = children.Length()?;
                    if !(1..=super::snapshot::MAX_CHILDREN as i32).contains(&n) {
                        return Ok(false);
                    }
                    let mut ids = Vec::new();
                    for index in 0..n {
                        let child = children.GetElement(index)?;
                        if child.CurrentControlType()? == UIA_ImageControlTypeId {
                            ids.push(runtime_id(&child));
                        }
                    }
                    if !reading
                        .objects
                        .images
                        .iter()
                        .all(|image| ids.iter().flatten().any(|id| *id == image.id))
                    {
                        return Ok(false);
                    }
                }
                if full_range(width, start, end) {
                    return Ok(true);
                }
                // A provider may count a virtual boundary before or after
                // the final position. Require equal full text, no omitted
                // objects and an empty gap. Never accept a short text prefix.
                if end < 0 && reading.objects.images.is_empty() {
                    return Ok(false);
                }
                let selected = range.GetText((MAX_TEXT_UNITS + 1) as i32)?;
                if selected.is_empty()
                    || selected.len() > MAX_TEXT_UNITS
                    || selected != document.GetText((MAX_TEXT_UNITS + 1) as i32)?
                {
                    return Ok(false);
                }
                let (long, short) = if end > 0 {
                    (&range, &document)
                } else {
                    (&document, &range)
                };
                let tail = long.Clone()?;
                tail.MoveEndpointByRange(START, short, END)?;
                if !tail.GetText(1)?.is_empty() {
                    return Ok(false);
                }
                let children = tail.GetChildren()?;
                let count = children.Length()?;
                if !(0..=super::snapshot::MAX_CHILDREN as i32).contains(&count) {
                    return Ok(false);
                }
                // Some providers repeat the same image nodes on an empty
                // boundary. Only allow identities already inside the selection.
                for index in 0..count {
                    let Some(id) = runtime_id(&children.GetElement(index)?) else {
                        return Ok(false);
                    };
                    if !reading
                        .objects
                        .images
                        .iter()
                        .any(|image| image.id == id && !image.span.is_empty())
                    {
                        return Ok(false);
                    }
                }
                Ok(true)
            })()
            .map_err(Into::into)
        }
    }
}

fn full_range(width: i32, start: i32, end: i32) -> bool {
    width < 0 && start == 0 && end == 0
}

fn composition_state(active: Option<bool>) -> Composition {
    match active {
        Some(true) => Composition::Active,
        Some(false) => Composition::Inactive,
        None => Composition::Unknown,
    }
}

fn read_with(
    source: Source,
    value: impl FnOnce() -> Option<BSTR>,
    text: impl FnOnce() -> Option<BSTR>,
) -> ProbeResult<Reading> {
    let by_value = |v| Ok(Reading::new(Source::Value, v));
    let by_text = |t| Ok(Reading::new(Source::Text, t));
    match source {
        Source::Value => match value() {
            Some(v) => {
                // A nonempty Value can silently be a prefix of the document.
                // Bind both representations if they differ. Never replace an
                // empty Value with a label or a provider's trailing newline.
                let mut reading = Reading::new(Source::Value, v);
                if let Some(t) = text() {
                    if reading.raw.is_empty() && t.contains(&0xfffc) {
                        return by_text(t);
                    }
                    if t != reading.raw {
                        reading.document = Some(t);
                    }
                }
                Ok(reading)
            }
            None => by_text(text().ok_or(Rejection::Unsupported)?),
        },
        Source::Text => match text() {
            Some(t) => by_text(t),
            None => by_value(value().ok_or(Rejection::Unsupported)?),
        },
        Source::Unreadable | Source::Native => Err(Rejection::Unsupported),
    }
}

#[cfg(test)]
mod tests {
    use super::super::snapshot::Fingerprint;
    use super::*;
    use windows::Win32::Foundation::E_FAIL;

    #[test]
    fn selection_requires_nonempty_range_and_both_endpoints() {
        assert!(full_range(-1, 0, 0));
        for (w, start, end) in [(0, 0, 0), (-1, 1, 0), (-1, 0, -1), (-1, -1, 0), (-1, 0, 1)] {
            assert!(!full_range(w, start, end));
        }
    }

    #[test]
    fn password_gate_distinguishes_unsupported_from_failure_before_reading() {
        let client = Automation::new().unwrap();
        // SAFETY: System UIA supplies both reserved values in this MTA.
        let unsupported = unsafe { client.raw.ReservedNotSupportedValue() }.unwrap();
        let mixed = unsafe { client.raw.ReservedMixedAttributeValue() }.unwrap();
        let mut reads = 0;
        let mut inspect = |flag| {
            client.password(flag)?;
            reads += 1;
            Ok(())
        };
        assert_eq!(inspect(Ok(VARIANT::from(true))), Err(Rejection::Password));
        assert_eq!(inspect(Err(E_FAIL.into())), Err(Rejection::Unsupported));
        assert_eq!(
            inspect(Ok(VARIANT::from(0i32))),
            Err(Rejection::Unsupported)
        );
        assert_eq!(
            inspect(Ok(VARIANT::from(mixed))),
            Err(Rejection::Unsupported)
        );
        assert_eq!(inspect(Ok(VARIANT::from(false))), Ok(()));
        let flag = VARIANT::from(unsupported);
        assert_eq!(client.flag(&flag), Ok(None));
        assert_eq!(inspect(Ok(flag)), Ok(()));
        assert_eq!(reads, 2);
    }

    #[test]
    fn compare_value_with_document_and_fall_back_on_unavailable() {
        let first = || Some(BSTR::from("first"));
        let never = || panic!("unnecessary provider read");
        for source in [Source::Text, Source::Value] {
            assert_eq!(read_with(source, first, || None).unwrap().raw, "first");
            assert_eq!(read_with(source, || None, first).unwrap().raw, "first");
            assert!(matches!(
                read_with(source, || None, || None),
                Err(Rejection::Unsupported)
            ));
        }
        let longer = || Some(BSTR::from("first and more"));
        let dual = read_with(Source::Value, first, longer).unwrap();
        assert_eq!(dual.raw, "first");
        assert_eq!(dual.document.as_ref().unwrap(), "first and more");
        let original = Fingerprint::of(&dual).unwrap();
        assert!(!original.matches(&read_with(Source::Value, first, first).unwrap()));
        assert!(!original.matches(
            &read_with(Source::Value, first, || Some(BSTR::from("first and less"))).unwrap()
        ));
        assert_eq!(read_with(Source::Text, never, first).unwrap().raw, "first");
        assert!(read_with(Source::Unreadable, never, never).is_err());
        for extra in ["accessibility label", "\r", "placeholder"] {
            assert!(
                read_with(
                    Source::Value,
                    || Some(BSTR::new()),
                    || Some(BSTR::from(extra))
                )
                .unwrap()
                .raw
                .is_empty()
            );
        }
        assert_eq!(
            read_with(
                Source::Value,
                || Some(BSTR::new()),
                || Some(BSTR::from("\u{fffc}"))
            )
            .unwrap()
            .raw,
            "\u{fffc}"
        );
    }

    #[test]
    fn complete_fingerprint_input_cannot_silently_shrink_to_fallback() {
        let at_limit = "🦀".repeat(MAX_TEXT_UNITS / 2);
        let text = || Some(BSTR::from(at_limit.as_str()));
        assert_eq!(
            read_with(Source::Text, || None, text).unwrap().raw.len(),
            MAX_TEXT_UNITS
        );
        let too_long = || Some(BSTR::from(format!("{at_limit}a").as_str()));
        let exact = read_with(Source::Text, || None, text).unwrap();
        let original = Fingerprint::of(&exact).unwrap();
        for reading in [
            read_with(Source::Value, too_long, text).unwrap(),
            read_with(Source::Text, text, too_long).unwrap(),
        ] {
            assert_eq!(reading.raw.len(), MAX_TEXT_UNITS + 1);
            assert!(Fingerprint::of(&reading).is_err());
            assert!(!original.matches(&reading));
            assert!(matches!(
                reading.snapshot(),
                crate::input_action::FocusedInputSnapshot::Readable {
                    truncated: true,
                    ..
                }
            ));
        }
    }

    #[test]
    fn missing_text_edit_is_unknown_and_only_active_composition_blocks() {
        let patterns = Patterns {
            value: None,
            text: None,
            edit: None,
        };
        assert_eq!(patterns.composition(), Composition::Unknown);
        assert_eq!(composition_state(None), Composition::Unknown);
        assert_eq!(composition_state(Some(true)), Composition::Active);
        assert_eq!(composition_state(Some(false)), Composition::Inactive);
        assert!(!patterns.can_select());
    }

    #[test]
    fn ambiguous_composition_requires_review_and_active_composition_always_blocks() {
        assert!(Composition::Ambiguous.blocks(false));
        assert!(!Composition::Ambiguous.blocks(true));
        assert!(Composition::Active.blocks(false));
        assert!(Composition::Active.blocks(true));
        assert!(!Composition::Inactive.blocks(false));
        assert!(!Composition::Unknown.blocks(false));
    }
}
