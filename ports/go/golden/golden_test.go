package golden

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"

	"zcbe/engine"
	"zcbe/mix"
)

func load(t testing.TB) (string, *engine.Catalog, []Request) {
	dir := DefaultDir()
	if _, err := os.Stat(filepath.Join(dir, "expected.csv")); err != nil {
		t.Skip("no golden data: generate it with the commands in ports/README.md")
	}
	cat, err := LoadCatalog(dir)
	if err != nil {
		t.Fatal(err)
	}
	reqs, err := LoadRequests(dir)
	if err != nil {
		t.Fatal(err)
	}
	return dir, cat, reqs
}

// TestGolden runs every request of requests.csv and diffs the results with expected.csv, line by line.
func TestGolden(t *testing.T) {
	dir, cat, reqs := load(t)
	expected, err := LoadExpected(dir, len(reqs))
	if err != nil {
		t.Fatal(err)
	}
	eng := engine.NewEngine(engine.NewCatalogRef(cat))
	res := engine.NewResult(cat.MaxHotelsPerDestination())
	var q engine.Request
	equal, lines, shown := 0, 0, 0
	for i := range reqs {
		r := &reqs[i]
		if err := r.Fill(&q); err != nil {
			t.Fatalf("request %d: %v", r.ID, err)
		}
		n := eng.Search(&q, res)
		exp := expected[r.ID]
		ok := n == len(exp)
		for k := 0; k < n; k++ {
			got := FormatOption(r.ID, &res.Options[k])
			if k < len(exp) && got == exp[k] {
				lines++
				continue
			}
			ok = false
			if shown < 20 {
				want := "<none>"
				if k < len(exp) {
					want = exp[k]
				}
				t.Errorf("request %s\n  got  %s\n  want %s", r.String(), got, want)
				shown++
			}
		}
		if ok {
			equal++
		} else if n != len(exp) && shown < 20 {
			t.Errorf("request %d: %d results, want %d", r.ID, n, len(exp))
			shown++
		}
	}
	t.Logf("golden: %d/%d requests equal, %d result lines equal", equal, len(reqs), lines)
	if equal != len(reqs) {
		t.Fatalf("%d/%d requests differ", len(reqs)-equal, len(reqs))
	}
}

// TestRequestMix checks that the Go port of the Java RequestMix (SplittableRandom) regenerates
// requests.csv exactly: the benchmark then uses the same requests as engine-bench.
func TestRequestMix(t *testing.T) {
	_, cat, reqs := load(t)
	id := 0
	for d := 0; d < cat.Destinations(); d++ {
		for _, nights := range []int{1, 3, 7, 14} {
			for occ := mix.A2; occ <= mix.A3; occ++ {
				for _, g := range mix.Generate(mix.Benchmark, d, nights, occ, 25) {
					r := Request{ID: id, Destination: g.Destination, CheckIn: g.CheckIn, Nights: g.Nights,
						BookingDay: g.BookingDay, Adults: g.Adults, ChildAges: g.ChildAges, Rooms: g.Rooms,
						Channel: g.Channel, Market: g.Market}
					if got, want := r.String(), reqs[id].String(); got != want {
						t.Fatalf("request %d\n  got  %s\n  want %s", id, got, want)
					}
					id++
				}
			}
		}
	}
	if id != len(reqs) {
		t.Fatalf("generated %d requests, file has %d", id, len(reqs))
	}
}

// TestSearchAllocatesNothing: the hot path must not allocate.
func TestSearchAllocatesNothing(t *testing.T) {
	_, cat, reqs := load(t)
	eng := engine.NewEngine(engine.NewCatalogRef(cat))
	res := engine.NewResult(cat.MaxHotelsPerDestination())
	qs := make([]engine.Request, len(reqs))
	for i := range reqs {
		if err := reqs[i].Fill(&qs[i]); err != nil {
			t.Fatal(err)
		}
	}
	k := 0
	allocs := testing.AllocsPerRun(2000, func() {
		eng.Search(&qs[k%len(qs)], res)
		k++
	})
	if allocs != 0 {
		t.Fatalf("Search allocates %.2f objects per call", allocs)
	}
}

// BenchmarkSearch: go test -run - -bench Search -cpu 1 ./golden (7 nights, 2 adults, RequestMix requests).
// The reference harness with percentiles is cmd/zcbe-bench.
func BenchmarkSearch(b *testing.B) {
	_, cat, _ := load(b)
	eng := engine.NewEngine(engine.NewCatalogRef(cat))
	res := engine.NewResult(cat.MaxHotelsPerDestination())
	for d := 0; d < cat.Destinations(); d++ {
		gen := mix.Generate(mix.Benchmark, d, 7, mix.A2, 4096)
		qs := make([]engine.Request, len(gen))
		for i, g := range gen {
			r := Request{Destination: g.Destination, CheckIn: g.CheckIn, Nights: g.Nights, BookingDay: g.BookingDay,
				Adults: g.Adults, ChildAges: g.ChildAges, Rooms: g.Rooms, Channel: g.Channel, Market: g.Market}
			if err := r.Fill(&qs[i]); err != nil {
				b.Fatal(err)
			}
		}
		b.Run(fmt.Sprintf("hotels=%d", cat.HotelsIn(d)), func(b *testing.B) {
			b.ReportAllocs()
			for i := 0; i < b.N; i++ {
				eng.Search(&qs[i&4095], res)
			}
		})
	}
}

// TestInventoryEvent: a ZCBI event (hotel stop sales on every day) decoded, applied copy-on-write
// and swapped in through the CatalogRef: the next search no longer finds the hotel.
func TestInventoryEvent(t *testing.T) {
	_, cat, reqs := load(t)
	ref := engine.NewCatalogRef(cat)
	eng := engine.NewEngine(ref)
	res := engine.NewResult(cat.MaxHotelsPerDestination())
	var q engine.Request
	if err := reqs[0].Fill(&q); err != nil {
		t.Fatal(err)
	}
	eng.Search(&q, res)
	if res.Len() == 0 || res.Options[0].HotelIndex != 0 {
		t.Skip("request 0 does not find hotel 0")
	}
	h := cat.Hotel(0)
	inv, err := engine.DecodeInventory(engine.EncodeInventory(h, 2))
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < (h.Days+63)/64; i++ {
		inv.Bits[i] = ^uint64(0) // hotel stop sales live in the first words
	}
	h2, err := h.WithInventory(inv)
	if err != nil {
		t.Fatal(err)
	}
	if cat.WithHotel(h2, 1) != cat {
		t.Fatal("an old version must be ignored")
	}
	ref.Store(cat.WithHotel(h2, inv.HotelVersion))
	eng.Search(&q, res)
	if res.Len() > 0 && res.Options[0].HotelIndex == 0 {
		t.Fatal("hotel 0 still available after stop sales")
	}
	if _, err := h.WithInventory(&engine.Inventory{HotelID: h.HotelID}); err == nil {
		t.Fatal("shape mismatch accepted")
	}
}
