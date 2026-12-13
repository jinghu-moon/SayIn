//! Local content identity and an optional, separately bounded display copy.
use super::focus::Source;
use crate::{Error, Result, input_action::FocusedInputSnapshot};
use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use unicode_segmentation::UnicodeSegmentation;
use windows::core::BSTR;
use zeroize::{Zeroize, Zeroizing};

pub(crate) const MAX_TEXT_UNITS: usize = 65_536;
pub(super) const MAX_CHILDREN: usize = 32;
const PREVIEW_SCALARS: usize = 300;

pub(super) struct Image {
    pub id: Vec<i32>,
    // UTF-16 positions in TextPattern, not necessarily in ValuePattern.
    pub span: std::ops::Range<usize>,
}

pub(super) enum Child {
    Other,
    Image(Image),
    UnverifiedImage,
}

#[derive(Default)]
pub(super) struct Objects {
    pub images: Vec<Image>,
    pub complete: bool,
    pub hint: bool,
    pub overflow: bool,
}

impl Objects {
    pub fn scan(count: usize, mut child: impl FnMut(usize) -> Option<Child>) -> Self {
        let mut objects = Self {
            complete: count <= MAX_CHILDREN,
            overflow: count > MAX_CHILDREN,
            ..Default::default()
        };
        for index in 0..count.min(MAX_CHILDREN) {
            match child(index) {
                Some(Child::Image(image)) => {
                    if let Some(old) = objects.images.iter().find(|old| old.id == image.id) {
                        if old.span != image.span {
                            objects.complete = false;
                        }
                    } else {
                        objects.images.push(image);
                    }
                }
                Some(Child::Other) => {}
                Some(Child::UnverifiedImage) => {
                    objects.hint = true;
                    objects.complete = false;
                }
                None => objects.complete = false,
            }
        }
        objects.images.sort_by(|a, b| {
            (a.span.start, a.span.end, &a.id).cmp(&(b.span.start, b.span.end, &b.id))
        });
        objects
    }

    fn count(&self) -> u32 {
        // A nonempty range can expose several elements for one object.
        // Electron can instead collapse *different* images to the same
        // empty text offset, where only the RuntimeIds distinguish them.
        self.images
            .chunk_by(|a, b| !a.span.is_empty() && a.span == b.span)
            .count() as u32
    }
}

pub(crate) struct Reading {
    pub(super) source: Source,
    pub(crate) raw: BSTR,
    // Preserve a differing TextPattern representation for identity checks.
    pub(super) document: Option<BSTR>,
    pub(super) objects: Objects,
}

impl Reading {
    pub(super) fn new(source: Source, raw: BSTR) -> Self {
        // ValuePattern has no length parameter. Release an oversized provider
        // allocation immediately, retaining one extra unit as an overflow flag.
        let raw = if raw.len() > MAX_TEXT_UNITS + 1 {
            BSTR::from_wide(&raw[..=MAX_TEXT_UNITS])
        } else {
            raw
        };
        Self {
            source,
            raw,
            document: None,
            objects: Objects::default(),
        }
    }

    pub(super) fn has_objects(&self) -> bool {
        !self.objects.images.is_empty()
            || self.objects.hint
            || self.raw.contains(&0xfffc)
            || self
                .document
                .as_ref()
                .is_some_and(|doc| doc.contains(&0xfffc))
    }

    pub(super) fn has_content(&self) -> bool {
        !self.raw.is_empty() || self.has_objects()
    }

    pub(super) fn verified_empty(&self, previous: &Fingerprint) -> bool {
        self.raw.is_empty() && self.no_remaining_objects(previous)
    }

    pub(super) fn no_remaining_objects(&self, previous: &Fingerprint) -> bool {
        !self.has_objects() && (!previous.has_objects || self.objects.complete)
    }

    fn over_limit(&self) -> bool {
        self.raw.len() > MAX_TEXT_UNITS
            || self
                .document
                .as_ref()
                .is_some_and(|doc| doc.len() > MAX_TEXT_UNITS)
    }

    pub(crate) fn snapshot(&self) -> FocusedInputSnapshot {
        let doc = self
            .document
            .as_ref()
            .filter(|doc| {
                !self.objects.images.is_empty()
                    || doc.contains(&0xfffc)
                    || !self.raw.is_empty()
                        && doc.len() > self.raw.len()
                        && doc.starts_with(&self.raw)
            })
            .unwrap_or(&self.raw);
        let mut units = &doc[..doc.len().min(MAX_TEXT_UNITS)];
        if self.over_limit()
            && units
                .last()
                .is_some_and(|unit| (0xd800..=0xdbff).contains(unit))
        {
            units = &units[..units.len() - 1];
        }
        // Exclude only spans proven to belong to an image. A provider may
        // synthesize a localized object label instead of U+FFFC (RichEdit).
        let mut images = self.objects.images.iter().peekable();
        let mut hint = self.objects.hint;
        let mut remaining = units
            .iter()
            .copied()
            .enumerate()
            .filter_map(|(index, unit)| {
                while images.peek().is_some_and(|image| image.span.end <= index) {
                    images.next();
                }
                if images
                    .peek()
                    .is_some_and(|image| image.span.contains(&index))
                {
                    return None;
                }
                if unit == 0xfffc {
                    hint = true;
                    return None;
                }
                Some(unit)
            });
        let mut clean = Zeroizing::new(String::new());
        let mut cr = false;
        for decoded in char::decode_utf16(&mut remaining) {
            let ch = decoded.unwrap_or(char::REPLACEMENT_CHARACTER);
            match ch {
                '\n' if cr => {}
                '\r' | '\n' => clean.push('\n'),
                '\t' => clean.push(ch),
                '\u{061c}'
                | '\u{200e}'
                | '\u{200f}'
                | '\u{202a}'..='\u{202e}'
                | '\u{2066}'..='\u{206f}'
                | '\u{feff}' => {}
                ch if ch.is_control() => {}
                ch => clean.push(ch),
            }
            cr = ch == '\r';
        }
        let count = self.objects.count();
        let overflow = self.over_limit();
        if clean.is_empty() && !hint && count == 0 {
            return if overflow || self.objects.overflow {
                FocusedInputSnapshot::Unavailable
            } else {
                FocusedInputSnapshot::Empty
            };
        }
        // Some providers insert line separators between adjacent images.
        if count != 0 && clean.chars().all(|c| c == '\n') {
            clean.zeroize();
        }
        let mut available = PREVIEW_SCALARS;
        let mut end = 0;
        for cluster in clean.graphemes(true) {
            let Some(left) = available.checked_sub(cluster.chars().count()) else {
                break;
            };
            available = left;
            end += cluster.len();
        }
        FocusedInputSnapshot::Readable {
            text: clean[..end].to_owned(),
            truncated: overflow || end < clean.len(),
            inline_object_count: count,
            inline_object_hint: hint,
            inline_objects_complete: self.objects.complete && !hint && !overflow,
        }
    }
}

fn digest(key: &[u8; 32], value: &BSTR) -> [u8; 32] {
    let mut mac = Hmac::<Sha256>::new_from_slice(key).expect("fixed HMAC key");
    mac.update(b"sayin.input.text\0");
    for unit in value.iter() {
        mac.update(&unit.to_le_bytes());
    }
    mac.finalize().into_bytes().into()
}

fn object_digest(key: &[u8; 32], reading: &Reading) -> [u8; 32] {
    let mut mac = Hmac::<Sha256>::new_from_slice(key).expect("fixed HMAC key");
    mac.update(b"sayin.input.objects\0");
    mac.update(&[
        reading.objects.complete as u8,
        reading.objects.hint as u8,
        reading.document.is_some() as u8,
    ]);
    if let Some(doc) = &reading.document {
        mac.update(&digest(key, doc));
    }
    for image in &reading.objects.images {
        mac.update(&image.span.start.to_le_bytes());
        mac.update(&image.span.end.to_le_bytes());
        mac.update(&image.id.len().to_le_bytes());
        for part in &image.id {
            mac.update(&part.to_le_bytes());
        }
    }
    mac.finalize().into_bytes().into()
}

/// Only digests, the source and a per-action key survive preflight.
pub(crate) struct Fingerprint {
    pub(super) source: Source,
    key: Zeroizing<[u8; 32]>,
    text: [u8; 32],
    objects: [u8; 32],
    pub(super) has_objects: bool,
}

impl Fingerprint {
    pub(crate) fn of(value: &Reading) -> Result<Self> {
        if value.over_limit() || value.objects.overflow {
            return Err(Error::Unavailable);
        }
        let mut key = Zeroizing::new([0; 32]);
        getrandom::fill(key.as_mut()).map_err(|_| Error::Unavailable)?;
        Ok(Self {
            source: value.source,
            text: digest(&key, &value.raw),
            objects: object_digest(&key, value),
            has_objects: value.has_objects(),
            key,
        })
    }

    pub(crate) fn matches(&self, value: &Reading) -> bool {
        self.source == value.source
            && !value.over_limit()
            && !value.objects.overflow
            && self.matches_selection(&value.raw)
            && self.objects == object_digest(&self.key, value)
    }

    fn matches_selection(&self, value: &BSTR) -> bool {
        value.len() <= MAX_TEXT_UNITS && digest(&self.key, value) == self.text
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn read(raw: &str) -> Reading {
        Reading::new(Source::Value, BSTR::from(raw))
    }

    fn card(reading: &Reading) -> Value {
        serde_json::to_value(reading.snapshot()).unwrap()
    }

    #[test]
    fn full_identity_binds_provider_and_text_beyond_the_preview() {
        let sample = |source, suffix: &str| {
            Reading::new(
                source,
                BSTR::from(format!("{}{suffix}", "字".repeat(300)).as_str()),
            )
        };
        let first = sample(Source::Value, "x");
        let key = Fingerprint::of(&first).unwrap();
        assert!(key.matches(&first));
        assert!(!key.matches(&sample(Source::Text, "x")));
        assert!(!key.matches(&sample(Source::Value, "y")));
        assert!(!key.matches(&sample(Source::Value, "x ")));
        assert!(key.matches_selection(&first.raw));
    }

    #[test]
    fn display_is_bounded_by_scalars_and_extended_graphemes() {
        assert_eq!(card(&read("")), json!({"kind":"empty"}));
        for symbol in ["字", "a", "🌈"] {
            for n in [1, 299, 300, 301] {
                let data = card(&read(&symbol.repeat(n)));
                assert_eq!(data["text"], symbol.repeat(n.min(300)));
                assert_eq!(data["truncated"], n > 300);
            }
        }
        for cluster in ["👩🏽‍💻", "a\u{301}", "🇨🇳", "👨‍👩‍👧‍👦"] {
            let full = "x".repeat(300 - cluster.chars().count()) + cluster;
            let preview = card(&read(&full));
            assert_eq!(preview["text"], full);
            assert_eq!(preview["truncated"], false);
            let prefix = "x".repeat(299);
            let split = card(&read(&format!("{prefix}{cluster}tail")));
            assert_eq!(split["text"], prefix);
            assert_eq!(split["truncated"], true);
        }
        let huge = card(&read(&format!("a{}z", "\u{301}".repeat(350))));
        assert_eq!(huge["text"], "");
        assert_eq!(huge["truncated"], true);
    }

    #[test]
    fn display_normalization_never_changes_what_is_confirmed() {
        let raw = read(" 中\tEn\r\n💬\rA\u{202e}B\u{2069}\u{0} ");
        let visible = " 中\tEn\n💬\nAB ";
        assert_eq!(card(&raw)["text"], visible);
        assert!(!Fingerprint::of(&raw).unwrap().matches(&read(visible)));
        assert_eq!(card(&read(" \t  "))["text"], " \t  ");
        assert_eq!(card(&read("Image"))["text"], "Image");
        let invalid = Reading::new(Source::Text, BSTR::from_wide(&[0xd800, 65, 0xdc00]));
        assert_eq!(card(&invalid)["text"], "�A�");
        let long = read(&"🌈".repeat(MAX_TEXT_UNITS));
        assert_eq!(long.raw.len(), MAX_TEXT_UNITS + 1);
        assert_eq!(card(&long)["text"], "🌈".repeat(300));
        assert!(Fingerprint::of(&long).is_err());
    }

    #[test]
    fn only_public_card_fields_can_be_serialized() {
        assert_eq!(
            serde_json::to_value(FocusedInputSnapshot::Password).unwrap(),
            json!({"kind":"password"})
        );
        assert_eq!(
            serde_json::to_value(FocusedInputSnapshot::Unavailable).unwrap(),
            json!({"kind":"unavailable"})
        );
        let data = card(&read(&("🌈".repeat(300) + "not visible")));
        assert_eq!(
            data,
            json!({
                "kind":"readable", "text":"🌈".repeat(300), "truncated":true,
                "inline_object_count":0, "inline_object_hint":false, "inline_objects_complete":false
            })
        );
        assert!(serde_json::to_vec(&data).unwrap().len() < 8192);
    }

    #[test]
    fn weak_markers_are_not_image_counts_and_verified_ranges_hide_labels() {
        let weak = card(&read("\u{fffc}\u{fffc}"));
        assert_eq!(weak["kind"], "readable");
        assert_eq!(weak["text"], "");
        assert_eq!(weak["inline_object_hint"], true);
        assert_eq!(weak["inline_object_count"], 0);
        assert_eq!(weak["inline_objects_complete"], false);
        let mut rich = read("前Image\u{fffc}后");
        rich.objects = Objects::scan(3, |i| {
            Some(Child::Image(if i < 2 {
                Image {
                    id: vec![12345],
                    span: 1..6,
                }
            } else {
                Image {
                    id: vec![67890],
                    span: 6..7,
                }
            }))
        });
        let mixed = card(&rich);
        assert_eq!(mixed["text"], "前后");
        assert_eq!(mixed["inline_object_count"], 2);
        assert_eq!(mixed["inline_object_hint"], false);
        assert_eq!(mixed["inline_objects_complete"], true);
        assert!(!mixed.to_string().contains("12345"));
        let identity = Fingerprint::of(&rich).unwrap();
        assert!(identity.matches(&rich));
        rich.objects.images[0].id[0] += 1;
        assert_eq!(card(&rich), mixed);
        assert!(!identity.matches(&rich));
        rich.objects.images[0].id[0] -= 1;
        rich.objects.images[0].span = 0..5;
        assert!(!identity.matches(&rich));
    }

    #[test]
    fn duplicate_ranges_preserve_all_verifiable_identities() {
        let mut reading = read("Image");
        reading.objects = Objects::scan(2, |i| {
            Some(Child::Image(Image {
                id: vec![i as i32],
                span: 0..5,
            }))
        });
        assert_eq!(card(&reading)["inline_object_count"], 1);
        let key = Fingerprint::of(&reading).unwrap();
        reading.objects.images[1].id[0] += 10;
        assert!(!key.matches(&reading));
        let mut empty_value = read("");
        empty_value.document = Some(BSTR::from("Image"));
        empty_value.objects = reading.objects;
        assert_eq!(card(&empty_value)["text"], "");
        assert_eq!(card(&empty_value)["inline_object_count"], 1);
    }

    #[test]
    fn limit_child_calls_and_never_sign_an_overflow_as_a_complete_document() {
        let mut reading = read("body");
        let mut calls = 0;
        reading.objects = Objects::scan(100_000, |i| {
            calls += 1;
            Some(Child::Image(Image {
                id: vec![i as i32],
                span: 0..0,
            }))
        });
        assert_eq!(calls, 32);
        assert_eq!(card(&reading)["inline_object_count"], 32);
        assert_eq!(card(&reading)["inline_objects_complete"], false);
        assert!(Fingerprint::of(&reading).is_err());
        reading.objects = Objects::scan(3, |i| match i {
            0 => None,
            1 => Some(Child::UnverifiedImage),
            _ => Some(Child::Other),
        });
        assert_eq!(card(&reading)["inline_object_hint"], true);
        assert_eq!(card(&reading)["text"], "body");
        assert_eq!(card(&reading)["inline_objects_complete"], false);
        reading.document = Some(BSTR::from("z".repeat(MAX_TEXT_UNITS + 1).as_str()));
        assert!(Fingerprint::of(&reading).is_err());
        assert_eq!(card(&reading)["truncated"], true);
    }
}
