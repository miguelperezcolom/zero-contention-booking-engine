package engine

import "errors"

// Request is a search (SearchRequest.java): Rooms identical rooms with the same occupancy, or rooms
// with their own occupancies (AddRoom), for a buyer (client, client group, agent type, sale scope),
// a channel and a market. Owned by the caller, reusable, one per goroutine. It also holds the
// per-hotel working state of the search (fixed-size arrays inside the struct), so the engine never
// allocates.
type Request struct {
	DestinationID int
	CheckIn       int // epoch day
	Nights        int
	BookingDay    int // epoch day of BookingMinute
	BookingMinute int // epoch minute
	Adults        int
	ChildAges     [MaxChildren]int
	ChildCount    int
	Rooms         int // rooms of the request (identical or not)
	Channel       int
	Market        int
	Client        int // 0 = anonymous
	ClientGroup   int // 0 = none
	AgentType     int // 0..63
	SaleScope     int // 0..63
	Promo         int // promo code index, 0 = none
	LoyaltyTier   int // 0 = not a member, 1..63

	ExtraCodes      [MaxRequestedExtras]int // optional extras asked for: code (>= 1) and quantity
	ExtraQuantities [MaxRequestedExtras]int
	ExtraCount      int

	// mixed occupancies: the rooms after the first
	ExtraRoomCount    int
	ExtraRoomAdults   [MaxRooms - 1]int
	ExtraRoomChildren [MaxRooms - 1]int
	ExtraRoomAges     [(MaxRooms - 1) * MaxChildren]int
	roomsInRequest    int
	roomRequests      [MaxRooms]*Request // allocated by AddRoom (building, not searching)
	mixed             *mixedScratch

	// working state (per hotel)
	effAdults, effChildren, effInfants, taxPayers int
	childBands                                    [MaxChildren]int
	priceAdults, priceChildren, priceInfants      int
	priceBands                                    [MaxChildren]int
	priceClassOf                                  int
	weights                                       [MaxSlots]int64
	nonZeroSlots                                  [MaxSlots]int
	nonZeroCount                                  int

	lineStatus    int
	hotelStamp    int32
	poolStamp     [MaxPools]int32
	poolOk        [MaxPools]uint64
	poolOnRequest [MaxPools]uint64
	poolLine      [MaxPools * MaxRoomTypes]int16
	shareLine     [MaxRoomTypes]int16

	eligibleOffers [MaxOffers]int
	offerNights    [MaxOffers]uint64
	eligibleCount  int
	offerRoomsOk   uint64
	upgradeRoom    int
	upgradeBoard   int
	boundBp        int64
	boundFixed     int64

	packageNights   [MaxPackages]int
	packageQty      [MaxPackages]int
	packagePerNight [MaxPackages]int64
	packagePerStay  [MaxPackages]int64

	nightOffsets [MaxNights]int
	blockNights  [MaxNights/boundBlock + 2]int
	nightUnits   [MaxNights]int64
	work         [MaxNights]int64
	offerMask    uint64
	stayDiscount int64
}

var (
	ErrNights   = errors.New("nights out of range")
	ErrAdults   = errors.New("adults out of range")
	ErrChildren = errors.New("too many children or child age out of 0..17")
	ErrRooms    = errors.New("rooms out of range")
	ErrChannel  = errors.New("channel must be in 0..63 and market in 0..255")
	ErrBuyer    = errors.New("client ids must be >= 0, agent type and sale scope in 0..63")
	ErrPromo    = errors.New("promo must be >= 0 and loyalty tier in 0..63")
	ErrExtra    = errors.New("extra code must be >= 1, quantity in 1..99, at most 4 different extras")
	ErrMixed    = errors.New("AddRoom cannot be combined with SetRooms")
)

// Set resets the request (no children, 1 room, channel 0, market 0, anonymous buyer, booked at
// midnight of bookingDay, no promo, no loyalty, no extras).
func (q *Request) Set(destination, checkIn, nights, bookingDay, adults int) error {
	if nights < 1 || nights > MaxNights {
		return ErrNights
	}
	if adults < 1 || adults > MaxAdults {
		return ErrAdults
	}
	q.DestinationID, q.CheckIn, q.Nights, q.BookingDay, q.Adults = destination, checkIn, nights, bookingDay, adults
	q.BookingMinute = bookingDay * MinutesPerDay
	q.ChildCount, q.Rooms, q.roomsInRequest, q.ExtraRoomCount, q.Channel, q.Market = 0, 1, 1, 0, 0, 0
	q.Client, q.ClientGroup, q.AgentType, q.SaleScope, q.Promo, q.LoyaltyTier, q.ExtraCount = 0, 0, 0, 0, 0, 0, 0
	return nil
}

// AddChild adds a child (or infant) to the first room, by age.
func (q *Request) AddChild(age int) error {
	if q.ChildCount == MaxChildren || age < 0 || age > 17 {
		return ErrChildren
	}
	q.ChildAges[q.ChildCount] = age
	q.ChildCount++
	return nil
}

// SetRooms asks for n identical rooms.
func (q *Request) SetRooms(n int) error {
	if n < 1 || n > MaxRooms {
		return ErrRooms
	}
	if q.ExtraRoomCount > 0 {
		return ErrMixed
	}
	q.Rooms, q.roomsInRequest = n, n
	return nil
}

// AddRoom adds another room with its own occupancy (the first room is the one given to Set and
// AddChild). Every room goes in the same plan and board; each gets its own room type. May allocate.
func (q *Request) AddRoom(adults int, childAges ...int) error {
	if q.Rooms != 1+q.ExtraRoomCount {
		return ErrMixed
	}
	if q.Rooms == MaxRooms || adults < 1 || adults > MaxAdults || len(childAges) > MaxChildren {
		return ErrRooms
	}
	for _, a := range childAges {
		if a < 0 || a > 17 {
			return ErrChildren
		}
	}
	k := q.ExtraRoomCount
	q.ExtraRoomCount++
	q.ExtraRoomAdults[k] = adults
	q.ExtraRoomChildren[k] = len(childAges)
	copy(q.ExtraRoomAges[k*MaxChildren:], childAges)
	q.Rooms++
	q.roomsInRequest++
	if q.mixed == nil {
		q.mixed = &mixedScratch{}
	}
	for i := 0; i < q.Rooms; i++ {
		if q.roomRequests[i] == nil {
			q.roomRequests[i] = &Request{}
		}
	}
	return nil
}

// RoomAdults, RoomChildCount and RoomChildAge describe room k (0 = the first room).
func (q *Request) RoomAdults(k int) int {
	if k == 0 {
		return q.Adults
	}
	return q.ExtraRoomAdults[k-1]
}

func (q *Request) RoomChildCount(k int) int {
	if k == 0 {
		return q.ChildCount
	}
	return q.ExtraRoomChildren[k-1]
}

func (q *Request) RoomChildAge(k, i int) int {
	if k == 0 {
		return q.ChildAges[i]
	}
	return q.ExtraRoomAges[(k-1)*MaxChildren+i]
}

// MixedOccupancies reports whether the rooms have different occupancies (children as sorted ages).
func (q *Request) MixedOccupancies() bool {
	for k := 0; k < q.ExtraRoomCount; k++ {
		if q.ExtraRoomAdults[k] != q.Adults || q.ExtraRoomChildren[k] != q.ChildCount {
			return true
		}
		for age := 0; age <= 17; age++ {
			a, b := 0, 0
			for i := 0; i < q.ChildCount; i++ {
				if q.ChildAges[i] == age {
					a++
				}
				if q.ExtraRoomAges[k*MaxChildren+i] == age {
					b++
				}
			}
			if a != b {
				return true
			}
		}
	}
	return false
}

// prepareRooms copies the request into one request per room (rooms of one unit; offers still see every room).
func (q *Request) prepareRooms() {
	for k := 0; k < q.Rooms; k++ {
		r := q.roomRequests[k]
		r.Set(q.DestinationID, q.CheckIn, q.Nights, q.BookingDay, q.RoomAdults(k))
		for i, n := 0, q.RoomChildCount(k); i < n; i++ {
			r.ChildAges[r.ChildCount] = q.RoomChildAge(k, i)
			r.ChildCount++
		}
		r.BookingMinute = q.BookingMinute
		r.Channel, r.Market = q.Channel, q.Market
		r.Client, r.ClientGroup, r.AgentType, r.SaleScope = q.Client, q.ClientGroup, q.AgentType, q.SaleScope
		r.Promo, r.LoyaltyTier = q.Promo, q.LoyaltyTier
		r.ExtraCodes, r.ExtraQuantities, r.ExtraCount = q.ExtraCodes, q.ExtraQuantities, q.ExtraCount
		r.roomsInRequest = q.Rooms
	}
}

// SetChannel sets the sales channel (0..63; markup is defined for 0..15) and market (0..255).
func (q *Request) SetChannel(channel, market int) error {
	if channel < 0 || channel > 63 || market < 0 || market >= MaxMarkets {
		return ErrChannel
	}
	q.Channel, q.Market = channel, market
	return nil
}

// SetBookingTime sets the booking instant in epoch minutes, and the booking day with it.
func (q *Request) SetBookingTime(epochMinute int) {
	q.BookingMinute = epochMinute
	q.BookingDay = floorDiv(epochMinute, MinutesPerDay)
}

// SetBuyer sets client and client group ids (0 = anonymous / none), agent type and sale scope (0..63).
func (q *Request) SetBuyer(client, clientGroup, agentType, saleScope int) error {
	if client < 0 || clientGroup < 0 || agentType < 0 || agentType >= MaxAgentTypes || saleScope < 0 ||
		saleScope >= MaxSaleScopes {
		return ErrBuyer
	}
	q.Client, q.ClientGroup, q.AgentType, q.SaleScope = client, clientGroup, agentType, saleScope
	return nil
}

// SetPromo sets the promo code index (0 = none) and loyalty tier (0 = not a member, 1..63).
func (q *Request) SetPromo(promo, loyaltyTier int) error {
	if promo < 0 || loyaltyTier < 0 || loyaltyTier > 63 {
		return ErrPromo
	}
	q.Promo, q.LoyaltyTier = promo, loyaltyTier
	return nil
}

// AddExtra asks for an optional extra by code, quantity times: only options that can provide
// every extra asked for are returned, with the extras priced in.
func (q *Request) AddExtra(code, quantity int) error {
	if code < 1 || quantity < 1 || quantity > 99 {
		return ErrExtra
	}
	for i := 0; i < q.ExtraCount; i++ {
		if q.ExtraCodes[i] == code {
			q.ExtraQuantities[i] = quantity
			return nil
		}
	}
	if q.ExtraCount == MaxRequestedExtras {
		return ErrExtra
	}
	q.ExtraCodes[q.ExtraCount], q.ExtraQuantities[q.ExtraCount] = code, quantity
	q.ExtraCount++
	return nil
}

func floorDiv(a, b int) int {
	d := a / b
	if (a%b != 0) && ((a < 0) != (b < 0)) {
		d--
	}
	return d
}

// mixedScratch is the scratch of the mixed-occupancy search: per room and room type, the
// valuation of the option.
type mixedScratch struct {
	grid      valuation
	net       [MaxRooms * MaxRoomTypes]int64
	tax       [MaxRooms * MaxRoomTypes]int64
	offers    [MaxRooms * MaxRoomTypes]uint64
	line      [MaxRooms * MaxRoomTypes]int16
	houseLine [MaxRooms * MaxRoomTypes]int16
	sold      [MaxRooms * MaxRoomTypes]int8
	soldBoard [MaxRooms * MaxRoomTypes]int8
	onRequest [MaxRooms * MaxRoomTypes]bool
	order     [MaxRooms * MaxRoomTypes]int8
	count     [MaxRooms]int
	restMin   [MaxRooms + 1]int64
	pick      [MaxRooms]int
	best      [MaxRooms]int
	bestNet   int64
	usedLine  [2 * MaxRooms]int
	usedCount [2 * MaxRooms]int
	used      int
	winRoom   [MaxRooms]int
	winPriced [MaxRooms]int
	winBoard  [MaxRooms]int
	winLine   [MaxRooms]int
}
