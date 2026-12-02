use windows::Win32::System::SystemInformation::{GetSystemFirmwareTable, RSMB};

pub(crate) fn detect() -> Option<&'static str> {
    let size = unsafe { GetSystemFirmwareTable(RSMB, 0, None) } as usize;
    if !(8..=1024 * 1024).contains(&size) {
        return None;
    }
    let mut raw = vec![0; size];
    if unsafe { GetSystemFirmwareTable(RSMB, 0, Some(&mut raw)) } as usize != size {
        return None;
    }
    let length = u32::from_le_bytes(raw[4..8].try_into().ok()?) as usize;
    from_smbios(raw[8..].get(..length)?)
}

fn from_smbios(mut table: &[u8]) -> Option<&'static str> {
    while table.len() >= 4 {
        let (kind, length) = (table[0], usize::from(table[1]));
        if length < 4 || length > table.len() || kind == 127 {
            return None;
        }
        let strings = &table[length..];
        let end = strings.windows(2).position(|pair| pair == [0, 0])?;
        // Type 3 is System Enclosure. The high bit indicates a chassis lock.
        if kind == 3 && length >= 6 {
            match table[5] & 0x7f {
                3..=7 | 13 | 15..=17 | 23 | 24 | 34..=36 => return Some("desktop"),
                8..=10 | 14 | 31 | 32 => return Some("laptop"),
                11 | 30 => return Some("tablet"),
                _ => {}
            }
        }
        table = &strings[end + 2..];
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_enclosure_after_a_string_table() {
        let mut table = [0, 4, 0, 0, b'A', 0, 0, 3, 6, 0, 0, 0, 0, 0, 0];
        for (chassis, expected) in [
            (0x89, Some("laptop")),
            (6, Some("desktop")),
            (30, Some("tablet")),
            (2, None),
        ] {
            table[12] = chassis;
            assert_eq!(from_smbios(&table), expected);
        }
        assert_eq!(from_smbios(&table[..12]), None);
        assert_eq!(from_smbios(&[0, 3, 0, 0]), None);
    }
}
