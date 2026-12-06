//! Search node (search-node SearchNode.java): the golden catalog in memory, served over HTTP/1.1.
//!
//! Same shape as the Java node: ONE IO thread (the JDK HttpServer dispatcher; here a tokio
//! current-thread runtime with hyper) and a fixed pool of search threads behind a BOUNDED queue.
//! When the queue is full the IO thread answers 503 at once, without searching.
//!
//! ```text
//! cargo run --release --bin node [-- --port 8080 --threads 1 --queue 128]
//! GET /v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9
//!     [&rooms=1][&channel=0][&market=0][&bookingDate=..][&limit=50][&offset=0]
//! GET /v2/destinations
//! ```
//! The catalog lives in a [`CatalogRef`] (arc-swap): an event consumer (phase 4) can build a new
//! catalog and swap it while the workers search, without locks on the search path.

use std::convert::Infallible;
use std::net::SocketAddr;
use std::sync::mpsc::{self, SyncSender, TrySendError};
use std::sync::Arc;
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

use zcbe::api::{self, ApiError, Query};
use zcbe::{engine, golden, CatalogRef, SearchRequest, SearchResult};

enum Route {
    Available,
    Destinations,
}

struct Job {
    route: Route,
    query: String,
    reply: oneshot::Sender<(StatusCode, Bytes)>,
}

/// Per-thread reusable state: request, result, sort order, JSON buffer.
struct Worker {
    request: SearchRequest,
    result: SearchResult,
    order: Vec<u64>,
    json: Vec<u8>,
}

fn today() -> i32 {
    (SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_secs() / 86_400) as i32
}

impl Worker {
    fn handle(&mut self, catalog: &CatalogRef, job: &Job) -> StatusCode {
        self.json.clear();
        let cat = catalog.load(); // one catalog for the search and the page
        if self.result.capacity() < cat.max_hotels_per_destination() {
            self.result = SearchResult::new(cat.max_hotels_per_destination()); // only after a catalog grows
        }
        let outcome: Result<(), ApiError> = match job.route {
            Route::Destinations => {
                api::render_destinations(&cat, &mut self.json);
                Ok(())
            }
            Route::Available => api::parse_available(&Query::parse(&job.query), today(), &mut self.request).map(|page| {
                let t0 = Instant::now();
                engine::search(&cat, &mut self.request, &mut self.result);
                let nanos = t0.elapsed().as_nanos() as u64;
                api::render_available(&cat, &self.request, &self.result, page, nanos, &mut self.order, &mut self.json);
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

fn arg(args: &[String], name: &str, default: &str) -> String {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).cloned().unwrap_or_else(|| default.to_string())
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

const OVERLOADED: &[u8] = b"{\"error\":\"overloaded, retry later\"}";

async fn serve(jobs: SyncSender<Job>, req: Request<Incoming>) -> Result<Response<Full<Bytes>>, Infallible> {
    if req.method() == Method::OPTIONS {
        return Ok(json(StatusCode::NO_CONTENT, Bytes::new()));
    }
    let route = match req.uri().path() {
        "/v2/hotel/available" => Route::Available,
        "/v2/destinations" => Route::Destinations,
        // cheap, on the IO thread: never queued behind searches (the generator reads it per step)
        "/v2/admin/cpu" => return Ok(json(StatusCode::OK, Bytes::from(cpu_json()))),
        _ => return Ok(json(StatusCode::NOT_FOUND, Bytes::from_static(b"{\"error\":\"not found\"}"))),
    };
    if req.method() != Method::GET {
        return Ok(json(StatusCode::METHOD_NOT_ALLOWED, Bytes::from_static(b"{\"error\":\"only GET\"}")));
    }
    let (tx, rx) = oneshot::channel();
    let job = Job { route, query: req.uri().query().unwrap_or("").to_string(), reply: tx };
    match jobs.try_send(job) {
        Ok(()) => {}
        Err(TrySendError::Full(_)) => {
            // rejected by the bounded queue: shed load, cheaply, on the IO thread
            let mut res = json(StatusCode::SERVICE_UNAVAILABLE, Bytes::from_static(OVERLOADED));
            res.headers_mut().insert(RETRY_AFTER, HeaderValue::from_static("1"));
            return Ok(res);
        }
        Err(TrySendError::Disconnected(_)) => panic!("search workers died"),
    }
    let (status, body) = rx.await.expect("worker dropped the reply");
    Ok(json(status, body))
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

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let port: u16 = arg(&args, "--port", "8080").parse().unwrap();
    let threads: usize = arg(&args, "--threads", &std::thread::available_parallelism().map_or(1, |n| n.get()).to_string())
        .parse().unwrap();
    let queue: usize = arg(&args, "--queue", "128").parse().unwrap();

    let t0 = Instant::now();
    let catalog = Arc::new(CatalogRef::new(golden::load_catalog(&golden::dir()).expect("golden catalog")));
    let cat = catalog.load();
    println!("catalog: {} hotels in {} destinations, decoded in {} ms", cat.size(), cat.destinations(), t0.elapsed().as_millis());
    let capacity = cat.max_hotels_per_destination();
    drop(cat);

    // fixed pool of search threads behind a bounded queue (std mpsc + a mutex on the receiver:
    // taken only by idle workers, never by the search itself)
    let (tx, rx) = mpsc::sync_channel::<Job>(queue);
    let rx = Arc::new(std::sync::Mutex::new(rx));
    for i in 0..threads {
        let (rx, catalog) = (rx.clone(), catalog.clone());
        std::thread::Builder::new().name(format!("search-{i}")).spawn(move || {
            let mut w = Worker { request: SearchRequest::default(), result: SearchResult::new(capacity),
                                 order: Vec::with_capacity(capacity), json: Vec::with_capacity(64 * 1024) };
            loop {
                let job = match rx.lock().unwrap().recv() {
                    Ok(job) => job,
                    Err(_) => return,
                };
                let status = w.handle(&catalog, &job);
                let _ = job.reply.send((status, Bytes::copy_from_slice(&w.json)));
            }
        }).unwrap();
    }

    let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
    rt.block_on(async move {
        let listener = TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], port))).await.expect("bind");
        println!("search node listening on http://localhost:{port} ({threads} search threads, queue {queue})");
        loop {
            let Ok((stream, _)) = listener.accept().await else { continue };
            let _ = stream.set_nodelay(true);
            let jobs = tx.clone();
            tokio::task::spawn(async move {
                let service = service_fn(move |req| serve(jobs.clone(), req));
                let _ = http1::Builder::new().serve_connection(TokioIo::new(stream), service).await;
            });
        }
    });
}
