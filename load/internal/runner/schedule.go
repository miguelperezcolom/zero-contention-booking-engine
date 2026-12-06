package runner

import "time"

// The scheduler is open-model: request i of a step at rate r is due at t0 + i/r, whatever happened
// to the earlier ones. Its latency is measured from that intended start, so a generator or server
// that falls behind cannot hide the wait (no coordinated omission). Integer nanoseconds avoid the
// drift of adding a rounded period n times.

// Offset is the intended start of request i (0-based) after the step start, at rate requests/s:
// ceil(i/rate) in nanoseconds, so that Offset(i) <= elapsed exactly when i < Due(elapsed).
func Offset(i int64, rate int) time.Duration {
	r := int64(rate)
	return time.Duration((i*int64(time.Second) + r - 1) / r)
}

// Due is the number of requests whose intended start is <= elapsed (requests 0..Due-1), capped at
// total. Request 0 is due at once.
func Due(elapsed time.Duration, rate int, total int64) int64 {
	if elapsed < 0 {
		return 0
	}
	n := int64(elapsed)*int64(rate)/int64(time.Second) + 1
	return min(n, total)
}

// Total is the number of requests of a step: rate × duration.
func Total(rate int, step time.Duration) int64 {
	return int64(rate) * int64(step) / int64(time.Second)
}
