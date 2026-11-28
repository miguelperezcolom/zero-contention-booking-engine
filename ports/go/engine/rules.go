package engine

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

// inventory of a room type over the stay for units rooms.
func inventory(h *Snapshot, r, d0, nights, units int) int {
	bits := h.bits
	w := r * h.words
	end := d0 + nights
	if anySet(bits, h.bitsRoomStop+w, d0, end) {
		return unavailable
	}
	allot := h.allotment[r*h.Days+d0 : r*h.Days+end]
	freeSale := anySet(bits, h.bitsFreeSale+w, d0, end)
	onRequest := anySet(bits, h.bitsOnRequest+w, d0, end)
	if !freeSale && !onRequest {
		for _, a := range allot { // the common case: plain allotment
			if int(a) < units {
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
		if int(a) < units {
			return unavailable
		}
	}
	return status
}

func planSellable(h *Snapshot, p int, q *Request) bool {
	o := h.planBase + p*planStride
	return h.masks[h.maskPlanChannels+p]&(1<<uint(q.Channel)) != 0 &&
		h.masks[h.maskPlanMarkets+p]&(1<<uint(q.Market)) != 0 &&
		q.BookingDay >= int(h.hdr[o+plSellFrom]) && q.BookingDay < int(h.hdr[o+plSellTo])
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
	hdr := h.hdr
	o := h.planBase + p*planStride
	w := &q.weights
	slots := int(hdr[o+plSlots])
	for k := 0; k < slots; k++ {
		w[k] = 0
	}
	adults, children, infants := q.effAdults, q.effChildren, q.effInfants
	bands := &q.childBands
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

// preparePackages counts the nights of the stay each package is charged on.
func preparePackages(h *Snapshot, q *Request) {
	n := q.Nights
	for k := range h.pkgPlans {
		count := 0
		for i := 0; i < n; i++ {
			if packageOnNight(h, k, q.CheckIn+i, i, n) {
				count++
			}
		}
		q.packageNights[k] = count
	}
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
		count := q.packageNights[k]
		if count == 0 || h.pkgPlans[k]&(1<<uint(p)) == 0 || h.pkgRooms[k]&(1<<uint(r)) == 0 ||
			int(h.pkgBoards[k])&(1<<uint(b)) == 0 {
			continue
		}
		perNight := int64(h.pkgPerRoom[k]) + int64(q.effAdults)*int64(h.pkgPerAdult[k]) +
			int64(q.effChildren)*int64(h.pkgPerChild[k])
		total += perNight*int64(count) + int64(h.pkgFlat[k])
	}
	return total * BP
}

// prepareOffers selects the offers eligible for this request, their night ranges and an upper
// bound of the discount they can give.
func prepareOffers(h *Snapshot, q *Request, lead int) {
	n := q.Nights
	count := 0
	var bestSingleBp, bestSingleFixed, comboFixed int64
	comboRemaining := BP
	for o := range h.offType {
		if h.offChannels[o]&(1<<uint(q.Channel)) == 0 ||
			q.BookingDay < int(h.offBookFrom[o]) || q.BookingDay >= int(h.offBookTo[o]) ||
			n < int(h.offMinNights[o]) || (h.offMaxNights[o] != 0 && n > int(h.offMaxNights[o])) ||
			lead < int(h.offMinAdvance[o]) || (h.offMaxAdvance[o] >= 0 && lead > int(h.offMaxAdvance[o])) {
			continue
		}
		from := max(0, int(h.offTravelFrom[o])-q.CheckIn)
		to := min(n, int(h.offTravelTo[o])-q.CheckIn)
		if from >= to {
			continue
		}
		q.eligibleOffers[count] = o
		q.offerFirstNight[count] = from
		q.offerEndNight[count] = to
		count++
		var bp, fixed int64
		switch h.offEffect[o] {
		case 0:
			bp = int64(h.offValue[o])
		case 1:
			window := to - from
			stay := int(h.offStay[o])
			free := window / stay * (stay - int(h.offPay[o]))
			bp = int64(free) * BP / int64(window)
		case 2:
			fixed = int64(h.offValue[o]) * BP * int64(to-from)
		default:
			fixed = int64(h.offValue[o]) * BP
		}
		if h.offCombinable[o] {
			comboRemaining = comboRemaining * (BP - bp) / BP
			comboFixed += fixed
		} else {
			bestSingleBp = max(bestSingleBp, bp)
			bestSingleFixed = max(bestSingleFixed, fixed)
		}
	}
	q.eligibleCount = count
	q.boundBp = max(bestSingleBp, BP-comboRemaining)
	q.boundFixed = max(bestSingleFixed, comboFixed)
}

// applyOffers applies the eligible offers to the nights in q.nightUnits: each non-combinable offer
// alone, and all combinable ones in cascade; keeps the cheapest outcome (mask in q.offerMask).
// Returns accommodation units after the best outcome (never below zero).
func applyOffers(h *Snapshot, q *Request, p, r, b int, baseTotal int64) int64 {
	n := q.Nights
	u := q.nightUnits[:n]
	work := q.work[:n]
	best := baseTotal
	var bestMask uint64
	planBit, roomBit, boardBit := uint64(1)<<uint(p), uint64(1)<<uint(r), 1<<uint(b)
	anyCombinable := false
	for e := 0; e < q.eligibleCount; e++ {
		o := q.eligibleOffers[e]
		if h.offPlans[o]&planBit == 0 || h.offRooms[o]&roomBit == 0 || int(h.offBoards[o])&boardBit == 0 {
			continue
		}
		if h.offCombinable[o] {
			anyCombinable = true
			continue
		}
		copy(work, u)
		stay := applyOne(h, o, work, q.offerFirstNight[e], q.offerEndNight[e])
		if total := max(0, sum(work)-stay); total < best {
			best = total
			bestMask = 1 << uint(o)
		}
	}
	if anyCombinable {
		copy(work, u)
		var stay int64
		var mask uint64
		for e := 0; e < q.eligibleCount; e++ {
			o := q.eligibleOffers[e]
			if !h.offCombinable[o] || h.offPlans[o]&planBit == 0 || h.offRooms[o]&roomBit == 0 ||
				int(h.offBoards[o])&boardBit == 0 {
				continue
			}
			stay += applyOne(h, o, work, q.offerFirstNight[e], q.offerEndNight[e])
			mask |= 1 << uint(o)
		}
		if total := max(0, sum(work)-stay); total < best {
			best = total
			bestMask = mask
		}
	}
	q.offerMask = bestMask
	return best
}

// applyOne applies offer o to nights [i0, i1) of work; returns its per-stay discount (units).
func applyOne(h *Snapshot, o int, work []int64, i0, i1 int) int64 {
	switch h.offEffect[o] {
	case 0: // PERCENT, rounded at 10^-4 cent
		bp := int64(h.offValue[o])
		for i := i0; i < i1; i++ {
			work[i] -= (work[i]*bp + BP/2) / BP
		}
		return 0
	case 1: // FREE_NIGHTS: the cheapest nights of the window, ties -> the latest
		stay := int(h.offStay[o])
		free := (i1 - i0) / stay * (stay - int(h.offPay[o]))
		var freed uint64
		for k := 0; k < free; k++ {
			pick := -1
			for i := i0; i < i1; i++ {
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
		for i := i0; i < i1; i++ {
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

// toCents converts units of 10^-4 cent to cents, half up (non-negative).
func toCents(units int64) int64 { return (units + BP/2) / BP }

// selling is the price before taxes, in cents, for a net total in cents.
func selling(h *Snapshot, p, channel int, netCents int64, rooms int) int64 {
	if h.hdr[h.planBase+p*planStride+plCommercial] != 0 || channel >= MaxChannels {
		return netCents // commissionable: price is retail
	}
	k := p*MaxChannels + channel
	return netCents + (netCents*int64(h.markupBp[k])+BP/2)/BP + int64(h.markupFixed[k])*int64(rooms)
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
