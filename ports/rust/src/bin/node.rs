//! Search node (search-node SearchNode.java): the catalog in memory, served over HTTP/1.1 with the
//! same contract as the Java node.
//!
//! Same shape as the Java node: ONE IO thread (the JDK HttpServer dispatcher; here a tokio
//! current-thread runtime with hyper) and a fixed pool of search threads behind a BOUNDED queue.
//! When the queue is full the IO thread answers 503 (`Retry-After: 1`) at once, without searching.
//!
//! ```text
//! cargo run --release --bin node [-- --port 8080 --threads 1 --queue 128 --kafka host:9092 ...]
//! GET /v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9
//!     [&rooms=1][&channel=0][&market=0][&bookingDate=..][&limit=50][&offset=0][&repeat=1] + model v3 fields
//! GET /v2/hotel/valuation?rateId=...
//! GET /v2/destinations
//! GET /v2/admin/status   GET /v2/admin/hotel?hotelId=N   GET /v2/admin/cpu   GET /health
//! ```
//! Catalog source: with `--kafka` (`ZCBE_KAFKA`) the node starts empty, bootstraps from the
//! write side's compacted topics before it listens and then follows them on one feed thread
//! (`zcbe::kafka`); without it, the golden catalog (`ports/golden`, `ZCBE_GOLDEN`). Either way the
//! catalog lives in a [`CatalogRef`] (arc-swap): the feed builds the next catalog and swaps it
//! while the workers search, without locks on the search path.
//!
//! Every option is `--name value` or the environment variable `ZCBE_NAME` (dashes as underscores),
//! see [`Config`].

use std::collections::HashMap;
use std::convert::Infallible;
use std::io::Write as _;
use std::net::{IpAddr, SocketAddr};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::mpsc::{self, SyncSender, TrySendError};
use std::sync::{Arc, Mutex};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use http_body_util::Full;
use hyper::body::{Bytes, Incoming};
use hyper::header::{HeaderValue, ACCESS_CONTROL_ALLOW_HEADERS, ACCESS_CONTROL_ALLOW_ORIGIN, CONTENT_TYPE, RETRY_AFTER};
use hyper::server::conn::http1;
use hyper::service::service_fn;
use hyper::{Method, Request, Response, StatusCode};
use hyper_util::rt::TokioIo;
use tokio::net::TcpListener;
use tokio::sync::oneshot;

use zcbe::api::{self, ApiError, ApiLimits, Query};
use zcbe::feed::{DestinationFilter, FeedStats};
use zcbe::valuation::{self, ValuationGrid};
use zcbe::{engine, golden, Catalog, CatalogRef, SearchRequest, SearchResult};

/// Node settings: `--name value` on the command line, else `ZCBE_NAME` in the environment.
struct Config {
    args: Vec<String>,
}

impl Config {
    fn get(&self, name: &str) -> Option<String> {
        let flag = format!("--{name}");
        if let Some(i) = self.args.iter().position(|a| *a == flag) {
            return self.args.get(i + 1).cloned();
        }
        std::env::var(format!("ZCBE_{}", name.to_uppercase().replace('-', "_"))).ok().filter(|v| !v.is_empty())
    }

    fn num<T: std::str::FromStr>(&self, name: &str, default: T) -> T {
        match self.get(name) {
            Some(v) => v.trim().parse().unwrap_or_else(|_| panic!("--{name}: not a number: {v}")),
            None => default,
        }
    }

    fn flag(&self, name: &str) -> bool {
        self.args.iter().any(|a| *a == format!("--{name}")) || self.get(name).is_some_and(|v| v == "true")
    }
}

enum Route {
    Available,
    Valuation,
    Destinations,
}

struct Job {
    route: Route,
    query: String,
    reply: oneshot::Sender<(StatusCode, Bytes)>,
}

/// What every thread shares: the catalog, the shard's destinations, the feed's counters.
struct Node {
    catalog: Arc<CatalogRef>,
    destinations: DestinationFilter,
    limits: ApiLimits,
    feed: Option<Arc<FeedStats>>,
    #[cfg(feature = "kafka")]
    kafka: Option<Arc<zcbe::kafka::KafkaStatus>>,
    rate_limiter: RateLimiter,
}

/// Per-thread reusable state: request, result, grid, sort order, JSON buffer.
struct Worker {
    request: SearchRequest,
    result: SearchResult,
    grid: ValuationGrid,
    order: Vec<u64>,
    repeat_nanos: Vec<u64>,
    json: Vec<u8>,
}

fn today() -> i32 {
    (SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_secs() / 86_400) as i32
}

impl Worker {
    fn handle(&mut self, node: &Node, job: &Job) -> StatusCode {
        self.json.clear();
        let cat = node.catalog.load(); // one catalog for the search and the page
        if self.result.capacity() < cat.max_hotels_per_destination() {
            // a fed catalog can grow: make room, with slack
            self.result = SearchResult::new(cat.max_hotels_per_destination() + 64);
        }
        let q = Query::parse(&job.query);
        let outcome: Result<(), ApiError> = match job.route {
            Route::Destinations => {
                api::render_destinations_served(&cat, |d| node.destinations.contains(d), &mut self.json);
                Ok(())
            }
            Route::Available => {
                api::parse_available_with(&q, today(), &mut self.request, &node.limits, |d| node.destinations.contains(d))
                    .map(|page| {
                        let t0 = Instant::now();
                        engine::search(&cat, &mut self.request, &mut self.result);
                        let nanos = t0.elapsed().as_nanos() as u64;
                        let mut warm = 0;
                        if page.repeat > 1 {
                            // same request again, back to back: data and code are now in the CPU caches
                            self.repeat_nanos.clear();
                            for _ in 1..page.repeat {
                                let t = Instant::now();
                                engine::search(&cat, &mut self.request, &mut self.result);
                                self.repeat_nanos.push(t.elapsed().as_nanos() as u64);
                            }
                            self.repeat_nanos.sort_unstable();
                            warm = self.repeat_nanos[(page.repeat - 2) / 2];
                        }
                        api::render_available_repeat(&cat, &self.request, &self.result, page, nanos, warm, &mut self.order,
                                                     &mut self.json);
                    })
            }
            Route::Valuation => api::parse_valuation(&q, &cat, &mut self.request).and_then(|option| {
                if valuation::valuate(&cat, option.hotel_index, option.plan, option.room, option.board, &mut self.request,
                                      &mut self.grid) {
                    api::render_valuation(&cat, &option, &self.grid, &mut self.json);
                    Ok(())
                } else {
                    Err(ApiError { status: 409, message: "option no longer available".into() })
                }
            }),
        };
        match outcome {
            Ok(()) => StatusCode::OK,
            Err(e) => {
                self.json.clear();
                api::render_error(&e, &mut self.json);
                StatusCode::from_u16(e.status).unwrap_or(StatusCode::BAD_REQUEST)
            }
        }
    }
}

/// Per-client fixed-window limiter, one-second windows (RateLimiter.java). The client is the address
/// the CDN proxy reports (`X-Nf-Client-Connection-Ip`, Netlify), else the first address of
/// `X-Forwarded-For`, else the socket peer. Only the IO thread takes the lock.
struct RateLimiter {
    per_second: u32,
    state: Mutex<(u64, HashMap<String, u32>)>,
}

impl RateLimiter {
    fn allow(&self, req: &Request<Incoming>, peer: IpAddr) -> bool {
        if self.per_second == 0 {
            return true;
        }
        let header = |name: &str| req.headers().get(name).and_then(|v| v.to_str().ok()).map(str::trim).filter(|v| !v.is_empty());
        let client = match (header("x-nf-client-connection-ip"), header("x-forwarded-for")) {
            (Some(cdn), _) => cdn.to_string(),
            (None, Some(xff)) => xff.split(',').next().unwrap_or("").trim().to_string(),
            _ => peer.to_string(),
        };
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs());
        let mut state = self.state.lock().unwrap();
        if state.0 != now {
            state.0 = now;
            state.1.clear();
        }
        let n = state.1.entry(client).or_insert(0);
        *n += 1;
        *n <= self.per_second
    }
}

fn json(status: StatusCode, body: Bytes) -> Response<Full<Bytes>> {
    let mut res = Response::new(Full::new(body));
    *res.status_mut() = status;
    let h = res.headers_mut();
    h.insert(CONTENT_TYPE, HeaderValue::from_static("application/json; charset=utf-8"));
    h.insert(ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
    h.insert(ACCESS_CONTROL_ALLOW_HEADERS, HeaderValue::from_static("Authorization, Content-Type"));
    res
}

fn retry_later(status: StatusCode, body: &'static [u8]) -> Response<Full<Bytes>> {
    let mut res = json(status, Bytes::from_static(body));
    res.headers_mut().insert(RETRY_AFTER, HeaderValue::from_static("1"));
    res
}

const OVERLOADED: &[u8] = b"{\"error\":\"overloaded, retry later\"}";
const RATE_LIMITED: &[u8] = b"{\"error\":\"too many requests, retry later\"}";

async fn serve(node: Arc<Node>, jobs: SyncSender<Job>, peer: IpAddr, req: Request<Incoming>)
    -> Result<Response<Full<Bytes>>, Infallible> {
    let path = req.uri().path();
    if path == "/health" {
        // liveness / readiness: no search, no queue, no rate limit
        return Ok(json(StatusCode::OK, Bytes::from(health_json(&node))));
    }
    let route = match path {
        "/v2/hotel/available" => Some(Route::Available),
        "/v2/hotel/valuation" => Some(Route::Valuation),
        "/v2/destinations" => Some(Route::Destinations),
        "/v2/admin/status" | "/v2/admin/hotel" | "/v2/admin/cpu" => None,
        _ => return Ok(json(StatusCode::NOT_FOUND, Bytes::from_static(b"{\"error\":\"not found\"}"))),
    };
    if !node.rate_limiter.allow(&req, peer) {
        return Ok(retry_later(StatusCode::TOO_MANY_REQUESTS, RATE_LIMITED));
    }
    if req.method() == Method::OPTIONS {
        let mut res = json(StatusCode::NO_CONTENT, Bytes::new());
        res.headers_mut().remove(CONTENT_TYPE);
        return Ok(res);
    }
    if req.method() != Method::GET {
        return Ok(json(StatusCode::METHOD_NOT_ALLOWED, Bytes::from_static(b"{\"error\":\"only GET\"}")));
    }
    let query = req.uri().query().unwrap_or("");
    let Some(route) = route else {
        // cheap, on the IO thread: never queued behind searches (probes, the load generator per step)
        let (status, body) = admin(&node, path, query);
        return Ok(json(status, Bytes::from(body)));
    };
    let (tx, rx) = oneshot::channel();
    let job = Job { route, query: query.to_string(), reply: tx };
    match jobs.try_send(job) {
        Ok(()) => {}
        // rejected by the bounded queue: shed load, cheaply, on the IO thread
        Err(TrySendError::Full(_)) => return Ok(retry_later(StatusCode::SERVICE_UNAVAILABLE, OVERLOADED)),
        Err(TrySendError::Disconnected(_)) => return Ok(retry_later(StatusCode::SERVICE_UNAVAILABLE, OVERLOADED)),
    }
    Ok(match rx.await {
        Ok((status, body)) => json(status, body),
        Err(_) => json(StatusCode::INTERNAL_SERVER_ERROR, Bytes::from_static(b"{\"error\":\"internal error\"}")),
    })
}

fn health_json(node: &Node) -> String {
    #[cfg(feature = "kafka")]
    let feed = match &node.kafka {
        Some(k) if !k.healthy.load(std::sync::atomic::Ordering::Relaxed) => ",\"feed\":\"retrying\"",
        Some(_) => ",\"feed\":\"following\"",
        None => "",
    };
    #[cfg(not(feature = "kafka"))]
    let feed = "";
    format!("{{\"status\":\"UP\",\"engine\":\"rust\",\"hotels\":{}{feed}}}", node.catalog.load().size())
}

/// `/v2/admin/status`, `/v2/admin/hotel`, `/v2/admin/cpu`.
fn admin(node: &Node, path: &str, query: &str) -> (StatusCode, Vec<u8>) {
    let mut out = Vec::with_capacity(512);
    match path {
        "/v2/admin/cpu" => out.extend_from_slice(cpu_json().as_bytes()),
        "/v2/admin/hotel" => {
            let q = Query::parse(query);
            match q.int("hotelId") {
                Ok(id) => {
                    let cat = node.catalog.load();
                    let version = cat.index_of(id).map_or(-1, |i| cat.versions[i]);
                    write!(out, "{{\"hotelId\":{id},\"version\":{version}}}").unwrap();
                }
                Err(e) => {
                    api::render_error(&e, &mut out);
                    return (StatusCode::BAD_REQUEST, out);
                }
            }
        }
        _ => {
            // readiness, catalog size and, when fed by events, feed counters and visibility latency (µs)
            let cat = node.catalog.load();
            write!(out, "{{\"ready\":true,\"hotels\":{},\"destinations\":", cat.size()).unwrap();
            out.extend_from_slice(&zcbe::catalog::json_string(&node.destinations.to_string()));
            if let Some(f) = &node.feed {
                let get = FeedStats::get;
                let v = f.visibility();
                write!(out, ",\"feed\":{{\"snapshots\":{},\"inventories\":{},\"stale\":{},\"rejected\":{},\"filtered\":{},\
                             \"tombstones\":{},\"removed\":{}}},\"visibilityMicros\":{{\"count\":{},\"last\":{},\"p50\":{},\
                             \"p99\":{},\"max\":{}}}",
                       get(&f.snapshots), get(&f.inventories), get(&f.stale), get(&f.rejected), get(&f.filtered),
                       get(&f.tombstones), get(&f.removed), v[0], v[1], v[2], v[3], v[4]).unwrap();
            }
            #[cfg(feature = "kafka")]
            if let Some(k) = &node.kafka {
                use std::sync::atomic::Ordering::Relaxed;
                write!(out, ",\"kafka\":{{\"partitions\":{},\"records\":{},\"errors\":{},\"healthy\":{},\"bootstrapRecords\":{},\
                             \"bootstrapMillis\":{}}}",
                       k.partitions.load(Relaxed), k.records.load(Relaxed), k.errors.load(Relaxed), k.healthy.load(Relaxed),
                       k.bootstrap_records.load(Relaxed), k.bootstrap_millis.load(Relaxed)).unwrap();
            }
            out.extend_from_slice(b",\"engine\":\"rust\"}");
        }
    }
    (StatusCode::OK, out)
}

/// CPU time of the process and the CPU model, for the load generator's requests per CPU-second
/// (load/README.md). Linux: utime + stime of /proc/self/stat in clock ticks (USER_HZ = 100, so 10 ms
/// resolution; a step lasts seconds). Elsewhere cpuNanos is -1 and the generator leaves it out.
fn cpu_json() -> String {
    let nanos = std::fs::read_to_string("/proc/self/stat")
        .ok()
        .and_then(|st| {
            let rest = &st[st.rfind(')')? + 2..]; // after "pid (comm) ": field 3 onwards
            let f: Vec<&str> = rest.split_whitespace().collect();
            Some((f.get(11)?.parse::<i64>().ok()? + f.get(12)?.parse::<i64>().ok()?) * 10_000_000)
        })
        .unwrap_or(-1);
    let model = std::fs::read_to_string("/proc/cpuinfo")
        .ok()
        .and_then(|c| c.lines().find(|l| l.starts_with("model name") || l.starts_with("Model")).map(|l| {
            l.split_once(':').map_or("", |(_, v)| v.trim()).chars().filter(|c| c.is_ascii_graphic() || *c == ' ')
                .filter(|c| *c != '"' && *c != '\\').take(80).collect::<String>()
        }))
        .unwrap_or_else(|| format!("{} {}", std::env::consts::OS, std::env::consts::ARCH));
    let cpus = std::thread::available_parallelism().map_or(1, |n| n.get());
    format!("{{\"cpuNanos\":{nanos},\"cpus\":{cpus},\"cpuModel\":\"{model}\",\"engine\":\"rust\"}}")
}

/// The catalog from Kafka (bootstrapped before this returns), or the golden files.
fn load_catalog(config: &Config, destinations: &DestinationFilter) -> (Arc<CatalogRef>, Option<Arc<FeedStats>>, KafkaHandle) {
    let t0 = Instant::now();
    if let Some(brokers) = config.get("kafka") {
        #[cfg(feature = "kafka")]
        {
            let catalog = Arc::new(CatalogRef::new(Catalog::empty()));
            let feed = zcbe::feed::Feed::new(catalog.clone(), destinations.clone());
            let stats = feed.stats.clone();
            let mut kc = zcbe::kafka::KafkaConfig::new(&brokers);
            kc.topic_wait = std::time::Duration::from_secs(config.num("kafka-wait", 60));
            kc.all_partitions = config.flag("kafka-all-partitions");
            if let Some(t) = config.get("snapshots-topic") {
                kc.snapshots_topic = t;
            }
            if let Some(t) = config.get("inventory-topic") {
                kc.inventory_topic = t;
            }
            let status = Arc::new(zcbe::kafka::KafkaStatus::default());
            match zcbe::kafka::start(kc, feed, destinations.clone(), status.clone()) {
                Ok(b) => println!("catalog: {} hotels (destinations {destinations}) from {brokers}, ready in {} ms \
                                   ({} records, {:.1} MB, {}/{} partitions)",
                                  catalog.load().size(), t0.elapsed().as_millis(), b.records, b.bytes as f64 / 1e6, b.partitions,
                                  b.total_partitions),
                Err(e) => {
                    eprintln!("feed: {e}");
                    std::process::exit(1);
                }
            }
            return (catalog, Some(stats), Some(status));
        }
        #[cfg(not(feature = "kafka"))]
        {
            eprintln!("--kafka {brokers}: this node was built without the `kafka` feature");
            std::process::exit(2);
        }
    }
    let all = golden::load_catalog(&golden::dir()).expect("golden catalog (ports/golden or ZCBE_GOLDEN)");
    let cat = if destinations.is_all() { all } else { all.retain_destinations(|d| destinations.contains(d)) };
    println!("catalog: {} hotels in {} destinations (destinations {destinations}), decoded in {} ms", cat.size(),
             cat.destinations(), t0.elapsed().as_millis());
    (Arc::new(CatalogRef::new(cat)), None, None)
}

#[cfg(feature = "kafka")]
type KafkaHandle = Option<Arc<zcbe::kafka::KafkaStatus>>;
#[cfg(not(feature = "kafka"))]
type KafkaHandle = Option<()>;

fn main() {
    let config = Config { args: std::env::args().collect() };
    let port: u16 = config.num("port", 8080);
    let threads: usize = config.num("threads", std::thread::available_parallelism().map_or(1, |n| n.get()));
    let queue: usize = config.num("queue", 128);
    let limits = ApiLimits { max_limit: config.num("max-limit", 1000), max_repeat: config.num("max-repeat", 1) };
    let destinations = DestinationFilter::parse(&config.get("destinations").unwrap_or_default()).unwrap_or_else(|e| {
        eprintln!("--destinations: {e}");
        std::process::exit(2);
    });

    let (catalog, feed, _kafka) = load_catalog(&config, &destinations);
    let node = Arc::new(Node {
        catalog,
        destinations,
        limits,
        feed,
        #[cfg(feature = "kafka")]
        kafka: _kafka,
        rate_limiter: RateLimiter { per_second: config.num("rate-limit", 0), state: Mutex::new((0, HashMap::new())) },
    });
    let capacity = node.catalog.load().max_hotels_per_destination();

    // fixed pool of search threads behind a bounded queue (std mpsc + a mutex on the receiver:
    // taken only by idle workers, never by the search itself)
    let (tx, rx) = mpsc::sync_channel::<Job>(queue);
    let rx = Arc::new(Mutex::new(rx));
    for i in 0..threads {
        let (rx, node) = (rx.clone(), node.clone());
        std::thread::Builder::new().name(format!("search-{i}")).spawn(move || {
            let mut w = Worker { request: SearchRequest::default(), result: SearchResult::new(capacity.max(1)),
                                 grid: ValuationGrid::default(), order: Vec::with_capacity(capacity),
                                 repeat_nanos: Vec::new(), json: Vec::with_capacity(64 * 1024) };
            loop {
                let job = match rx.lock().unwrap().recv() {
                    Ok(job) => job,
                    Err(_) => return,
                };
                // a bug (or a snapshot the decoder let through) must cost one request, not the worker
                let status = match catch_unwind(AssertUnwindSafe(|| w.handle(&node, &job))) {
                    Ok(status) => status,
                    Err(_) => {
                        w = Worker { request: SearchRequest::default(), result: SearchResult::new(capacity.max(1)),
                                     grid: ValuationGrid::default(), order: Vec::new(), repeat_nanos: Vec::new(),
                                     json: b"{\"error\":\"internal error\"}".to_vec() };
                        StatusCode::INTERNAL_SERVER_ERROR
                    }
                };
                let _ = job.reply.send((status, Bytes::copy_from_slice(&w.json)));
            }
        }).unwrap();
    }

    let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
    rt.block_on(async move {
        let listener = TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], port))).await.expect("bind");
        println!("search node listening on http://localhost:{port} ({threads} search threads, queue {queue}, \
                  maxLimit {}, maxRepeat {}, rateLimit {})", node.limits.max_limit, node.limits.max_repeat,
                 node.rate_limiter.per_second);
        loop {
            let Ok((stream, peer)) = listener.accept().await else { continue };
            let _ = stream.set_nodelay(true);
            let (jobs, node) = (tx.clone(), node.clone());
            tokio::task::spawn(async move {
                let service = service_fn(move |req| serve(node.clone(), jobs.clone(), peer.ip(), req));
                let _ = http1::Builder::new().serve_connection(TokioIo::new(stream), service).await;
            });
        }
    });
}
