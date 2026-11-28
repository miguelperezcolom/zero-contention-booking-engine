//! A search request plus the per-hotel working state of the search (SearchRequest.java).
//! Owned by the caller, one per thread, reused: the engine itself holds no state and allocates
//! nothing. Every buffer is a fixed-size array inside the struct (no heap).

use crate::limits::*;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RequestError {
    Nights,
    Adults,
    TooManyChildren,
    ChildAge,
    Rooms,
    Channel,
}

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
    pub weights: [i64; MAX_SLOTS],
    pub non_zero_slots: [usize; MAX_SLOTS],
    pub non_zero_count: usize,

    pub eligible_offers: [usize; MAX_OFFERS],
    pub offer_first_night: [usize; MAX_OFFERS],
    pub offer_end_night: [usize; MAX_OFFERS],
    pub eligible_count: usize,
    pub bound_bp: i64,
    pub bound_fixed: i64,

    pub package_nights: [i32; MAX_PACKAGES],

    pub night_offsets: [usize; MAX_NIGHTS],
    pub block_nights: [i64; MAX_NIGHTS / 28 + 2],
    pub night_units: [i64; MAX_NIGHTS],
    pub work: [i64; MAX_NIGHTS],
    pub offer_mask: i64,
}

impl Default for Scratch {
    fn default() -> Self {
        Scratch {
            eff_adults: 0,
            eff_children: 0,
            eff_infants: 0,
            tax_payers: 0,
            child_bands: [0; MAX_CHILDREN],
            weights: [0; MAX_SLOTS],
            non_zero_slots: [0; MAX_SLOTS],
            non_zero_count: 0,
            eligible_offers: [0; MAX_OFFERS],
            offer_first_night: [0; MAX_OFFERS],
            offer_end_night: [0; MAX_OFFERS],
            eligible_count: 0,
            bound_bp: 0,
            bound_fixed: 0,
            package_nights: [0; MAX_PACKAGES],
            night_offsets: [0; MAX_NIGHTS],
            block_nights: [0; MAX_NIGHTS / 28 + 2],
            night_units: [0; MAX_NIGHTS],
            work: [0; MAX_NIGHTS],
            offer_mask: 0,
        }
    }
}

#[derive(Clone)]
pub struct SearchRequest {
    pub destination_id: i32,
    pub check_in: i32,
    pub nights: i32,
    pub booking_day: i32,
    pub adults: i32,
    pub child_ages: [i32; MAX_CHILDREN],
    pub child_count: usize,
    pub rooms: i32,
    pub channel: i32,
    pub market: i32,
    pub scratch: Scratch,
}

impl Default for SearchRequest {
    fn default() -> Self {
        SearchRequest {
            destination_id: 0,
            check_in: 0,
            nights: 1,
            booking_day: 0,
            adults: 2,
            child_ages: [0; MAX_CHILDREN],
            child_count: 0,
            rooms: 1,
            channel: 0,
            market: 0,
            scratch: Scratch::default(),
        }
    }
}

impl SearchRequest {
    /// Resets the request: one room, channel 0, market 0, no children.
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
        self.adults = adults;
        self.child_count = 0;
        self.rooms = 1;
        self.channel = 0;
        self.market = 0;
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

    pub fn set_rooms(&mut self, n: i32) -> Result<&mut Self, RequestError> {
        if !(1..=MAX_ROOMS).contains(&n) {
            return Err(RequestError::Rooms);
        }
        self.rooms = n;
        Ok(self)
    }

    pub fn set_channel(&mut self, channel: i32, market: i32) -> Result<&mut Self, RequestError> {
        if !(0..=63).contains(&channel) || !(0..=63).contains(&market) {
            return Err(RequestError::Channel);
        }
        self.channel = channel;
        self.market = market;
        Ok(self)
    }

    pub fn children(&self) -> &[i32] {
        &self.child_ages[..self.child_count]
    }
}
