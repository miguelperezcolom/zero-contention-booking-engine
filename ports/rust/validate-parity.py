#!/usr/bin/env python3
"""Random corruptions of the golden snapshots, decoded by Java (HotelSnapshot.validate) and by the
Rust port: both must accept the same files and name the same failing check; Rust must never panic.

    cargo build --release --example validate_files && mvn -q -pl engine-core compile   # once
    python3 -I ports/rust/validate-parity.py [cases] [seed]
"""
import os, random, struct, subprocess, sys, tempfile, collections

root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
cases = int(sys.argv[1]) if len(sys.argv) > 1 else 3000
rng = random.Random(int(sys.argv[2]) if len(sys.argv) > 2 else 7)
cat = os.path.join(root, "ports", "golden", "catalog")
files = sorted(f for f in os.listdir(cat) if f.endswith(".zcbs"))

with tempfile.TemporaryDirectory() as tmp:
    paths = []
    for i in range(cases):
        b = bytearray(open(os.path.join(cat, rng.choice(files)), "rb").read())
        for _ in range(rng.choice((1, 1, 1, 2))):
            at = rng.randrange(16, len(b) - 4)        # after magic, format and hotel version
            kind = rng.random()
            if kind < 0.4:                            # one byte
                b[at] = rng.randrange(256)
            elif kind < 0.8:                          # a small int, the kind of value indexes hold
                b[at:at + 4] = struct.pack("<i", rng.randrange(-3, 80))
            else:                                     # a 16-bit value (cal indexes, lines)
                b[at:at + 2] = struct.pack("<h", rng.randrange(-3, 300))
        p = os.path.join(tmp, f"c{i}.zcbs")
        open(p, "wb").write(b)
        paths.append(p)

    def run(cmd):
        out = []
        for k in range(0, len(paths), 500):
            out += subprocess.run(cmd + paths[k:k + 500], capture_output=True, text=True, check=True).stdout.split("\n")[:-1]
        return out

    rust = run([os.path.join(root, "ports", "rust", "target", "release", "examples", "validate_files")])
    java = run(["java", "-cp", os.path.join(root, "engine-core", "target", "classes"),
                os.path.join(root, "ports", "rust", "ValidateFiles.java")])
    keep = os.path.join(root, "ports", "rust", "target", "parity-diffs")
    for i, (j, r) in enumerate(zip(java, rust)):
        if j != r:
            os.makedirs(keep, exist_ok=True)
            os.replace(paths[i], os.path.join(keep, f"c{i}.zcbs"))   # kept for debugging

counts = collections.Counter(j.split(" ")[0] for j in java)
diff = [(i, j, r) for i, (j, r) in enumerate(zip(java, rust)) if j != r]
print(f"{cases} corruptions: Java {dict(counts)}; Rust panics {sum(r.startswith("panic") for r in rust)}; differences {len(diff)}")
checks = collections.Counter(j for j in java if j.startswith("corrupt"))
print("checks hit:", len(checks), dict(checks.most_common()))
for i, j, r in diff[:20]:
    print(f"  case {i}: java={j!r} rust={r!r}")
sys.exit(1 if diff or any(r.startswith("panic") for r in rust) else 0)
