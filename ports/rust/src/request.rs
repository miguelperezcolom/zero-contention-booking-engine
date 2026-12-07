//! A search request plus the per-hotel working state of the search (SearchRequest.java).
//! Owned by the caller, one per thread, reused: the engine itself holds no state and allocates
//! nothing. Every buffer is a fixed-size array inside the struct (no heap); a request with mixed
//! occupancies allocates its per-room requests once, when it is built ([`SearchRequest::room`]).

use crate::limits::*;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RequestError {
    Nights,
    Adults,
    TooManyChildren,
    ChildAge,
    Rooms,
    Channel,
    Buyer,
    Promo,
    Loyalty,
    Extra,
}

const RT: usize = MAX_ROOM_TYPES as usize;

/// Working state, rewritten for every hotel. Kept apart from the query fields so the rules can
/// borrow it mutably while reading the query.
#[derive(Clone)]
pub struct Scratch {
    pub eff_adults: i32,
    pub eff_children: i32,
    pub eff_infants: i32,
    pub tax_payers: i32,
    /// Bands of the non-infant children, oldest first.
    pub child_bands: [i32; MAX_CHILDREN],
    /// The same classification for prices: the hotel's, or that of a plan with its own bands
    /// (`price_class_of` = that plan, -1 = the hotel's).
    pub price_adults: i32,
    pub price_children: i32,
    pub price_infants: i32,
    pub price_bands: [i32; MAX_CHILDREN],
    pub price_class_of: i32,
    pub weights: [i64; MAX_SLOTS],
    pub non_zero_slots: [usize; MAX_SLOTS],
    pub non_zero_count: usize,

    /// Status of the last line chosen by `rules::pool_room_line`.
    pub line_status: i32,
    /// Per pool, memo of one hotel's inventory (rooms available, on request, line per room).
    pub hotel_stamp: i32,
    pub pool_stamp: [i32; MAX_POOLS],
    pub pool_ok: [u64; MAX_POOLS],
    pub pool_on_request: [u64; MAX_POOLS],
    pub pool_line: [i16; MAX_POOLS * RT],
    /// The same for a plan limited to a share of its pool (not memoized).
    pub share_line: [i16; RT],

    pub eligible_offers: [usize; MAX_OFFERS],
    /// Nights of the stay (bit i = night i) each eligible offer applies to.
    pub offer_nights: [u64; MAX_OFFERS],
    pub eligible_count: usize,
    /// Rooms the plan of the candidate can sell (upgrades need their room available).
    pub offer_rooms_ok: u64,
    /// Room and board the best offer outcome sells (-1 = the requested ones).
    pub upgrade_room: i32,
    pub upgrade_board: i32,
    pub bound_bp: i64,
    pub bound_fixed: i64,

    pub package_nights: [i32; MAX_PACKAGES],
    pub package_qty: [i32; MAX_PACKAGES],
    pub package_per_night: [i64; MAX_PACKAGES],
    pub package_per_stay: [i64; MAX_PACKAGES],

    pub night_offsets: [usize; MAX_NIGHTS],
    pub block_nights: [i64; MAX_NIGHTS / 28 + 2],
    pub night_units: [i64; MAX_NIGHTS],
    pub work: [i64; MAX_NIGHTS],
    /// Nights after the best offer outcome (valuation only: `rules::apply_offers_keeping_nights`).
    pub best_nights: [i64; MAX_NIGHTS],
    pub offer_mask: i64,
    pub stay_discount: i64,
}

impl Default for Scratch {
    fn default() -> Self {
        Scratch {
            eff_adults: 0,
            eff_children: 0,
            eff_infants: 0,
            tax_payers: 0,
            child_bands: [0; MAX_CHILDREN],
            price_adults: 0,
            price_children: 0,
            price_infants: 0,
            price_bands: [0; MAX_CHILDREN],
            price_class_of: -1,
            weights: [0; MAX_SLOTS],
            non_zero_slots: [0; MAX_SLOTS],
            non_zero_count: 0,
            line_status: 0,
            hotel_stamp: 0,
            pool_stamp: [0; MAX_POOLS],
            pool_ok: [0; MAX_POOLS],
            pool_on_request: [0; MAX_POOLS],
            pool_line: [0; MAX_POOLS * RT],
            share_line: [0; RT],
            eligible_offers: [0; MAX_OFFERS],
            offer_nights: [0; MAX_OFFERS],
            eligible_count: 0,
            offer_rooms_ok: 0,
            upgrade_room: -1,
            upgrade_board: -1,
            bound_bp: 0,
            bound_fixed: 0,
            package_nights: [0; MAX_PACKAGES],
            package_qty: [0; MAX_PACKAGES],
            package_per_night: [0; MAX_PACKAGES],
            package_per_stay: [0; MAX_PACKAGES],
            night_offsets: [0; MAX_NIGHTS],
            block_nights: [0; MAX_NIGHTS / 28 + 2],
            night_units: [0; MAX_NIGHTS],
            work: [0; MAX_NIGHTS],
            best_nights: [0; MAX_NIGHTS],
            offer_mask: 0,
            stay_discount: 0,
        }
    }
}

const RR: usize = MAX_ROOMS * RT;

/// Scratch of the mixed-occupancy search: per room and room type, the valuation of the option.
#[derive(Clone)]
pub struct MixedScratch {
    pub net: [i64; RR],
    pub tax: [i64; RR],
    pub offers: [i64; RR],
    pub line: [i16; RR],
    pub house_line: [i16; RR],
    pub sold: [u8; RR],
    pub sold_board: [u8; RR],
    pub on_request: [bool; RR],
    /// Per room: room types that can take it, cheapest first, and how many.
    pub order: [u8; RR],
    pub count: [usize; MAX_ROOMS],
    /// Cheapest net of the rooms from k on (lower bound of the rest of an assignment).
    pub rest_min: [i64; MAX_ROOMS + 1],
    /// Current and best assignment: room type per room.
    pub pick: [usize; MAX_ROOMS],
    pub best: [usize; MAX_ROOMS],
    pub best_net: i64,
    /// Units taken per line by the current partial assignment (at most 2 lines per room).
    pub used_line: [i32; 2 * MAX_ROOMS],
    pub used_count: [i32; 2 * MAX_ROOMS],
    pub used: usize,
    /// The winner so far of this hotel: per room, room sold, room priced, board sold, line.
    pub win_room: [i32; MAX_ROOMS],
    pub win_priced: [i32; MAX_ROOMS],
    pub win_board: [i32; MAX_ROOMS],
    pub win_line: [i32; MAX_ROOMS],
}

impl Default for MixedScratch {
    fn default() -> Self {
        MixedScratch {
            net: [0; RR],
            tax: [0; RR],
            offers: [0; RR],
            line: [0; RR],
            house_line: [0; RR],
            sold: [0; RR],
            sold_board: [0; RR],
            on_request: [false; RR],
            order: [0; RR],
            count: [0; MAX_ROOMS],
            rest_min: [0; MAX_ROOMS + 1],
            pick: [0; MAX_ROOMS],
            best: [0; MAX_ROOMS],
            best_net: 0,
            used_line: [0; 2 * MAX_ROOMS],
            used_count: [0; 2 * MAX_ROOMS],
            used: 0,
            win_room: [0; MAX_ROOMS],
            win_priced: [0; MAX_ROOMS],
            win_board: [0; MAX_ROOMS],
            win_line: [0; MAX_ROOMS],
        }
    }
}

/// Per room of a mixed request: its own request, and the search's scratch.
#[derive(Clone)]
pub struct Mixed {
    pub rooms: [SearchRequest; MAX_ROOMS],
    pub m: MixedScratch,
}

/// Who buys and when: the request fields the audience of plans and offers is checked against.
#[derive(Clone, Copy, Debug)]
pub struct Audience {
    pub channel: i32,
    pub market: i32,
    pub client: i32,
    pub client_group: i32,
    pub agent_type: i32,
    pub sale_scope: i32,
    pub booking_minute: i32,
}

#[derive(Clone)]
pub struct SearchRequest {
    pub destination_id: i32,
    pub check_in: i32,
    pub nights: i32,
    pub booking_day: i32,
    /// Booking instant in epoch minutes; `booking_day` is its day.
    pub booking_minute: i32,
    pub adults: i32,
    pub child_ages: [i32; MAX_CHILDREN],
    pub child_count: usize,
    /// Rooms requested (identical, or the first plus the mixed ones).
    pub rooms: i32,
    /// Rooms of the whole request, for offer conditions (a room of a mixed request is priced alone).
    pub rooms_in_request: i32,
    /// Mixed occupancies (model-v3 §1): the rooms after the first, given with [`SearchRequest::room`].
    pub extra_room_count: usize,
    pub extra_room_adults: [i32; MAX_ROOMS - 1],
    pub extra_room_children: [usize; MAX_ROOMS - 1],
    pub extra_room_ages: [i32; (MAX_ROOMS - 1) * MAX_CHILDREN],
    pub channel: i32,
    pub market: i32,
    /// Buyer: client and client group ids (0 = anonymous / none), agent type and sale scope (0..63).
    pub client: i32,
    pub client_group: i32,
    pub agent_type: i32,
    pub sale_scope: i32,
    /// Promo code index (0 = none) and loyalty tier (0 = not a member, 1..63).
    pub promo: i32,
    pub loyalty_tier: i32,
    /// Optional extras asked for: code (>= 1) and quantity.
    pub extra_codes: [i32; MAX_REQUESTED_EXTRAS],
    pub extra_quantities: [i32; MAX_REQUESTED_EXTRAS],
    pub extra_count: usize,
    pub scratch: Scratch,
    /// Allocated by the first [`SearchRequest::room`] call (building the request, not searching).
    pub mixed: Option<Box<Mixed>>,
}

impl Default for SearchRequest {
    fn default() -> Self {
        SearchRequest {
            destination_id: 0,
            check_in: 0,
            nights: 1,
            booking_day: 0,
            booking_minute: 0,
            adults: 2,
            child_ages: [0; MAX_CHILDREN],
            child_count: 0,
            rooms: 1,
            rooms_in_request: 1,
            extra_room_count: 0,
            extra_room_adults: [0; MAX_ROOMS - 1],
            extra_room_children: [0; MAX_ROOMS - 1],
            extra_room_ages: [0; (MAX_ROOMS - 1) * MAX_CHILDREN],
            channel: 0,
            market: 0,
            client: 0,
            client_group: 0,
            agent_type: 0,
            sale_scope: 0,
            promo: 0,
            loyalty_tier: 0,
            extra_codes: [0; MAX_REQUESTED_EXTRAS],
            extra_quantities: [0; MAX_REQUESTED_EXTRAS],
            extra_count: 0,
            scratch: Scratch::default(),
            mixed: None,
        }
    }
}

impl SearchRequest {
    /// Resets the request: one room, channel 0, market 0, anonymous buyer, no children, no
    /// extras, booked at midnight of `booking_day`.
    pub fn set(&mut self, destination_id: i32, check_in: i32, nights: i32, booking_day: i32, adults: i32)
        -> Result<&mut Self, RequestError> {
        if nights < 1 || nights > MAX_NIGHTS as i32 {
            return Err(RequestError::Nights);
        }
        if !(1..=MAX_ADULTS).contains(&adults) {
            return Err(RequestError::Adults);
        }
        self.destination_id = destination_id;
        self.check_in = check_in;
        self.nights = nights;
        self.booking_day = booking_day;
        self.booking_minute = booking_day.wrapping_mul(MINUTES_PER_DAY);
        self.adults = adults;
        self.child_count = 0;
        self.rooms = 1;
        self.rooms_in_request = 1;
        self.extra_room_count = 0;
        self.channel = 0;
        self.market = 0;
        self.client = 0;
        self.client_group = 0;
        self.agent_type = 0;
        self.sale_scope = 0;
        self.promo = 0;
        self.loyalty_tier = 0;
        self.extra_count = 0;
        Ok(self)
    }

    pub fn add_child(&mut self, age: i32) -> Result<&mut Self, RequestError> {
        if self.child_count == MAX_CHILDREN {
            return Err(RequestError::TooManyChildren);
        }
        if !(0..=17).contains(&age) {
            return Err(RequestError::ChildAge);
        }
        self.child_ages[self.child_count] = age;
        self.child_count += 1;
        Ok(self)
    }

    /// Number of identical rooms, each with the occupancy above.
    pub fn set_rooms(&mut self, n: i32) -> Result<&mut Self, RequestError> {
        if !(1..=MAX_ROOMS as i32).contains(&n) || self.extra_room_count > 0 {
            return Err(RequestError::Rooms);
        }
        self.rooms = n;
        self.rooms_in_request = n;
        Ok(self)
    }

    /// Adds another room with its own occupancy (model-v3 §1). The first room is the one given
    /// to [`SearchRequest::set`] and [`SearchRequest::add_child`]; every room goes in the same
    /// plan and board, each gets its own room type.
    pub fn room(&mut self, adults: i32, child_ages: &[i32]) -> Result<&mut Self, RequestError> {
        if self.rooms != 1 + self.extra_room_count as i32 || self.rooms == MAX_ROOMS as i32 {
            return Err(RequestError::Rooms);
        }
        if !(1..=MAX_ADULTS).contains(&adults) || child_ages.len() > MAX_CHILDREN {
            return Err(RequestError::Adults);
        }
        if child_ages.iter().any(|a| !(0..=17).contains(a)) {
            return Err(RequestError::ChildAge);
        }
        let k = self.extra_room_count;
        self.extra_room_count += 1;
        self.extra_room_adults[k] = adults;
        self.extra_room_children[k] = child_ages.len();
        self.extra_room_ages[k * MAX_CHILDREN..k * MAX_CHILDREN + child_ages.len()].copy_from_slice(child_ages);
        self.rooms += 1;
        self.rooms_in_request += 1;
        if self.mixed.is_none() {
            self.mixed = Some(Box::new(Mixed {
                rooms: std::array::from_fn(|_| SearchRequest::default()),
                m: MixedScratch::default(),
            }));
        }
        Ok(self)
    }

    /// Sales channel (0..63; markup is defined for 0..15) and market (0..255).
    pub fn set_channel(&mut self, channel: i32, market: i32) -> Result<&mut Self, RequestError> {
        if !(0..=63).contains(&channel) || !(0..MAX_MARKETS).contains(&market) {
            return Err(RequestError::Channel);
        }
        self.channel = channel;
        self.market = market;
        Ok(self)
    }

    /// Booking instant in epoch minutes (sell windows have a time); also sets the booking day.
    pub fn booking_time(&mut self, epoch_minute: i32) -> &mut Self {
        self.booking_minute = epoch_minute;
        self.booking_day = epoch_minute.div_euclid(MINUTES_PER_DAY);
        self
    }

    /// Who buys: client and client group ids (0 = anonymous), agent type and sale scope (0..63).
    pub fn buyer(&mut self, client: i32, client_group: i32, agent_type: i32, sale_scope: i32)
        -> Result<&mut Self, RequestError> {
        if client < 0 || client_group < 0 || !(0..MAX_AGENT_TYPES).contains(&agent_type)
            || !(0..MAX_SALE_SCOPES).contains(&sale_scope) {
            return Err(RequestError::Buyer);
        }
        self.client = client;
        self.client_group = client_group;
        self.agent_type = agent_type;
        self.sale_scope = sale_scope;
        Ok(self)
    }

    /// Promo code the request carries, as its index (0 = none).
    pub fn set_promo(&mut self, code: i32) -> Result<&mut Self, RequestError> {
        if code < 0 {
            return Err(RequestError::Promo);
        }
        self.promo = code;
        Ok(self)
    }

    /// Loyalty tier of the buyer: 0 = not a member, 1..63.
    pub fn set_loyalty(&mut self, tier: i32) -> Result<&mut Self, RequestError> {
        if !(0..=63).contains(&tier) {
            return Err(RequestError::Loyalty);
        }
        self.loyalty_tier = tier;
        Ok(self)
    }

    /// Asks for an optional extra (e.g. a cot) by code, `quantity` times.
    pub fn extra(&mut self, code: i32, quantity: i32) -> Result<&mut Self, RequestError> {
        if code < 1 || !(1..=99).contains(&quantity) {
            return Err(RequestError::Extra);
        }
        if let Some(i) = self.extra_codes[..self.extra_count].iter().position(|&c| c == code) {
            self.extra_quantities[i] = quantity;
            return Ok(self);
        }
        if self.extra_count == MAX_REQUESTED_EXTRAS {
            return Err(RequestError::Extra);
        }
        self.extra_codes[self.extra_count] = code;
        self.extra_quantities[self.extra_count] = quantity;
        self.extra_count += 1;
        Ok(self)
    }

    pub fn children(&self) -> &[i32] {
        &self.child_ages[..self.child_count]
    }

    pub fn extras(&self) -> &[i32] {
        &self.extra_codes[..self.extra_count]
    }

    pub fn audience(&self) -> Audience {
        Audience {
            channel: self.channel,
            market: self.market,
            client: self.client,
            client_group: self.client_group,
            agent_type: self.agent_type,
            sale_scope: self.sale_scope,
            booking_minute: self.booking_minute,
        }
    }

    /// Adults of room `k` (0 = the first room).
    pub fn room_adults(&self, k: usize) -> i32 {
        if k == 0 { self.adults } else { self.extra_room_adults[k - 1] }
    }

    /// Child ages of room `k`.
    pub fn room_children(&self, k: usize) -> &[i32] {
        if k == 0 {
            self.children()
        } else {
            let at = (k - 1) * MAX_CHILDREN;
            &self.extra_room_ages[at..at + self.extra_room_children[k - 1]]
        }
    }

    /// Whether the rooms have different occupancies (the children compared as sorted ages).
    pub fn mixed_occupancies(&self) -> bool {
        for k in 0..self.extra_room_count {
            if self.extra_room_adults[k] != self.adults || self.extra_room_children[k] != self.child_count {
                return true;
            }
            for age in 0..=17 {
                let mut a = 0;
                let mut b = 0;
                for i in 0..self.child_count {
                    a += (self.child_ages[i] == age) as i32;
                    b += (self.extra_room_ages[k * MAX_CHILDREN + i] == age) as i32;
                }
                if a != b {
                    return true;
                }
            }
        }
        false
    }

    /// Copies the request into one request per room (rooms of one unit; offers still see every room).
    pub(crate) fn prepare_rooms(&mut self) {
        let Some(mut mx) = self.mixed.take() else { return };
        for k in 0..self.rooms as usize {
            let r = &mut mx.rooms[k];
            r.destination_id = self.destination_id;
            r.check_in = self.check_in;
            r.nights = self.nights;
            r.booking_day = self.booking_day;
            r.booking_minute = self.booking_minute;
            r.adults = self.room_adults(k);
            let ages = self.room_children(k);
            r.child_ages[..ages.len()].copy_from_slice(ages);
            r.child_count = ages.len();
            r.rooms = 1;
            r.rooms_in_request = self.rooms;
            r.extra_room_count = 0;
            r.channel = self.channel;
            r.market = self.market;
            r.client = self.client;
            r.client_group = self.client_group;
            r.agent_type = self.agent_type;
            r.sale_scope = self.sale_scope;
            r.promo = self.promo;
            r.loyalty_tier = self.loyalty_tier;
            r.extra_codes = self.extra_codes;
            r.extra_quantities = self.extra_quantities;
            r.extra_count = self.extra_count;
        }
        self.mixed = Some(mx);
    }
}
