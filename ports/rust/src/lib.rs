//! Rust port of the search engine of `engine-core` (model v2, docs/design/model-v2.md).
//!
//! - [`codec`]: `ZCBS` snapshots and `ZCBI` inventory events (SnapshotCodec.java);
//! - [`snapshot`]: the packed, immutable read model of one hotel (HotelSnapshot.java);
//! - [`catalog`]: immutable set of hotels + destination index, swapped atomically (Catalog/CatalogRef);
//! - [`engine`] and [`rules`]: the search (SearchEngine.java, Rules.java), allocation-free;
//! - [`request`], [`result`]: caller-owned, reusable request (with scratch) and result;
//! - [`mix`]: the benchmark request generator (RequestMix.java + java.util.SplittableRandom);
//! - [`golden`]: loaders for the golden data of ports/README.md.

pub mod api;
pub mod catalog;
pub mod codec;
pub mod engine;
pub mod golden;
pub mod limits;
pub mod mix;
pub mod request;
pub mod result;
pub mod rules;
pub mod snapshot;

pub use catalog::{Catalog, CatalogRef};
pub use engine::search;
pub use request::SearchRequest;
pub use result::SearchResult;
pub use snapshot::HotelSnapshot;
