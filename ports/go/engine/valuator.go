package engine

// valuation is what the mixed-occupancy search needs of Valuator.valuate (Valuator.java): the
// option's money, offers, sold room and board, and inventory line. The night-by-night breakdown of
// the Java ValuationGrid is not ported.
type valuation struct {
	netCents     int64
	sellingCents int64
	vatCents     int64
	taxCents     int64
	offers       uint64
	line         int
	room         int
	board        int
	onRequest    bool
}

// valuate values (plan, room, board) of hotel h for the request with the same rules as the search.
// Returns false if the option is not available.
func valuate(h *Snapshot, plan, room, board int, q *Request, out *valuation) bool {
	nights := q.Nights
	lead := q.CheckIn - q.BookingDay
	if lead < 0 || plan < 0 || plan >= h.Plans || room < 0 || room >= h.Rooms || board < 0 || board >= h.Boards {
		return false
	}
	d0 := openDayIndex(h, q.CheckIn, nights)
	if d0 < 0 {
		return false
	}
	classify(h, q)
	if !occupancyFits(h, room, q.effAdults, q.effChildren, q.effInfants) {
		return false
	}
	// rooms the plan can sell (a room upgrade needs its room available), then the requested one
	var roomsOk uint64
	if len(h.offType) > 0 {
		for t := 0; t < h.Rooms; t++ {
			if occupancyFits(h, t, q.effAdults, q.effChildren, q.effInfants) &&
				planRoomLine(h, plan, t, q, d0, nights, q.Rooms) >= 0 {
				roomsOk |= 1 << uint(t)
			}
		}
	}
	line := planRoomLine(h, plan, room, q, d0, nights, q.Rooms)
	inventory := q.lineStatus
	if line < 0 || !planSellable(h, plan, q) || !restrictionsOk(h, plan, room, d0, nights, lead, q.Channel) {
		return false
	}
	main := weights(h, plan, room, q)
	if main < 0 {
		return false
	}
	units := q.Rooms
	slots := int(h.hdr[h.planBase+plan*planStride+plSlots])
	hdr := h.hdr
	w := &q.weights
	nightOffsets(h, plan, room, d0, nights, q)
	var accommodation int64
	for n := 0; n < nights; n++ {
		v := q.nightOffsets[n] + board*slots
		if hdr[v+main] <= 0 {
			return false
		}
		var night int64
		for z := 0; z < q.nonZeroCount; z++ {
			night += w[q.nonZeroSlots[z]] * int64(hdr[v+q.nonZeroSlots[z]])
		}
		q.nightUnits[n] = night
		accommodation += night
	}

	prepareOffers(h, q, lead)
	preparePackages(h, q)
	if !extrasAvailable(h, q, plan, room, board) {
		return false
	}
	afterOffers := accommodation
	var mask uint64
	soldRoom, soldBoard := room, board
	if q.eligibleCount > 0 {
		q.offerRoomsOk = roomsOk
		afterOffers = applyOffers(h, q, plan, room, board, accommodation, nil)
		mask = q.offerMask
		if q.upgradeRoom >= 0 {
			soldRoom = q.upgradeRoom
			line = planRoomLine(h, plan, soldRoom, q, d0, nights, q.Rooms)
			inventory = q.lineStatus
		}
		if q.upgradeBoard >= 0 {
			soldBoard = q.upgradeBoard
		}
	}
	packages := packageUnits(h, q, plan, room, board)
	out.netCents = netCents(h, plan, (afterOffers+packages)*int64(units))
	out.sellingCents = selling(h, plan, q.Channel, out.netCents, units)
	out.vatCents = vat(h, plan, out.sellingCents)
	out.taxCents = touristTax(h, q) + out.vatCents
	out.room, out.board, out.line, out.offers = soldRoom, soldBoard, line, mask
	out.onRequest = inventory == availableOnRequest
	return true
}
