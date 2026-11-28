//! Immutable set of hotel snapshots plus the destination index (Catalog.java), and the single
//! mutable point of the read model (CatalogRef.java): an [`ArcSwap`] the search loads once.
//!
//! Events (phase 4, not ported yet) would build a new `Catalog` with [`Catalog::with_hotel`] and
//! [`CatalogRef::swap`] it: readers keep the catalog they loaded, never block, never see a partial one.

use std::sync::Arc;

use arc_swap::{ArcSwap, Guard};

use crate::snapshot::HotelSnapshot;

pub struct Catalog {
    pub hotels: Vec<Arc<HotelSnapshot>>,
    pub versions: Vec<i64>,
    by_destination: Arc<Vec<Vec<u32>>>,
    sorted: Arc<Vec<(i32, u32)>>, // (hotel id, catalog index), ids ascending
}

impl Catalog {
    pub fn new(hotels: Vec<Arc<HotelSnapshot>>) -> Catalog {
        let versions = vec![0; hotels.len()];
        Catalog::build(hotels, versions)
    }

    fn build(hotels: Vec<Arc<HotelSnapshot>>, versions: Vec<i64>) -> Catalog {
        let max_dest = hotels.iter().map(|h| h.destination_id).max().unwrap_or(-1);
        let mut by_destination = vec![Vec::new(); (max_dest + 1) as usize];
        for (i, h) in hotels.iter().enumerate() {
            by_destination[h.destination_id as usize].push(i as u32);
        }
        let mut sorted: Vec<(i32, u32)> = hotels.iter().enumerate().map(|(i, h)| (h.hotel_id, i as u32)).collect();
        sorted.sort_unstable();
        Catalog { hotels, versions, by_destination: Arc::new(by_destination), sorted: Arc::new(sorted) }
    }

    /// Catalog with `snapshot` replacing (or adding) its hotel at `version`; `None` if the catalog
    /// already holds a newer or equal version (late or duplicated events are harmless).
    pub fn with_hotel(&self, snapshot: Arc<HotelSnapshot>, version: i64) -> Option<Catalog> {
        let Some(i) = self.index_of(snapshot.hotel_id) else {
            let mut hotels = self.hotels.clone();
            let mut versions = self.versions.clone();
            hotels.push(snapshot);
            versions.push(version);
            return Some(Catalog::build(hotels, versions));
        };
        if self.versions[i] >= version {
            return None;
        }
        let same_destination = self.hotels[i].destination_id == snapshot.destination_id;
        let mut hotels = self.hotels.clone(); // copies references only
        let mut versions = self.versions.clone();
        hotels[i] = snapshot;
        versions[i] = version;
        if !same_destination {
            return Some(Catalog::build(hotels, versions));
        }
        Some(Catalog { hotels, versions, by_destination: self.by_destination.clone(), sorted: self.sorted.clone() })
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
        self.by_destination.iter().map(Vec::len).max().unwrap_or(0)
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

    pub fn swap(&self, next: Catalog) {
        self.inner.store(Arc::new(next));
    }
}
