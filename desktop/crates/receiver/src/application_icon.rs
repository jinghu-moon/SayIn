//! Local executable resources only. Call on a background worker, never in render.
use std::path::Path;

pub const ICON_EDGE: u32 = 48;
pub const MAX_ICON_BYTES: usize = 4096;

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct ApplicationDisplay {
    pub name: String,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        with = "encoded_icon"
    )]
    pub icon_webp: Option<Vec<u8>>,
}

impl ApplicationDisplay {
    pub(crate) fn capture_name(path: &Path) -> Option<String> {
        let name = crate::application_name::display_name(path).or_else(|| {
            path.file_stem()?
                .to_str()
                .filter(|s| !s.is_empty())
                .map(str::to_owned)
        })?;
        Self::valid_name(&name).then_some(name)
    }

    pub fn capture(path: &Path) -> Option<Self> {
        let display = Self {
            name: Self::capture_name(path)?,
            icon_webp: webp(path),
        };
        display.valid().then_some(display)
    }

    fn valid_name(name: &str) -> bool {
        !name.trim().is_empty() && name.chars().count() <= 96 && !name.chars().any(char::is_control)
    }

    pub fn valid(&self) -> bool {
        Self::valid_name(&self.name)
            && self.icon_webp.as_ref().is_none_or(|bytes| {
                bytes.len() <= MAX_ICON_BYTES
                    && image::ImageReader::new(std::io::Cursor::new(bytes))
                        .with_guessed_format()
                        .ok()
                        .filter(|r| r.format() == Some(image::ImageFormat::WebP))
                        .and_then(|r| r.into_dimensions().ok())
                        == Some((ICON_EDGE, ICON_EDGE))
            })
    }
}

mod encoded_icon {
    use base64::{Engine as _, engine::general_purpose::STANDARD};
    use serde::{Deserialize, Deserializer, Serializer};

    pub fn serialize<S: Serializer>(
        value: &Option<Vec<u8>>,
        serializer: S,
    ) -> Result<S::Ok, S::Error> {
        serializer.serialize_some(&STANDARD.encode(value.as_ref().expect("skip none")))
    }
    pub fn deserialize<'de, D: Deserializer<'de>>(
        deserializer: D,
    ) -> Result<Option<Vec<u8>>, D::Error> {
        let value = Option::<String>::deserialize(deserializer)?;
        value
            .map(|s| {
                if s.len() > 5464 {
                    return Err(serde::de::Error::custom("ICON_LIMIT"));
                }
                let bytes = STANDARD.decode(&s).map_err(serde::de::Error::custom)?;
                if STANDARD.encode(&bytes) != s {
                    return Err(serde::de::Error::custom("ICON_ENCODING"));
                }
                Ok(bytes)
            })
            .transpose()
    }
}

pub fn webp(path: &Path) -> Option<Vec<u8>> {
    if !path.is_absolute() || path.to_string_lossy().starts_with(r"\\") {
        return None;
    }
    extract(path)
}

#[cfg(windows)]
fn extract(path: &Path) -> Option<Vec<u8>> {
    let icon = win_icon_extractor::extract_icon_best(path, ICON_EDGE).ok()?;
    if (icon.width, icon.height) != (ICON_EDGE, ICON_EDGE) {
        return None;
    }
    encode_icon(&icon.rgba)
}

#[cfg(any(windows, test))]
fn encode_icon(rgba: &[u8]) -> Option<Vec<u8>> {
    let encode = |pixels: &[u8]| {
        let mut bytes = Vec::new();
        image::codecs::webp::WebPEncoder::new_lossless(&mut bytes)
            .encode(
                pixels,
                ICON_EDGE,
                ICON_EDGE,
                image::ExtendedColorType::Rgba8,
            )
            .ok()?;
        (bytes.len() <= MAX_ICON_BYTES).then_some(bytes)
    };
    if let Some(original) = encode(rgba) {
        return Some(original);
    }
    // Gradient-heavy icons can exceed the wire budget. Round RGB only,
    // always from the original, preserving every alpha value and both endpoints.
    let mut reduced = rgba.to_vec();
    for levels in [127_u32, 63, 31] {
        for (src, dst) in rgba
            .as_chunks::<4>()
            .0
            .iter()
            .zip(reduced.as_chunks_mut::<4>().0)
        {
            for channel in 0..3 {
                let step = (u32::from(src[channel]) * levels + 127) / 255;
                dst[channel] = ((step * 255 + levels / 2) / levels) as u8;
            }
        }
        if let Some(bytes) = encode(&reduced) {
            return Some(bytes);
        }
    }
    None
}

#[cfg(not(windows))]
fn extract(_: &Path) -> Option<Vec<u8>> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn large_icons_preserve_alpha_and_bound_rgb_error_or_are_omitted() {
        let mut seed = 1_u32;
        let mut noise = || {
            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            (seed >> 24) as u8
        };
        let mut pixels = vec![0_u8; (ICON_EDGE * ICON_EDGE * 4) as usize];
        for (i, pixel) in pixels.as_chunks_mut::<4>().0.iter_mut().enumerate() {
            for channel in &mut pixel[..3] {
                *channel = 120 + noise() % 32;
            }
            pixel[3] = [0, 128, 255][i / (ICON_EDGE as usize * 16)];
        }
        let mut original = Vec::new();
        image::codecs::webp::WebPEncoder::new_lossless(&mut original)
            .encode(
                &pixels,
                ICON_EDGE,
                ICON_EDGE,
                image::ExtendedColorType::Rgba8,
            )
            .unwrap();
        assert!(original.len() > MAX_ICON_BYTES);
        let icon = encode_icon(&pixels).unwrap();
        assert!(icon.len() <= MAX_ICON_BYTES);
        let decoded = image::load_from_memory(&icon).unwrap().into_rgba8();
        assert_eq!(decoded.dimensions(), (ICON_EDGE, ICON_EDGE));
        for (i, (&a, &b)) in pixels.iter().zip(decoded.as_raw()).enumerate() {
            assert!(a.abs_diff(b) <= if i % 4 == 3 { 0 } else { 4 });
        }
        pixels.fill_with(noise);
        assert!(encode_icon(&pixels).is_none());
    }

    #[test]
    fn invalid_display_metadata_cannot_enter_a_receipt() {
        for name in [String::new(), "x".repeat(97), "Editor\nspoof".into()] {
            assert!(
                !ApplicationDisplay {
                    name,
                    icon_webp: None
                }
                .valid()
            );
        }
        assert!(
            !ApplicationDisplay {
                name: "Editor".into(),
                icon_webp: Some(vec![0; MAX_ICON_BYTES + 1])
            }
            .valid()
        );
        assert!(
            !ApplicationDisplay {
                name: "Editor".into(),
                icon_webp: Some(vec![0; 64])
            }
            .valid()
        );
        let display = ApplicationDisplay {
            name: "😀".repeat(96),
            icon_webp: None,
        };
        assert!(display.valid());
        assert_eq!(
            serde_json::from_slice::<ApplicationDisplay>(&serde_json::to_vec(&display).unwrap())
                .unwrap(),
            display
        );
    }
    #[test]
    fn refuses_nonlocal_paths() {
        assert!(webp(Path::new("app.exe")).is_none());
        assert!(webp(Path::new(r"\\server\share\app.exe")).is_none());
    }
    #[test]
    fn legacy_png_history_keeps_the_application_name() {
        let display: ApplicationDisplay =
            serde_json::from_str(r#"{"name":"Original editor","icon_png":"legacy-icon"}"#).unwrap();
        assert_eq!(display.name, "Original editor");
        assert!(display.icon_webp.is_none());
        assert!(display.valid());
    }
    #[cfg(windows)]
    #[test]
    fn real_executable_icon_is_bounded_and_decodable_with_alpha() {
        let path = std::env::var("WINDIR").unwrap() + r"\explorer.exe";
        let display = ApplicationDisplay::capture(Path::new(&path)).unwrap();
        assert!(display.valid());
        assert!(!display.name.is_empty() && !display.name.ends_with(".exe"));
        assert!(display.icon_webp.is_some());
        let encoded = serde_json::to_vec(&display).unwrap();
        assert_eq!(
            serde_json::from_slice::<ApplicationDisplay>(&encoded).unwrap(),
            display,
        );
        let bytes = webp(Path::new(&path)).unwrap();
        assert!(bytes.len() <= 4096);
        assert_eq!(
            image::guess_format(&bytes).unwrap(),
            image::ImageFormat::WebP
        );
        let image = image::load_from_memory(&bytes).unwrap().into_rgba8();
        assert_eq!(image.dimensions(), (ICON_EDGE, ICON_EDGE));
        assert!(image.pixels().any(|p| p.0[3] != 0));
        let original = win_icon_extractor::extract_icon_best(Path::new(&path), ICON_EDGE).unwrap();
        assert_eq!(image.as_raw(), &original.rgba);
        assert!(webp(Path::new(r"C:\missing-sayin-icon-test.exe")).is_none());
    }
}
