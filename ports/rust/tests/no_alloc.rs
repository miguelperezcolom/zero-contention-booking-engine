//! The search allocates nothing: a counting global allocator around every golden search (mixed occupancies included).
//! (The only `unsafe` of the crate, test-only: implementing `GlobalAlloc` requires it.)

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering};

use zcbe::{golden, search, SearchResult};

struct Counting;
static ALLOCATIONS: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        ALLOCATIONS.fetch_add(1, Ordering::Relaxed);
        System.alloc(layout)
    }
    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        System.dealloc(ptr, layout)
    }
}

#[global_allocator]
static GLOBAL: Counting = Counting;

#[test]
fn search_does_not_allocate() {
    let dir = golden::dir();
    let catalog = golden::load_catalog(&dir).unwrap();
    let mut requests = golden::load_requests(&dir).unwrap();
    let mut result = SearchResult::new(catalog.max_hotels_per_destination());
    let before = ALLOCATIONS.load(Ordering::Relaxed);
    let mut found = 0;
    for req in requests.iter_mut() {
        found += search(&catalog, req, &mut result);
    }
    let allocations = ALLOCATIONS.load(Ordering::Relaxed) - before;
    assert!(found > 200_000);
    assert_eq!(allocations, 0, "{allocations} allocations in the golden searches");
}
