//! Snapshot validation (Java HotelSnapshot.validate): every golden snapshot passes, and a corrupt
//! one is rejected at decode time with the name of the failing check, instead of panicking inside a
//! search. Random corruptions are compared with Java by ports/rust/validate-parity.py.

use std::fs;
use std::sync::Arc;

use zcbe::codec::{self, DecodeError};
use zcbe::{golden, HotelSnapshot};

fn golden_files() -> Vec<Vec<u8>> {
    let dir = golden::dir().join("catalog");
    let index = fs::read_to_string(dir.join("index.csv")).expect("golden data: see ports/README.md");
    index.lines().skip(1).map(|line| fs::read(dir.join(line.split(',').nth(3).unwrap())).unwrap()).collect()
}

/// A golden snapshot with plans, offers, packages, cancellation rules and more than one line.
fn rich() -> HotelSnapshot {
    golden_files()
        .iter()
        .map(|b| codec::decode(b).unwrap().snapshot)
        .find(|h| h.plans > 1 && h.offers() > 0 && !h.pkg_plans.is_empty() && !h.cx_from.is_empty() && h.lines > h.rooms)
        .expect("a rich golden hotel")
}

fn corrupt(h: &HotelSnapshot) -> Option<&'static str> {
    match h.validate() {
        Ok(()) => None,
        Err(DecodeError::Corrupt(what)) => Some(what),
        Err(e) => panic!("unexpected {e}"),
    }
}

fn with<T: Copy>(a: &Arc<[T]>, i: usize, v: T) -> Arc<[T]> {
    let mut c = a.to_vec();
    c[i] = v;
    c.into()
}

#[test]
fn every_golden_snapshot_is_valid() {
    let files = golden_files();
    assert!(files.len() > 100);
    for b in &files {
        let h = codec::decode(b).expect("golden snapshot decodes");
        assert_eq!(h.snapshot.validate(), Ok(()));
    }
}

#[test]
fn a_corrupt_snapshot_is_rejected_when_decoded() {
    let mut b = golden_files().swap_remove(0);
    b[20..24].copy_from_slice(&(1i32 << 20).to_le_bytes()); // destination id out of range
    assert_eq!(codec::decode(&b).err(), Some(DecodeError::Corrupt("destination id")));
    assert_eq!(DecodeError::Corrupt("destination id").to_string(), "corrupt snapshot: destination id");
}

#[test]
fn each_check_names_what_is_wrong() {
    let h = rich();
    assert_eq!(corrupt(&h), None);
    let rd = (h.rooms * h.days) as usize;

    let mut x = h.clone();
    x.cal = with(&h.cal, 2 * rd, 9999); // tariff index of plan 1, room 0, day 0
    assert_eq!(corrupt(&x), Some("cal index"));

    let mut x = h.clone();
    x.cal = with(&h.cal, 1, h.restriction_sets as i16); // restriction set index
    assert_eq!(corrupt(&x), Some("cal index"));

    let mut x = h.clone();
    x.cal = h.cal[..h.cal.len() - 2].into();
    assert_eq!(corrupt(&x), Some("cal length"));

    let plan0 = h.plan_base as usize;
    let mut x = h.clone();
    x.hdr = with(&h.hdr, plan0 + zcbe::snapshot::PL_SLOTS, 99);
    assert_eq!(corrupt(&x), Some("plan mode"));

    let mut x = h.clone();
    x.hdr = with(&h.hdr, plan0 + zcbe::snapshot::PL_TARIFFS, i32::MAX - 1); // tariffs past the end of hdr
    assert_eq!(corrupt(&x), Some("plan tariffs"));

    let mut x = h.clone();
    x.hdr = with(&h.hdr, plan0 + zcbe::snapshot::PL_BLOCK_MIN, -5);
    assert_eq!(corrupt(&x), Some("plan bounds"));

    let mut x = h.clone();
    x.hdr = with(&h.hdr, zcbe::snapshot::RM_MAX_ADULTS, 0);
    assert_eq!(corrupt(&x), Some("room adults"));

    let mut x = h.clone();
    x.days = h.days + 1;
    assert!(corrupt(&x).is_some()); // days no longer match the arrays

    let last = h.lines as usize - 1;
    let mut x = h.clone();
    x.line_fallback = with(&h.line_fallback, last, last as i16); // a line falling back to itself
    assert_eq!(corrupt(&x), Some("line"));

    let mut x = h.clone();
    x.line_room = with(&h.line_room, 0, 1); // house line 0 must be room 0
    assert_eq!(corrupt(&x), Some(if h.rooms > 1 { "house line" } else { "line" }));

    let mut x = h.clone();
    x.pool_room_start = with(&h.pool_room_start, 0, 1);
    assert_eq!(corrupt(&x), Some("pool index"));

    // a middle entry past the lines (the last one right): rejected before line_order is read there
    let mut x = h.clone();
    x.pool_room_start = with(&h.pool_room_start, 1, h.lines + 5);
    assert_eq!(corrupt(&x), Some("pool index order"));

    let mut x = h.clone();
    x.use_masks = with(&h.use_masks, 0, 1);
    assert_eq!(corrupt(&x), Some("pool arrays"));

    let mut x = h.clone();
    x.off_group = with(&h.off_group, 0, h.offers() as i16);
    assert_eq!(corrupt(&x), Some("offer conditions"));

    let mut x = h.clone();
    x.off_effect = with(&h.off_effect, 0, 4); // ROOM_UPGRADE
    x.off_target = with(&h.off_target, 0, h.rooms as i8);
    assert_eq!(corrupt(&x), Some("offer upgrade room"));

    let mut x = h.clone();
    x.off_effect = with(&h.off_effect, 0, 1); // FREE_NIGHTS
    x.off_stay = with(&h.off_stay, 0, 0);
    assert_eq!(corrupt(&x), Some("offer free nights"));

    let mut x = h.clone();
    x.off_markets = h.off_markets[1..].into();
    assert_eq!(corrupt(&x), Some("offers v3"));

    let mut x = h.clone();
    x.pkg_rhythm = with(&h.pkg_rhythm, 0, 4);
    assert_eq!(corrupt(&x), Some("package value"));

    let mut x = h.clone();
    x.cx_type = with(&h.cx_type, 0, 3);
    assert_eq!(corrupt(&x), Some("penalty type"));

    let mut x = h.clone();
    let p = h.plans as usize;
    x.cx_plan_start = with(&h.cx_plan_start, p, h.cx_from.len() as i32 + 1);
    assert_eq!(corrupt(&x), Some("cancellation index"));

    let mut x = h.clone();
    x.tax_min_age = 19;
    assert_eq!(corrupt(&x), Some("tourist tax"));
}
