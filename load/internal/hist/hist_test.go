package hist

import (
	"math"
	"math/rand"
	"slices"
	"testing"
)

func TestBucketsAreContiguousAndTight(t *testing.T) {
	// every value maps to a bucket whose range contains it and whose width is < 1/128 of it
	for _, v := range []int64{0, 1, 255, 256, 257, 511, 512, 1000, 1_000_000, 123_456_789, 5e9, math.MaxInt64 / 3} {
		i := index(v)
		lo := int64(0)
		if i > 0 {
			lo = upper(i-1) + 1
		}
		hi := upper(i)
		if v < lo || v > hi {
			t.Fatalf("v=%d in bucket %d [%d, %d]", v, i, lo, hi)
		}
		if v >= 256 && float64(hi-lo+1)/float64(v) > 1.0/128 {
			t.Fatalf("v=%d bucket width %d too wide", v, hi-lo+1)
		}
	}
	for i := 1; i <= index(math.MaxInt64); i++ { // buckets past int64 are never used
		if upper(i) <= upper(i-1) {
			t.Fatalf("upper not increasing at %d", i)
		}
	}
}

func TestQuantilesUniform(t *testing.T) {
	h := New()
	for v := int64(1); v <= 10_000; v++ { // 1..10,000 µs in ns
		h.Record(v * 1000)
	}
	for _, c := range []struct {
		q    float64
		want int64
	}{{0.5, 5_000_000}, {0.9, 9_000_000}, {0.99, 9_900_000}, {0.999, 9_990_000}, {1, 10_000_000}} {
		got := h.Quantile(c.q)
		if got < c.want || float64(got-c.want) > float64(c.want)/128 {
			t.Errorf("q%.3f = %d, want %d (+0.8 %%)", c.q, got, c.want)
		}
	}
	if h.Max() != 10_000_000 || h.Min() != 1000 || h.Count() != 10_000 {
		t.Fatalf("max %d min %d count %d", h.Max(), h.Min(), h.Count())
	}
	if m := h.Mean(); math.Abs(m-5_000_500) > 1 {
		t.Fatalf("mean %f", m)
	}
}

func TestQuantilesAgainstSortedSample(t *testing.T) {
	r := rand.New(rand.NewSource(1))
	h := New()
	vals := make([]int64, 100_000)
	for i := range vals {
		vals[i] = int64(r.ExpFloat64() * 2e6) // exponential, mean 2 ms
		h.Record(vals[i])
	}
	slices.Sort(vals)
	for _, q := range []float64{0.5, 0.9, 0.99, 0.999} {
		exact := vals[int(math.Ceil(q*float64(len(vals))))-1]
		got := h.Quantile(q)
		if got < exact || float64(got-exact) > float64(exact)/128+1 {
			t.Errorf("q%.3f = %d, exact %d", q, got, exact)
		}
	}
}

func TestMergeEmptyAndOutlier(t *testing.T) {
	a, b := New(), New()
	if a.Quantile(0.99) != 0 || a.Max() != 0 {
		t.Fatal("empty histogram not zero")
	}
	for i := 0; i < 999; i++ {
		a.Record(100_000)
	}
	b.Record(5_000_000_000) // one 5 s outlier
	a.Merge(b)
	if a.Count() != 1000 || a.Quantile(0.999) != upper(index(100_000)) || a.Quantile(1) != 5_000_000_000 {
		t.Fatalf("count %d p99.9 %d max %d", a.Count(), a.Quantile(0.999), a.Quantile(1))
	}
	a.Reset()
	if a.Count() != 0 {
		t.Fatal("reset")
	}
}
