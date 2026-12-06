//! Kafka transport of the [`Feed`] (KafkaFeed.java), with `rskafka` (pure Rust, no librdkafka).
//!
//! No consumer group, no committed offsets: the node assigns itself the partitions it needs of the
//! two compacted topics (key = hotel id, partition = destination mod P, see EventPartitions) and
//! reads them from the beginning, which is the latest state of every hotel.
//!
//! 1. [`start`] connects, waits for the topics (up to `topic_wait`), takes the end offsets and
//!    reads every assigned partition up to them; it returns once the catalog is bootstrapped (the
//!    node listens only then, as the Java node does);
//! 2. the same thread then follows the topics: each batch of fetched records is applied as one
//!    batch, one catalog copy, one swap. It is the only writer of the catalog.
//!
//! One thread ("catalog-feed") with its own single-threaded tokio runtime: one fetch task per
//! partition (long-poll fetches) feeding a bounded channel, and the applier on the same thread.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering::Relaxed};
use std::sync::{mpsc as std_mpsc, Arc};
use std::time::{Duration, Instant};

use rskafka::client::error::{Error as KafkaError, ProtocolError};
use rskafka::client::partition::{OffsetAt, PartitionClient, UnknownTopicHandling};
use rskafka::client::{Client, ClientBuilder};
use rskafka::record::RecordAndOffset;
use rskafka::BackoffConfig;
use tokio::sync::mpsc;

use crate::catalog::Labels;
use crate::feed::{now_micros, DestinationFilter, Feed};

pub const SNAPSHOTS: &str = "zcbe.snapshots";
pub const INVENTORY: &str = "zcbe.inventory";
pub const H_VERSION: &str = "zcbe-version";
pub const H_BASE: &str = "zcbe-base-version";
pub const H_CREATED: &str = "zcbe-created-us";
pub const H_NAME: &str = "zcbe-hotel-name";
pub const H_STARS: &str = "zcbe-stars";
pub const H_PLANS: &str = "zcbe-plan-names";

/// Where and what to read.
#[derive(Clone, Debug)]
pub struct KafkaConfig {
    /// `host:port[,host:port]`.
    pub brokers: Vec<String>,
    pub snapshots_topic: String,
    pub inventory_topic: String,
    /// How long to wait for the broker and the topics at start (`zcbe.kafka.wait`, 60 s).
    pub topic_wait: Duration,
    /// Read every partition even when sharded (`zcbe.kafka.all-partitions`).
    pub all_partitions: bool,
    /// Bytes per partition fetch (16 MB, as the Java consumer's max.partition.fetch.bytes).
    pub fetch_bytes: i32,
}

impl KafkaConfig {
    pub fn new(brokers: &str) -> KafkaConfig {
        KafkaConfig {
            brokers: brokers.split(',').map(|b| b.trim().to_string()).filter(|b| !b.is_empty()).collect(),
            snapshots_topic: SNAPSHOTS.into(),
            inventory_topic: INVENTORY.into(),
            topic_wait: Duration::from_secs(60),
            all_partitions: false,
            fetch_bytes: 16 * 1024 * 1024,
        }
    }
}

/// What the feed thread publishes for the admin endpoint.
#[derive(Default)]
pub struct KafkaStatus {
    pub bootstrap_records: AtomicI64,
    pub bootstrap_bytes: AtomicI64,
    pub bootstrap_millis: AtomicI64,
    pub partitions: AtomicI64,
    /// Records applied since start (bootstrap included).
    pub records: AtomicI64,
    /// Fetch errors since start (the fetch is retried).
    pub errors: AtomicI64,
    /// False while a fetch keeps failing (the node serves the catalog it has).
    pub healthy: AtomicBool,
}

/// Bootstrap summary, returned by [`start`].
#[derive(Debug, Clone)]
pub struct Bootstrap {
    pub hotels: usize,
    pub records: i64,
    pub bytes: i64,
    pub partitions: usize,
    pub total_partitions: usize,
    pub millis: u128,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Topic {
    Snapshots,
    Inventory,
}

struct Batch {
    slot: usize,
    records: Vec<RecordAndOffset>,
    next_offset: i64,
}

/// Starts the feed thread and blocks until the catalog is bootstrapped (or fails to).
pub fn start(config: KafkaConfig, feed: Feed, destinations: DestinationFilter, status: Arc<KafkaStatus>)
    -> Result<Bootstrap, String> {
    let (ready_tx, ready_rx) = std_mpsc::channel();
    std::thread::Builder::new()
        .name("catalog-feed".into())
        .spawn(move || {
            let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("feed runtime");
            rt.block_on(run(config, feed, destinations, status, ready_tx));
        })
        .map_err(|e| e.to_string())?;
    ready_rx.recv().map_err(|_| "feed thread died during the bootstrap".to_string())?
}

async fn connect(config: &KafkaConfig, deadline: Instant) -> Result<Client, String> {
    loop {
        let backoff = BackoffConfig { deadline: Some(Duration::from_secs(10)), ..BackoffConfig::default() };
        match ClientBuilder::new(config.brokers.clone())
            .client_id("zcbe-search-node-rust")
            .max_message_size(config.fetch_bytes as usize * 4)
            .backoff_config(backoff)
            .build()
            .await {
            Ok(c) => return Ok(c),
            Err(e) if Instant::now() < deadline => {
                eprintln!("feed: cannot connect to {:?} yet ({e}), retrying", config.brokers);
                tokio::time::sleep(Duration::from_secs(1)).await;
            }
            Err(e) => return Err(format!("cannot connect to {:?}: {e}", config.brokers)),
        }
    }
}

/// Partition count of a topic, waiting for it to exist until `deadline`.
async fn partition_count(client: &Client, topic: &str, deadline: Instant) -> Result<i32, String> {
    loop {
        if let Ok(topics) = client.list_topics().await {
            if let Some(t) = topics.iter().find(|t| t.name == topic).filter(|t| !t.partitions.is_empty()) {
                return Ok(t.partitions.len() as i32);
            }
        }
        if Instant::now() > deadline {
            return Err(format!("topic {topic} not found (is the backoffice relay running?)"));
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
}

async fn run(config: KafkaConfig, mut feed: Feed, destinations: DestinationFilter, status: Arc<KafkaStatus>,
             ready: std_mpsc::Sender<Result<Bootstrap, String>>) {
    let t0 = Instant::now();
    let deadline = t0 + config.topic_wait;
    let setup = async {
        let client = Arc::new(connect(&config, deadline).await?);
        let mut pending = Vec::new();
        let mut total = 0usize;
        for (kind, topic) in [(Topic::Snapshots, &config.snapshots_topic), (Topic::Inventory, &config.inventory_topic)] {
            let p = partition_count(&client, topic, deadline).await?;
            total += p as usize;
            let assigned = if config.all_partitions { DestinationFilter::all() } else { destinations.clone() }.partitions(p);
            for partition in assigned {
                // every partition's client and offsets at once (one round trip each, not one after another)
                let (client, topic) = (client.clone(), topic.clone());
                pending.push(tokio::spawn(async move {
                    let err = |e: KafkaError| format!("{topic}/{partition}: {e}");
                    let pc = client.partition_client(topic.as_str(), partition, UnknownTopicHandling::Retry).await.map_err(err)?;
                    let start = pc.get_offset(OffsetAt::Earliest).await.map_err(err)?;
                    let end = pc.get_offset(OffsetAt::Latest).await.map_err(err)?;
                    Ok::<_, String>((kind, Arc::new(pc), start, end))
                }));
            }
        }
        let mut slots: Vec<(Topic, Arc<PartitionClient>, i64, i64)> = Vec::new(); // topic, client, start, end
        for p in pending {
            slots.push(p.await.map_err(|e| e.to_string())??);
        }
        if std::env::var_os("ZCBE_FEED_TRACE").is_some() {
            println!("feed: {} partitions and their offsets in {} ms", slots.len(), t0.elapsed().as_millis());
        }
        Ok::<_, String>((client, slots, total))
    };
    let (_client, slots, total) = match setup.await {
        Ok(s) => s,
        Err(e) => {
            let _ = ready.send(Err(e));
            return;
        }
    };
    status.partitions.store(slots.len() as i64, Relaxed);
    status.healthy.store(true, Relaxed);

    let (tx, mut rx) = mpsc::channel::<Batch>(4);
    let mut positions: Vec<i64> = Vec::with_capacity(slots.len());
    let ends: Vec<i64> = slots.iter().map(|s| s.3).collect();
    let kinds: Vec<Topic> = slots.iter().map(|s| s.0).collect();
    for (slot, (_, pc, start, _)) in slots.into_iter().enumerate() {
        positions.push(start);
        tokio::spawn(fetch(slot, pc, start, config.fetch_bytes, tx.clone(), status.clone()));
    }
    drop(tx);

    let trace = std::env::var_os("ZCBE_FEED_TRACE").is_some();
    let mut bootstrapping = true;
    let mut records = 0i64;
    let mut bytes = 0i64;
    let caught_up = |positions: &[i64]| positions.iter().zip(&ends).all(|(p, e)| p >= e);
    if caught_up(&positions) {
        bootstrapping = false;
        let _ = ready.send(Ok(Bootstrap { hotels: 0, records: 0, bytes: 0, partitions: positions.len(), total_partitions: total,
                                          millis: t0.elapsed().as_millis() }));
    }
    while let Some(first) = rx.recv().await {
        let mut batch = Some(first);
        while let Some(b) = batch {
            if trace && bootstrapping {
                println!("feed: +{} ms slot {} {} records, offset {} of {}", t0.elapsed().as_millis(), b.slot, b.records.len(),
                         b.next_offset, ends[b.slot]);
            }
            positions[b.slot] = positions[b.slot].max(b.next_offset);
            for r in &b.records {
                bytes += r.record.approximate_size() as i64;
                apply(&mut feed, kinds[b.slot], &r.record.key, &r.record.value, &r.record.headers);
            }
            records += b.records.len() as i64;
            batch = rx.try_recv().ok();
        }
        feed.flush(!bootstrapping);
        status.records.store(records, Relaxed);
        if bootstrapping && caught_up(&positions) {
            bootstrapping = false;
            let millis = t0.elapsed().as_millis();
            let s = &feed.stats;
            let get = crate::feed::FeedStats::get;
            println!("feed: bootstrapped {} hotels from {records} records ({:.1} MB) of {}/{total} partitions in {millis} ms \
                      ({} filtered, {} tombstones, {} inventories parked, {} stale, {} rejected)",
                     feed.catalog().load().size(), bytes as f64 / 1e6, positions.len(), get(&s.filtered), get(&s.tombstones),
                     feed.parked_count(), get(&s.stale), get(&s.rejected));
            status.bootstrap_records.store(records, Relaxed);
            status.bootstrap_bytes.store(bytes, Relaxed);
            status.bootstrap_millis.store(millis as i64, Relaxed);
            let _ = ready.send(Ok(Bootstrap { hotels: feed.catalog().load().size(), records, bytes, partitions: positions.len(),
                                              total_partitions: total, millis }));
        }
    }
}

/// Long-polls one partition forever, from `offset`.
async fn fetch(slot: usize, pc: Arc<PartitionClient>, mut offset: i64, max_bytes: i32, tx: mpsc::Sender<Batch>,
               status: Arc<KafkaStatus>) {
    let mut failures = 0u32;
    loop {
        match pc.fetch_records(offset, 1..max_bytes, 500).await {
            Ok((records, high_watermark)) => {
                failures = 0;
                status.healthy.store(true, Relaxed);
                let records: Vec<RecordAndOffset> = records.into_iter().filter(|r| r.offset >= offset).collect();
                let next = match records.last() {
                    Some(r) => r.offset + 1,
                    // nothing readable at `offset` although the log goes further: a batch emptied by
                    // compaction (kept for the idempotent producer's state) or a control batch; step over
                    // it (rskafka does not expose the batch's last offset)
                    None if offset < high_watermark => offset + 1,
                    None => offset,
                };
                if next != offset || !records.is_empty() {
                    offset = next;
                    if tx.send(Batch { slot, records, next_offset: next }).await.is_err() {
                        return;
                    }
                }
            }
            Err(KafkaError::ServerError { protocol_error: ProtocolError::OffsetOutOfRange, .. }) => {
                // the log start moved (retention): restart from the earliest record kept
                if let Ok(earliest) = pc.get_offset(OffsetAt::Earliest).await {
                    eprintln!("feed: {}/{} offset {offset} out of range, restarting at {earliest}", pc.topic(), pc.partition());
                    offset = earliest;
                }
            }
            Err(e) => {
                failures += 1;
                status.errors.fetch_add(1, Relaxed);
                if failures >= 3 {
                    status.healthy.store(false, Relaxed);
                }
                if failures <= 3 || failures.is_multiple_of(60) {
                    eprintln!("feed: fetch {}/{} at {offset} failed ({e}), retrying", pc.topic(), pc.partition());
                }
                tokio::time::sleep(Duration::from_millis(500 * failures.min(10) as u64)).await;
            }
        }
    }
}

/// One record (KafkaFeed.apply): a tombstone, a snapshot or an inventory.
fn apply(feed: &mut Feed, topic: Topic, key: &Option<Vec<u8>>, value: &Option<Vec<u8>>, headers: &BTreeMap<String, Vec<u8>>) {
    let Some(value) = value else {
        // tombstone: the hotel left this partition
        match key.as_deref().and_then(|k| std::str::from_utf8(k).ok()).and_then(|k| k.parse::<i32>().ok()) {
            Some(id) => feed.tombstone(id, long_header(headers, H_VERSION, i64::MAX)),
            None => feed.rejected_record("tombstone"),
        }
        return;
    };
    let created = long_header(headers, H_CREATED, 0);
    match topic {
        Topic::Snapshots => feed.snapshot(value, labels(headers).map(Arc::new), created),
        Topic::Inventory => feed.inventory(value, long_header(headers, H_BASE, 0), created),
    }
}

/// The labels the write side sends with a snapshot (none without `zcbe-hotel-name`).
fn labels(headers: &BTreeMap<String, Vec<u8>>) -> Option<Labels> {
    let name = header(headers, H_NAME)?;
    let plans = header(headers, H_PLANS).unwrap_or_default();
    let plans: Vec<&str> = if plans.is_empty() { Vec::new() } else { plans.split('\n').collect() };
    Some(Labels::new(&name, long_header(headers, H_STARS, 0) as i32, &plans))
}

fn header(headers: &BTreeMap<String, Vec<u8>>, key: &str) -> Option<String> {
    headers.get(key).map(|v| String::from_utf8_lossy(v).into_owned())
}

fn long_header(headers: &BTreeMap<String, Vec<u8>>, key: &str, default: i64) -> i64 {
    header(headers, key).and_then(|v| v.trim().parse().ok()).unwrap_or(default)
}

/// Epoch microseconds, for producers in tests.
pub fn created_now() -> i64 {
    now_micros()
}
