// Package engine is the Go port of engine-core (io.mateu.zcbe.core): the immutable packed hotel
// snapshot, its binary codec and the allocation-free availability search.
package engine

// Hard limits of the engine (Limits.java). They keep every intermediate amount inside an int64.
const (
	MaxNights          = 60
	MaxAdults          = 20
	MaxChildren        = 8
	MaxRooms           = 9
	MaxRoomTypes       = 64
	MaxPlans           = 64
	MaxChannels        = 16
	MaxMarkets         = 256
	MarketWords        = MaxMarkets / 64
	MaxAgentTypes      = 64
	MaxSaleScopes      = 64
	MinutesPerDay      = 1440
	MaxPools           = 64
	MaxUses            = 64
	MaxLines           = 4096
	MaxFallbackHops    = 4
	MaxBands           = 4
	PosAdults          = 4
	PosChildren        = 3
	MaxSlots           = 2 + PosAdults + MaxBands*PosChildren + 1
	MaxOffers          = 64
	MaxPackages        = 32
	MaxRequestedExtras = 4
	MaxAllotment       = 32767
	MaxDestination     = 1 << 20
)

// BP is basis points in 100 %, also the scale of raw units (10^-4 cent) over cents (Money.java).
const BP int64 = 10_000

// boundBlock is the length in days of a block of the price lower bounds (HotelSnapshotBuilder.BOUND_BLOCK).
const boundBlock = 28

// notSellable marks a block minimum with no sellable night (HotelSnapshotBuilder.NOT_SELLABLE).
const notSellable = int32(0x7FFFFFFF)
