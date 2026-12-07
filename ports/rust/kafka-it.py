#!/usr/bin/env python3
"""Integration test of the Rust node against a real Kafka and the Java node (see README, "Events").

  ports/rust/kafka-it.py            # needs docker, java 21+, cargo; from any directory

1. starts its own single-node Kafka container (apache/kafka, uniquely named, free host port) and
   creates the two compacted topics (16 partitions, as deploy/local);
2. the Java SyntheticPublisher publishes the synthetic catalog (lz4, label headers, version 1);
   SyntheticChange adds a record in the model v2 wire format, which both nodes must reject;
3. starts the Java search node and the Rust node, both fed by that Kafka (they bootstrap from the
   compacted topics before they listen);
4. compares the two answers byte for byte (timings removed): availability over every destination,
   dates, occupancies, rooms, channels, pages; valuations of the rate ids found; destinations;
   error statuses and bodies; feed counters;
5. publishes live changes with SyntheticChange (a hotel-wide stop sale as an inventory event, a
   new price snapshot of another hotel) and checks that each shows up in the Rust node's search,
   and that both nodes then still answer the same;
6. removes the container and stops the nodes, whatever happened.

Exit status 0 if everything matched. Environment: ZCBE_IT_HOTELS (destination sizes, default
10,50,100), ZCBE_IT_KEEP=1 keeps the container (prints its name), ZCBE_IT_LOGS (directory of the
node logs, /tmp), ZCBE_IT_ONLY_START=1 stops after both nodes bootstrapped and prints the Rust log.
"""
import json
import os
import re
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
JAR = os.path.join(ROOT, "search-node", "target", "search-node.jar")
NODE = os.path.join(HERE, "target", "release", "node")
HOTELS = os.environ.get("ZCBE_IT_HOTELS", "10,50,100")
IMAGE = "apache/kafka:4.1.1"


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def get(port, path, timeout=10):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=timeout) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def without_timings(body):
    return re.sub(r'"(computeNanos|warmComputeNanos)":\d+', '"\\1":0', body)


def wait_http(port, proc, what, seconds=180):
    deadline = time.time() + seconds
    while time.time() < deadline:
        if proc.poll() is not None:
            raise SystemExit(f"{what} exited with {proc.returncode}")
        try:
            if get(port, "/v2/destinations", timeout=2)[0] == 200:
                return
        except OSError:
            pass
        time.sleep(0.5)
    raise SystemExit(f"{what} did not start in {seconds} s")


def java(*props, cls="io.mateu.zcbe.node.SearchNode", background=False, log=None):
    cmd = ["java", *props, "-cp", JAR, cls]
    if background:
        return subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
    out = subprocess.run(cmd, check=True, capture_output=True, text=True).stdout
    print("\n".join(line for line in out.splitlines() if line.startswith("published")))


def main():
    if not os.path.exists(JAR):
        raise SystemExit(f"{JAR} missing: mvn -q -DskipTests install -pl search-node -am")
    subprocess.run(["cargo", "build", "--release", "--bin", "node"], cwd=HERE, check=True)
    kafka_port, java_port, rust_port = free_port(), free_port(), free_port()
    name = f"zcbe-rust-it-{os.getpid()}"
    logs = os.environ.get("ZCBE_IT_LOGS", "/tmp")
    procs = []
    print(f"kafka container {name} on localhost:{kafka_port}; java node :{java_port}; rust node :{rust_port}", flush=True)
    try:
        subprocess.run(["docker", "run", "-d", "--name", name, "-p", f"127.0.0.1:{kafka_port}:9094",
                        "-e", "KAFKA_NODE_ID=1", "-e", "KAFKA_PROCESS_ROLES=broker,controller",
                        "-e", "KAFKA_LISTENERS=INTERNAL://:9092,CONTROLLER://:9093,EXTERNAL://:9094",
                        "-e", f"KAFKA_ADVERTISED_LISTENERS=INTERNAL://localhost:9092,EXTERNAL://localhost:{kafka_port}",
                        "-e", "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=INTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT,EXTERNAL:PLAINTEXT",
                        "-e", "KAFKA_INTER_BROKER_LISTENER_NAME=INTERNAL", "-e", "KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER",
                        "-e", "KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093",
                        "-e", "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1", "-e", "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1",
                        "-e", "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1", "-e", "KAFKA_AUTO_CREATE_TOPICS_ENABLE=false",
                        "-e", "KAFKA_MESSAGE_MAX_BYTES=16777216", "-e", "KAFKA_HEAP_OPTS=-Xmx512m",
                        IMAGE], check=True, stdout=subprocess.DEVNULL)
        deadline = time.time() + 120
        while subprocess.run(["docker", "exec", name, "/opt/kafka/bin/kafka-broker-api-versions.sh", "--bootstrap-server",
                              "localhost:9092"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode != 0:
            if time.time() > deadline:
                raise SystemExit("kafka did not start")
            time.sleep(1)
        for topic in ("zcbe.snapshots", "zcbe.inventory"):
            subprocess.run(["docker", "exec", name, "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "localhost:9092",
                            "--create", "--topic", topic, "--partitions", "16", "--replication-factor", "1",
                            "--config", "cleanup.policy=compact", "--config", "max.message.bytes=16777216"],
                           check=True, stdout=subprocess.DEVNULL)
        brokers = f"localhost:{kafka_port}"
        t0 = time.time()
        java(f"-Dzcbe.kafka={brokers}", f"-Dzcbe.hotels={HOTELS}", cls="io.mateu.zcbe.node.SyntheticPublisher")
        java(f"-Dzcbe.kafka={brokers}", f"-Dzcbe.hotels={HOTELS}", "-Dzcbe.change=v2", "-Dzcbe.change.hotel=3",
             "-Dzcbe.change.version=9", cls="io.mateu.zcbe.node.SyntheticChange")
        print(f"published in {time.time() - t0:.1f} s")

        jlog = open(os.path.join(logs, f"{name}-java.log"), "w")
        rlog = open(os.path.join(logs, f"{name}-rust.log"), "w")
        procs.append(java(f"-Dzcbe.port={java_port}", f"-Dzcbe.kafka={brokers}", f"-Dzcbe.hotels={HOTELS}",
                          "-Dzcbe.threads=2", "-Dzcbe.maxRepeat=5", "-Dzcbe.maxLimit=100", "-Dzcbe.feed.log=false",
                          background=True, log=jlog))
        t1 = time.time()
        procs.append(subprocess.Popen([NODE, "--port", str(rust_port), "--kafka", brokers, "--threads", "2",
                                       "--max-repeat", "5", "--max-limit", "100"],
                                      stdout=rlog, stderr=subprocess.STDOUT, env={**os.environ, "ZCBE_FEED_LOG": "false", "ZCBE_FEED_TRACE": "1"}))
        wait_http(rust_port, procs[1], "rust node")
        print(f"rust node ready in {time.time() - t1:.1f} s")
        wait_http(java_port, procs[0], "java node")

        if os.environ.get("ZCBE_IT_ONLY_START") == "1":  # bootstrap timings only (the Rust log has a trace)
            print(open(rlog.name).read())
            return
        failures = compare_all(java_port, rust_port)
        failures += live_changes(brokers, java_port, rust_port)
        failures += compare_all(java_port, rust_port, quick=True)
        print(f"rust log: {rlog.name}\njava log: {jlog.name}")
        if failures:
            raise SystemExit(f"FAILED: {failures} differences")
        print("OK: the Rust node answers like the Java node, before and after live changes")
    finally:
        for p in procs:
            p.terminate()
        if os.environ.get("ZCBE_IT_KEEP") != "1":
            subprocess.run(["docker", "rm", "-f", name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def requests(destinations, quick=False):
    dates = [("2027-03-01", "2027-03-08", "2027-01-15"), ("2027-07-10", "2027-07-17", "2027-03-01"),
             ("2027-08-01", "2027-08-04", "2027-07-30"), ("2027-12-20", "2027-12-31", "2027-06-01")]
    occupancies = ["2", "2-5-9", "1", "3", "2-1", "4-12-14"]
    extras = ["", "&rooms=2", "&channel=3&market=7", "&limit=5&offset=3", "&limit=100", "&repeat=3", "&rooms=2&extraRooms=1",
              "&extraRooms=2-5;1&rooms=3", "&client=3&clientGroup=2&agentType=1&saleScope=2&promo=1&loyalty=2"]
    if quick:
        dates, occupancies, extras = dates[:2], occupancies[:2], extras[:3]
    for d in destinations:
        for checkin, checkout, booking in dates:
            for occ in occupancies:
                for extra in extras:
                    yield (f"/v2/hotel/available?destination={d}&checkin={checkin}&checkout={checkout}&occupancy={occ}"
                           f"&bookingDate={booking}{extra}")


ERRORS = ["/v2/hotel/available?destination=x&checkin=2027-03-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/available?checkin=2027-03-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/available?destination=1&checkin=2027-3-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/available?destination=1&checkin=2027-13-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-01&occupancy=2",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-06-01&occupancy=2",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-x",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-1000",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=0",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2&limit=",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2&limit=abc",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2&rooms=10",
          "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2&extraRooms=2&rooms=5",
          "/v2/hotel/available?destination=-1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/available?destination=77&checkin=2027-03-01&checkout=2027-03-08&occupancy=2",
          "/v2/hotel/valuation",
          "/v2/hotel/valuation?rateId=x1",
          "/v2/hotel/valuation?rateId=h1.p0.r0.b0.20600.3",
          "/v2/hotel/valuation?rateId=h999999.p0.r0.b0.20600.3.20500.1.0.0.2",
          "/v2/hotel/valuation?rateId=h1.p0.r0.b0.21000.3.20900.1.0.0.2",
          "/v2/hotel/valuation?rateId=h1.p0.r0.b0.21000.3.20900.1.0.0.2~z1",
          "/v2/hotel/valuation?rateId=h1.p99.r0.b0.21000.3.20900.1.0.0.2",
          "/v2/admin/hotel?hotelId=5",
          "/v2/admin/hotel?hotelId=999999"]


def compare_all(java_port, rust_port, quick=False):
    failures = 0
    checked = 0
    status, body = get(java_port, "/v2/destinations")
    rs, rb = get(rust_port, "/v2/destinations")
    destinations = [d["id"] for d in json.loads(body)["destinations"]]
    if (status, body) != (rs, rb):
        failures += 1
        print(f"DIFF /v2/destinations\n java {body}\n rust {rb}")
    rate_ids = []
    for path in requests(destinations, quick):
        j = get(java_port, path)
        r = get(rust_port, path)
        checked += 1
        if (j[0], without_timings(j[1])) != (r[0], without_timings(r[1])):
            failures += 1
            if failures <= 5:
                print(f"DIFF {path}\n java {j[0]} {without_timings(j[1])[:1500]}\n rust {r[0]} {without_timings(r[1])[:1500]}")
        elif j[0] == 200:
            rate_ids += re.findall(r'"rateId":"([^"]+)"', j[1])[:3]
    for rate_id in rate_ids[:: max(1, len(rate_ids) // (40 if quick else 400))]:
        path = "/v2/hotel/valuation?rateId=" + urllib.request.quote(rate_id, safe="")
        j, r = get(java_port, path), get(rust_port, path)
        checked += 1
        if j != r:
            failures += 1
            if failures <= 10:
                print(f"DIFF {path}\n java {j}\n rust {r}")
    for path in ERRORS:
        j, r = get(java_port, path), get(rust_port, path)
        j, r = (j[0], without_timings(j[1])), (r[0], without_timings(r[1]))
        checked += 1
        if j != r:
            failures += 1
            print(f"DIFF {path}\n java {j}\n rust {r}")
    js = json.loads(get(java_port, "/v2/admin/status")[1])
    rst = json.loads(get(rust_port, "/v2/admin/status")[1])
    for k in ("snapshots", "inventories", "stale", "rejected", "filtered", "tombstones", "removed"):
        if js["feed"][k] != rst["feed"][k]:
            failures += 1
            print(f"DIFF feed counter {k}: java {js['feed'][k]} rust {rst['feed'][k]}")
    print(f"compared {checked} requests ({'quick' if quick else 'full'}), {failures} differences; "
          f"rust feed {rst['feed']}, hotels {rst['hotels']}")
    return failures


def live_changes(brokers, java_port, rust_port):
    failures = 0
    search = "/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2&bookingDate=2027-01-15&limit=100"
    before = json.loads(get(rust_port, search)[1])
    hotels = [h["hotelId"] for h in before["hotels"]]
    if len(hotels) < 2:
        print("not enough available hotels in destination 1 for the live test")
        return 1
    stopped, repriced = hotels[0], hotels[1]

    def wait(cond, what):
        t = time.time()
        while time.time() - t < 15:
            if cond():
                print(f"live: {what} visible in the rust search {1000 * (time.time() - t0):.0f} ms after the publisher returned")
                return 0
            time.sleep(0.02)
        print(f"FAIL live: {what} not visible after 15 s")
        return 1

    # 1. inventory event: hotel-wide stop sale over the stay -> the hotel leaves the search
    java(f"-Dzcbe.kafka={brokers}", f"-Dzcbe.hotels={HOTELS}", "-Dzcbe.change=stop", f"-Dzcbe.change.hotel={stopped}",
         "-Dzcbe.change.version=2", "-Dzcbe.change.from=2027-03-01", "-Dzcbe.change.to=2027-03-08",
         cls="io.mateu.zcbe.node.SyntheticChange")
    t0 = time.time()
    failures += wait(lambda: stopped not in [h["hotelId"] for h in json.loads(get(rust_port, search)[1])["hotels"]],
                     f"stop sale of hotel {stopped}")
    # 2. new snapshot: other prices and a new name for another hotel
    old = next(h for h in before["hotels"] if h["hotelId"] == repriced)
    java(f"-Dzcbe.kafka={brokers}", f"-Dzcbe.hotels={HOTELS}", "-Dzcbe.change=price", f"-Dzcbe.change.hotel={repriced}",
         "-Dzcbe.change.version=3", cls="io.mateu.zcbe.node.SyntheticChange")
    t0 = time.time()

    def repriced_visible():
        hs = [h for h in json.loads(get(rust_port, search)[1])["hotels"] if h["hotelId"] == repriced]
        return not hs or hs[0]["hotelName"].endswith("(changed)")
    failures += wait(repriced_visible, f"new snapshot of hotel {repriced}")
    hs = [h for h in json.loads(get(rust_port, search)[1])["hotels"] if h["hotelId"] == repriced]
    print(f"live: hotel {repriced} total {old['bestDeal']['total']['amount']} -> "
          f"{hs[0]['bestDeal']['total']['amount'] if hs else 'not available'} EUR")
    time.sleep(1)  # the Java node too
    j, r = get(java_port, search), get(rust_port, search)
    if without_timings(j[1]) != without_timings(r[1]):
        failures += 1
        print(f"DIFF after the live changes\n java {j[1][:800]}\n rust {r[1][:800]}")
    rv = json.loads(get(rust_port, "/v2/admin/status")[1])["visibilityMicros"]
    jv = json.loads(get(java_port, "/v2/admin/status")[1])["visibilityMicros"]
    print(f"live: visibility (write side created -> swap), rust {rv}, java {jv}")
    for port, who in ((rust_port, "rust"), (java_port, "java")):
        for hotel, version in ((stopped, 2), (repriced, 3)):
            got = json.loads(get(port, f"/v2/admin/hotel?hotelId={hotel}")[1])["version"]
            if got != version:
                failures += 1
                print(f"FAIL {who} serves hotel {hotel} v{got}, expected v{version}")
    return failures


if __name__ == "__main__":
    main()
