// Command zcbe-bench measures the Go search with the methodology of engine-bench
// (SearchBenchmark.search, JMH SampleTime): one operation = one search over a whole destination,
// cycling over 4096 requests of the Java RequestMix (regenerated bit for bit), warm-up then
// measurement, every operation timed. One goroutine on one OS thread with GOMAXPROCS=1.
//
//	go run ./cmd/zcbe-bench [-hotels 10,100,1000] [-nights 7] [-occ A2] [-warmup 5s] [-measure 10s] [-rounds 2]
package main

import (
	"flag"
	"fmt"
	"os"
	"os/exec"
	"runtime"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"
	"time"

	"zcbe/engine"
	"zcbe/golden"
	"zcbe/mix"
)

const requests = 4096 // power of two, as Dataset.REQUESTS

func main() {
	dir := flag.String("golden", golden.DefaultDir(), "golden data directory (ports/golden)")
	hotelsFlag := flag.String("hotels", "10,100,1000", "destination sizes")
	nightsFlag := flag.String("nights", "7", "nights")
	occFlag := flag.String("occ", "A2", "occupancies: A2, A2C2, A3")
	warmup := flag.Duration("warmup", 5*time.Second, "warm-up per scenario (JMH: 5 x 1 s)")
	measure := flag.Duration("measure", 10*time.Second, "measurement per round (JMH: 5 x 2 s)")
	rounds := flag.Int("rounds", 2, "rounds per scenario (JMH: 2 forks)")
	flag.Parse()

	runtime.GOMAXPROCS(1)
	runtime.LockOSThread()

	t0 := time.Now()
	cat, err := golden.LoadCatalog(*dir)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	runtime.GC()
	debug.SetGCPercent(-1) // the search allocates nothing; make sure the GC never runs while measuring
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)

	fmt.Printf("# Go search benchmark\n\n```\n%s, %s/%s, GOMAXPROCS=%d\nuptime: %s\ncatalog: %d hotels loaded in %d ms, heap %.0f MB\n```\n\n",
		runtime.Version(), runtime.GOOS, runtime.GOARCH, runtime.GOMAXPROCS(0), uptime(),
		cat.Size(), time.Since(t0).Milliseconds(), float64(ms.HeapAlloc)/(1<<20))
	fmt.Printf("warm-up %v, %d rounds x %v measurement, every search timed\n\n", *warmup, *rounds, *measure)
	fmt.Println("| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | ns / hotel | searches/s | allocs/search |")
	fmt.Println("|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|")

	eng := engine.NewEngine(engine.NewCatalogRef(cat))
	res := engine.NewResult(cat.MaxHotelsPerDestination())
	for _, hs := range ints(*hotelsFlag) {
		dest := -1
		for d := 0; d < cat.Destinations(); d++ {
			if cat.HotelsIn(d) == hs {
				dest = d
			}
		}
		if dest < 0 {
			fmt.Fprintf(os.Stderr, "no destination with %d hotels\n", hs)
			os.Exit(1)
		}
		for _, nights := range ints(*nightsFlag) {
			for _, occName := range strings.Split(*occFlag, ",") {
				occ := map[string]mix.Occupancy{"A2": mix.A2, "A2C2": mix.A2C2, "A3": mix.A3}[occName]
				qs := make([]engine.Request, requests)
				for i, g := range mix.Generate(mix.Benchmark, dest, nights, occ, requests) {
					r := golden.Request{Destination: g.Destination, CheckIn: g.CheckIn, Nights: g.Nights,
						BookingDay: g.BookingDay, Adults: g.Adults, ChildAges: g.ChildAges, Rooms: g.Rooms,
						Channel: g.Channel, Market: g.Market}
					if err := r.Fill(&qs[i]); err != nil {
						panic(err)
					}
				}
				run(eng, res, qs, hs, nights, occName, *warmup, *measure, *rounds)
			}
		}
	}
	fmt.Printf("\nuptime after: %s\n", uptime())
}

var sink int64

func run(eng *engine.Engine, res *engine.Result, qs []engine.Request, hotels, nights int, occ string,
	warmup, measure time.Duration, rounds int) {
	next := 0
	op := func() {
		n := eng.Search(&qs[next&(requests-1)], res)
		next++
		s := int64(n)
		for i := range res.Options[:n] {
			s += res.Options[i].TotalCents()
		}
		sink += s // checksum, as the JMH benchmark returns
	}
	for end := time.Now().Add(warmup); time.Now().Before(end); {
		for k := 0; k < 64; k++ {
			op()
		}
	}
	// preallocate the samples: nothing is allocated while measuring
	samples := make([]int64, 0, min(30_000_000, int(time.Duration(rounds)*measure/time.Microsecond)+1))
	var total time.Duration
	var before, after runtime.MemStats
	runtime.ReadMemStats(&before)
	for r := 0; r < rounds; r++ {
		start := time.Now()
		end := start.Add(measure)
		for {
			t := time.Now()
			if !t.Before(end) {
				break
			}
			op()
			if len(samples) < cap(samples) {
				samples = append(samples, int64(time.Since(t)))
			}
		}
		total += time.Since(start)
	}
	runtime.ReadMemStats(&after)
	sort.Slice(samples, func(a, b int) bool { return samples[a] < samples[b] })
	var sum int64
	for _, s := range samples {
		sum += s
	}
	n := len(samples)
	mean := float64(sum) / float64(n) / 1e3
	pct := func(p float64) float64 { return float64(samples[min(n-1, int(p*float64(n)))]) / 1e3 }
	fmt.Printf("| %d | %d | %s | %.2f | %.2f | %.2f | %.2f | %.1f | %s | %.3f |\n",
		hotels, nights, occ, mean, pct(0.50), pct(0.99), pct(0.999), mean*1000/float64(hotels),
		thousands(float64(n)/total.Seconds()), float64(after.Mallocs-before.Mallocs)/float64(n))
}

func ints(csv string) []int {
	var out []int
	for _, s := range strings.Split(csv, ",") {
		v, err := strconv.Atoi(strings.TrimSpace(s))
		if err != nil {
			panic(err)
		}
		out = append(out, v)
	}
	return out
}

func thousands(v float64) string {
	s := strconv.FormatInt(int64(v+0.5), 10)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	return s
}

func uptime() string {
	out, err := exec.Command("uptime").Output()
	if err != nil {
		return "?"
	}
	return strings.TrimSpace(string(out))
}
