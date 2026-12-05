package engine

import (
	"encoding/binary"
	"errors"
	"fmt"
	"math"
)

// Wire format (SnapshotCodec.java), little-endian, arrays as u32 length + elements:
//
//	snapshot  := "ZCBS" i32 version i64 hotelVersion fields...  (fields in HotelSnapshot order)
//	inventory := "ZCBI" i32 version i32 hotelId i64 hotelVersion short[] allotment long[] bits
//
// The Java javadoc says "u16 version", but the code writes a 4-byte int: this decoder follows
// the code.
const (
	FormatVersion  = 2
	snapshotMagic  = 0x5342435A // "ZCBS"
	inventoryMagic = 0x4942435A // "ZCBI"
)

var errInventoryShape = errors.New("inventory does not match the hotel's shape")

// Inventory is a decoded ZCBI event, to apply with Snapshot.WithInventory.
type Inventory struct {
	HotelID      int
	HotelVersion int64
	Allotment    []int16
	Bits         []uint64
}

type reader struct {
	b   []byte
	pos int
	err error
}

func (r *reader) need(n int) bool {
	if r.err != nil {
		return false
	}
	if n < 0 || n > len(r.b)-r.pos {
		r.err = fmt.Errorf("truncated at byte %d (need %d)", r.pos, n)
		return false
	}
	return true
}

func (r *reader) i32() int32 {
	if !r.need(4) {
		return 0
	}
	v := int32(binary.LittleEndian.Uint32(r.b[r.pos:]))
	r.pos += 4
	return v
}

func (r *reader) int() int { return int(r.i32()) }

func (r *reader) i64() int64 {
	if !r.need(8) {
		return 0
	}
	v := int64(binary.LittleEndian.Uint64(r.b[r.pos:]))
	r.pos += 8
	return v
}

func (r *reader) length(elem int) int {
	n := int(r.i32())
	if r.err == nil && (n < 0 || n > (len(r.b)-r.pos)/elem) {
		r.err = fmt.Errorf("corrupt array length %d at byte %d", n, r.pos-4)
		return 0
	}
	return n
}

func (r *reader) bytes() []int8 {
	n := r.length(1)
	v := make([]int8, n)
	for i := range v {
		v[i] = int8(r.b[r.pos+i])
	}
	r.pos += n
	return v
}

func (r *reader) bools() []bool {
	n := r.length(1)
	v := make([]bool, n)
	for i := range v {
		v[i] = r.b[r.pos+i] != 0
	}
	r.pos += n
	return v
}

func (r *reader) str() string {
	n := r.length(1)
	s := string(r.b[r.pos : r.pos+n])
	r.pos += n
	return s
}

func (r *reader) shorts() []int16 {
	n := r.length(2)
	v := make([]int16, n)
	for i := range v {
		v[i] = int16(binary.LittleEndian.Uint16(r.b[r.pos+2*i:]))
	}
	r.pos += 2 * n
	return v
}

func (r *reader) ints() []int32 {
	n := r.length(4)
	v := make([]int32, n)
	for i := range v {
		v[i] = int32(binary.LittleEndian.Uint32(r.b[r.pos+4*i:]))
	}
	r.pos += 4 * n
	return v
}

func (r *reader) longs() []uint64 {
	n := r.length(8)
	v := make([]uint64, n)
	for i := range v {
		v[i] = binary.LittleEndian.Uint64(r.b[r.pos+8*i:])
	}
	r.pos += 8 * n
	return v
}

// DecodeSnapshot decodes a ZCBS snapshot; returns it with the hotel version it represents.
func DecodeSnapshot(b []byte) (*Snapshot, int64, error) {
	r := &reader{b: b}
	if uint32(r.i32()) != snapshotMagic {
		return nil, 0, errors.New("not a ZCBE snapshot")
	}
	if v := r.i32(); v != FormatVersion {
		return nil, 0, fmt.Errorf("unsupported snapshot format %d", v)
	}
	version := r.i64()
	h := &Snapshot{}
	h.HotelID = r.int()
	h.DestinationID = r.int()
	h.FirstDay = r.int()
	h.Days = r.int()
	h.Rooms = r.int()
	h.Boards = r.int()
	h.Plans = r.int()
	h.words = r.int()
	h.Currency = r.str()
	h.infantMaxAge = r.int()
	h.bandFromAge = r.bytes()
	h.bandToAge = r.bytes()
	h.hdr = r.ints()
	h.cal = r.shorts()
	h.masks = r.longs()
	h.planBase = r.int()
	h.rsBase = r.int()
	h.planOrderBase = r.int()
	h.boundBlocks = r.int()
	h.restrictionSets = r.int()
	h.maskPlanChannels = r.int()
	h.maskPlanMarkets = r.int()
	h.maskPlanAgentTypes = r.int()
	h.maskPlanSaleScopes = r.int()
	h.maskClosedChannels = r.int()
	h.markupBp = r.shorts()
	h.markupFixed = r.ints()
	h.allotment = r.shorts()
	h.bits = r.longs()
	h.bitsRoomStop = r.int()
	h.bitsFreeSale = r.int()
	h.bitsOnRequest = r.int()
	h.pkgPlans = r.longs()
	h.pkgRooms = r.longs()
	h.pkgBoards = r.bytes()
	h.pkgFrom = r.ints()
	h.pkgTo = r.ints()
	h.pkgRhythm = r.bytes()
	h.pkgWeekdays = r.bytes()
	h.pkgPerRoom = r.ints()
	h.pkgPerAdult = r.ints()
	h.pkgPerChild = r.ints()
	h.pkgFlat = r.ints()
	h.offType = r.bytes()
	h.offEffect = r.bytes()
	h.offCombinable = r.bools()
	h.offPlans = r.longs()
	h.offRooms = r.longs()
	h.offBoards = r.bytes()
	h.offChannels = r.longs()
	h.offBookFrom = r.ints()
	h.offBookTo = r.ints()
	h.offTravelFrom = r.ints()
	h.offTravelTo = r.ints()
	h.offMinNights = r.bytes()
	h.offMaxNights = r.bytes()
	h.offMinAdvance = r.shorts()
	h.offMaxAdvance = r.shorts()
	h.offValue = r.ints()
	h.offStay = r.bytes()
	h.offPay = r.bytes()
	h.cxPlanStart = r.ints()
	h.cxFrom = r.bytes()
	h.cxDays = r.shorts()
	h.cxDate = r.ints()
	h.cxBasis = r.bytes()
	h.cxValue = r.ints()
	h.taxCents = r.int()
	h.taxMinAge = r.int()
	h.taxMaxNights = r.int()
	h.lines = r.int()
	h.pools = r.int()
	h.lineRoom = r.shorts()
	h.lineUse = r.shorts()
	h.lineFallback = r.shorts()
	h.poolRoomStart = r.ints()
	h.lineOrder = r.shorts()
	h.useMasks = r.longs()
	h.poolFlags = r.bytes()
	h.offGroup = r.shorts()
	h.offWeekdays = r.bytes()
	h.offClient = r.ints()
	h.offClientGroup = r.ints()
	h.offAgentTypes = r.longs()
	h.offSaleScopes = r.longs()
	h.offMarkets = r.longs()
	h.offPromo = r.ints()
	h.offLoyalty = r.longs()
	h.offMinRooms = r.bytes()
	h.offMaxRooms = r.bytes()
	h.offMinGuests = r.bytes()
	h.offMaxGuests = r.bytes()
	h.offGuestType = r.bytes()
	h.offOccupancy = r.longs()
	h.offTarget = r.bytes()
	h.pkgPerBand = r.ints()
	h.pkgPerInfant = r.ints()
	h.pkgFlatPerGuest = r.ints()
	h.pkgOccupancy = r.longs()
	h.pkgExtra = r.ints()
	h.cxType = r.bytes()
	h.cxPayment = r.longs()
	if r.err != nil {
		return nil, 0, r.err
	}
	if r.pos != len(b) {
		return nil, 0, fmt.Errorf("%d trailing bytes after the snapshot", len(b)-r.pos)
	}
	if err := h.validate(); err != nil {
		return nil, 0, err
	}
	return h, version, nil
}

// DecodeInventory decodes a ZCBI inventory event.
func DecodeInventory(b []byte) (*Inventory, error) {
	r := &reader{b: b}
	if uint32(r.i32()) != inventoryMagic {
		return nil, errors.New("not a ZCBE inventory")
	}
	if v := r.i32(); v != FormatVersion {
		return nil, fmt.Errorf("unsupported inventory format %d", v)
	}
	inv := &Inventory{HotelID: r.int(), HotelVersion: r.i64()}
	inv.Allotment = r.shorts()
	inv.Bits = r.longs()
	if r.err != nil {
		return nil, r.err
	}
	return inv, nil
}

// EncodeInventory writes the ZCBI event of a snapshot's current inventory (as the Java
// SnapshotCodec.encodeInventory): for tests and for a future Go producer.
func EncodeInventory(h *Snapshot, hotelVersion int64) []byte {
	b := make([]byte, 0, 28+2*len(h.allotment)+8*len(h.bits))
	b = binary.LittleEndian.AppendUint32(b, inventoryMagic)
	b = binary.LittleEndian.AppendUint32(b, FormatVersion)
	b = binary.LittleEndian.AppendUint32(b, uint32(h.HotelID))
	b = binary.LittleEndian.AppendUint64(b, uint64(hotelVersion))
	b = binary.LittleEndian.AppendUint32(b, uint32(len(h.allotment)))
	for _, v := range h.allotment {
		b = binary.LittleEndian.AppendUint16(b, uint16(v))
	}
	b = binary.LittleEndian.AppendUint32(b, uint32(len(h.bits)))
	for _, v := range h.bits {
		b = binary.LittleEndian.AppendUint64(b, v)
	}
	return b
}

// validate checks the shape the search relies on, so a corrupt snapshot fails at load time rather
// than with an index panic on the search path.
func (h *Snapshot) validate() error {
	bad := func(what string) error { return fmt.Errorf("hotel %d: bad snapshot (%s)", h.HotelID, what) }
	no, np := len(h.offType), len(h.pkgPlans)
	switch {
	case h.Rooms < 1 || h.Rooms > MaxRoomTypes, h.Boards < 1 || h.Boards > 8, h.Plans < 1 || h.Plans > MaxPlans:
		return bad("shape")
	case h.Days < 1 || h.words != (h.Days+63)/64:
		return bad("days")
	case len(h.cal) != 2*h.Plans*h.Rooms*h.Days:
		return bad("cal")
	case h.lines < h.Rooms || h.lines > MaxLines || h.pools < 1 || h.pools > MaxPools:
		return bad("lines and pools")
	case len(h.allotment) != h.lines*h.Days || len(h.bits) != h.words+h.Rooms*h.words+2*h.lines*h.words ||
		h.bitsRoomStop != h.words || h.bitsFreeSale != h.words+h.Rooms*h.words ||
		h.bitsOnRequest != h.bitsFreeSale+h.lines*h.words:
		return bad("inventory")
	case len(h.lineRoom) != h.lines || len(h.lineUse) != h.lines || len(h.lineFallback) != h.lines ||
		len(h.poolFlags) != h.pools || len(h.useMasks) < 1 || len(h.useMasks) > MaxUses ||
		len(h.poolRoomStart) != h.pools*h.Rooms+1 || len(h.lineOrder) != h.lines:
		return bad("pool arrays")
	case len(h.markupBp) < h.Plans*MaxChannels || len(h.markupFixed) < h.Plans*MaxChannels:
		return bad("markup")
	case no > MaxOffers || np > MaxPackages:
		return bad("offers/packages")
	case len(h.offGroup) != no || len(h.offWeekdays) != no || len(h.offClient) != no || len(h.offClientGroup) != no ||
		len(h.offAgentTypes) != no || len(h.offSaleScopes) != no || len(h.offMarkets) != no*MarketWords ||
		len(h.offPromo) != no || len(h.offLoyalty) != no || len(h.offMinRooms) != no || len(h.offMaxRooms) != no ||
		len(h.offMinGuests) != no || len(h.offMaxGuests) != no || len(h.offGuestType) != no ||
		len(h.offOccupancy) != no || len(h.offTarget) != no:
		return bad("offers v3")
	case len(h.pkgPerBand) != np*MaxBands || len(h.pkgPerInfant) != np || len(h.pkgFlatPerGuest) != np ||
		len(h.pkgOccupancy) != np || len(h.pkgExtra) != np:
		return bad("packages v3")
	case h.planOrderBase+h.Plans > len(h.hdr) || h.rsBase+h.restrictionSets*rsStride > len(h.hdr):
		return bad("hdr")
	case h.maskClosedChannels+h.restrictionSets > len(h.masks) ||
		h.maskPlanSaleScopes+h.Plans > len(h.masks) || h.maskPlanMarkets+h.Plans*MarketWords > len(h.masks):
		return bad("masks")
	case len(h.bandFromAge) > MaxBands || h.taxMaxNights < 0 || h.taxCents < 0 || h.taxCents > math.MaxInt32:
		return bad("bands/taxes")
	}
	for k := 0; k < h.lines; k++ {
		if int(h.lineRoom[k]) >= h.Rooms || h.lineRoom[k] < 0 || h.lineUse[k] < 0 || int(h.lineUse[k]) >= len(h.useMasks) ||
			h.lineFallback[k] < -1 || int(h.lineFallback[k]) >= h.lines {
			return bad("line")
		}
	}
	for _, l := range h.lineOrder {
		if l < 0 || int(l) >= h.lines {
			return bad("pool line")
		}
	}
	for k := 0; k < h.pools*h.Rooms; k++ {
		if h.poolRoomStart[k] < 0 || h.poolRoomStart[k] > h.poolRoomStart[k+1] || int(h.poolRoomStart[k+1]) > h.lines {
			return bad("pool index")
		}
	}
	for p := 0; p < h.Plans; p++ {
		o := h.planBase + p*planStride
		if pool := h.hdr[o+plPool]; pool < 0 || int(pool) >= h.pools {
			return bad("plan pool")
		}
	}
	for k := 0; k < no; k++ {
		if h.offGroup[k] < 0 || int(h.offGroup[k]) >= no {
			return bad("offer group")
		}
	}
	return nil
}
