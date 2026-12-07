package engine

import (
	"math"
	"math/bits"
)

// Engine is the availability and pricing search (SearchEngine.java). Stateless: any number of
// goroutines may share it, each with its own Request and Result.
//
// Hot path contract: one atomic load of the catalog, no locks, no allocation. Cheap discards
// first, prices last; offers only for candidates that can still win; the tourist tax only for
// the winner.
type Engine struct {
	catalog *CatalogRef
}

func NewEngine(c *CatalogRef) *Engine { return &Engine{catalog: c} }

// Search fills out with the cheapest option (selling price plus VAT) of every available hotel of
// the destination, in catalog order. Returns the number of hotels with an option.
func (e *Engine) Search(q *Request, out *Result) int {
	cat := e.catalog.Load() // the only shared read
	out.Catalog = cat
	out.Options = out.Options[:0]
	lead := q.CheckIn - q.BookingDay
	if lead < 0 {
		return 0 // arrival in the past
	}
	hotels := cat.hotels
	if q.ExtraRoomCount > 0 && q.MixedOccupancies() {
		q.prepareRooms() // rooms with different occupancies: the slower path
		for _, hi := range cat.hotelsOf(q.DestinationID) {
			searchMixed(hotels[hi], int(hi), q, out)
		}
		return len(out.Options)
	}
	for _, hi := range cat.hotelsOf(q.DestinationID) {
		searchHotel(hotels[hi], int(hi), q, lead, out)
	}
	return len(out.Options)
}

// searchMixed: one plan and board for the whole booking, a room type per room. Per (plan, board)
// every room is valued alone in every room type; then a depth-first search with lower bounds picks
// the cheapest assignment whose rooms fit the inventory together. Markup and VAT are applied once
// to the booking's net.
func searchMixed(h *Snapshot, hi int, q *Request, out *Result) {
	nights := q.Nights
	d0 := openDayIndex(h, q.CheckIn, nights)
	if d0 < 0 {
		return
	}
	m := q.mixed
	rooms := q.Rooms
	types := h.Rooms
	g := &m.grid
	bestTotal := int64(math.MaxInt64)
	var bestSelling, bestNet, bestTax int64
	var bestOffers uint64
	bestOnRequest := false
	bestPlan, bestBoard := -1, -1
	for p := 0; p < h.Plans; p++ {
		if !planSellable(h, p, q) {
			continue
		}
		planAt := h.planBase + p*planStride
		pool := int(h.hdr[planAt+plPool])
		bound := pool != 0 && h.poolFlags[pool]&poolBoundToHouse != 0
		for b := 0; b < h.Boards; b++ {
			every := true
			for k := 0; k < rooms && every; k++ {
				one := q.roomRequests[k]
				c := 0
				base := k * MaxRoomTypes
				for r := 0; r < types; r++ {
					if !valuate(h, p, r, b, one, g) {
						continue
					}
					at := base + r
					m.net[at] = g.netCents
					m.tax[at] = g.taxCents - g.vatCents
					m.offers[at] = g.offers
					m.line[at] = int16(g.line)
					m.sold[at] = int8(g.room)
					m.soldBoard[at] = int8(g.board)
					m.onRequest[at] = g.onRequest
					m.houseLine[at] = -1
					if bound {
						m.houseLine[at] = int16(matchingLine(h, 0, g.room, one.effAdults, one.effChildren))
					}
					j := c // keep the room types of room k cheapest first
					c++
					for j > 0 && m.net[base+int(m.order[base+j-1])] > m.net[at] {
						m.order[base+j] = m.order[base+j-1]
						j--
					}
					m.order[base+j] = int8(r)
				}
				m.count[k] = c
				every = c > 0
			}
			if !every {
				continue
			}
			m.restMin[rooms] = 0
			for k := rooms - 1; k >= 0; k-- {
				m.restMin[k] = m.restMin[k+1] + m.net[k*MaxRoomTypes+int(m.order[k*MaxRoomTypes])]
			}
			m.bestNet = math.MaxInt64
			m.used = 0
			assign(h, int(h.hdr[planAt+plShare]), m, rooms, 0, 0, d0, nights)
			if m.bestNet == math.MaxInt64 {
				continue
			}
			sell := selling(h, p, q.Channel, m.bestNet, rooms)
			v := vat(h, p, sell)
			if sell+v < bestTotal { // ties keep the lower plan, then board
				bestTotal, bestSelling, bestNet, bestPlan, bestBoard = sell+v, sell, m.bestNet, p, b
				bestOffers, bestOnRequest, bestTax = 0, false, v
				for k := 0; k < rooms; k++ {
					at := k*MaxRoomTypes + m.best[k]
					m.winRoom[k] = int(m.sold[at])
					m.winPriced[k] = m.best[k]
					m.winBoard[k] = int(m.soldBoard[at])
					m.winLine[k] = int(m.line[at])
					bestOffers |= m.offers[at]
					bestOnRequest = bestOnRequest || m.onRequest[at]
					bestTax += m.tax[at]
				}
			}
		}
	}
	if bestPlan < 0 {
		return
	}
	var flags int8
	if bestOnRequest {
		flags = OnRequest
	}
	if h.hdr[h.planBase+bestPlan*planStride+plRefundable] != 0 {
		flags |= Refundable
	}
	i := len(out.Options)
	out.add(Option{
		HotelIndex: int32(hi), HotelID: int32(h.HotelID), Plan: int8(bestPlan),
		Room: int8(m.winRoom[0]), Board: int8(m.winBoard[0]), PricedRoom: int8(m.winPriced[0]), PricedBoard: int8(bestBoard),
		Line: int16(m.winLine[0]), Flags: flags, MixedRooms: int8(rooms),
		Offers: bestOffers, NetCents: bestNet, SellingCents: bestSelling, TaxCents: bestTax,
	})
	for k := 0; k < rooms; k++ {
		out.mixed[i*MaxRooms+k] = MixedRoom{Room: int8(m.winRoom[k]), PricedRoom: int8(m.winPriced[k]),
			Board: int8(m.winBoard[k]), Line: int16(m.winLine[k])}
	}
}

// assign: depth-first from room k, cheapest room types first, pruned by the best net found.
func assign(h *Snapshot, shareBp int, m *mixedScratch, rooms, k int, net int64, d0, nights int) {
	if k == rooms {
		if net < m.bestNet {
			m.bestNet = net
			copy(m.best[:rooms], m.pick[:rooms])
		}
		return
	}
	base := k * MaxRoomTypes
	for c := 0; c < m.count[k]; c++ {
		r := int(m.order[base+c])
		at := base + r
		next := net + m.net[at]
		if next+m.restMin[k+1] >= m.bestNet {
			return // cheapest first: no later type can do better
		}
		line := int(m.line[at])
		house := int(m.houseLine[at])
		if !take(h, m, line, shareBp, d0, nights) {
			continue
		}
		if house >= 0 && !take(h, m, house, int(BP), d0, nights) {
			release(m, line)
			continue
		}
		m.pick[k] = r
		assign(h, shareBp, m, rooms, k+1, next, d0, nights)
		if house >= 0 {
			release(m, house)
		}
		release(m, line)
	}
}

// take one more unit of line: fine for the first room (it was valued alone), checked from the second.
func take(h *Snapshot, m *mixedScratch, line, shareBp, d0, nights int) bool {
	for i := 0; i < m.used; i++ {
		if m.usedLine[i] == line {
			if lineInventory(h, line, d0, nights, m.usedCount[i]+1, shareBp) == unavailable {
				return false
			}
			m.usedCount[i]++
			return true
		}
	}
	m.usedLine[m.used] = line
	m.usedCount[m.used] = 1
	m.used++
	return true
}

func release(m *mixedScratch, line int) {
	for i := 0; i < m.used; i++ {
		if m.usedLine[i] == line {
			m.usedCount[i]--
			if m.usedCount[i] == 0 {
				m.usedLine[i] = m.usedLine[m.used-1]
				m.usedCount[i] = m.usedCount[m.used-1]
				m.used--
			}
			return
		}
	}
}

// poolInventory: rooms of roomsFit that pool can sell for the stay, memoized in the request for this hotel.
func poolInventory(h *Snapshot, pool int, roomsFit uint64, q *Request, d0, nights, units int, stamp int32) {
	var ok, onRequest uint64
	base := pool * MaxRoomTypes
	for left := roomsFit; left != 0; left &= left - 1 {
		r := bits.TrailingZeros64(left)
		line := poolRoomLine(h, pool, r, q, d0, nights, units, int(BP))
		if line >= 0 {
			ok |= 1 << uint(r)
			q.poolLine[base+r] = int16(line)
			if q.lineStatus == availableOnRequest {
				onRequest |= 1 << uint(r)
			}
		}
	}
	q.poolOk[pool] = ok
	q.poolOnRequest[pool] = onRequest
	q.poolStamp[pool] = stamp
}

func searchHotel(h *Snapshot, hi int, q *Request, lead int, out *Result) {
	nights := q.Nights
	d0 := openDayIndex(h, q.CheckIn, nights)
	if d0 < 0 {
		return
	}
	classify(h, q)
	units := q.Rooms

	// rooms whose occupancy fits, then the house inventory (pool 0), once for every plan
	var roomsFit uint64
	for r := 0; r < h.Rooms; r++ {
		if occupancyFits(h, r, q.effAdults, q.effChildren, q.effInfants) {
			roomsFit |= 1 << uint(r)
		}
	}
	if roomsFit == 0 {
		return
	}
	q.hotelStamp++
	stamp := q.hotelStamp
	if stamp == 0 { // wrapped: forget every memo
		q.poolStamp = [MaxPools]int32{}
		q.hotelStamp++
		stamp = q.hotelStamp
	}
	poolInventory(h, 0, roomsFit, q, d0, nights, units, stamp)
	if q.poolOk[0] == 0 && h.pools == 1 {
		return
	}
	if len(h.offType) > 0 {
		prepareOffers(h, q, lead)
	} else {
		q.eligibleCount = 0
	}
	packages := len(h.pkgPlans) > 0
	if packages {
		preparePackages(h, q)
	} else if q.ExtraCount > 0 {
		return // extras asked for and none offered
	}
	extras := q.ExtraCount > 0

	// nights of the stay per 28-day block of the price lower bounds
	firstBlock := d0 / boundBlock
	lastBlock := (d0 + nights - 1) / boundBlock
	for k := firstBlock; k <= lastBlock; k++ {
		from := max(d0, k*boundBlock)
		to := min(d0+nights, (k+1)*boundBlock)
		q.blockNights[k-firstBlock] = to - from
	}
	blockNights := q.blockNights[:lastBlock-firstBlock+1]

	boards := h.Boards
	hdr := h.hdr
	w := &q.weights
	nz := &q.nonZeroSlots
	offsets := q.nightOffsets[:nights]
	nightUnits := q.nightUnits[:nights]
	offers := q.eligibleCount > 0
	keepBp, minusFixed := BP, int64(0)
	if offers {
		keepBp, minusFixed = BP-q.boundBp, q.boundFixed
	}

	bestTotal := int64(math.MaxInt64) // selling + VAT: what the client pays, the ranking key
	var bestSelling, bestVat, bestNet int64
	var bestOffers uint64
	bestLine := -1
	bestOnRequest := false
	bestSoldRoom, bestSoldBoard := -1, -1
	bestKey := math.MaxInt32 // (plan, room, board): breaks ties as catalog order

	// cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest
	for po := 0; po < h.Plans; po++ {
		p := int(hdr[h.planOrderBase+po])
		if !planSellable(h, p, q) {
			continue
		}
		planAt := h.planBase + p*planStride
		plan := hdr[planAt : planAt+planStride]
		// inventory of the plan's pool: memoized per pool, or for this plan alone if it has a share
		pool := int(plan[plPool])
		share := int(plan[plShare])
		var roomsOk, roomsOnRequest uint64
		var lineOf []int16
		if int64(share) == BP {
			if q.poolStamp[pool] != stamp {
				poolInventory(h, pool, roomsFit, q, d0, nights, units, stamp)
			}
			roomsOk, roomsOnRequest = q.poolOk[pool], q.poolOnRequest[pool]
			lineOf = q.poolLine[pool*MaxRoomTypes : (pool+1)*MaxRoomTypes]
		} else {
			for left := roomsFit; left != 0; left &= left - 1 {
				r := bits.TrailingZeros64(left)
				line := poolRoomLine(h, pool, r, q, d0, nights, units, share)
				if line >= 0 {
					roomsOk |= 1 << uint(r)
					q.shareLine[r] = int16(line)
					if q.lineStatus == availableOnRequest {
						roomsOnRequest |= 1 << uint(r)
					}
				}
			}
			lineOf = q.shareLine[:]
		}
		if roomsOk == 0 {
			continue
		}
		slots := int(plan[plSlots])
		roomOrder := int(plan[plRoomOrder])
		boardOrder := int(plan[plBoardOrder])
		blockMin := int(plan[plBlockMin])
		for ro := 0; ro < h.Rooms; ro++ {
			r := int(hdr[roomOrder+ro])
			if roomsOk&(1<<uint(r)) == 0 {
				continue
			}
			main := weights(h, p, r, q)
			if main < 0 {
				continue
			}
			// lower bound per board: no night can cost less than the cheapest main slot of its block
			wMain := w[main]
			boardsToPrice := 0
			for bo := 0; bo < boards; bo++ {
				b := int(hdr[boardOrder+bo])
				at := blockMin + (r*boards+b)*h.boundBlocks + firstBlock
				mins := hdr[at : at+len(blockNights)]
				var bound int64
				sellable := true
				for k, mn := range mins {
					if mn == notSellable {
						sellable = false
						break
					}
					bound += int64(mn) * int64(blockNights[k])
				}
				if !sellable {
					continue
				}
				lower := max(0, bound*wMain*keepBp/BP-minusFixed)
				lowerSelling := selling(h, p, q.Channel, netCents(h, p, lower*int64(units)), units)
				if lowerSelling+vat(h, p, lowerSelling) > bestTotal {
					continue // cannot win, not even with the best offer
				}
				boardsToPrice |= 1 << uint(bo)
			}
			if boardsToPrice == 0 || !restrictionsOk(h, p, r, d0, nights, lead, q.Channel) {
				continue
			}
			nightOffsets(h, p, r, d0, nights, q) // tariff of each night, read once for every board
			nzCount := q.nonZeroCount
			s0 := nz[0]
			w0 := w[s0]
			s1, w1 := 0, int64(0)
			if nzCount > 1 {
				s1, w1 = nz[1], w[nz[1]]
			}
			for bo := 0; bo < boards; bo++ {
				if boardsToPrice&(1<<uint(bo)) == 0 {
					continue
				}
				b := int(hdr[boardOrder+bo])
				if extras && !extrasAvailable(h, q, p, r, b) {
					continue // cannot provide an extra the client asked for
				}
				boardOffset := b * slots
				var accommodation int64
				i := 0
				for ; i < nights; i++ {
					v := offsets[i] + boardOffset
					if hdr[v+main] <= 0 {
						break // not for sale on this night
					}
					var night int64
					switch nzCount {
					case 1:
						night = w0 * int64(hdr[v+s0])
					case 2:
						night = w0*int64(hdr[v+s0]) + w1*int64(hdr[v+s1])
					default:
						for z := 0; z < nzCount; z++ {
							night += w[nz[z]] * int64(hdr[v+nz[z]])
						}
					}
					nightUnits[i] = night
					accommodation += night
				}
				if i < nights {
					continue
				}
				var packageU int64
				if packages {
					packageU = packageUnits(h, q, p, r, b)
				}
				var mask uint64
				soldRoom, soldBoard := r, b
				if offers {
					// offers only if the best they could do might beat the current winner
					lower := max(0, accommodation*keepBp/BP-minusFixed)
					lowerSelling := selling(h, p, q.Channel, netCents(h, p, (lower+packageU)*int64(units)), units)
					if lowerSelling+vat(h, p, lowerSelling) <= bestTotal {
						q.offerRoomsOk = roomsOk
						accommodation = applyOffers(h, q, p, r, b, accommodation, nil)
						mask = q.offerMask
						if q.upgradeRoom >= 0 {
							soldRoom = q.upgradeRoom
						}
						if q.upgradeBoard >= 0 {
							soldBoard = q.upgradeBoard
						}
					}
				}
				net := netCents(h, p, (accommodation+packageU)*int64(units))
				sell := selling(h, p, q.Channel, net, units)
				v := vat(h, p, sell)
				total := sell + v
				key := (p*MaxRoomTypes+r)*8 + b
				if total < bestTotal || (total == bestTotal && key < bestKey) {
					// cheapest wins; ties keep the lower plan, room, board
					bestTotal, bestSelling, bestVat, bestNet, bestOffers, bestKey = total, sell, v, net, mask, key
					bestLine = int(lineOf[soldRoom])
					bestOnRequest = roomsOnRequest>>uint(soldRoom)&1 != 0
					bestSoldRoom, bestSoldBoard = soldRoom, soldBoard
				}
			}
		}
	}
	if bestKey == math.MaxInt32 {
		return
	}
	bestPlan := bestKey / (MaxRoomTypes * 8)
	bestRoom := (bestKey / 8) % MaxRoomTypes
	bestBoard := bestKey % 8
	var flags int8
	if bestOnRequest {
		flags = OnRequest
	}
	if hdr[h.planBase+bestPlan*planStride+plRefundable] != 0 {
		flags |= Refundable
	}
	out.add(Option{
		HotelIndex: int32(hi), HotelID: int32(h.HotelID), Plan: int8(bestPlan),
		Room: int8(bestSoldRoom), Board: int8(bestSoldBoard), PricedRoom: int8(bestRoom), PricedBoard: int8(bestBoard),
		Line: int16(bestLine), Flags: flags,
		Offers: bestOffers, NetCents: bestNet, SellingCents: bestSelling, TaxCents: touristTax(h, q) + bestVat,
	})
}
