// Package hist is a log-linear latency histogram in the style of HdrHistogram: values (nanoseconds)
// below 256 have their own bucket; above that each power of two is split into 128 linear
// sub-buckets, so a recorded value is known to within 1/128 (< 0.8 %) over the whole int64 range,
// with a fixed ~60 KB of counters and O(1) recording. Not safe for concurrent use.
package hist

import (
	"math"
	"math/bits"
	"time"
)

const (
	subBits  = 8 // 2^subBits values per linear range
	half     = 1 << (subBits - 1)
	nBuckets = (64-subBits)*half + 2*half
)

// H counts values in log-linear buckets and keeps exact count, min, max and sum.
type H struct {
	counts   [nBuckets]uint64
	n        uint64
	min, max int64
	sum      float64
}

// New returns an empty histogram.
func New() *H { return &H{min: math.MaxInt64} }

// index of the bucket holding v (v >= 0): v itself below 2^subBits, else e*half + v>>e with
// e = bitlen(v) - subBits, which keeps the top subBits bits of v (top one always set).
func index(v int64) int {
	u := uint64(v)
	if u < 1<<subBits {
		return int(u)
	}
	e := bits.Len64(u) - subBits
	return e*half + int(u>>e)
}

// upper returns the largest value that falls in bucket i (HdrHistogram's "highest equivalent").
func upper(i int) int64 {
	if i < 1<<subBits {
		return int64(i)
	}
	e := (i - half) / half // i = e*half + m with e >= 1 and m in [half, 2*half)
	m := i - e*half
	return int64((uint64(m)+1)<<e - 1)
}

// Record adds one value (negative values count as 0).
func (h *H) Record(v int64) {
	if v < 0 {
		v = 0
	}
	h.counts[index(v)]++
	h.n++
	h.sum += float64(v)
	if v < h.min {
		h.min = v
	}
	if v > h.max {
		h.max = v
	}
}

// RecordDuration adds one duration.
func (h *H) RecordDuration(d time.Duration) { h.Record(int64(d)) }

// Merge adds every value of o.
func (h *H) Merge(o *H) {
	if o.n == 0 {
		return
	}
	for i, c := range o.counts {
		h.counts[i] += c
	}
	h.n += o.n
	h.sum += o.sum
	h.min = min(h.min, o.min)
	h.max = max(h.max, o.max)
}

// Reset empties the histogram.
func (h *H) Reset() { *h = H{min: math.MaxInt64} }

// Count is the number of recorded values.
func (h *H) Count() uint64 { return h.n }

// Max is the exact largest value (0 when empty).
func (h *H) Max() int64 {
	if h.n == 0 {
		return 0
	}
	return h.max
}

// Min is the exact smallest value (0 when empty).
func (h *H) Min() int64 {
	if h.n == 0 {
		return 0
	}
	return h.min
}

// Mean is the exact mean (0 when empty).
func (h *H) Mean() float64 {
	if h.n == 0 {
		return 0
	}
	return h.sum / float64(h.n)
}

// Quantile returns the value at quantile q (0..1): the upper edge of the bucket holding the
// ceil(q*n)-th smallest value, clamped to [min, max]. It never under-reports by more than one
// bucket width and is exact at q = 1. 0 when empty.
func (h *H) Quantile(q float64) int64 {
	if h.n == 0 {
		return 0
	}
	rank := uint64(math.Ceil(q * float64(h.n)))
	if rank < 1 {
		rank = 1
	}
	if rank >= h.n {
		return h.max
	}
	var seen uint64
	for i, c := range h.counts {
		seen += c
		if seen >= rank {
			return max(min(upper(i), h.max), h.min)
		}
	}
	return h.max
}
