//! The event feed (CatalogFeedTest.java, same scenarios) on the golden snapshots: versions,
//! batches and swaps, parked inventories, tombstones, shards, rejected records, labels; and a
//! catalog built by the feed searches exactly like the golden catalog.

use std::fs;
use std::sync::Arc;

use zcbe::catalog::Labels;
use zcbe::feed::{DestinationFilter, Feed, FeedStats};
use zcbe::{codec, golden, search, Catalog, CatalogRef, SearchResult};

/// Golden snapshot files in catalog order: (hotel id, destination, bytes).
fn golden_snapshots() -> Vec<(i32, i32, Vec<u8>)> {
    let dir = golden::dir().join("catalog");
    let index = fs::read_to_string(dir.join("index.csv")).expect("golden data: see ports/README.md");
    index.lines().skip(1).map(|line| {
        let f: Vec<&str> = line.split(',').collect();
        (f[1].parse().unwrap(), f[2].parse().unwrap(), fs::read(dir.join(f[3])).unwrap())
    }).collect()
}

/// The snapshot re-stamped with `version` (and moved to `destination` if given): `ZCBS` i32 format,
/// i64 hotelVersion, then hotel id and destination id.
fn stamped(bytes: &[u8], version: i64, destination: Option<i32>) -> Vec<u8> {
    let mut b = bytes.to_vec();
    b[8..16].copy_from_slice(&version.to_le_bytes());
    if let Some(d) = destination {
        b[20..24].copy_from_slice(&d.to_le_bytes());
    }
    b
}

/// A `ZCBI` inventory of the snapshot with every allotment set to `units`.
fn inventory(snapshot: &[u8], version: i64, units: i16) -> Vec<u8> {
    let h = codec::decode(snapshot).unwrap().snapshot;
    let mut v = Vec::new();
    v.extend_from_slice(b"ZCBI");
    v.extend_from_slice(&codec::FORMAT_VERSION.to_le_bytes());
    v.extend_from_slice(&h.hotel_id.to_le_bytes());
    v.extend_from_slice(&version.to_le_bytes());
    v.extend_from_slice(&(h.allotment.len() as i32).to_le_bytes());
    h.allotment.iter().for_each(|_| v.extend_from_slice(&units.to_le_bytes()));
    v.extend_from_slice(&(h.bits.len() as i32).to_le_bytes());
    h.bits.iter().for_each(|b| v.extend_from_slice(&b.to_le_bytes()));
    v
}

fn labels(name: &str) -> Option<Arc<Labels>> {
    Some(Arc::new(Labels::new(name, 4, &["Flexible", "Non refundable"])))
}

fn fed(destinations: DestinationFilter) -> (Arc<CatalogRef>, Feed) {
    let catalog = Arc::new(CatalogRef::new(Catalog::empty()));
    let feed = Feed::new(catalog.clone(), destinations);
    (catalog, feed)
}

fn get(c: &std::sync::atomic::AtomicU64) -> u64 {
    FeedStats::get(c)
}

/// The first 7 golden hotels: 0-9 are destination 0, so take 5 of destination 0 and 2 of destination 1.
fn seven() -> Vec<(i32, i32, Vec<u8>)> {
    let all = golden_snapshots();
    let mut out: Vec<_> = all.iter().filter(|h| h.1 == 0).take(5).cloned().collect();
    out.extend(all.iter().filter(|h| h.1 == 1).take(2).cloned());
    out
}

#[test]
fn snapshots_replace_only_when_newer_and_batches_swap_once() {
    let hotels = seven();
    let (catalog, mut feed) = fed(DestinationFilter::all());
    let empty = catalog.load_full();
    for (id, _, bytes) in &hotels {
        feed.snapshot(&stamped(bytes, 3, None), labels(&format!("Hotel Test {id}")), 0);
    }
    assert!(Arc::ptr_eq(&empty, &catalog.load_full()), "nothing visible before the flush");
    assert_eq!(feed.flush(false), 7);
    let c1 = catalog.load_full();
    assert_eq!((c1.size(), c1.hotels_in(0), c1.hotels_in(1)), (7, 5, 2));
    let (id5, _, bytes5) = &hotels[5];
    let i = c1.index_of(*id5).unwrap();
    assert_eq!(&*c1.labels[i].as_ref().unwrap().name, format!("\"Hotel Test {id5}\"").as_bytes());

    feed.snapshot(&stamped(bytes5, 2, None), None, 0);
    assert_eq!(get(&feed.stats.stale), 1);
    assert_eq!(feed.flush(true), 0);
    assert!(Arc::ptr_eq(&c1, &catalog.load_full()));

    feed.snapshot(&stamped(bytes5, 4, None), None, zcbe::feed::now_micros() - 1000);
    assert_eq!(feed.flush(true), 1);
    let c2 = catalog.load_full();
    assert_eq!(c2.versions[c2.index_of(*id5).unwrap()], 4);
    assert!(c2.labels[c2.index_of(*id5).unwrap()].is_some(), "a snapshot without labels keeps the hotel's labels");
    let v = feed.stats.visibility();
    assert_eq!(v[0], 1);
    assert!(v[1] >= 1000, "latency measured from the creation stamp: {}", v[1]);
}

#[test]
fn inventory_arriving_before_its_snapshot_waits_for_it() {
    let hotels = seven();
    let (_, _, v1) = &hotels[1];
    let id = hotels[1].0;
    let (catalog, mut feed) = fed(DestinationFilter::all());
    feed.snapshot(&stamped(v1, 1, None), labels("Labelled"), 0);
    feed.flush(false);

    // the contract changes (v2), then a booking (v3, computed on v2) overtakes it on the wire
    feed.inventory(&inventory(v1, 3, 0), 2, 0);
    feed.flush(true);
    let c = catalog.load_full();
    assert_eq!(c.versions[c.index_of(id).unwrap()], 1, "not applied on the old contract");
    assert_eq!(feed.parked_count(), 1);

    feed.snapshot(&stamped(v1, 2, None), None, 0);
    feed.flush(true);
    let c = catalog.load_full();
    let i = c.index_of(id).unwrap();
    assert_eq!(c.versions[i], 3);
    assert!(c.hotels[i].allotment.iter().all(|&a| a == 0), "contract v2 + inventory v3");
    assert!(c.labels[i].is_some(), "an inventory keeps the labels");
    assert_eq!(feed.parked_count(), 0);

    // an inventory computed on an older snapshot is obsolete
    feed.inventory(&inventory(v1, 4, 1), 1, 0);
    assert_eq!(feed.flush(true), 0);
    // a newer inventory on the current snapshot applies
    feed.inventory(&inventory(v1, 5, 2), 2, 0);
    assert_eq!(feed.flush(true), 1);
    let c = catalog.load_full();
    assert!(c.hotels[c.index_of(id).unwrap()].allotment.iter().all(|&a| a == 2));
    assert_eq!(get(&feed.stats.inventories), 2);

    feed.snapshot(&[1, 2, 3], None, 0);
    feed.inventory(&[1, 2, 3], 0, 0);
    assert_eq!(get(&feed.stats.rejected), 2);
}

#[test]
fn records_of_the_v2_wire_format_are_rejected() {
    let hotels = seven();
    let (catalog, mut feed) = fed(DestinationFilter::all());
    let mut v1 = stamped(&hotels[0].2, 1, None);
    v1[4] = 1; // format 1 = model v2
    feed.snapshot(&v1, None, 0);
    let mut inv = inventory(&hotels[0].2, 2, 0);
    inv[4] = 1;
    feed.inventory(&inv, 1, 0);
    let mut trailing = stamped(&hotels[0].2, 1, None);
    trailing.push(0);
    feed.snapshot(&trailing, None, 0);
    assert_eq!(feed.flush(false), 0);
    assert_eq!(get(&feed.stats.rejected), 3);
    assert_eq!(catalog.load().size(), 0);
}

#[test]
fn tombstone_before_the_new_snapshot_removes_the_hotel_until_it_arrives() {
    let hotels = seven();
    let (catalog, mut feed) = fed(DestinationFilter::all());
    for (id, _, bytes) in &hotels {
        feed.snapshot(&stamped(bytes, 3, None), labels(&format!("Hotel Test {id}")), 0);
    }
    feed.flush(false);
    let (id1, _, b1) = &hotels[1];
    // hotel 1 moves from destination 0 to 1: tombstone at 4 in the old partition, snapshot at 5 in the new one
    feed.tombstone(*id1, 4);
    assert_eq!(feed.flush(true), 1);
    let c = catalog.load_full();
    assert!(c.index_of(*id1).is_none(), "removed");
    assert_eq!((c.hotels_in(0), c.size()), (4, 6));
    let id5 = hotels[5].0;
    assert_eq!(&*c.labels[c.index_of(id5).unwrap()].as_ref().unwrap().name, format!("\"Hotel Test {id5}\"").as_bytes(),
               "labels follow the new indexes");
    // late events older than the tombstone are stale, not parked
    feed.inventory(&inventory(b1, 4, 0), 3, 0);
    feed.snapshot(&stamped(b1, 3, None), None, 0);
    assert_eq!(feed.parked_count(), 0);
    assert_eq!(feed.flush(true), 0);

    feed.snapshot(&stamped(b1, 5, Some(1)), labels("Hotel Moved"), 0);
    assert_eq!(feed.flush(true), 1);
    let c = catalog.load_full();
    let i = c.index_of(*id1).unwrap();
    assert_eq!((c.hotels_in(1), c.hotels[i].destination_id), (3, 1));
    assert_eq!(&*c.labels[i].as_ref().unwrap().name, b"\"Hotel Moved\"");
    assert_eq!((get(&feed.stats.tombstones), get(&feed.stats.removed)), (1, 1));
}

#[test]
fn tombstone_after_the_new_snapshot_is_ignored() {
    let hotels = seven();
    let (catalog, mut feed) = fed(DestinationFilter::all());
    for (_, _, bytes) in &hotels {
        feed.snapshot(&stamped(bytes, 3, None), None, 0);
    }
    feed.flush(false);
    let (id1, _, b1) = &hotels[1];
    feed.snapshot(&stamped(b1, 5, Some(1)), None, 0); // the new partition came first
    feed.tombstone(*id1, 4);
    feed.flush(true);
    let c = catalog.load_full();
    assert_eq!((c.size(), c.hotels[c.index_of(*id1).unwrap()].destination_id), (7, 1));
    assert_eq!(get(&feed.stats.removed), 0);
    // in the same batch, either order: a tombstone then a newer snapshot keeps the hotel
    let (id2, _, b2) = &hotels[2];
    feed.tombstone(*id2, 6);
    feed.snapshot(&stamped(b2, 7, Some(1)), None, 0);
    feed.flush(true);
    let c = catalog.load_full();
    assert_eq!((c.size(), c.versions[c.index_of(*id2).unwrap()]), (7, 7));
    // a tombstone of a hotel the node never had, or without a version header (i64::MAX)
    feed.tombstone(99_999, 1);
    assert_eq!(feed.flush(true), 0);
    let id6 = hotels[6].0;
    feed.tombstone(id6, i64::MAX);
    assert_eq!(feed.flush(true), 1);
    assert!(catalog.load().index_of(id6).is_none());
}

#[test]
fn a_shard_drops_a_hotel_that_moves_to_a_foreign_destination() {
    let hotels = seven();
    let (catalog, mut feed) = fed(DestinationFilter::parse("0").unwrap());
    for (_, _, bytes) in &hotels {
        feed.snapshot(&stamped(bytes, 3, None), None, 0);
    }
    feed.flush(false);
    assert_eq!(catalog.load().size(), 5);
    assert_eq!(get(&feed.stats.filtered), 2);
    let (id2, _, b2) = &hotels[2];
    // an old snapshot of the hotel in the foreign destination: stale, the hotel stays
    feed.snapshot(&stamped(b2, 2, Some(1)), None, 0);
    assert_eq!(feed.flush(true), 0);
    // its newer snapshot names destination 1, not served here: removed
    feed.snapshot(&stamped(b2, 4, Some(1)), None, 0);
    assert_eq!(feed.flush(true), 1);
    assert!(catalog.load().index_of(*id2).is_none());
    assert_eq!(catalog.load().hotels_in(0), 4);
    feed.inventory(&inventory(b2, 5, 0), 4, 0);
    assert_eq!(feed.parked_count(), 0, "its inventories are dropped");
}

/// The whole golden catalog through the feed (in two batches, labels on half of it) searches
/// exactly like the golden catalog loaded from the files.
#[test]
fn a_fed_catalog_searches_like_the_golden_one() {
    let dir = golden::dir();
    let reference = golden::load_catalog(&dir).unwrap();
    let (catalog, mut feed) = fed(DestinationFilter::all());
    let hotels = golden_snapshots();
    let half = hotels.len() / 2;
    for (k, (id, _, bytes)) in hotels.iter().enumerate() {
        feed.snapshot(&stamped(bytes, 1, None), if k % 2 == 0 { labels(&format!("H{id}")) } else { None }, 0);
        if k == half {
            feed.flush(false);
        }
    }
    feed.flush(false);
    let cat = catalog.load_full();
    assert_eq!(cat.size(), reference.size());
    let mut requests = golden::load_requests(&dir).unwrap();
    let mut a = SearchResult::new(reference.max_hotels_per_destination());
    let mut b = SearchResult::new(cat.max_hotels_per_destination());
    let (mut ta, mut tb) = (String::new(), String::new());
    for (id, req) in requests.iter_mut().enumerate() {
        search(&reference, req, &mut a);
        ta.clear();
        golden::format_result(id, &a, &mut ta);
        search(&cat, req, &mut b);
        tb.clear();
        golden::format_result(id, &b, &mut tb);
        assert_eq!(ta, tb, "request {id}");
    }
}
