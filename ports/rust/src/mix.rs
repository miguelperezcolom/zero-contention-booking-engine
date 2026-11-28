//! The benchmark request mix (engine-datagen RequestMix.java), bit-for-bit: same seeds, same
//! `java.util.SplittableRandom` sequence. The golden test checks that the first 25 requests of
//! every combination equal `requests.csv`, so the benchmark measures the same 4096 requests per
//! scenario as engine-bench (on the golden catalog's destination ids).

use crate::request::SearchRequest;

pub const DEFAULT_SEED: i64 = 20_271_128;
pub const FIRST_DAY: i32 = 20_819; // 2027-01-01
pub const DAYS: i32 = 365;

const GOLDEN_GAMMA: u64 = 0x9E37_79B9_7F4A_7C15;
pub const CHANNEL_WEB: i32 = 0;
pub const CHANNEL_MOBILE: i32 = 1;
pub const CHANNEL_OTA: i32 = 2;
pub const CHANNEL_B2B: i32 = 3;
pub const MARKET_INTERNATIONAL: i32 = 0;
pub const MARKET_DOMESTIC: i32 = 1;

/// Occupancies of the benchmark scenarios (Occupancy.java): (adults, children), in ordinal order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Occupancy {
    A2,
    A2C2,
    A3,
}

impl Occupancy {
    pub const ALL: [Occupancy; 3] = [Occupancy::A2, Occupancy::A2C2, Occupancy::A3];

    fn adults_children(self) -> (i32, i32) {
        match self {
            Occupancy::A2 => (2, 0),
            Occupancy::A2C2 => (2, 2),
            Occupancy::A3 => (3, 0),
        }
    }
}

/// `java.util.SplittableRandom`, the methods RequestMix uses.
pub struct SplittableRandom {
    seed: u64,
}

impl SplittableRandom {
    pub fn new(seed: i64) -> Self {
        SplittableRandom { seed: seed as u64 }
    }

    fn next_seed(&mut self) -> u64 {
        self.seed = self.seed.wrapping_add(GOLDEN_GAMMA);
        self.seed
    }

    fn mix64(mut z: u64) -> u64 {
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn mix32(mut z: u64) -> i32 {
        z = (z ^ (z >> 33)).wrapping_mul(0x62A9_D9ED_7997_05F5);
        ((z ^ (z >> 28)).wrapping_mul(0xCB24_D0A5_C88C_35B3) >> 32) as i32
    }

    pub fn next_int(&mut self) -> i32 {
        Self::mix32(self.next_seed())
    }

    /// `nextInt(bound)`: RandomSupport.boundedNextInt (rejection of over-represented values).
    pub fn next_int_bounded(&mut self, bound: i32) -> i32 {
        let mut r = self.next_int();
        let m = bound - 1;
        if bound & m == 0 {
            return r & m;
        }
        let mut u = ((r as u32) >> 1) as i32;
        loop {
            r = u % bound;
            if u.wrapping_add(m).wrapping_sub(r) >= 0 {
                return r;
            }
            u = ((self.next_int() as u32) >> 1) as i32;
        }
    }

    pub fn next_double(&mut self) -> f64 {
        (Self::mix64(self.next_seed()) >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
    }
}

/// SyntheticCatalog.mix: splitmix64 of a seed and an id.
pub fn mix(seed: i64, id: i64) -> i64 {
    let z = (seed as u64).wrapping_add((id as u64).wrapping_mul(GOLDEN_GAMMA));
    SplittableRandom::mix64(z) as i64
}

fn lead(rnd: &mut SplittableRandom) -> i32 {
    let p = rnd.next_double();
    if p < 0.2 {
        return rnd.next_int_bounded(8);
    }
    if p < 0.5 {
        return 8 + rnd.next_int_bounded(23);
    }
    if p < 0.8 {
        return 31 + rnd.next_int_bounded(60);
    }
    91 + rnd.next_int_bounded(90)
}

/// RequestMix.generate for the benchmark spec (seed, 2027-01-01, 365 days).
pub fn generate(destination: i32, nights: i32, occupancy: Occupancy, count: usize) -> Vec<SearchRequest> {
    let id = ((destination as i64) << 40) ^ ((nights as i64) << 20) ^ ((occupancy as i64) << 8);
    let mut rnd = SplittableRandom::new(mix(DEFAULT_SEED ^ 0x5EA2C4, id));
    let span = DAYS - nights;
    let (adults, children) = occupancy.adults_children();
    (0..count)
        .map(|_| {
            let check_in = FIRST_DAY + rnd.next_int_bounded(span + 1);
            let mut req = SearchRequest::default();
            req.set(destination, check_in, nights, check_in - lead(&mut rnd), adults).unwrap();
            for _ in 0..children {
                req.add_child(2 + rnd.next_int_bounded(10)).unwrap();
            }
            let ch = rnd.next_double();
            let channel = if ch < 0.45 {
                CHANNEL_WEB
            } else if ch < 0.60 {
                CHANNEL_MOBILE
            } else if ch < 0.90 {
                CHANNEL_OTA
            } else {
                CHANNEL_B2B
            };
            let market = if rnd.next_double() < 0.3 { MARKET_DOMESTIC } else { MARKET_INTERNATIONAL };
            req.set_channel(channel, market).unwrap();
            if rnd.next_double() < 0.1 {
                req.set_rooms(2).unwrap();
            }
            req
        })
        .collect()
}
