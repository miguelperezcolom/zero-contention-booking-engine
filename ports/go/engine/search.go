package engine

import "math"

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

// Search fills out with the cheapest option (selling price before taxes) of every available hotel
// of the destination, in catalog order. Returns the number of hotels with an option.
func (e *Engine) Search(q *Request, out *Result) int {
	cat := e.catalog.Load() // the only shared read
	out.Catalog = cat
	out.Options = out.Options[:0]
	lead := q.CheckIn - q.BookingDay
	if lead < 0 {
		return 0 // arrival in the past
	}
	hotels := cat.hotels
	for _, hi := range cat.hotelsOf(q.DestinationID) {
		searchHotel(hotels[hi], int(hi), q, lead, out)
	}
	return len(out.Options)
}

func searchHotel(h *Snapshot, hi int, q *Request, lead int, out *Result) {
	nights := q.Nights
	d0 := openDayIndex(h, q.CheckIn, nights)
	if d0 < 0 {
		return
	}
	classify(h, q)
	units := q.Rooms

	// rooms: occupancy and shared inventory, once for every plan
	var roomsOk, roomsOnRequest uint64
	for r := 0; r < h.Rooms; r++ {
		if !occupancyFits(h, r, q.effAdults, q.effChildren, q.effInfants) {
			continue
		}
		status := inventory(h, r, d0, nights, units)
		if status == unavailable {
			continue
		}
		roomsOk |= 1 << uint(r)
		if status == availableOnRequest {
			roomsOnRequest |= 1 << uint(r)
		}
	}
	if roomsOk == 0 {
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
	}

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

	bestSelling := int64(math.MaxInt64)
	var bestNet int64
	var bestOffers uint64
	bestKey := math.MaxInt32 // (plan, room, board): breaks ties as catalog order

	// cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest
	for po := 0; po < h.Plans; po++ {
		p := int(hdr[h.planOrderBase+po])
		if !planSellable(h, p, q) {
			continue
		}
		plan := hdr[h.planBase+p*planStride : h.planBase+p*planStride+planStride]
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
				for k, m := range mins {
					if m == notSellable {
						sellable = false
						break
					}
					bound += int64(m) * int64(blockNights[k])
				}
				if !sellable {
					continue
				}
				lower := max(0, bound*wMain*keepBp/BP-minusFixed)
				if selling(h, p, q.Channel, toCents(lower*int64(units)), units) > bestSelling {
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
				if offers {
					// offers only if the best they could do might beat the current winner
					lower := max(0, accommodation*keepBp/BP-minusFixed)
					if selling(h, p, q.Channel, toCents((lower+packageU)*int64(units)), units) <= bestSelling {
						accommodation = applyOffers(h, q, p, r, b, accommodation)
						mask = q.offerMask
					}
				}
				net := toCents((accommodation + packageU) * int64(units))
				sell := selling(h, p, q.Channel, net, units)
				key := (p*MaxRoomTypes+r)*8 + b
				if sell < bestSelling || (sell == bestSelling && key < bestKey) {
					bestSelling, bestNet, bestOffers, bestKey = sell, net, mask, key // ties keep the lower plan, room, board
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
	if roomsOnRequest>>uint(bestRoom)&1 != 0 {
		flags = OnRequest
	}
	if hdr[h.planBase+bestPlan*planStride+plRefundable] != 0 {
		flags |= Refundable
	}
	out.add(Option{
		HotelIndex: int32(hi), HotelID: int32(h.HotelID),
		Plan: int8(bestPlan), Room: int8(bestRoom), Board: int8(bestBoard), Flags: flags,
		Offers: bestOffers, NetCents: bestNet, SellingCents: bestSelling, TaxCents: touristTax(h, q),
	})
}
