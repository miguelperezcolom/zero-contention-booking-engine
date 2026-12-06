//! Valuation of one option, night by night (Valuator.java + ValuationGrid.java): the same rules
//! as the search, so net, selling price and tax always equal the search's. Serves
//! `GET /v2/hotel/valuation`; never runs on the search path.

use crate::catalog::Catalog;
use crate::limits::{BP, MAX_NIGHTS, POS_ADULTS};
use crate::request::SearchRequest;
use crate::rules::{self, AVAILABLE_ON_REQUEST};
use crate::snapshot::{HotelSnapshot, PLAN_STRIDE, PL_ADULT_FACTOR, PL_MODE, PL_REFUNDABLE, PL_SLOTS, RM_INCLUDED, ROOM_STRIDE};

/// Per-night breakdown of one option, in raw units (10^-4 cent), and its totals in cents.
#[derive(Clone)]
pub struct ValuationGrid {
    pub day: [i32; MAX_NIGHTS],
    pub base: [i64; MAX_NIGHTS],
    pub extra_adults: [i64; MAX_NIGHTS],
    pub children: [i64; MAX_NIGHTS],
    pub offer: [i64; MAX_NIGHTS],
    pub packages: [i64; MAX_NIGHTS],
    pub nights: usize,
    pub stay_offer: i64,
    pub stay_packages: i64,
    pub net_cents: i64,
    pub markup_cents: i64,
    pub selling_cents: i64,
    pub vat_cents: i64,
    pub tax_cents: i64,
    pub rooms: i32,
    pub hotel_id: i32,
    pub plan: usize,
    /// Room and board sold (after upgrades) and the ones the option is priced as.
    pub room: usize,
    pub board: usize,
    pub priced_room: usize,
    pub priced_board: usize,
    pub line: i32,
    pub offers: i64,
    pub extra_adult_count: i32,
    pub on_request: bool,
    pub refundable: bool,
}

impl Default for ValuationGrid {
    fn default() -> Self {
        ValuationGrid {
            day: [0; MAX_NIGHTS],
            base: [0; MAX_NIGHTS],
            extra_adults: [0; MAX_NIGHTS],
            children: [0; MAX_NIGHTS],
            offer: [0; MAX_NIGHTS],
            packages: [0; MAX_NIGHTS],
            nights: 0,
            stay_offer: 0,
            stay_packages: 0,
            net_cents: 0,
            markup_cents: 0,
            selling_cents: 0,
            vat_cents: 0,
            tax_cents: 0,
            rooms: 0,
            hotel_id: 0,
            plan: 0,
            room: 0,
            board: 0,
            priced_room: 0,
            priced_board: 0,
            line: -1,
            offers: 0,
            extra_adult_count: 0,
            on_request: false,
            refundable: false,
        }
    }
}

impl ValuationGrid {
    pub fn night_units(&self, n: usize) -> i64 {
        self.base[n] + self.extra_adults[n] + self.children[n] + self.offer[n] + self.packages[n]
    }

    pub fn total_cents(&self) -> i64 {
        self.selling_cents + self.tax_cents
    }

    /// Raw units to cents, half up (ValuationGrid.cents). Cells rounded one by one may differ
    /// from the total by a cent.
    pub fn cents(units: i64) -> i64 {
        (units + BP / 2).div_euclid(BP)
    }
}

fn plan_field(h: &HotelSnapshot, p: usize, field: usize) -> i32 {
    h.hdr[h.plan_base as usize + p * PLAN_STRIDE + field]
}

/// Valuates hotel `hotel_index`, `plan`, `room`, `board` for `req` (Valuator.valuate).
/// Returns false if the option is not available (the grid is then left with 0 nights).
pub fn valuate(catalog: &Catalog, hotel_index: usize, plan: usize, room: usize, board: usize, req: &mut SearchRequest,
               out: &mut ValuationGrid) -> bool {
    out.nights = 0;
    let Some(h) = catalog.hotels.get(hotel_index) else { return false };
    let h: &HotelSnapshot = h;
    let nights = req.nights as usize;
    let lead = req.check_in - req.booking_day;
    if lead < 0 || plan >= h.plans as usize || room >= h.rooms as usize || board >= h.boards as usize {
        return false;
    }
    let Some(d0) = rules::open_day_index(h, req.check_in, req.nights) else { return false };
    rules::classify(h, req);
    let units = req.rooms;
    {
        let s = &req.scratch;
        if !rules::occupancy_fits(h, room, s.eff_adults, s.eff_children, s.eff_infants) {
            return false;
        }
    }
    // rooms the plan can sell (a room upgrade needs its room available), then the requested one
    let mut rooms_ok = 0u64;
    {
        let s = &mut req.scratch;
        if !h.off_type.is_empty() {
            for t in 0..h.rooms as usize {
                if rules::occupancy_fits(h, t, s.eff_adults, s.eff_children, s.eff_infants)
                    && rules::plan_room_line(h, plan, t, s, d0, nights, units) >= 0 {
                    rooms_ok |= 1 << t;
                }
            }
        }
    }
    let mut line = rules::plan_room_line(h, plan, room, &mut req.scratch, d0, nights, units);
    let mut inventory = req.scratch.line_status;
    if line < 0 || !rules::plan_sellable(h, plan, &req.audience())
        || !rules::restrictions_ok(h, plan, room, d0, nights, lead, req.channel) {
        return false;
    }
    let main = {
        let ages = &req.child_ages[..req.child_count];
        rules::weights(h, plan, room, req.adults, ages, &mut req.scratch)
    };
    if main < 0 {
        return false;
    }
    let main = main as usize;
    let slots = plan_field(h, plan, PL_SLOTS) as usize;
    let units64 = units as i64;

    // split the weights into base / extra adults / children, per pricing mode
    let mode = plan_field(h, plan, PL_MODE);
    let mut accommodation = 0i64;
    let mut extra_adults = 0i32;
    {
        let s = &mut req.scratch;
        let w = s.weights;
        let mut extra_w1 = 0i64;
        let mut adult_w0 = w[0];
        if mode == 0 {
            extra_adults = (s.price_adults - h.hdr[room * ROOM_STRIDE + RM_INCLUDED]).max(0);
            extra_w1 = extra_adults as i64 * BP;
        } else if mode == 1 {
            adult_w0 = 0;
            if s.price_adults == 1 {
                adult_w0 = plan_field(h, plan, PL_ADULT_FACTOR) as i64;
            } else {
                for a in 1..=s.price_adults {
                    adult_w0 += plan_field(h, plan, PL_ADULT_FACTOR + a.min(4) as usize) as i64;
                }
            }
        } else if mode == 2 {
            extra_adults = (s.price_adults - 5).max(0);
        }
        rules::night_offsets(h, plan, room, d0, nights, s);
        let values = &h.hdr;
        for n in 0..nights {
            let v = s.night_offsets[n] + board * slots;
            if values[v + main] <= 0 {
                out.nights = 0;
                return false;
            }
            let (mut b, mut e, mut c) = (0i64, 0i64, 0i64);
            if mode == 0 {
                b = w[0] * values[v] as i64;
                e = extra_w1 * values[v + 1] as i64;
                c = (w[1] - extra_w1) * values[v + 1] as i64;
            } else if mode == 1 {
                b = adult_w0 * values[v] as i64;
                c = (w[0] - adult_w0) * values[v] as i64;
            } else if mode == 2 {
                b = w[main] * values[v + main] as i64;
                e = w[5] * values[v + 5] as i64;
                for k in 6..slots {
                    c += w[k] * values[v + k] as i64;
                }
            } else {
                // positional: unit and adults / children and infants
                for k in 0..2 + POS_ADULTS {
                    b += w[k] * values[v + k] as i64;
                }
                for k in 2 + POS_ADULTS..slots {
                    c += w[k] * values[v + k] as i64;
                }
            }
            s.night_units[n] = b + e + c;
            accommodation += b + e + c;
            out.day[n] = req.check_in + n as i32;
            out.base[n] = b * units64;
            out.extra_adults[n] = e * units64;
            out.children[n] = c * units64;
        }
    }

    rules::prepare_offers(h, req, lead);
    rules::prepare_packages(h, req);
    if !rules::extras_available(h, &req.scratch, &req.extra_codes[..req.extra_count], plan, room, board) {
        out.nights = 0;
        return false;
    }
    let s = &mut req.scratch;
    let mut after_offers = accommodation;
    let mut mask = 0i64;
    let mut sold_room = room;
    let mut sold_board = board;
    let offers = s.eligible_count > 0;
    if offers {
        s.offer_rooms_ok = rooms_ok;
        after_offers = rules::apply_offers_keeping_nights(h, s, nights, plan, room, board, accommodation);
        mask = s.offer_mask;
        if s.upgrade_room >= 0 {
            sold_room = s.upgrade_room as usize;
            line = rules::plan_room_line(h, plan, sold_room, s, d0, nights, units);
            inventory = s.line_status;
        }
        if s.upgrade_board >= 0 {
            sold_board = s.upgrade_board as usize;
        }
    }
    let packages_count = h.pkg_plans.len();
    for n in 0..nights {
        out.offer[n] = if offers { (s.best_nights[n] - s.night_units[n]) * units64 } else { 0 };
        let mut pk = 0i64;
        for k in 0..packages_count {
            if rules::package_active(h, s, k, plan, room, board)
                && rules::package_on_night(h, k, req.check_in + n as i32, n as i32, nights as i32) {
                pk += s.package_per_night[k] * s.package_qty[k] as i64;
            }
        }
        out.packages[n] = pk * BP * units64;
    }
    let mut flat = 0i64;
    for k in 0..packages_count {
        if rules::package_active(h, s, k, plan, room, board) {
            flat += s.package_per_stay[k] * s.package_qty[k] as i64;
        }
    }
    // the per-stay offer cannot take the accommodation below zero (same rule as the search)
    let nights_after: i64 = (0..nights).map(|n| if offers { s.best_nights[n] } else { s.night_units[n] }).sum();
    out.stay_offer = -(nights_after - after_offers) * units64;
    out.stay_packages = flat * BP * units64;

    let packages = rules::package_units(h, s, plan, room, board);
    out.net_cents = rules::net_cents(h, plan, (after_offers + packages) * units64);
    out.selling_cents = rules::selling(h, plan, req.channel, out.net_cents, units);
    out.markup_cents = out.selling_cents - out.net_cents;
    out.vat_cents = rules::vat(h, plan, out.selling_cents);
    out.tax_cents = rules::tourist_tax(h, req) + out.vat_cents;
    out.nights = nights;
    out.rooms = units;
    out.hotel_id = h.hotel_id;
    out.plan = plan;
    out.room = sold_room;
    out.board = sold_board;
    out.priced_room = room;
    out.priced_board = board;
    out.line = line;
    out.offers = mask;
    out.extra_adult_count = extra_adults;
    out.on_request = inventory == AVAILABLE_ON_REQUEST;
    out.refundable = plan_field(h, plan, PL_REFUNDABLE) != 0;
    true
}
