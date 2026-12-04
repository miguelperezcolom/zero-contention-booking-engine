package io.mateu.zcbe.core;

/**
 * Availability and pricing search (model v2). Stateless and thread-safe: any number of threads may
 * share one engine, each with its own {@link SearchRequest} and {@link SearchResult}.
 *
 * <p>Hot path contract: one volatile read of the catalog, no locks, no allocation, no boxing, no
 * collections. Cheap discards first, prices last; offers only for candidates that can still win;
 * the tourist tax only for the winner. See docs/design/model-v2.md §13.
 */
public final class SearchEngine {

    private final CatalogRef catalog;

    public SearchEngine(CatalogRef catalog) {
        this.catalog = catalog;
    }

    /**
     * Fills {@code out} with the cheapest option (selling price before taxes) of every available
     * hotel of the destination, in catalog order.
     *
     * @return number of hotels with an option
     */
    public int search(SearchRequest req, SearchResult out) {
        final Catalog cat = catalog.get();              // the only shared read
        out.clear(cat);
        final int lead = req.checkIn - req.bookingDay;
        if (lead < 0) {
            return 0;                                   // arrival in the past
        }
        final Catalog.Chunk chunk = cat.chunk(req.destinationId);
        final HotelSnapshot[] hotels = chunk.hotels;   // the destination's hotels, in catalog order
        final int[] indexes = chunk.indexes;
        for (int k = 0; k < hotels.length; k++) {
            searchHotel(hotels[k], indexes[k], req, lead, out);
        }
        return out.size();
    }

    /** Rooms of {@code roomsFit} that {@code pool} can sell for the stay, memoized in the request for this hotel. */
    private static void poolInventory(HotelSnapshot h, int pool, long roomsFit, SearchRequest req, int d0, int nights,
                                      int units, int stamp) {
        long ok = 0;
        long onRequest = 0;
        final int base = pool * Limits.MAX_ROOM_TYPES;
        for (long left = roomsFit; left != 0; left &= left - 1) {
            int r = Long.numberOfTrailingZeros(left);
            int line = Rules.poolRoomLine(h, pool, r, req, d0, nights, units, (int) Money.BP);
            if (line >= 0) {
                ok |= 1L << r;
                req.poolLine[base + r] = (short) line;
                if (req.lineStatus == Rules.AVAILABLE_ON_REQUEST) {
                    onRequest |= 1L << r;
                }
            }
        }
        req.poolOk[pool] = ok;
        req.poolOnRequest[pool] = onRequest;
        req.poolStamp[pool] = stamp;
    }

    private static void searchHotel(HotelSnapshot h, int hi, SearchRequest req, int lead, SearchResult out) {
        final int nights = req.nights;
        final int d0 = Rules.openDayIndex(h, req.checkIn, nights);
        if (d0 < 0) {
            return;
        }
        Rules.classify(h, req);
        final int units = req.roomsRequested;

        // rooms whose occupancy fits, then the house inventory (pool 0), once for every plan
        long roomsFit = 0;
        for (int r = 0, rooms = h.rooms; r < rooms; r++) {
            if (Rules.occupancyFits(h, r, req.effAdults, req.effChildren, req.effInfants)) {
                roomsFit |= 1L << r;
            }
        }
        if (roomsFit == 0) {
            return;
        }
        int stamp = ++req.hotelStamp;
        if (stamp == 0) {                               // wrapped: forget every memo
            java.util.Arrays.fill(req.poolStamp, 0);
            stamp = ++req.hotelStamp;
        }
        poolInventory(h, 0, roomsFit, req, d0, nights, units, stamp);
        if (req.poolOk[0] == 0 && h.pools == 1) {
            return;
        }
        if (h.offType.length > 0) {
            Rules.prepareOffers(h, req, lead);
        } else {
            req.eligibleCount = 0;
        }
        if (h.pkgPlans.length > 0) {
            Rules.preparePackages(h, req);
        } else if (req.extraCount > 0) {
            return;                                     // extras asked for and none offered
        }
        final boolean extras = req.extraCount > 0;

        // nights of the stay per 28-day block of the price lower bounds
        final int firstBlock = d0 / HotelSnapshotBuilder.BOUND_BLOCK;
        final int lastBlock = (d0 + nights - 1) / HotelSnapshotBuilder.BOUND_BLOCK;
        final int[] blockNights = req.blockNights;
        for (int k = firstBlock; k <= lastBlock; k++) {
            int from = Math.max(d0, k * HotelSnapshotBuilder.BOUND_BLOCK);
            int to = Math.min(d0 + nights, (k + 1) * HotelSnapshotBuilder.BOUND_BLOCK);
            blockNights[k - firstBlock] = to - from;
        }
        final int blockCount = lastBlock - firstBlock + 1;

        final int boards = h.boards;
        final int[] hdr = h.hdr;
        final long[] w = req.weights;
        final int[] nz = req.nonZeroSlots;
        final int[] offsets = req.nightOffsets;
        final long[] nightUnits = req.nightUnits;
        final boolean offers = req.eligibleCount > 0;
        final boolean packages = h.pkgPlans.length > 0;
        final long keepBp = offers ? Money.BP - req.boundBp : Money.BP;
        final long minusFixed = offers ? req.boundFixed : 0;

        long bestSelling = Long.MAX_VALUE;
        long bestTotal = Long.MAX_VALUE;                // selling + VAT: what the client pays, the ranking key
        long bestVat = 0;
        long bestNet = 0;
        long bestOffers = 0;
        int bestLine = -1;
        boolean bestOnRequest = false;
        int bestSoldRoom = -1;
        int bestSoldBoard = -1;
        int bestKey = Integer.MAX_VALUE;            // (plan, room, board): breaks ties as catalog order

        // cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest
        for (int po = 0, plans = h.plans; po < plans; po++) {
            final int p = hdr[h.planOrderBase + po];
            if (!Rules.planSellable(h, p, req)) {
                continue;
            }
            final int planAt = h.planBase + p * HotelSnapshot.PLAN_STRIDE;
            // inventory of the plan's pool: memoized per pool, or for this plan alone if it has a share
            final int pool = hdr[planAt + HotelSnapshot.PL_POOL];
            final int share = hdr[planAt + HotelSnapshot.PL_SHARE];
            final long roomsOk;
            final long roomsOnRequest;
            final short[] lineOf;
            final int lineBase;
            if (share == Money.BP) {
                if (req.poolStamp[pool] != stamp) {
                    poolInventory(h, pool, roomsFit, req, d0, nights, units, stamp);
                }
                roomsOk = req.poolOk[pool];
                roomsOnRequest = req.poolOnRequest[pool];
                lineOf = req.poolLine;
                lineBase = pool * Limits.MAX_ROOM_TYPES;
            } else {
                long ok = 0;
                long onRequest = 0;
                for (long left = roomsFit; left != 0; left &= left - 1) {
                    int r = Long.numberOfTrailingZeros(left);
                    int line = Rules.poolRoomLine(h, pool, r, req, d0, nights, units, share);
                    if (line >= 0) {
                        ok |= 1L << r;
                        req.shareLine[r] = (short) line;
                        if (req.lineStatus == Rules.AVAILABLE_ON_REQUEST) {
                            onRequest |= 1L << r;
                        }
                    }
                }
                roomsOk = ok;
                roomsOnRequest = onRequest;
                lineOf = req.shareLine;
                lineBase = 0;
            }
            if (roomsOk == 0) {
                continue;
            }
            final int slots = hdr[planAt + HotelSnapshot.PL_SLOTS];
            final int roomOrder = hdr[planAt + HotelSnapshot.PL_ROOM_ORDER];
            final int boardOrder = hdr[planAt + HotelSnapshot.PL_BOARD_ORDER];
            final int blockMin = hdr[planAt + HotelSnapshot.PL_BLOCK_MIN];
            for (int ro = 0, rooms = h.rooms; ro < rooms; ro++) {
                final int r = hdr[roomOrder + ro];
                if ((roomsOk & (1L << r)) == 0) {
                    continue;
                }
                final int main = Rules.weights(h, p, r, req);
                if (main < 0) {
                    continue;
                }
                // lower bound per board: no night can cost less than the cheapest main slot of its block
                final long wMain = w[main];
                int boardsToPrice = 0;
                for (int bo = 0; bo < boards; bo++) {
                    final int b = hdr[boardOrder + bo];
                    final int at = blockMin + (r * boards + b) * h.boundBlocks + firstBlock;
                    long bound = 0;
                    boolean sellable = true;
                    for (int k = 0; k < blockCount; k++) {
                        final int min = hdr[at + k];
                        if (min == HotelSnapshotBuilder.NOT_SELLABLE) {
                            sellable = false;
                            break;
                        }
                        bound += (long) min * blockNights[k];
                    }
                    if (!sellable) {
                        continue;
                    }
                    long lower = Math.max(0, bound * wMain * keepBp / Money.BP - minusFixed);
                    long lowerSellingB = Rules.selling(h, p, req.channel, Rules.netCents(h, p, lower * units), units);
                    if (lowerSellingB + Rules.vat(h, p, lowerSellingB) > bestTotal) {
                        continue;                       // cannot win, not even with the best offer
                    }
                    boardsToPrice |= 1 << bo;
                }
                if (boardsToPrice == 0 || !Rules.restrictionsOk(h, p, r, d0, nights, lead, req.channel)) {
                    continue;
                }
                Rules.nightOffsets(h, p, r, d0, nights, req);  // tariff of each night, read once for every board
                final int nzCount = req.nonZeroCount;
                final int s0 = nz[0];
                final long w0 = w[s0];
                final int s1 = nzCount > 1 ? nz[1] : 0;
                final long w1 = nzCount > 1 ? w[s1] : 0;
                for (int bo = 0; bo < boards; bo++) {
                    if ((boardsToPrice & (1 << bo)) == 0) {
                        continue;
                    }
                    final int b = hdr[boardOrder + bo];
                    if (extras && !Rules.extrasAvailable(h, req, p, r, b)) {
                        continue;                       // cannot provide an extra the client asked for
                    }
                    final int boardOffset = b * slots;
                    long accommodation = 0;
                    int i = 0;
                    for (; i < nights; i++) {
                        final int v = offsets[i] + boardOffset;
                        if (hdr[v + main] <= 0) {
                            break;                      // not for sale on this night
                        }
                        long night;
                        if (nzCount == 1) {
                            night = w0 * hdr[v + s0];
                        } else if (nzCount == 2) {
                            night = w0 * hdr[v + s0] + w1 * hdr[v + s1];
                        } else {
                            night = 0;
                            for (int z = 0; z < nzCount; z++) {
                                night += w[nz[z]] * hdr[v + nz[z]];
                            }
                        }
                        nightUnits[i] = night;
                        accommodation += night;
                    }
                    if (i < nights) {
                        continue;
                    }
                    final long packageUnits = packages ? Rules.packageUnits(h, req, p, r, b) : 0;
                    long mask = 0;
                    int soldRoom = r;
                    int soldBoard = b;
                    if (offers) {
                        // offers only if the best they could do might beat the current winner
                        long lower = Math.max(0, accommodation * keepBp / Money.BP - minusFixed);
                        long lowerSelling = Rules.selling(h, p, req.channel, Rules.netCents(h, p, (lower + packageUnits) * units), units);
                        if (lowerSelling + Rules.vat(h, p, lowerSelling) <= bestTotal) {
                            req.offerRoomsOk = roomsOk;
                            accommodation = Rules.applyOffers(h, req, p, r, b, accommodation, false);
                            mask = req.offerMask;
                            if (req.upgradeRoom >= 0) {
                                soldRoom = req.upgradeRoom;
                            }
                            if (req.upgradeBoard >= 0) {
                                soldBoard = req.upgradeBoard;
                            }
                        }
                    }
                    final long net = Rules.netCents(h, p, (accommodation + packageUnits) * units);
                    final long selling = Rules.selling(h, p, req.channel, net, units);
                    final long vat = Rules.vat(h, p, selling);
                    final long total = selling + vat;
                    final int key = (p * Limits.MAX_ROOM_TYPES + r) * 8 + b;
                    if (total < bestTotal || (total == bestTotal && key < bestKey)) {
                        bestTotal = total;          // cheapest wins; ties keep the lower plan, room, board
                        bestSelling = selling;
                        bestVat = vat;
                        bestNet = net;
                        bestOffers = mask;
                        bestKey = key;
                        bestLine = lineOf[lineBase + soldRoom];
                        bestOnRequest = ((roomsOnRequest >>> soldRoom) & 1L) != 0;
                        bestSoldRoom = soldRoom;
                        bestSoldBoard = soldBoard;
                    }
                }
            }
        }
        final int bestPlan = bestKey == Integer.MAX_VALUE ? -1 : bestKey / (Limits.MAX_ROOM_TYPES * 8);
        final int bestRoom = bestPlan < 0 ? -1 : (bestKey / 8) % Limits.MAX_ROOM_TYPES;
        final int bestBoard = bestPlan < 0 ? -1 : bestKey % 8;
        if (bestPlan >= 0) {
            int flags = bestOnRequest ? SearchResult.ON_REQUEST : 0;
            if (hdr[h.planBase + bestPlan * HotelSnapshot.PLAN_STRIDE + HotelSnapshot.PL_REFUNDABLE] != 0) {
                flags |= SearchResult.REFUNDABLE;
            }
            out.add(hi, h.hotelId, bestPlan, bestSoldRoom, bestSoldBoard, bestRoom, bestBoard, bestLine, bestOffers,
                    bestNet, bestSelling,
                    Rules.touristTax(h, req) + bestVat, flags);
        }
    }
}
