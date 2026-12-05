//! Cheapest option per available hotel, as parallel arrays (SearchResult.java). Owned by the
//! caller, sized once with `Catalog::max_hotels_per_destination`, reused.

use crate::limits::MAX_ROOMS;

pub const ON_REQUEST: u8 = 1;
pub const REFUNDABLE: u8 = 2;

pub struct SearchResult {
    pub hotel_index: Vec<u32>,
    pub hotel_id: Vec<i32>,
    pub plan: Vec<u8>,
    /// Room and board sold (after upgrades).
    pub room: Vec<u8>,
    pub board: Vec<u8>,
    /// Inventory line sold from (the room's house line when the plan uses no pool).
    pub line: Vec<i16>,
    /// Room and board the option is priced as.
    pub priced_room: Vec<u8>,
    pub priced_board: Vec<u8>,
    /// Applied offers: bit `o` = offer index `o` of the hotel.
    pub offers: Vec<i64>,
    pub net_cents: Vec<i64>,
    pub selling_cents: Vec<i64>,
    pub tax_cents: Vec<i64>,
    pub flags: Vec<u8>,
    /// Mixed occupancies: rooms of the option (0 = identical rooms) and, per room, room sold,
    /// room priced, board sold and line (`MAX_ROOMS` entries per option).
    pub room_count: Vec<u8>,
    pub rooms_sold: Vec<u8>,
    pub rooms_priced: Vec<u8>,
    pub rooms_board: Vec<u8>,
    pub rooms_line: Vec<i16>,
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
            line: vec![0; capacity],
            priced_room: vec![0; capacity],
            priced_board: vec![0; capacity],
            offers: vec![0; capacity],
            net_cents: vec![0; capacity],
            selling_cents: vec![0; capacity],
            tax_cents: vec![0; capacity],
            flags: vec![0; capacity],
            room_count: vec![0; capacity],
            rooms_sold: vec![0; capacity * MAX_ROOMS],
            rooms_priced: vec![0; capacity * MAX_ROOMS],
            rooms_board: vec![0; capacity * MAX_ROOMS],
            rooms_line: vec![0; capacity * MAX_ROOMS],
            size: 0,
        }
    }

    pub(crate) fn clear(&mut self) {
        self.size = 0;
    }

    /// Panics when full, like Java: size the result for the largest destination.
    #[allow(clippy::too_many_arguments)]
    #[inline]
    pub(crate) fn add(&mut self, hotel_index: usize, hotel_id: i32, plan: usize, room: i32, board: i32,
                      priced_room: usize, priced_board: usize, line: i32, offers: i64, net: i64, selling: i64,
                      tax: i64, flags: u8) {
        let i = self.size;
        assert!(i < self.hotel_index.len(), "SearchResult capacity exceeded: size it with max_hotels_per_destination()");
        self.hotel_index[i] = hotel_index as u32;
        self.hotel_id[i] = hotel_id;
        self.plan[i] = plan as u8;
        self.room[i] = room as u8;
        self.board[i] = board as u8;
        self.room_count[i] = 0;
        self.line[i] = line as i16;
        self.priced_room[i] = priced_room as u8;
        self.priced_board[i] = priced_board as u8;
        self.offers[i] = offers;
        self.net_cents[i] = net;
        self.selling_cents[i] = selling;
        self.tax_cents[i] = tax;
        self.flags[i] = flags;
        self.size = i + 1;
    }

    /// Records the per-room assignment of the option just added (mixed occupancies).
    pub(crate) fn set_rooms(&mut self, count: usize, sold: &[i32], priced: &[i32], board: &[i32], line: &[i32]) {
        let i = self.size - 1;
        self.room_count[i] = count as u8;
        for k in 0..count {
            let at = i * MAX_ROOMS + k;
            self.rooms_sold[at] = sold[k] as u8;
            self.rooms_priced[at] = priced[k] as u8;
            self.rooms_board[at] = board[k] as u8;
            self.rooms_line[at] = line[k] as i16;
        }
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

    /// Rooms with their own assignment (mixed occupancies), 0 when every room is the same.
    pub fn mixed_rooms(&self, i: usize) -> usize {
        self.room_count[i] as usize
    }

    /// Room type sold for room `k` of the request.
    pub fn room_of(&self, i: usize, k: usize) -> u8 {
        if self.room_count[i] == 0 { self.room[i] } else { self.rooms_sold[i * MAX_ROOMS + k] }
    }

    /// Room type room `k` is priced as.
    pub fn priced_room_of(&self, i: usize, k: usize) -> u8 {
        if self.room_count[i] == 0 { self.priced_room[i] } else { self.rooms_priced[i * MAX_ROOMS + k] }
    }

    /// Board sold for room `k`.
    pub fn board_of(&self, i: usize, k: usize) -> u8 {
        if self.room_count[i] == 0 { self.board[i] } else { self.rooms_board[i * MAX_ROOMS + k] }
    }

    /// Inventory line room `k` sells from.
    pub fn line_of(&self, i: usize, k: usize) -> i16 {
        if self.room_count[i] == 0 { self.line[i] } else { self.rooms_line[i * MAX_ROOMS + k] }
    }
}
