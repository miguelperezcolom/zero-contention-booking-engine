//! The engine as a WebAssembly module (wasm32-unknown-unknown), used through `zcbe.js`.
//!
//! Plain C-ABI exports over numbers only; bytes travel through two buffers owned by this module
//! (`input` and `output`), which JavaScript reads and writes in the module's memory. No `unsafe`,
//! no imports: timing is done on the JavaScript side around the calls (browsers coarsen
//! `performance.now()`, so per-search figures come from batches, see `run_searches`).
//!
//! Single-threaded (one wasm instance = one thread): the state lives in a `thread_local`.

use std::cell::RefCell;
use std::sync::Arc;

use zcbe::api::{self, ApiError, Page, Query};
use zcbe::mix::{self, Occupancy};
use zcbe::{codec, engine, golden, Catalog, SearchRequest, SearchResult};

struct State {
    catalog: Option<Catalog>,
    request: SearchRequest,
    result: SearchResult,
    order: Vec<u64>,
    last: Result<Page, ApiError>,
    bench: Vec<SearchRequest>,
    input: Vec<u8>,
    output: Vec<u8>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State {
        catalog: None,
        request: SearchRequest::default(),
        result: SearchResult::new(0),
        order: Vec::new(),
        last: Err(ApiError { status: 400, message: "no search yet".into() }),
        bench: Vec::new(),
        input: Vec::new(),
        output: Vec::new(),
    });
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with(|s| f(&mut s.borrow_mut()))
}

/// Resizes the input buffer to `len` bytes and returns its address (JavaScript writes there).
#[no_mangle]
pub extern "C" fn input(len: usize) -> *mut u8 {
    with(|s| {
        s.input.clear();
        s.input.resize(len, 0);
        s.input.as_mut_ptr()
    })
}

/// Address of the output buffer (valid until the next call).
#[no_mangle]
pub extern "C" fn output() -> *const u8 {
    with(|s| s.output.as_ptr())
}

/// Loads the input buffer as a `ZCBB` bundle. Returns the number of hotels, or -1 if invalid.
#[no_mangle]
pub extern "C" fn load_bundle() -> i32 {
    with(|s| match codec::decode_bundle(&s.input) {
        Ok(hotels) => {
            let catalog = Catalog::new(hotels.into_iter().map(Arc::new).collect());
            s.result = SearchResult::new(catalog.max_hotels_per_destination());
            s.order = Vec::with_capacity(catalog.max_hotels_per_destination());
            s.bench.clear();
            let n = catalog.size() as i32;
            s.catalog = Some(catalog);
            s.input = Vec::new();
            n
        }
        Err(_) => -1,
    })
}

/// Destination id of the first hotel of the catalog (the demo bundles one destination), or -1.
#[no_mangle]
pub extern "C" fn first_destination() -> i32 {
    with(|s| s.catalog.as_ref().and_then(|c| c.hotels.first()).map_or(-1, |h| h.destination_id))
}

/// Hotels of a destination in the loaded catalog.
#[no_mangle]
pub extern "C" fn hotels_in(destination: i32) -> i32 {
    with(|s| s.catalog.as_ref().map_or(0, |c| c.hotels_in(destination) as i32))
}

/// Parses the input buffer as the query string of `/v2/hotel/available` and searches.
/// Returns the number of available hotels, or minus the HTTP status of the error.
#[no_mangle]
pub extern "C" fn search(today: i32) -> i32 {
    with(|s| {
        let State { catalog, request, result, last, input, .. } = s;
        let Some(cat) = catalog.as_ref() else {
            *last = Err(ApiError { status: 503, message: "no catalog loaded".into() });
            return -503;
        };
        let query = String::from_utf8_lossy(input);
        *last = api::parse_available(&Query::parse(&query), today, request);
        match last {
            Ok(_) => engine::search(cat, request, result) as i32,
            Err(e) => -(e.status as i32),
        }
    })
}

/// Writes the JSON page of the last search into the output buffer; returns its length.
#[no_mangle]
pub extern "C" fn render(compute_nanos: f64) -> usize {
    with(|s| {
        s.output.clear();
        match (&s.last, s.catalog.as_ref()) {
            (Ok(page), Some(cat)) => api::render_available(cat, &s.request, &s.result, *page, compute_nanos as u64,
                                                            &mut s.order, &mut s.output),
            (Err(e), _) => api::render_error(e, &mut s.output),
            (Ok(_), None) => {}
        }
        s.output.len()
    })
}

/// Writes the last result in the format of golden `expected.csv` (request id 0, catalog order).
#[no_mangle]
pub extern "C" fn render_csv() -> usize {
    with(|s| {
        let mut text = String::new();
        if s.last.is_ok() {
            golden::format_result(0, &s.result, &mut text);
        }
        s.output.clear();
        s.output.extend_from_slice(text.as_bytes());
        s.output.len()
    })
}

/// Runs `n` searches over the destination, cycling over the 4096 requests of the benchmark mix
/// (`nights`, 2 adults; same generator as engine-bench). Returns a checksum (sum of totals) so
/// the work cannot be optimised away; JavaScript times the call.
#[no_mangle]
pub extern "C" fn run_searches(destination: i32, nights: i32, n: u32) -> f64 {
    with(|s| {
        let State { catalog, result, bench, .. } = s;
        let Some(cat) = catalog.as_ref() else { return -1.0 };
        if bench.first().is_none_or(|q| q.destination_id != destination || q.nights != nights) {
            *bench = mix::generate(destination, nights, Occupancy::A2, 4096);
        }
        let mut checksum = 0i64;
        for k in 0..n as usize {
            let found = engine::search(cat, &mut bench[k & 4095], result);
            for i in 0..found {
                checksum = checksum.wrapping_add(result.total_cents(i));
            }
        }
        checksum as f64
    })
}
