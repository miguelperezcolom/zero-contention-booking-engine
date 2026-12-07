//! Binary wire format (SnapshotCodec.java). Little-endian, length-prefixed arrays, fields in the
//! declaration order of the snapshot:
//!
//! ```text
//!   snapshot  := "ZCBS" i32 version i64 hotelVersion fields...
//!   inventory := "ZCBI" i32 version i32 hotelId i64 hotelVersion short[] allotment long[] bits
//!   array     := i32 length, elements
//! ```
//! (The Java javadoc says `u16 version`; the code writes a 4-byte int, which is what is read here.)

use std::fmt;
use std::sync::Arc;

use crate::snapshot::HotelSnapshot;

pub const FORMAT_VERSION: i32 = 2;
const SNAPSHOT_MAGIC: i32 = 0x5342_435A; // "ZCBS" little-endian
const INVENTORY_MAGIC: i32 = 0x4942_435A; // "ZCBI"

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DecodeError {
    BadMagic,
    UnsupportedVersion(i32),
    Truncated,
    CorruptLength(i32),
    InventoryMismatch,
    TrailingBytes,
    NegativeAllotment,
    /// A check of [`HotelSnapshot::validate`] failed (Java: "corrupt snapshot of hotel N: <check>").
    Corrupt(&'static str),
}

impl fmt::Display for DecodeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DecodeError::BadMagic => write!(f, "not a ZCBE snapshot/inventory"),
            DecodeError::UnsupportedVersion(v) => write!(f, "unsupported format {v}"),
            DecodeError::Truncated => write!(f, "truncated input"),
            DecodeError::CorruptLength(n) => write!(f, "corrupt array length {n}"),
            DecodeError::InventoryMismatch => write!(f, "inventory does not match the hotel"),
            DecodeError::TrailingBytes => write!(f, "trailing bytes"),
            DecodeError::NegativeAllotment => write!(f, "negative allotment"),
            DecodeError::Corrupt(what) => write!(f, "corrupt snapshot: {what}"),
        }
    }
}

impl std::error::Error for DecodeError {}

pub type Result<T> = std::result::Result<T, DecodeError>;

/// Little-endian reader over a byte slice.
pub struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub fn new(buf: &'a [u8]) -> Self {
        Reader { buf, pos: 0 }
    }

    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        let end = self.pos.checked_add(n).ok_or(DecodeError::Truncated)?;
        let s = self.buf.get(self.pos..end).ok_or(DecodeError::Truncated)?;
        self.pos = end;
        Ok(s)
    }

    /// Decoding is strict, as in Java (`In.requireEnd`): nothing may follow the last field.
    pub fn require_end(&self) -> Result<()> {
        if self.pos == self.buf.len() { Ok(()) } else { Err(DecodeError::TrailingBytes) }
    }

    pub fn int(&mut self) -> Result<i32> {
        Ok(i32::from_le_bytes(self.take(4)?.try_into().unwrap()))
    }

    pub fn long(&mut self) -> Result<i64> {
        Ok(i64::from_le_bytes(self.take(8)?.try_into().unwrap()))
    }

    /// Array length, checked against the bytes left (stricter than Java, which checks elements).
    fn length(&mut self, elem: usize) -> Result<usize> {
        let n = self.int()?;
        if n < 0 || (n as usize).saturating_mul(elem) > self.buf.len() - self.pos {
            return Err(DecodeError::CorruptLength(n));
        }
        Ok(n as usize)
    }

    pub fn string(&mut self) -> Result<String> {
        let n = self.length(1)?;
        // lossy, as Java's new String(bytes, UTF_8): a bad currency code is not a reason to drop the hotel
        Ok(String::from_utf8_lossy(self.take(n)?).into_owned())
    }

    pub fn bytes(&mut self) -> Result<Arc<[i8]>> {
        let n = self.length(1)?;
        Ok(self.take(n)?.iter().map(|&b| b as i8).collect())
    }

    pub fn booleans(&mut self) -> Result<Arc<[bool]>> {
        let n = self.length(1)?;
        Ok(self.take(n)?.iter().map(|&b| b != 0).collect())
    }

    pub fn shorts(&mut self) -> Result<Arc<[i16]>> {
        let n = self.length(2)?;
        Ok(self.take(2 * n)?.chunks_exact(2).map(|c| i16::from_le_bytes([c[0], c[1]])).collect())
    }

    pub fn ints(&mut self) -> Result<Arc<[i32]>> {
        let n = self.length(4)?;
        Ok(self.take(4 * n)?.chunks_exact(4).map(|c| i32::from_le_bytes(c.try_into().unwrap())).collect())
    }

    pub fn longs(&mut self) -> Result<Arc<[i64]>> {
        let n = self.length(8)?;
        Ok(self.take(8 * n)?.chunks_exact(8).map(|c| i64::from_le_bytes(c.try_into().unwrap())).collect())
    }
}

/// A decoded snapshot and the version of the hotel it represents.
pub struct Decoded {
    pub snapshot: HotelSnapshot,
    pub hotel_version: i64,
}

pub fn decode(bytes: &[u8]) -> Result<Decoded> {
    let mut r = Reader::new(bytes);
    if r.int()? != SNAPSHOT_MAGIC {
        return Err(DecodeError::BadMagic);
    }
    let version = r.int()?;
    if version != FORMAT_VERSION {
        return Err(DecodeError::UnsupportedVersion(version));
    }
    let hotel_version = r.long()?;
    let snapshot = HotelSnapshot::read(&mut r)?;
    r.require_end()?;
    snapshot.validate()?;
    Ok(Decoded { snapshot, hotel_version })
}

/// Inventory of a hotel, applied to its current snapshot with [`HotelSnapshot::with_inventory`].
pub struct Inventory {
    pub hotel_id: i32,
    pub hotel_version: i64,
    pub allotment: Arc<[i16]>,
    pub bits: Arc<[i64]>,
}

pub fn decode_inventory(bytes: &[u8]) -> Result<Inventory> {
    let mut r = Reader::new(bytes);
    if r.int()? != INVENTORY_MAGIC {
        return Err(DecodeError::BadMagic);
    }
    let version = r.int()?;
    if version != FORMAT_VERSION {
        return Err(DecodeError::UnsupportedVersion(version));
    }
    let hotel_id = r.int()?;
    let hotel_version = r.long()?;
    let allotment = r.shorts()?;
    let bits = r.longs()?;
    r.require_end()?;
    if allotment.iter().any(|&a| a < 0) {
        return Err(DecodeError::NegativeAllotment);
    }
    Ok(Inventory { hotel_id, hotel_version, allotment, bits })
}

// ------------------------------------------------------------------ bundle (Rust port only)

const BUNDLE_MAGIC: i32 = 0x4242_435A; // "ZCBB"

/// Several snapshots in one file, for the browser demo (one download, compresses well):
/// `"ZCBB" i32 version i32 count, count × (i32 length, ZCBS bytes)`, in catalog order.
pub fn encode_bundle(snapshots: &[Vec<u8>]) -> Vec<u8> {
    let mut out = Vec::with_capacity(12 + snapshots.iter().map(|s| s.len() + 4).sum::<usize>());
    out.extend_from_slice(&BUNDLE_MAGIC.to_le_bytes());
    out.extend_from_slice(&FORMAT_VERSION.to_le_bytes());
    out.extend_from_slice(&(snapshots.len() as i32).to_le_bytes());
    for s in snapshots {
        out.extend_from_slice(&(s.len() as i32).to_le_bytes());
        out.extend_from_slice(s);
    }
    out
}

/// Decodes a bundle into its snapshots, in order.
pub fn decode_bundle(bytes: &[u8]) -> Result<Vec<HotelSnapshot>> {
    let mut r = Reader::new(bytes);
    if r.int()? != BUNDLE_MAGIC {
        return Err(DecodeError::BadMagic);
    }
    let version = r.int()?;
    if version != FORMAT_VERSION {
        return Err(DecodeError::UnsupportedVersion(version));
    }
    let count = r.length(4)?;
    let mut hotels = Vec::with_capacity(count);
    for _ in 0..count {
        let n = r.length(1)?;
        hotels.push(decode(r.take(n)?)?.snapshot);
    }
    Ok(hotels)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn inventory_bytes(hotel: i32, allotment: &[i16], bits: &[i64]) -> Vec<u8> {
        let mut v = Vec::new();
        v.extend_from_slice(&INVENTORY_MAGIC.to_le_bytes());
        v.extend_from_slice(&FORMAT_VERSION.to_le_bytes());
        v.extend_from_slice(&hotel.to_le_bytes());
        v.extend_from_slice(&7i64.to_le_bytes());
        v.extend_from_slice(&(allotment.len() as i32).to_le_bytes());
        allotment.iter().for_each(|a| v.extend_from_slice(&a.to_le_bytes()));
        v.extend_from_slice(&(bits.len() as i32).to_le_bytes());
        bits.iter().for_each(|b| v.extend_from_slice(&b.to_le_bytes()));
        v
    }

    #[test]
    fn inventory_round_trip() {
        let bytes = inventory_bytes(42, &[3, 0, 5], &[-1, 9]);
        let inv = decode_inventory(&bytes).unwrap();
        assert_eq!(inv.hotel_id, 42);
        assert_eq!(inv.hotel_version, 7);
        assert_eq!(&*inv.allotment, &[3, 0, 5]);
        assert_eq!(&*inv.bits, &[-1, 9]);
    }

    #[test]
    fn rejects_corrupt_input() {
        let bytes = inventory_bytes(42, &[3, 4], &[1]);
        assert_eq!(decode_inventory(&bytes[..bytes.len() - 1]).err(), Some(DecodeError::CorruptLength(1)));
        assert_eq!(decode_inventory(b"ZCBS\x01\0\0\0").err(), Some(DecodeError::BadMagic));
        assert_eq!(decode(b"ZCB").err(), Some(DecodeError::Truncated));
        let mut trailing = inventory_bytes(42, &[3], &[1]);
        trailing.push(0);
        assert_eq!(decode_inventory(&trailing).err(), Some(DecodeError::TrailingBytes));
        assert_eq!(decode_inventory(&inventory_bytes(42, &[3, -1], &[1])).err(), Some(DecodeError::NegativeAllotment));
        // a record of the model v2 wire format (format 1) is refused, as SnapshotCodec does
        let mut v1 = inventory_bytes(42, &[3], &[1]);
        v1[4..8].copy_from_slice(&1i32.to_le_bytes());
        assert_eq!(decode_inventory(&v1).err(), Some(DecodeError::UnsupportedVersion(1)));
    }
}
