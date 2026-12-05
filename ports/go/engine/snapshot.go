package engine

// Packed layout of Snapshot.hdr (HotelSnapshot.java): offsets and strides of the room blocks,
// plan blocks and restriction sets.
const (
	roomStride   = 7
	rmMinAdults  = 0
	rmMaxAdults  = 1
	rmMaxChild   = 2
	rmMaxInfants = 3
	rmMinOcc     = 4
	rmMaxOcc     = 5
	rmIncluded   = 6

	planStride     = 46
	plMode         = 0
	plCommercial   = 1
	plSellFrom     = 2
	plSellTo       = 3
	plSlots        = 4
	plTariffs      = 5
	plCommission   = 6
	plRefundable   = 7
	plInfantPct    = 8
	plInfantFactor = 9
	plChildPct     = 10 // + band
	plAdultFactor  = 14 // + position (5)
	plChildFactor  = 19 // + band*2 + position
	plTariffCount  = 27
	plBlockMin     = 28
	plRoomOrder    = 29
	plBoardOrder   = 30
	plClient       = 31 // 0 = any client
	plClientGroup  = 32 // 0 = any client group
	plPool         = 33 // inventory pool the plan consumes (0 = house)
	plShare        = 34 // share of the pool's units the plan may sell, bp (BP = all)
	plPosFlags     = 35 // positional plans: posPerUnit, posSingleUse
	plOwnBands     = 36 // number of the plan's own child bands, 0 = the hotel's
	plInfantMax    = 37 // the plan's infant max age when it has own bands
	plBandTo       = 38 // + band: last age of each own band
	plMarkupMin    = 42 // markup per stay, cents (0 = none)
	plMarkupMax    = 43
	plFxPpm        = 44 // plan currency -> hotel currency, ppm
	plVatBp        = 45 // VAT on top of the selling price, bp

	posPerUnit   = 1
	posSingleUse = 2

	poolBoundToHouse = 1

	rsStride        = 8
	rsFlags         = 0
	rsMinLosArrival = 1
	rsMaxLosArrival = 2
	rsLosMask       = 3
	rsMinThrough    = 4
	rsMaxThrough    = 5
	rsMinAdvance    = 6
	rsMaxAdvance    = 7

	rsClosed      = 1
	rsCTA         = 2
	rsCTD         = 4
	rsHasChannels = 8
)

// Snapshot is the immutable read model of one hotel, packed exactly as the Java HotelSnapshot
// (field order = wire order). Nobody mutates it after decoding; an inventory update builds a new
// Snapshot sharing every contract slice (WithInventory).
type Snapshot struct {
	HotelID       int
	DestinationID int
	FirstDay      int
	Days          int
	Rooms         int
	Boards        int
	Plans         int
	words         int
	Currency      string
	infantMaxAge  int
	bandFromAge   []int8
	bandToAge     []int8

	hdr                []int32
	cal                []int16
	masks              []uint64
	planBase           int
	rsBase             int
	planOrderBase      int
	boundBlocks        int
	restrictionSets    int
	maskPlanChannels   int
	maskPlanMarkets    int // MarketWords words per plan
	maskPlanAgentTypes int
	maskPlanSaleScopes int
	maskClosedChannels int
	markupBp           []int16
	markupFixed        []int32

	allotment     []int16
	bits          []uint64
	bitsRoomStop  int
	bitsFreeSale  int
	bitsOnRequest int

	pkgPlans    []uint64
	pkgRooms    []uint64
	pkgBoards   []int8
	pkgFrom     []int32
	pkgTo       []int32
	pkgRhythm   []int8
	pkgWeekdays []int8
	pkgPerRoom  []int32
	pkgPerAdult []int32
	pkgPerChild []int32
	pkgFlat     []int32

	offType       []int8
	offEffect     []int8
	offCombinable []bool
	offPlans      []uint64
	offRooms      []uint64
	offBoards     []int8
	offChannels   []uint64
	offBookFrom   []int32
	offBookTo     []int32
	offTravelFrom []int32
	offTravelTo   []int32
	offMinNights  []int8
	offMaxNights  []int8
	offMinAdvance []int16
	offMaxAdvance []int16
	offValue      []int32
	offStay       []int8
	offPay        []int8

	cxPlanStart  []int32
	cxFrom       []int8
	cxDays       []int16
	cxDate       []int32
	cxBasis      []int8
	cxValue      []int32
	taxCents     int
	taxMinAge    int
	taxMaxNights int

	// pools and uses (model v3): a line is a (pool, room, use); lines [0, Rooms) are the house
	lines         int
	pools         int
	lineRoom      []int16
	lineUse       []int16
	lineFallback  []int16
	poolRoomStart []int32
	lineOrder     []int16
	useMasks      []uint64
	poolFlags     []int8

	// offers v3, one entry per benefit; markets: MarketWords per offer
	offGroup       []int16
	offWeekdays    []int8
	offClient      []int32
	offClientGroup []int32
	offAgentTypes  []uint64
	offSaleScopes  []uint64
	offMarkets     []uint64
	offPromo       []int32
	offLoyalty     []uint64
	offMinRooms    []int8
	offMaxRooms    []int8
	offMinGuests   []int8
	offMaxGuests   []int8
	offGuestType   []int8
	offOccupancy   []uint64
	offTarget      []int8

	// packages v3 and penalty tiers
	pkgPerBand      []int32
	pkgPerInfant    []int32
	pkgFlatPerGuest []int32
	pkgOccupancy    []uint64
	pkgExtra        []int32
	cxType          []int8
	cxPayment       []uint64
}

// OfferTypeNames and OfferEffectNames are the Java enum names, by ordinal.
var (
	OfferTypeNames   = [...]string{"EARLY_BOOKING", "LONG_STAY", "LAST_MINUTE", "FREE_NIGHTS", "OTHER"}
	OfferEffectNames = [...]string{"PERCENT", "FREE_NIGHTS", "FIXED_PER_NIGHT", "FIXED_PER_STAY",
		"ROOM_UPGRADE", "BOARD_UPGRADE", "POINTS"}
)

// Offers is the number of offers of the hotel.
func (h *Snapshot) Offers() int { return len(h.offType) }

// OfferType, OfferEffect and OfferValue describe offer o (value: basis points or cents).
func (h *Snapshot) OfferType(o int) string   { return OfferTypeNames[h.offType[o]] }
func (h *Snapshot) OfferEffect(o int) string { return OfferEffectNames[h.offEffect[o]] }
func (h *Snapshot) OfferValue(o int) int     { return int(h.offValue[o]) }

// Lines is the number of inventory lines (the first Rooms are the house).
func (h *Snapshot) Lines() int { return h.lines }

// WithInventory returns a snapshot with another inventory, sharing every contract slice: the
// copy-on-write path for inventory events (ZCBI).
func (h *Snapshot) WithInventory(inv *Inventory) (*Snapshot, error) {
	if inv.HotelID != h.HotelID || len(inv.Allotment) != len(h.allotment) || len(inv.Bits) != len(h.bits) {
		return nil, errInventoryShape
	}
	c := *h
	c.allotment = inv.Allotment
	c.bits = inv.Bits
	return &c, nil
}

// ageClass classifies a child age: -2 adult, -1 infant, else band index.
func (h *Snapshot) ageClass(age int) int {
	if age <= h.infantMaxAge {
		return -1
	}
	for i := range h.bandFromAge {
		if age >= int(h.bandFromAge[i]) && age <= int(h.bandToAge[i]) {
			return i
		}
	}
	return -2
}
