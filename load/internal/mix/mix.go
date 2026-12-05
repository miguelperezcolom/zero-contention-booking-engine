// Package mix is a copy of ports/go/mix (keep them in sync; targets_test.go checks the output
// against ports/go's `zcbe-node -targets`). It regenerates the benchmark request mix of
// engine-datagen (RequestMix.java) bit for bit, with a port of java.util.SplittableRandom, so the
// load generator sends the same requests as the vegeta runs in docs/results/JOURNAL.md.
package mix

// Spec is the part of DatasetSpec the request mix needs.
type Spec struct {
	Seed     int64
	FirstDay int
	Days     int
}

// Benchmark is DatasetSpec.benchmark(...): seed 20271128, horizon 365 days from 2027-01-01.
var Benchmark = Spec{Seed: 20_271_128, FirstDay: 20819, Days: 365}

// Occupancy of the benchmark scenarios (Occupancy.java, same ordinals).
type Occupancy int

const (
	A2 Occupancy = iota
	A2C2
	A3
)

func (o Occupancy) Adults() int {
	if o == A3 {
		return 3
	}
	return 2
}

func (o Occupancy) Children() int {
	if o == A2C2 {
		return 2
	}
	return 0
}

func (o Occupancy) String() string { return [...]string{"A2", "A2C2", "A3"}[o] }

// Request is a generated search.
type Request struct {
	Destination, CheckIn, Nights, BookingDay, Adults int
	ChildAges                                        []int
	Rooms, Channel, Market                           int
}

// splittable is java.util.SplittableRandom (seed + golden gamma, mix64 / mix32).
type splittable struct{ seed, gamma uint64 }

func newSplittable(seed int64) *splittable {
	return &splittable{seed: uint64(seed), gamma: 0x9e3779b97f4a7c15}
}

func (s *splittable) next() uint64 {
	s.seed += s.gamma
	return s.seed
}

func mix64(z uint64) uint64 {
	z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9
	z = (z ^ (z >> 27)) * 0x94d049bb133111eb
	return z ^ (z >> 31)
}

func mix32(z uint64) int32 {
	z = (z ^ (z >> 33)) * 0x62a9d9ed799705f5
	return int32(((z ^ (z >> 28)) * 0xcb24d0a5c88c35b3) >> 32)
}

func (s *splittable) nextInt() int32 { return mix32(s.next()) }

// nextIntN is RandomSupport.boundedNextInt (bound > 0).
func (s *splittable) nextIntN(bound int32) int {
	r := s.nextInt()
	m := bound - 1
	if bound&m == 0 {
		return int(r & m)
	}
	for u := int32(uint32(r) >> 1); ; u = int32(uint32(s.nextInt()) >> 1) {
		r = u % bound
		if u+m-r >= 0 { // Java: loop while u + m - r < 0 (int overflow)
			return int(r)
		}
	}
}

func (s *splittable) nextDouble() float64 {
	return float64(mix64(s.next())>>11) * (1.0 / (1 << 53))
}

// seedMix is SyntheticCatalog.mix.
func seedMix(seed, id int64) int64 {
	return int64(mix64(uint64(seed) + uint64(id)*0x9E3779B97F4A7C15))
}

func lead(r *splittable) int {
	p := r.nextDouble()
	switch {
	case p < 0.2:
		return r.nextIntN(8)
	case p < 0.5:
		return 8 + r.nextIntN(23)
	case p < 0.8:
		return 31 + r.nextIntN(60)
	default:
		return 91 + r.nextIntN(90)
	}
}

// Generate is RequestMix.generate.
func Generate(spec Spec, destination, nights int, occ Occupancy, count int) []Request {
	r := newSplittable(seedMix(spec.Seed^0x5EA2C4,
		int64(destination)<<40^int64(nights)<<20^int64(occ)<<8))
	out := make([]Request, count)
	span := spec.Days - nights
	for i := range out {
		checkIn := spec.FirstDay + r.nextIntN(int32(span+1))
		q := Request{Destination: destination, CheckIn: checkIn, Nights: nights, Adults: occ.Adults(), Rooms: 1}
		q.BookingDay = checkIn - lead(r)
		for c := 0; c < occ.Children(); c++ {
			q.ChildAges = append(q.ChildAges, 2+r.nextIntN(10))
		}
		ch := r.nextDouble()
		switch {
		case ch < 0.45:
			q.Channel = 0 // web
		case ch < 0.60:
			q.Channel = 1 // mobile
		case ch < 0.90:
			q.Channel = 2 // OTA
		default:
			q.Channel = 3 // B2B
		}
		if r.nextDouble() < 0.3 {
			q.Market = 1 // domestic
		}
		if r.nextDouble() < 0.1 {
			q.Rooms = 2
		}
		out[i] = q
	}
	return out
}
