package engine

import "math/bits"

// Rules of the search (Rules.java), reading the packed layout of Snapshot. Allocation-free;
// working state lives in the Request.

const (
	unavailable        = -1
	available          = 0
	availableOnRequest = 1
)

// anySet reports whether any bit in [from, to) of the bitset at word offset base is set (from < to).
func anySet(w []uint64, base, from, to int) bool {
	fw := from >> 6
	lw := (to - 1) >> 6
	first := ^uint64(0) << (uint(from) & 63)
	last := ^uint64(0) >> (63 - (uint(to-1) & 63))
	if fw == lw {
		return w[base+fw]&first&last != 0
	}
	if w[base+fw]&first != 0 {
		return true
	}
	for i := fw + 1; i < lw; i++ {
		if w[base+i] != 0 {
			return true
		}
	}
	return w[base+lw]&last != 0
}

func bitGet(w []uint64, base, i int) bool {
	return w[base+i>>6]&(1<<(uint(i)&63)) != 0
}

// openDayIndex: stay inside the horizon and no hotel stop sales. Day index or -1.
func openDayIndex(h *Snapshot, checkIn, nights int) int {
	d0 := checkIn - h.FirstDay
	if d0 < 0 || d0+nights > h.Days || anySet(h.bits, 0, d0, d0+nights) {
		return -1
	}
	return d0
}

// classify splits guests with the hotel's age policy (children oldest band first) and counts
// tourist-tax payers.
func classify(h *Snapshot, q *Request) {
	adults, children, infants, payers := q.Adults, 0, 0, q.Adults
	bands := &q.childBands
	for i := 0; i < q.ChildCount; i++ {
		age := q.ChildAges[i]
		if age >= h.taxMinAge {
			payers++
		}
		switch c := h.ageClass(age); c {
		case -2:
			adults++
		case -1:
			infants++
		default:
			j := children
			children++
			for j > 0 && bands[j-1] < c { // keep oldest (highest band) first
				bands[j] = bands[j-1]
				j--
			}
			bands[j] = c
		}
	}
	q.effAdults, q.effChildren, q.effInfants, q.taxPayers = adults, children, infants, payers
	hotelPriceClasses(q)
}

// hotelPriceClasses: prices use the hotel's classification (plans without their own bands).
func hotelPriceClasses(q *Request) {
	q.priceAdults, q.priceChildren, q.priceInfants = q.effAdults, q.effChildren, q.effInfants
	copy(q.priceBands[:q.effChildren], q.childBands[:q.effChildren])
	q.priceClassOf = -1
}

// priceClasses: classification for the prices of plan p, its own bands if it has them, else the
// hotel's. Occupancy and inventory always use the hotel's.
func priceClasses(h *Snapshot, p int, q *Request) {
	o := h.planBase + p*planStride
	hdr := h.hdr
	own := int(hdr[o+plOwnBands])
	if own == 0 {
		if q.priceClassOf != -1 {
			hotelPriceClasses(q)
		}
		return
	}
	if q.priceClassOf == p {
		return
	}
	infantMax := int(hdr[o+plInfantMax])
	adults, children, infants := q.Adults, 0, 0
	bands := &q.priceBands
	for i := 0; i < q.ChildCount; i++ {
		age := q.ChildAges[i]
		c := -2
		if age <= infantMax {
			c = -1
		} else {
			for k := 0; k < own; k++ {
				if age <= int(hdr[o+plBandTo+k]) {
					c = k
					break
				}
			}
		}
		switch c {
		case -2:
			adults++
		case -1:
			infants++
		default:
			j := children
			children++
			for j > 0 && bands[j-1] < c {
				bands[j] = bands[j-1]
				j--
			}
			bands[j] = c
		}
	}
	q.priceAdults, q.priceChildren, q.priceInfants, q.priceClassOf = adults, children, infants, p
}

func occupancyFits(h *Snapshot, r, adults, children, infants int) bool {
	o := h.hdr[r*roomStride : r*roomStride+roomStride]
	if adults < int(o[rmMinAdults]) || adults > int(o[rmMaxAdults]) || children > int(o[rmMaxChild]) ||
		infants > int(o[rmMaxInfants]) {
		return false
	}
	occ := adults + children
	if occ < int(o[rmMinOcc]) || occ > int(o[rmMaxOcc]) {
		return false
	}
	allowed := h.masks[r]
	return allowed == 0 || (adults < 8 && children < 8 && allowed&(1<<uint(8*adults+children)) != 0)
}

// occupancyBit is the (adults, children) bit of the use and occupancy masks, 0 if out of range.
func occupancyBit(adults, children int) uint64 {
	if adults < 8 && children < 8 {
		return 1 << uint(8*adults+children)
	}
	return 0
}

// lineInventory of one line over the stay for units rooms. A plan limited to a share of the pool
// sees units*shareBp/BP (rounded down).
func lineInventory(h *Snapshot, line, d0, nights, units, shareBp int) int {
	bits := h.bits
	w := line * h.words
	end := d0 + nights
	allot := h.allotment[line*h.Days+d0 : line*h.Days+end]
	freeSale := anySet(bits, h.bitsFreeSale+w, d0, end)
	onRequest := anySet(bits, h.bitsOnRequest+w, d0, end)
	share := int64(shareBp) < BP
	if !freeSale && !onRequest {
		for _, a := range allot { // the common case: plain allotment
			v := int(a)
			if share {
				v = int(int64(a) * int64(shareBp) / BP)
			}
			if v < units {
				return unavailable
			}
		}
		return available
	}
	status := available
	for i, a := range allot {
		d := d0 + i
		if freeSale && bitGet(bits, h.bitsFreeSale+w, d) {
			continue
		}
		if onRequest && bitGet(bits, h.bitsOnRequest+w, d) {
			status = availableOnRequest
			continue
		}
		v := int(a)
		if share {
			v = int(int64(a) * int64(shareBp) / BP)
		}
		if v < units {
			return unavailable
		}
	}
	return status
}

// planRoomLine is the inventory line that sells room r to plan p, or -1 (status in q.lineStatus).
func planRoomLine(h *Snapshot, p, r int, q *Request, d0, nights, units int) int {
	o := h.planBase + p*planStride
	return poolRoomLine(h, int(h.hdr[o+plPool]), r, q, d0, nights, units, int(h.hdr[o+plShare]))
}

// poolRoomLine: the first of the pool's lines for room r whose use allows the occupancy; if it
// cannot sell the stay, its fallbacks in turn. A pool bound to the house also needs the house to
// have the room. Room stop sales close every pool.
func poolRoomLine(h *Snapshot, pool, r int, q *Request, d0, nights, units, shareBp int) int {
	if anySet(h.bits, h.bitsRoomStop+r*h.words, d0, d0+nights) {
		q.lineStatus = unavailable
		return -1
	}
	line := matchingLine(h, pool, r, q.effAdults, q.effChildren)
	for hop := 0; line >= 0 && hop <= MaxFallbackHops; hop++ {
		status := lineInventory(h, line, d0, nights, units, shareBp)
		if status != unavailable {
			if pool != 0 && h.poolFlags[pool]&poolBoundToHouse != 0 {
				house := matchingLine(h, 0, r, q.effAdults, q.effChildren)
				houseStatus := unavailable
				if house >= 0 {
					houseStatus = lineInventory(h, house, d0, nights, units, int(BP))
				}
				if houseStatus == unavailable {
					break
				}
				status = max(status, houseStatus)
			}
			q.lineStatus = status
			return line
		}
		line = int(h.lineFallback[line])
	}
	q.lineStatus = unavailable
	return -1
}

// matchingLine is the first line of (pool, room) whose use allows the occupancy, or -1.
func matchingLine(h *Snapshot, pool, r, adults, children int) int {
	bit := occupancyBit(adults, children)
	at := pool*h.Rooms + r
	for k, end := int(h.poolRoomStart[at]), int(h.poolRoomStart[at+1]); k < end; k++ {
		line := int(h.lineOrder[k])
		mask := h.useMasks[h.lineUse[line]]
		if mask == 0 || mask&bit != 0 {
			return line
		}
	}
	return -1
}

// planSellable: audience of a plan (client and client group, 0 = any; agent type, sale scope,
// channel, market) and sell window (epoch minutes).
func planSellable(h *Snapshot, p int, q *Request) bool {
	o := h.planBase + p*planStride
	hdr, masks := h.hdr, h.masks
	client, group := int(hdr[o+plClient]), int(hdr[o+plClientGroup])
	return masks[h.maskPlanChannels+p]&(1<<uint(q.Channel)) != 0 &&
		masks[h.maskPlanMarkets+p*MarketWords+q.Market>>6]&(1<<uint(q.Market&63)) != 0 &&
		(client == 0 || client == q.Client) && (group == 0 || group == q.ClientGroup) &&
		masks[h.maskPlanAgentTypes+p]&(1<<uint(q.AgentType)) != 0 &&
		masks[h.maskPlanSaleScopes+p]&(1<<uint(q.SaleScope)) != 0 &&
		q.BookingMinute >= int(hdr[o+plSellFrom]) && q.BookingMinute < int(hdr[o+plSellTo])
}

// restrictionsOk checks every restriction of a plan and room for the stay. A restriction set is
// checked once per run of equal consecutive nights (release grows with the night).
func restrictionsOk(h *Snapshot, p, r, d0, nights, lead, channel int) bool {
	cal, hdr, rsBase := h.cal, h.hdr, h.rsBase
	at := ((p*h.Rooms+r)*h.Days+d0)*2 + 1
	if arrival := int(cal[at]); arrival != 0 {
		o := hdr[rsBase+arrival*rsStride : rsBase+arrival*rsStride+rsStride]
		if o[rsFlags]&rsCTA != 0 {
			return false
		}
		if mx := int(o[rsMaxLosArrival]); nights < int(o[rsMinLosArrival]) || (mx != 0 && nights > mx) {
			return false
		}
		if nights <= 8 && o[rsLosMask]&(1<<uint(nights-1)) != 0 {
			return false
		}
		if mx := int(o[rsMaxAdvance]); mx != 0 && lead > mx {
			return false
		}
	}
	channelBit := uint64(1) << uint(channel)
	previous := -1
	for i := 0; i < nights; i, at = i+1, at+2 {
		s := int(cal[at])
		if s == previous || s == 0 {
			previous = s
			continue // same set as the night before, or fully open
		}
		previous = s
		o := hdr[rsBase+s*rsStride : rsBase+s*rsStride+rsStride]
		flags := o[rsFlags]
		if flags&rsClosed != 0 || (flags&rsHasChannels != 0 && h.masks[h.maskClosedChannels+s]&channelBit != 0) {
			return false
		}
		if mx := int(o[rsMaxThrough]); nights < int(o[rsMinThrough]) || (mx != 0 && nights > mx) {
			return false
		}
		if lead+i < int(o[rsMinAdvance]) {
			return false
		}
	}
	if departure := d0 + nights; departure < h.Days {
		s := int(cal[((p*h.Rooms+r)*h.Days+departure)*2+1])
		if hdr[rsBase+s*rsStride+rsFlags]&rsCTD != 0 {
			return false
		}
	}
	return true
}

// weights computes the slot weights (basis points) of plan p, room r for the classified occupancy.
// Returns the main slot, or -1 if the plan cannot price the occupancy.
func weights(h *Snapshot, p, r int, q *Request) int {
	priceClasses(h, p, q)
	hdr := h.hdr
	o := h.planBase + p*planStride
	w := &q.weights
	slots := int(hdr[o+plSlots])
	for k := 0; k < slots; k++ {
		w[k] = 0
	}
	adults, children, infants := q.priceAdults, q.priceChildren, q.priceInfants
	bands := &q.priceBands
	var main int
	switch hdr[o+plMode] {
	case 0: // PER_ROOM
		main = 0
		w[0] = BP
		extra := int64(max(0, adults-int(hdr[r*roomStride+rmIncluded]))) * BP
		for c := 0; c < children; c++ {
			extra += int64(hdr[o+plChildPct+bands[c]])
		}
		extra += int64(infants) * int64(hdr[o+plInfantPct])
		w[1] = extra
	case 1: // PER_PERSON
		main = 0
		var f int64
		if adults == 1 {
			f += int64(hdr[o+plAdultFactor])
		} else {
			for a := 1; a <= adults; a++ {
				f += int64(hdr[o+plAdultFactor+min(a, 4)])
			}
		}
		for c := 0; c < children; c++ {
			pos := 1
			if c == 0 {
				pos = 0
			}
			f += int64(hdr[o+plChildFactor+bands[c]*2+pos])
		}
		f += int64(infants) * int64(hdr[o+plInfantFactor])
		w[0] = f
	case 3: // POSITIONAL: every occupied position weighs 1
		flags := hdr[o+plPosFlags]
		if flags&posSingleUse != 0 && adults == 1 && children == 0 {
			main = 1 // a lone adult pays the single-use price
			w[1] = BP
		} else {
			main = 2
			if flags&posPerUnit != 0 {
				main = 0
				w[0] = BP
			}
			for a := 1; a <= adults; a++ {
				w[1+min(a, PosAdults)] += BP
			}
			for c := 0; c < children; c++ {
				w[2+PosAdults+bands[c]*PosChildren+min(c, PosChildren-1)] += BP
			}
		}
		if infants > 0 {
			w[slots-1] += int64(infants) * BP
		}
	default: // OCCUPANCY_TABLE
		main = min(adults, 5) - 1
		w[main] = BP
		if adults > 5 {
			w[5] = int64(adults-5) * BP
		}
		for c := 0; c < children; c++ {
			w[6+bands[c]] += BP
		}
	}
	n := 0
	for k := 0; k < slots; k++ {
		if w[k] != 0 {
			q.nonZeroSlots[n] = k
			n++
		}
	}
	q.nonZeroCount = n
	return main
}

// nightOffsets: hdr offset of the tariff of each night (board 0) for a plan and room.
func nightOffsets(h *Snapshot, p, r, d0, nights int, q *Request) {
	o := h.planBase + p*planStride
	tariffs := int(h.hdr[o+plTariffs])
	width := h.Boards * int(h.hdr[o+plSlots])
	at := ((p*h.Rooms+r)*h.Days + d0) * 2
	cal := h.cal[at : at+2*nights]
	out := q.nightOffsets[:nights]
	for i := range out {
		out[i] = tariffs + int(cal[2*i])*width
	}
}

// weekday of an epoch day, Monday = 0.
func weekday(epochDay int) int {
	return ((epochDay+3)%7 + 7) % 7
}

// preparePackages: per package, the nights of the stay it is charged on, the times it is charged
// (0 = not, 1 = mandatory, n = extra asked n times) and its amounts per night and per stay.
func preparePackages(h *Snapshot, q *Request) {
	n := q.Nights
	bit := occupancyBit(q.effAdults, q.effChildren)
	for k := range h.pkgPlans {
		qty := 1
		if extra := int(h.pkgExtra[k]); extra != 0 {
			qty = 0
			for i := 0; i < q.ExtraCount; i++ {
				if q.ExtraCodes[i] == extra {
					qty = q.ExtraQuantities[i]
				}
			}
		}
		count := 0
		if qty > 0 && (h.pkgOccupancy[k] == 0 || h.pkgOccupancy[k]&bit != 0) {
			for i := 0; i < n; i++ {
				if packageOnNight(h, k, q.CheckIn+i, i, n) {
					count++
				}
			}
		}
		q.packageNights[k] = count
		q.packageQty[k] = qty
		perNight := int64(h.pkgPerRoom[k]) + int64(q.effAdults)*int64(h.pkgPerAdult[k]) +
			int64(q.effChildren)*int64(h.pkgPerChild[k]) + int64(q.effInfants)*int64(h.pkgPerInfant[k])
		for c := 0; c < q.effChildren; c++ {
			perNight += int64(h.pkgPerBand[k*MaxBands+q.childBands[c]])
		}
		q.packagePerNight[k] = perNight
		q.packagePerStay[k] = int64(h.pkgFlat[k]) + int64(q.effAdults+q.effChildren)*int64(h.pkgFlatPerGuest[k])
	}
}

// packageActive: package k is charged to (plan, room, board).
func packageActive(h *Snapshot, q *Request, k, p, r, b int) bool {
	return q.packageNights[k] > 0 && h.pkgPlans[k]&(1<<uint(p)) != 0 && h.pkgRooms[k]&(1<<uint(r)) != 0 &&
		int(h.pkgBoards[k])&(1<<uint(b)) != 0
}

// extrasAvailable: every extra the request asks for can be provided with (plan, room, board).
func extrasAvailable(h *Snapshot, q *Request, p, r, b int) bool {
	for i := 0; i < q.ExtraCount; i++ {
		code := int32(q.ExtraCodes[i])
		found := false
		for k := 0; k < len(h.pkgPlans) && !found; k++ {
			found = h.pkgExtra[k] == code && packageActive(h, q, k, p, r, b)
		}
		if !found {
			return false
		}
	}
	return true
}

func packageOnNight(h *Snapshot, k, date, i, nights int) bool {
	if date < int(h.pkgFrom[k]) || date >= int(h.pkgTo[k]) {
		return false
	}
	switch h.pkgRhythm[k] {
	case 1:
		return i == 0 // ARRIVAL_NIGHT
	case 2:
		return i == nights-1 // LAST_NIGHT
	case 3:
		return int(h.pkgWeekdays[k])&(1<<uint(weekday(date))) != 0
	default:
		return true // EVERY_NIGHT
	}
}

// packageUnits is the package amount for one room of the stay, in units of 10^-4 cent.
func packageUnits(h *Snapshot, q *Request, p, r, b int) int64 {
	var total int64
	for k := range h.pkgPlans {
		if !packageActive(h, q, k, p, r, b) {
			continue
		}
		total += (q.packagePerNight[k]*int64(q.packageNights[k]) + q.packagePerStay[k]) * int64(q.packageQty[k])
	}
	return total * BP
}

// prepareOffers selects the offers eligible for this request, the nights each applies to (travel
// window and weekdays) and an upper bound of the discount they can give.
func prepareOffers(h *Snapshot, q *Request, lead int) {
	n := q.Nights
	count := 0
	var bestSingleBp, bestSingleFixed, comboFixed int64
	comboRemaining := BP
	startWeekday := weekday(q.CheckIn)
	var groupBp, groupFixed int64 // the non-combinable group being summed
	group := -1
	for o := range h.offType {
		if !offerConditions(h, o, q, lead) {
			continue
		}
		from := max(0, int64(h.offTravelFrom[o])-int64(q.CheckIn))
		to := min(int64(n), int64(h.offTravelTo[o])-int64(q.CheckIn))
		if from >= to {
			continue
		}
		var nightsMask uint64
		if to-from == 64 {
			nightsMask = ^uint64(0) << uint(from)
		} else {
			nightsMask = ((uint64(1) << uint(to-from)) - 1) << uint(from)
		}
		if weekdays := int(h.offWeekdays[o]); weekdays != 0x7F {
			for left := nightsMask; left != 0; left &= left - 1 {
				i := bits.TrailingZeros64(left)
				if weekdays&(1<<uint((startWeekday+i)%7)) == 0 {
					nightsMask &^= 1 << uint(i)
				}
			}
			if nightsMask == 0 {
				continue
			}
		}
		effect := h.offEffect[o]
		if effect == 6 { // POINTS: informative, only the valuation reads it
			continue
		}
		q.eligibleOffers[count] = o
		q.offerNights[count] = nightsMask
		count++
		var bp, fixed int64
		window := int64(bits.OnesCount64(nightsMask))
		switch effect {
		case 0:
			bp = int64(h.offValue[o])
		case 1:
			stay := int64(h.offStay[o])
			free := window / stay * (stay - int64(h.offPay[o]))
			bp = (free*BP + window - 1) / window // rounded up: a bound never above the price
		case 2:
			fixed = int64(h.offValue[o]) * BP * window
		case 3:
			fixed = int64(h.offValue[o]) * BP
		}
		if h.offCombinable[o] {
			comboRemaining = comboRemaining * (BP - bp) / BP
			comboFixed += fixed
		} else {
			// the benefits of one offer add up: bound the group by the sum of its benefits
			if int(h.offGroup[o]) != group {
				group = int(h.offGroup[o])
				groupBp, groupFixed = 0, 0
			}
			groupBp = min(BP, groupBp+bp)
			groupFixed += fixed
			bestSingleBp = max(bestSingleBp, groupBp)
			bestSingleFixed = max(bestSingleFixed, groupFixed)
		}
	}
	q.eligibleCount = count
	q.boundBp = max(bestSingleBp, BP-comboRemaining)
	// apply rounds each night's percentage discount half up: one unit per night and offer of slack
	q.boundFixed = max(bestSingleFixed, comboFixed) + int64(n)*int64(count)
}

// offerConditions: request-level conditions of an offer (channel, booking window, nights, advance,
// buyer, market, promo code, loyalty tier, rooms in the request, guests per room, guest type, use).
func offerConditions(h *Snapshot, o int, q *Request, lead int) bool {
	n := q.Nights
	guests := q.effAdults + q.effChildren
	kids := q.effChildren+q.effInfants > 0
	bit := occupancyBit(q.effAdults, q.effChildren)
	return h.offChannels[o]&(1<<uint(q.Channel)) != 0 &&
		q.BookingDay >= int(h.offBookFrom[o]) && q.BookingDay < int(h.offBookTo[o]) &&
		n >= int(h.offMinNights[o]) && (h.offMaxNights[o] == 0 || n <= int(h.offMaxNights[o])) &&
		lead >= int(h.offMinAdvance[o]) && (h.offMaxAdvance[o] < 0 || lead <= int(h.offMaxAdvance[o])) &&
		q.roomsInRequest >= int(h.offMinRooms[o]) && (h.offMaxRooms[o] == 0 || q.roomsInRequest <= int(h.offMaxRooms[o])) &&
		guests >= int(h.offMinGuests[o]) && (h.offMaxGuests[o] == 0 || guests <= int(h.offMaxGuests[o])) &&
		!(h.offGuestType[o] == 1 && !kids) && !(h.offGuestType[o] == 2 && kids) &&
		(h.offOccupancy[o] == 0 || h.offOccupancy[o]&bit != 0) &&
		(h.offClient[o] == 0 || int(h.offClient[o]) == q.Client) &&
		(h.offClientGroup[o] == 0 || int(h.offClientGroup[o]) == q.ClientGroup) &&
		h.offAgentTypes[o]&(1<<uint(q.AgentType)) != 0 &&
		h.offSaleScopes[o]&(1<<uint(q.SaleScope)) != 0 &&
		h.offMarkets[o*MarketWords+q.Market>>6]&(1<<uint(q.Market&63)) != 0 &&
		(h.offPromo[o] == 0 || int(h.offPromo[o]) == q.Promo) &&
		h.offLoyalty[o]&(1<<uint(q.LoyaltyTier)) != 0
}

// applyOffers applies the eligible offers to the nights in q.nightUnits: every non-combinable
// offer alone (all its benefits together), and all combinable ones in cascade; keeps the cheapest
// outcome (on a tie, the one with more upgrades) in q.offerMask, q.stayDiscount, q.upgradeRoom,
// q.upgradeBoard and (if bestNights != nil) bestNights. A room upgrade needs its room in
// q.offerRoomsOk. Returns accommodation units after the best outcome (never below zero).
func applyOffers(h *Snapshot, q *Request, p, r, b int, baseTotal int64, bestNights []int64) int64 {
	n := q.Nights
	u := q.nightUnits[:n]
	work := q.work[:n]
	best := baseTotal
	var bestMask uint64
	var bestStay int64
	bestUpgrades, bestRoom, bestBoard := 0, -1, -1
	if bestNights != nil {
		copy(bestNights, u)
	}
	planBit, roomBit, boardBit := uint64(1)<<uint(p), uint64(1)<<uint(r), 1<<uint(b)
	anyCombinable := false
	count := q.eligibleCount
	for e := 0; e < count; {
		o := q.eligibleOffers[e]
		if h.offCombinable[o] {
			anyCombinable = true
			e++
			continue
		}
		// one non-combinable offer: its eligible benefits are consecutive entries of one group
		group := h.offGroup[o]
		copy(work, u)
		var stay int64
		var mask uint64
		upgrades, room, board := 0, -1, -1
		for ; e < count && h.offGroup[q.eligibleOffers[e]] == group; e++ {
			k := q.eligibleOffers[e]
			if h.offPlans[k]&planBit == 0 || h.offRooms[k]&roomBit == 0 || int(h.offBoards[k])&boardBit == 0 {
				continue
			}
			switch h.offEffect[k] {
			case 4:
				t := int(h.offTarget[k])
				if room >= 0 || t == r || (q.offerRoomsOk>>uint(t))&1 == 0 {
					continue
				}
				room = t
				upgrades++
			case 5:
				t := int(h.offTarget[k])
				if board >= 0 || t == b {
					continue
				}
				board = t
				upgrades++
			default:
				stay += applyOne(h, k, work, q.offerNights[e])
			}
			mask |= 1 << uint(k)
		}
		if mask == 0 {
			continue
		}
		if total := max(0, sum(work)-stay); total < best || (total == best && upgrades > bestUpgrades) {
			best, bestMask, bestStay, bestUpgrades, bestRoom, bestBoard = total, mask, stay, upgrades, room, board
			if bestNights != nil {
				copy(bestNights, work)
			}
		}
	}
	if anyCombinable {
		copy(work, u)
		var stay int64
		var mask uint64
		upgrades, room, board := 0, -1, -1
		for e := 0; e < count; e++ {
			o := q.eligibleOffers[e]
			if !h.offCombinable[o] || h.offPlans[o]&planBit == 0 || h.offRooms[o]&roomBit == 0 ||
				int(h.offBoards[o])&boardBit == 0 {
				continue
			}
			switch h.offEffect[o] {
			case 4:
				t := int(h.offTarget[o])
				if room >= 0 || t == r || (q.offerRoomsOk>>uint(t))&1 == 0 {
					continue
				}
				room = t
				upgrades++
			case 5:
				t := int(h.offTarget[o])
				if board >= 0 || t == b {
					continue
				}
				board = t
				upgrades++
			default:
				stay += applyOne(h, o, work, q.offerNights[e])
			}
			mask |= 1 << uint(o)
		}
		if total := max(0, sum(work)-stay); mask != 0 && (total < best || (total == best && upgrades > bestUpgrades)) {
			best, bestMask, bestStay, bestUpgrades, bestRoom, bestBoard = total, mask, stay, upgrades, room, board
			if bestNights != nil {
				copy(bestNights, work)
			}
		}
	}
	q.offerMask, q.stayDiscount, q.upgradeRoom, q.upgradeBoard = bestMask, bestStay, bestRoom, bestBoard
	return best
}

// applyOne applies offer o to the nights of work in the mask nights; returns its per-stay discount (units).
func applyOne(h *Snapshot, o int, work []int64, nights uint64) int64 {
	switch h.offEffect[o] {
	case 0: // PERCENT, rounded at 10^-4 cent
		bp := int64(h.offValue[o])
		for left := nights; left != 0; left &= left - 1 {
			i := bits.TrailingZeros64(left)
			work[i] -= (work[i]*bp + BP/2) / BP
		}
		return 0
	case 1: // FREE_NIGHTS: the cheapest nights of the window, ties -> the latest
		stay := int(h.offStay[o])
		free := bits.OnesCount64(nights) / stay * (stay - int(h.offPay[o]))
		var freed uint64
		for k := 0; k < free; k++ {
			pick := -1
			for left := nights; left != 0; left &= left - 1 {
				i := bits.TrailingZeros64(left)
				if freed&(1<<uint(i)) == 0 && (pick < 0 || work[i] <= work[pick]) {
					pick = i
				}
			}
			freed |= 1 << uint(pick)
			work[pick] = 0
		}
		return 0
	case 2: // FIXED_PER_NIGHT
		off := int64(h.offValue[o]) * BP
		for left := nights; left != 0; left &= left - 1 {
			i := bits.TrailingZeros64(left)
			work[i] = max(0, work[i]-off)
		}
		return 0
	default: // FIXED_PER_STAY
		return int64(h.offValue[o]) * BP
	}
}

func sum(a []int64) int64 {
	var s int64
	for _, v := range a {
		s += v
	}
	return s
}

// toCents converts units of 10^-4 cent to cents, half up (also below zero).
func toCents(units int64) int64 {
	x := units + BP/2
	d := x / BP
	if x%BP != 0 && x < 0 {
		d--
	}
	return d
}

// selling is the price before taxes, in cents, for a net total in cents.
func selling(h *Snapshot, p, channel int, netCents int64, rooms int) int64 {
	o := h.planBase + p*planStride
	if h.hdr[o+plCommercial] != 0 || channel >= MaxChannels {
		return netCents // commissionable: price is retail
	}
	k := p*MaxChannels + channel
	markup := (netCents*int64(h.markupBp[k])+BP/2)/BP + int64(h.markupFixed[k])*int64(rooms)
	mn, mx := int64(h.hdr[o+plMarkupMin]), int64(h.hdr[o+plMarkupMax])
	if markup < mn { // limits per stay
		markup = mn
	}
	if mx != 0 && markup > mx {
		markup = mx
	}
	return netCents + markup
}

// netCents: units of the plan's currency to cents, then the exchange rate to the hotel's currency.
func netCents(h *Snapshot, p int, units int64) int64 {
	cents := toCents(units)
	ppm := int64(h.hdr[h.planBase+p*planStride+plFxPpm])
	if ppm == 1_000_000 {
		return cents
	}
	return (cents*ppm + 500_000) / 1_000_000
}

// vat on top of the selling price for plans priced without taxes (0 when included).
func vat(h *Snapshot, p int, sellingCents int64) int64 {
	bp := int64(h.hdr[h.planBase+p*planStride+plVatBp])
	if bp == 0 {
		return 0
	}
	return (sellingCents*bp + BP/2) / BP
}

// touristTax in cents for the stay and all rooms.
func touristTax(h *Snapshot, q *Request) int64 {
	if h.taxCents == 0 {
		return 0
	}
	nights := q.Nights
	if h.taxMaxNights != 0 {
		nights = min(nights, h.taxMaxNights)
	}
	return int64(h.taxCents) * int64(q.taxPayers) * int64(nights) * int64(q.Rooms)
}
