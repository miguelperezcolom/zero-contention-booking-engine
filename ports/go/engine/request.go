package engine

import "errors"

// Request is a search: Rooms identical rooms with the same occupancy, for a channel and market.
// Owned by the caller, reusable, one per goroutine. It also holds the per-hotel working state of
// the search (fixed-size arrays inside the struct), so the engine never allocates.
type Request struct {
	DestinationID int
	CheckIn       int // epoch day
	Nights        int
	BookingDay    int // epoch day
	Adults        int
	ChildAges     [MaxChildren]int
	ChildCount    int
	Rooms         int
	Channel       int
	Market        int

	// working state (per hotel)
	effAdults, effChildren, effInfants, taxPayers int
	childBands                                    [MaxChildren]int
	weights                                       [MaxSlots]int64
	nonZeroSlots                                  [MaxSlots]int
	nonZeroCount                                  int

	eligibleOffers  [MaxOffers]int
	offerFirstNight [MaxOffers]int
	offerEndNight   [MaxOffers]int
	eligibleCount   int
	boundBp         int64
	boundFixed      int64

	packageNights [MaxPackages]int

	nightOffsets [MaxNights]int
	blockNights  [MaxNights/boundBlock + 2]int
	nightUnits   [MaxNights]int64
	work         [MaxNights]int64
	offerMask    uint64
}

var (
	ErrNights   = errors.New("nights out of range")
	ErrAdults   = errors.New("adults out of range")
	ErrChildren = errors.New("too many children or child age out of 0..17")
	ErrRooms    = errors.New("rooms out of range")
	ErrChannel  = errors.New("channel and market must be in 0..63")
)

// Set resets the request (no children, 1 room, channel 0, market 0).
func (q *Request) Set(destination, checkIn, nights, bookingDay, adults int) error {
	if nights < 1 || nights > MaxNights {
		return ErrNights
	}
	if adults < 1 || adults > MaxAdults {
		return ErrAdults
	}
	q.DestinationID, q.CheckIn, q.Nights, q.BookingDay, q.Adults = destination, checkIn, nights, bookingDay, adults
	q.ChildCount, q.Rooms, q.Channel, q.Market = 0, 1, 0, 0
	return nil
}

// AddChild adds a child (or infant) per room, by age.
func (q *Request) AddChild(age int) error {
	if q.ChildCount == MaxChildren || age < 0 || age > 17 {
		return ErrChildren
	}
	q.ChildAges[q.ChildCount] = age
	q.ChildCount++
	return nil
}

func (q *Request) SetRooms(n int) error {
	if n < 1 || n > MaxRooms {
		return ErrRooms
	}
	q.Rooms = n
	return nil
}

func (q *Request) SetChannel(channel, market int) error {
	if channel < 0 || channel > 63 || market < 0 || market > 63 {
		return ErrChannel
	}
	q.Channel, q.Market = channel, market
	return nil
}
