//! Applies the write side's events (binary snapshots and inventories) to a node's catalog
//! (CatalogFeed.java, DestinationFilter.java, Visibility.java). Transport-agnostic: the Kafka
//! consumer (`kafka.rs`, feature `kafka`) feeds it, the tests call it directly.
//!
//! SINGLE WRITER: only the feed thread calls it; searches keep loading the catalog from the
//! [`CatalogRef`] (one atomic load) and never wait for it. Events are staged and [`Feed::flush`]
//! applies everything staged since the previous flush with one [`Catalog::with_changes`] and one swap.
//!
//! Versions, parking, shards and tombstones follow the Java feed exactly:
//! - a snapshot replaces the hotel if newer than what the node holds (staged or in the catalog);
//! - an inventory carries the version of the snapshot it was computed on (its *base*): if that
//!   snapshot has not arrived yet the inventory is parked until it does; one based on an older
//!   snapshot is obsolete and dropped (stale);
//! - with a [`DestinationFilter`] only those destinations are kept: a snapshot of another one is
//!   dropped (filtered) and its hotel remembered, so its inventories are dropped too; a hotel held
//!   here whose newer snapshot names a foreign destination is removed;
//! - a tombstone (the hotel left this partition) removes the hotel if the node holds an older state;
//!   events older than a tombstone that arrive after it are stale;
//! - undecodable records (corrupt, or the model v2 wire format, format 1) are rejected and counted.

use std::collections::{HashMap, HashSet};
use std::fmt;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use crate::catalog::{CatalogRef, Labels, Update};
use crate::codec::{self, Inventory};
use crate::snapshot::HotelSnapshot;

// ------------------------------------------------------------------ destinations

/// The destinations a shard serves: a comma-separated list of ids and inclusive ranges, e.g.
/// `0-17`, `3,7,20-29`; empty or `*` means every destination (DestinationFilter.java).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DestinationFilter {
    ids: Option<Vec<bool>>, // None = all
    text: String,
}

impl DestinationFilter {
    pub fn all() -> DestinationFilter {
        DestinationFilter { ids: None, text: "*".into() }
    }

    pub fn parse(spec: &str) -> Result<DestinationFilter, String> {
        let spec = spec.trim();
        if spec.is_empty() || spec == "*" {
            return Ok(DestinationFilter::all());
        }
        let mut ids = Vec::new();
        for part in spec.split(',').map(str::trim).filter(|p| !p.is_empty()) {
            let dash = part[1..].find('-').map(|i| i + 1);
            let num = |s: &str| s.trim().parse::<i64>().map_err(|_| format!("bad destination range: {part}"));
            let from = num(dash.map_or(part, |d| &part[..d]))?;
            let to = match dash {
                Some(d) => num(&part[d + 1..])?,
                None => from,
            };
            if from < 0 || to < from || to > 1 << 20 {
                return Err(format!("bad destination range: {part}"));
            }
            if ids.len() <= to as usize {
                ids.resize(to as usize + 1, false);
            }
            ids[from as usize..=to as usize].iter_mut().for_each(|b| *b = true);
        }
        if !ids.contains(&true) {
            return Err(format!("no destinations in: {spec}"));
        }
        Ok(DestinationFilter { ids: Some(ids), text: spec.to_string() })
    }

    pub fn is_all(&self) -> bool {
        self.ids.is_none()
    }

    #[inline]
    pub fn contains(&self, destination: i32) -> bool {
        destination >= 0 && self.ids.as_ref().is_none_or(|ids| ids.get(destination as usize).copied().unwrap_or(false))
    }

    /// Partitions of the event topics (of `partitions`) holding these destinations' events:
    /// `{d mod partitions}` (EventPartitions); every partition for all destinations.
    pub fn partitions(&self, partitions: i32) -> Vec<i32> {
        match &self.ids {
            None => (0..partitions).collect(),
            Some(ids) => {
                let mut ps: Vec<i32> = ids.iter().enumerate().filter(|(_, &b)| b)
                    .map(|(d, _)| (d as i64).rem_euclid(partitions as i64) as i32).collect();
                ps.sort_unstable();
                ps.dedup();
                ps
            }
        }
    }
}

impl fmt::Display for DestinationFilter {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.text)
    }
}

// ------------------------------------------------------------------ visibility

/// Epoch microseconds (the write side stamps `zcbe-created-us` with the same clock).
pub fn now_micros() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_micros() as i64)
}

const WINDOW: usize = 4096;

/// Visibility latency of live events: from the write side creating the event to the swap that
/// makes it searchable here (Visibility.java). Written by the feed thread, read by the admin
/// endpoint; never touched by searches.
pub struct Visibility {
    samples: Vec<i64>,
    count: u64,
    last_us: i64,
    log: bool,
}

impl Visibility {
    fn new(log: bool) -> Visibility {
        Visibility { samples: vec![0; WINDOW], count: 0, last_us: 0, log }
    }

    fn record(&mut self, hotel_id: i32, version: i64, micros: i64) {
        self.samples[(self.count % WINDOW as u64) as usize] = micros;
        self.count += 1;
        self.last_us = micros;
        if self.log {
            println!("swap: hotel {hotel_id} v{version} visible {:.2} ms after the write side created it", micros as f64 / 1000.0);
        }
    }

    /// count, last, p50, p99, max (µs) over the last 4096 events.
    pub fn stats(&self) -> [i64; 5] {
        let n = (self.count as usize).min(WINDOW);
        let mut s = self.samples[..n].to_vec();
        s.sort_unstable();
        let at = |k: usize| if n == 0 { 0 } else { s[k.min(n - 1)] };
        [self.count as i64, self.last_us, at(n / 2), at((n as f64 * 0.99) as usize), at(n.saturating_sub(1))]
    }
}

// ------------------------------------------------------------------ feed

/// Counters of a feed, readable from any thread (the admin endpoint) while the feed thread writes.
#[derive(Default)]
pub struct FeedStats {
    pub snapshots: AtomicU64,
    pub inventories: AtomicU64,
    pub stale: AtomicU64,
    pub rejected: AtomicU64,
    pub filtered: AtomicU64,
    pub tombstones: AtomicU64,
    pub removed: AtomicU64,
    pub parked: AtomicU64,
    pub visibility: Mutex<Option<Visibility>>,
}

impl FeedStats {
    pub fn get(c: &AtomicU64) -> u64 {
        c.load(Relaxed)
    }

    pub fn visibility(&self) -> [i64; 5] {
        self.visibility.lock().unwrap().as_ref().map_or([0; 5], Visibility::stats)
    }
}

fn inc(c: &AtomicU64) {
    c.fetch_add(1, Relaxed);
}

#[derive(Clone)]
struct Staged {
    snapshot: Arc<HotelSnapshot>,
    version: i64,
    snapshot_version: i64,
    created_us: i64,
    /// `None`: keep the labels the catalog holds.
    labels: Option<Arc<Labels>>,
}

struct Parked {
    inventory: Inventory,
    base: i64,
    created_us: i64,
}

pub struct Feed {
    catalog: Arc<CatalogRef>,
    destinations: DestinationFilter,
    pub stats: Arc<FeedStats>,
    /// Hotels seen in snapshots of destinations this shard does not serve.
    foreign: HashSet<i32>,
    snapshot_versions: HashMap<i32, i64>,
    parked: HashMap<i32, Parked>,
    /// Version of the latest tombstone per hotel: older events of the hotel are stale.
    tombstoned: HashMap<i32, i64>,
    /// Hotels to remove at the next flush (insertion order kept, like Java's LinkedHashSet).
    removed: Vec<i32>,
    removed_set: HashSet<i32>,
    /// Staged events in first-staged order (Java's LinkedHashMap); `None` = unstaged since.
    staged: Vec<Option<Staged>>,
    staged_at: HashMap<i32, usize>,
    rejections_logged: u64,
}

impl Feed {
    pub fn new(catalog: Arc<CatalogRef>, destinations: DestinationFilter) -> Feed {
        let log = std::env::var("ZCBE_FEED_LOG").map_or(true, |v| v != "false");
        let stats = FeedStats { visibility: Mutex::new(Some(Visibility::new(log))), ..FeedStats::default() };
        Feed {
            catalog,
            destinations,
            stats: Arc::new(stats),
            foreign: HashSet::new(),
            snapshot_versions: HashMap::new(),
            parked: HashMap::new(),
            tombstoned: HashMap::new(),
            removed: Vec::new(),
            removed_set: HashSet::new(),
            staged: Vec::new(),
            staged_at: HashMap::new(),
            rejections_logged: 0,
        }
    }

    pub fn catalog(&self) -> &Arc<CatalogRef> {
        &self.catalog
    }

    fn reject(&mut self, what: &str, error: &dyn fmt::Display) {
        inc(&self.stats.rejected);
        // log the first ones, then one in a thousand (a topic full of v2 records would flood the log)
        if self.rejections_logged < 10 || self.rejections_logged.is_multiple_of(1000) {
            eprintln!("feed: rejected {what} ({error}); {} rejected so far", FeedStats::get(&self.stats.rejected));
        }
        self.rejections_logged += 1;
    }

    /// A `ZCBS` snapshot. `created_us`: when the write side produced it (epoch µs), or 0.
    pub fn snapshot(&mut self, bytes: &[u8], labels: Option<Arc<Labels>>, created_us: i64) {
        let d = match codec::decode(bytes) {
            Ok(d) => d,
            Err(e) => return self.reject("snapshot", &e),
        };
        let id = d.snapshot.hotel_id;
        if self.tombstoned.get(&id).is_some_and(|&gone| gone >= d.hotel_version) {
            inc(&self.stats.stale);
            return;
        }
        let cur = self.current(id);
        if cur.as_ref().is_some_and(|c| c.version >= d.hotel_version) {
            inc(&self.stats.stale);
            return;
        }
        if !self.destinations.contains(d.snapshot.destination_id) {
            inc(&self.stats.filtered);
            self.foreign.insert(id);
            self.parked.remove(&id);
            if cur.is_some() {
                self.remove(id); // moved out of the destinations served here
            }
            return;
        }
        self.foreign.remove(&id);
        self.tombstoned.remove(&id);
        if self.removed_set.remove(&id) {
            self.removed.retain(|&r| r != id);
        }
        self.stage(id, Staged { snapshot: Arc::new(d.snapshot), version: d.hotel_version, snapshot_version: d.hotel_version,
                                created_us, labels });
        inc(&self.stats.snapshots);
        if let Some(p) = self.parked.remove(&id) {
            if p.base == d.hotel_version {
                self.apply_inventory(p.inventory, p.base, p.created_us);
            } else if p.base > d.hotel_version {
                self.parked.insert(id, p);
            } else {
                inc(&self.stats.stale);
            }
        }
        self.stats.parked.store(self.parked.len() as u64, Relaxed);
    }

    /// A `ZCBI` inventory computed on the snapshot of version `base`.
    pub fn inventory(&mut self, bytes: &[u8], base: i64, created_us: i64) {
        match codec::decode_inventory(bytes) {
            Ok(inv) => self.apply_inventory(inv, base, created_us),
            Err(e) => self.reject("inventory", &e),
        }
        self.stats.parked.store(self.parked.len() as u64, Relaxed);
    }

    fn apply_inventory(&mut self, inv: Inventory, base: i64, created_us: i64) {
        let id = inv.hotel_id;
        if self.foreign.contains(&id) {
            inc(&self.stats.filtered);
            return;
        }
        if self.tombstoned.get(&id).is_some_and(|&gone| gone >= inv.hotel_version) {
            inc(&self.stats.stale);
            return;
        }
        let cur = match self.current(id) {
            Some(cur) if cur.snapshot_version >= base => cur,
            _ => {
                if self.parked.get(&id).is_none_or(|p| p.inventory.hotel_version < inv.hotel_version) {
                    self.parked.insert(id, Parked { inventory: inv, base, created_us });
                }
                return;
            }
        };
        if cur.snapshot_version > base || cur.version >= inv.hotel_version {
            inc(&self.stats.stale);
            return;
        }
        let next = match cur.snapshot.with_inventory(&inv) {
            Ok(next) => next,
            Err(e) => return self.reject("inventory", &e),
        };
        self.stage(id, Staged { snapshot: Arc::new(next), version: inv.hotel_version, snapshot_version: cur.snapshot_version,
                                created_us, labels: cur.labels });
        inc(&self.stats.inventories);
    }

    /// A tombstone of `hotel_id` at `version` (the hotel left this partition): removes the hotel if
    /// the node holds an older state of it; ignored if it holds a newer one or does not hold it.
    pub fn tombstone(&mut self, hotel_id: i32, version: i64) {
        inc(&self.stats.tombstones);
        let t = self.tombstoned.entry(hotel_id).or_insert(version);
        *t = (*t).max(version);
        let Some(cur) = self.current(hotel_id) else { return };
        if cur.version >= version {
            inc(&self.stats.stale);
            return;
        }
        self.remove(hotel_id);
    }

    /// A record that could not even be read as an event (e.g. a tombstone with a bad key).
    pub fn rejected_record(&mut self, what: &str) {
        self.reject(what, &"unreadable record");
    }

    fn stage(&mut self, id: i32, s: Staged) {
        match self.staged_at.get(&id) {
            Some(&k) => self.staged[k] = Some(s),
            None => {
                self.staged_at.insert(id, self.staged.len());
                self.staged.push(Some(s));
            }
        }
    }

    fn remove(&mut self, hotel_id: i32) {
        if let Some(k) = self.staged_at.remove(&hotel_id) {
            self.staged[k] = None;
        }
        if self.catalog.load().index_of(hotel_id).is_some() && self.removed_set.insert(hotel_id) {
            self.removed.push(hotel_id);
        }
    }

    /// Makes the staged events visible: one catalog copy, one swap. `live`: record visibility
    /// latencies (false while bootstrapping: old events). Returns the hotels changed.
    pub fn flush(&mut self, live: bool) -> usize {
        if self.staged_at.is_empty() && self.removed.is_empty() {
            self.staged.clear();
            return 0;
        }
        let staged: Vec<Staged> = self.staged.drain(..).flatten().collect();
        self.staged_at.clear();
        let updates: Vec<Update> = staged.iter()
            .map(|s| Update { snapshot: s.snapshot.clone(), version: s.version, labels: s.labels.clone() })
            .collect();
        let next = self.catalog.load().with_changes(&updates, &self.removed);
        for id in &self.removed {
            self.snapshot_versions.remove(id);
        }
        self.stats.removed.fetch_add(self.removed.len() as u64, Relaxed);
        self.catalog.swap(next);
        let now = now_micros();
        let mut visibility = self.stats.visibility.lock().unwrap();
        for s in &staged {
            self.snapshot_versions.insert(s.snapshot.hotel_id, s.snapshot_version);
            if live && s.created_us > 0 {
                if let Some(v) = visibility.as_mut() {
                    v.record(s.snapshot.hotel_id, s.version, now - s.created_us);
                }
            }
        }
        drop(visibility);
        let n = staged.len() + self.removed.len();
        self.removed.clear();
        self.removed_set.clear();
        n
    }

    pub fn parked_count(&self) -> usize {
        self.parked.len()
    }

    /// Latest state of a hotel: staged in this batch, or in the catalog; `None` if unknown.
    fn current(&self, hotel_id: i32) -> Option<Staged> {
        if self.removed_set.contains(&hotel_id) {
            return None;
        }
        if let Some(&k) = self.staged_at.get(&hotel_id) {
            return self.staged[k].clone();
        }
        let cat = self.catalog.load();
        let i = cat.index_of(hotel_id)?;
        let version = cat.versions[i];
        Some(Staged {
            snapshot: cat.hotels[i].clone(),
            version,
            snapshot_version: self.snapshot_versions.get(&hotel_id).copied().unwrap_or(version),
            created_us: 0,
            labels: None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn destination_filter() {
        let f = DestinationFilter::parse("3,7,20-29").unwrap();
        assert!(f.contains(3) && f.contains(25) && !f.contains(4) && !f.contains(30) && !f.contains(-1));
        assert_eq!(f.partitions(16), vec![3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13]);
        assert_eq!(f.to_string(), "3,7,20-29");
        assert!(DestinationFilter::parse("*").unwrap().is_all());
        assert!(DestinationFilter::parse("").unwrap().contains(1000));
        assert!(!DestinationFilter::parse("").unwrap().contains(-1));
        assert!(DestinationFilter::parse("5-2").is_err());
        assert!(DestinationFilter::parse("x").is_err());
        assert_eq!(DestinationFilter::all().partitions(4), vec![0, 1, 2, 3]);
    }

    #[test]
    fn visibility_stats() {
        let mut v = Visibility::new(false);
        for us in 1..=100 {
            v.record(1, us, us);
        }
        assert_eq!(v.stats(), [100, 100, 51, 100, 100]);
    }
}
