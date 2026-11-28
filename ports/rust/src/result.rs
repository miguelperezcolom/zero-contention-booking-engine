//! Cheapest option per available hotel, as parallel arrays (SearchResult.java). Owned by the
//! caller, sized once with `Catalog::max_hotels_per_destination`, reused.

pub const ON_REQUEST: u8 = 1;
pub const REFUNDABLE: u8 = 2;

pub struct SearchResult {
    pub hotel_index: Vec<u32>,
    pub hotel_id: Vec<i32>,
    pub plan: Vec<u8>,
    pub room: Vec<u8>,
    pub board: Vec<u8>,
    /// Applied offers: bit `o` = offer index `o` of the hotel.
    pub offers: Vec<i64>,
    pub net_cents: Vec<i64>,
    pub selling_cents: Vec<i64>,
    pub tax_cents: Vec<i64>,
    pub flags: Vec<u8>,
    size: usize,
}

impl SearchResult {
    pub fn new(capacity: usize) -> SearchResult {
        SearchResult {
            hotel_index: vec![0; capacity],
            hotel_id: vec![0; capacity],
            plan: vec![0; capacity],
            room: vec![0; capacity],
            board: vec![0; capacity],
            offers: vec![0; capacity],
            net_cents: vec![0; capacity],
            selling_cents: vec![0; capacity],
            tax_cents: vec![0; capacity],
            flags: vec![0; capacity],
            size: 0,
        }
    }

    pub(crate) fn clear(&mut self) {
        self.size = 0;
    }

    /// Panics when full, like Java: size the result for the largest destination.
    #[allow(clippy::too_many_arguments)]
    #[inline]
    pub(crate) fn add(&mut self, hotel_index: usize, hotel_id: i32, plan: usize, room: usize, board: usize,
                      offers: i64, net: i64, selling: i64, tax: i64, flags: u8) {
        let i = self.size;
        assert!(i < self.hotel_index.len(), "SearchResult capacity exceeded: size it with max_hotels_per_destination()");
        self.hotel_index[i] = hotel_index as u32;
        self.hotel_id[i] = hotel_id;
        self.plan[i] = plan as u8;
        self.room[i] = room as u8;
        self.board[i] = board as u8;
        self.offers[i] = offers;
        self.net_cents[i] = net;
        self.selling_cents[i] = selling;
        self.tax_cents[i] = tax;
        self.flags[i] = flags;
        self.size = i + 1;
    }

    pub fn capacity(&self) -> usize {
        self.hotel_index.len()
    }

    pub fn size(&self) -> usize {
        self.size
    }

    pub fn total_cents(&self, i: usize) -> i64 {
        self.selling_cents[i] + self.tax_cents[i]
    }

    pub fn on_request(&self, i: usize) -> bool {
        self.flags[i] & ON_REQUEST != 0
    }

    pub fn refundable(&self, i: usize) -> bool {
        self.flags[i] & REFUNDABLE != 0
    }
}
