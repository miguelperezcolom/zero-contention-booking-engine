//! Immutable set of hotel snapshots plus the destination index (Catalog.java), and the single
//! mutable point of the read model (CatalogRef.java): an [`ArcSwap`] the search loads once.
//!
//! The event feed (`feed.rs`) builds the next catalog with [`Catalog::with_changes`] (one batch,
//! one copy) and [`CatalogRef::swap`]s it: readers keep the catalog they loaded, never block, never
//! see a partial one. The descriptive labels the write side sends with each snapshot (name, stars,
//! plan names) live in the catalog, by hotel index, so one load gives a search both the hotels and
//! their names (Java keeps them in a separate `StaticInfo` published before the catalog).

use std::collections::HashMap;
use std::sync::Arc;

use arc_swap::{ArcSwap, Guard};

use crate::snapshot::HotelSnapshot;

/// Descriptive data of one hotel as the write side sends it (headers of its snapshot), with the
/// strings pre-encoded as JSON (quotes included), so a response only copies bytes (StaticInfo.Labels).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Labels {
    pub name: Box<[u8]>,
    pub stars: i32,
    pub plans: Box<[Box<[u8]>]>,
}

impl Labels {
    pub fn new(name: &str, stars: i32, plans: &[&str]) -> Labels {
        Labels {
            name: json_string(name).into_boxed_slice(),
            stars,
            plans: plans.iter().map(|p| json_string(p).into_boxed_slice()).collect(),
        }
    }
}

/// A JSON string literal (quotes included) escaped like JsonWriter.string: `"` and `\` escaped,
/// control characters as `\u00XX`, everything else as UTF-8.
pub fn json_string(s: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(s.len() + 2);
    out.push(b'"');
    for c in s.chars() {
        match c {
            '"' | '\\' => {
                out.push(b'\\');
                out.push(c as u8);
            }
            c if (c as u32) < 0x20 => out.extend_from_slice(format!("\\u{:04x}", c as u32).as_bytes()),
            c => {
                let mut buf = [0u8; 4];
                out.extend_from_slice(c.encode_utf8(&mut buf).as_bytes());
            }
        }
    }
    out.push(b'"');
    out
}

/// One hotel of a feed batch: its snapshot at `version`, and its labels (`None`: keep the ones the
/// catalog holds for it).
#[derive(Clone)]
pub struct Update {
    pub snapshot: Arc<HotelSnapshot>,
    pub version: i64,
    pub labels: Option<Arc<Labels>>,
}

pub struct Catalog {
    pub hotels: Vec<Arc<HotelSnapshot>>,
    pub versions: Vec<i64>,
    /// Labels by hotel index (`None`: neutral placeholders, as Java's `Labels.placeholder`).
    pub labels: Vec<Option<Arc<Labels>>>,
    by_destination: Arc<Vec<Vec<u32>>>,
    sorted: Arc<Vec<(i32, u32)>>, // (hotel id, catalog index), ids ascending
    max_per_destination: usize,
}

impl Catalog {
    pub fn new(hotels: Vec<Arc<HotelSnapshot>>) -> Catalog {
        let versions = vec![0; hotels.len()];
        let labels = vec![None; hotels.len()];
        Catalog::build(hotels, versions, labels)
    }

    /// The empty catalog a node fed by events starts with.
    pub fn empty() -> Catalog {
        Catalog::new(Vec::new())
    }

    fn build(hotels: Vec<Arc<HotelSnapshot>>, versions: Vec<i64>, labels: Vec<Option<Arc<Labels>>>) -> Catalog {
        let max_dest = hotels.iter().map(|h| h.destination_id).max().unwrap_or(-1);
        let mut by_destination = vec![Vec::new(); (max_dest + 1) as usize];
        for (i, h) in hotels.iter().enumerate() {
            by_destination[h.destination_id as usize].push(i as u32);
        }
        let mut sorted: Vec<(i32, u32)> = hotels.iter().enumerate().map(|(i, h)| (h.hotel_id, i as u32)).collect();
        sorted.sort_unstable();
        let max_per_destination = by_destination.iter().map(Vec::len).max().unwrap_or(0);
        Catalog { hotels, versions, labels, by_destination: Arc::new(by_destination), sorted: Arc::new(sorted), max_per_destination }
    }

    /// Catalog with `snapshot` replacing (or adding) its hotel at `version`; `None` if the catalog
    /// already holds a newer or equal version (late or duplicated events are harmless).
    pub fn with_hotel(&self, snapshot: Arc<HotelSnapshot>, version: i64) -> Option<Catalog> {
        if self.index_of(snapshot.hotel_id).is_some_and(|i| self.versions[i] >= version) {
            return None;
        }
        Some(self.with_changes(&[Update { snapshot, version, labels: None }], &[]))
    }

    /// Batch update (Catalog.withHotels + Catalog.without): every update newer than what the
    /// catalog (or an earlier update of the batch) holds replaces its hotel in place, new hotels
    /// are appended in batch order, then the `removed` hotel ids are dropped (the others keep their
    /// relative order). One copy of the reference arrays per batch; the destination and id indexes
    /// are shared unless a hotel was added, moved to another destination or removed.
    pub fn with_changes(&self, updates: &[Update], removed: &[i32]) -> Catalog {
        let mut hotels = self.hotels.clone(); // copies references only
        let mut versions = self.versions.clone();
        let mut labels = self.labels.clone();
        let mut structural = false;
        let mut added: HashMap<i32, usize> = HashMap::new();
        for u in updates {
            let id = u.snapshot.hotel_id;
            match self.index_of(id).or_else(|| added.get(&id).copied()) {
                None => {
                    added.insert(id, hotels.len());
                    hotels.push(u.snapshot.clone());
                    versions.push(u.version);
                    labels.push(u.labels.clone());
                    structural = true;
                }
                Some(i) => {
                    if versions[i] >= u.version {
                        continue; // stale or duplicate
                    }
                    if hotels[i].destination_id != u.snapshot.destination_id {
                        structural = true;
                    }
                    hotels[i] = u.snapshot.clone();
                    versions[i] = u.version;
                    if u.labels.is_some() {
                        labels[i] = u.labels.clone();
                    }
                }
            }
        }
        if !removed.is_empty() {
            let drop: Vec<bool> = {
                let mut d = vec![false; hotels.len()];
                for &id in removed {
                    if let Some(i) = self.index_of(id).or_else(|| added.get(&id).copied()) {
                        d[i] = true;
                    }
                }
                d
            };
            if drop.iter().any(|&d| d) {
                let mut k = 0;
                for i in 0..hotels.len() {
                    if !drop[i] {
                        hotels.swap(k, i);
                        versions.swap(k, i);
                        labels.swap(k, i);
                        k += 1;
                    }
                }
                hotels.truncate(k);
                versions.truncate(k);
                labels.truncate(k);
                structural = true;
            }
        }
        if structural {
            return Catalog::build(hotels, versions, labels);
        }
        Catalog {
            hotels,
            versions,
            labels,
            by_destination: self.by_destination.clone(),
            sorted: self.sorted.clone(),
            max_per_destination: self.max_per_destination,
        }
    }

    /// The hotels of `keep` destinations only (a shard of a catalog loaded from files).
    pub fn retain_destinations(&self, keep: impl Fn(i32) -> bool) -> Catalog {
        let ids: Vec<i32> = self.hotels.iter().filter(|h| !keep(h.destination_id)).map(|h| h.hotel_id).collect();
        self.with_changes(&[], &ids)
    }

    pub fn index_of(&self, hotel_id: i32) -> Option<usize> {
        self.sorted.binary_search_by_key(&hotel_id, |&(id, _)| id).ok().map(|k| self.sorted[k].1 as usize)
    }

    pub fn size(&self) -> usize {
        self.hotels.len()
    }

    pub fn hotels_of(&self, destination_id: i32) -> &[u32] {
        if destination_id >= 0 {
            if let Some(d) = self.by_destination.get(destination_id as usize) {
                return d;
            }
        }
        &[]
    }

    pub fn hotels_in(&self, destination_id: i32) -> usize {
        self.hotels_of(destination_id).len()
    }

    pub fn destinations(&self) -> usize {
        self.by_destination.len()
    }

    pub fn max_hotels_per_destination(&self) -> usize {
        self.max_per_destination
    }
}

/// Readers do one atomic load (no reference-count write in the common case), writers swap.
pub struct CatalogRef {
    inner: ArcSwap<Catalog>,
}

impl CatalogRef {
    pub fn new(initial: Catalog) -> CatalogRef {
        CatalogRef { inner: ArcSwap::from_pointee(initial) }
    }

    #[inline]
    pub fn load(&self) -> Guard<Arc<Catalog>> {
        self.inner.load()
    }

    /// A reference that outlives the guard (writer side: the feed keeps the catalog it builds on).
    pub fn load_full(&self) -> Arc<Catalog> {
        self.inner.load_full()
    }

    pub fn swap(&self, next: Catalog) {
        self.inner.store(Arc::new(next));
    }
}
