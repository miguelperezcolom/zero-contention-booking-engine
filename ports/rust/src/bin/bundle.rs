//! Writes one destination of the golden catalog as a single `ZCBB` bundle (the browser demo's
//! data): `bundle <destination> <out.zcbb>`. The ZCBS bytes are copied as exported by Java.

use std::fs;

use zcbe::{codec, golden};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let destination: String = args.get(1).cloned().unwrap_or_else(|| "1".into());
    let out = args.get(2).cloned().unwrap_or_else(|| "wasm/demo/destination-1.zcbb".into());
    let dir = golden::dir().join("catalog");
    let index = fs::read_to_string(dir.join("index.csv")).expect("golden data (see ports/README.md)");
    let snapshots: Vec<Vec<u8>> = index.lines().skip(1)
        .map(|l| l.split(',').collect::<Vec<_>>())
        .filter(|f| f[2] == destination)
        .map(|f| fs::read(dir.join(f[3])).unwrap())
        .collect();
    let bundle = codec::encode_bundle(&snapshots);
    let hotels = codec::decode_bundle(&bundle).expect("round trip");
    assert_eq!(hotels.len(), snapshots.len());
    fs::write(&out, &bundle).unwrap();
    println!("{out}: destination {destination}, {} hotels, {} bytes", snapshots.len(), bundle.len());
}
