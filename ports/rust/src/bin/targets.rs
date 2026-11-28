//! Writes vegeta targets for the HTTP node from the benchmark request mix (varied dates, nights
//! 3/7/14, occupancies, channels, markets, lead times): `targets <destination> <count> [base-url]`.

use zcbe::api::civil;
use zcbe::mix::{self, Occupancy};

fn date(z: i32) -> String {
    let (y, m, d) = civil(z);
    format!("{y:04}-{m:02}-{d:02}")
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let destination: i32 = args.get(1).map_or(1, |s| s.parse().unwrap());
    let count: usize = args.get(2).map_or(5000, |s| s.parse().unwrap());
    let base = args.get(3).map_or("http://localhost:8080", String::as_str);
    let combos: Vec<(i32, Occupancy)> = [3, 7, 14].iter().flat_map(|&n| Occupancy::ALL.map(|o| (n, o))).collect();
    let per = count.div_ceil(combos.len());
    let mut lines = Vec::new();
    for &(nights, occupancy) in &combos {
        for q in mix::generate(destination, nights, occupancy, per) {
            let mut occ = q.adults.to_string();
            for a in q.children() {
                occ.push_str(&format!("-{a}"));
            }
            lines.push(format!("GET {base}/v2/hotel/available?destination={}&checkin={}&checkout={}&occupancy={occ}&rooms={}&channel={}&market={}&bookingDate={}",
                               q.destination_id, date(q.check_in), date(q.check_in + q.nights), q.rooms, q.channel, q.market, date(q.booking_day)));
        }
    }
    // interleave the combinations
    let mut out = Vec::with_capacity(count);
    for k in 0..per {
        for c in 0..combos.len() {
            if let Some(l) = lines.get(c * per + k) {
                out.push(l.as_str());
            }
        }
    }
    for l in out.into_iter().take(count) {
        println!("{l}");
    }
}
