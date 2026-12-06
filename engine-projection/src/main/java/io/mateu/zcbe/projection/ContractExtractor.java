package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.IntToLongFunction;

/**
 * The inverse of {@link HotelProjector}: compresses a snapshot's per-day data into periods (runs of
 * equal values), grouping with {@code "*"} when every room (and then every plan) shares the same
 * runs. Used to seed the write model from synthetic data; {@code project(extract(s))} reproduces
 * {@code s} exactly.
 */
public final class ContractExtractor {

    private ContractExtractor() {
    }

    /** Names of the hotel, its rooms and its plans, which the read model does not keep. */
    public record Names(String hotel, int stars, String[] roomCodes, String[] roomNames, String[] planCodes, String[] planNames) {
    }

    public static HotelContract extract(HotelSnapshot s, Names names) {
        return new Extraction(s, names).run();
    }

    /** A run of equal values over days {@code [from, to)} (day indexes). */
    private record Run(int from, int to, long value) {
    }

    private static final class Extraction {
        final HotelSnapshot s;
        final Names n;
        final int days;

        Extraction(HotelSnapshot s, Names n) {
            this.s = s;
            this.n = n;
            this.days = s.days();
        }

        HotelContract run() {
            List<HotelContract.AgeBand> bands = new ArrayList<>();
            for (int i = 0; i < s.childBands(); i++) {
                bands.add(new HotelContract.AgeBand(s.childBandFromAge(i), s.childBandToAge(i)));
            }
            List<HotelContract.RoomType> rooms = new ArrayList<>();
            for (int r = 0; r < s.rooms(); r++) {
                rooms.add(new HotelContract.RoomType(n.roomCodes()[r], n.roomNames()[r], s.minAdults(r), s.maxAdults(r),
                        s.maxChildren(r), s.maxInfants(r), s.minOccupancy(r), s.maxOccupancy(r), s.includedAdults(r),
                        s.allowedOccupancy(r)));
            }
            List<HotelContract.RatePlan> plans = new ArrayList<>();
            List<HotelContract.PlanMarkup> markups = new ArrayList<>();
            List<HotelContract.CancellationTier> cancellation = new ArrayList<>();
            for (int p = 0; p < s.plans(); p++) {
                plans.add(plan(p, bands.size()));
                markups(p, markups);
                for (int t = 0; t < s.cancellationTiers(p); t++) {
                    HotelSnapshotBuilder.CancellationTier tier = s.cancellationTier(p, t);
                    cancellation.add(new HotelContract.CancellationTier(n.planCodes()[p], tier.from(), tier.days(),
                            tier.from() == io.mateu.zcbe.core.DeadlineFrom.ABSOLUTE ? LocalDate.ofEpochDay(tier.date()) : null,
                            tier.basis(), tier.value()));
                }
            }
            return new HotelContract(s.hotelId(), s.destinationId(), n.hotel(), n.stars(), s.currency(), s.infantMaxAge(),
                    bands, rooms, plans, markups, cancellation, prices(), allotments(), inventoryModes(), stopSales(),
                    roomStopSales(), restrictions(), packages(), offers(),
                    s.touristTaxCents() == 0 ? null
                            : new HotelContract.TouristTax(s.touristTaxCents(), s.touristTaxMinAge(), s.touristTaxMaxNights()));
        }

        // ------------------------------------------------------------ plans

        private HotelContract.RatePlan plan(int p, int bandCount) {
            int[] childPct = new int[bandCount];
            int[][] childFactors = new int[bandCount][2];
            for (int band = 0; band < bandCount; band++) {
                childPct[band] = s.childPct(p, band);
                childFactors[band][0] = s.childFactor(p, band, 0);
                childFactors[band][1] = s.childFactor(p, band, 1);
            }
            int[] adultFactors = new int[5];
            for (int pos = 0; pos < 5; pos++) {
                adultFactors[pos] = s.adultFactor(p, pos);
            }
            int sellFrom = s.planSellFrom(p);
            int sellTo = s.planSellTo(p);
            return new HotelContract.RatePlan(n.planCodes()[p], n.planNames()[p], s.pricingMode(p), s.commercialModel(p),
                    numbers(s.planChannels(p)), numbers(s.planMarkets(p, 0)),
                    sellFrom == HotelSnapshotBuilder.OPEN_START ? null : LocalDate.ofEpochDay(sellFrom),
                    sellTo == HotelSnapshotBuilder.OPEN_END ? null : LocalDate.ofEpochDay(sellTo - 1L),
                    s.commissionBp(p), childPct, s.infantPct(p),
                    s.pricingMode(p) == PricingMode.PER_PERSON ? adultFactors : null,
                    s.pricingMode(p) == PricingMode.PER_PERSON ? childFactors : null,
                    s.infantFactor(p));
        }

        private void markups(int p, List<HotelContract.PlanMarkup> out) {
            boolean uniform = true;
            for (int c = 1; c < Limits.MAX_CHANNELS; c++) {
                uniform &= s.markupBp(p, c) == s.markupBp(p, 0) && s.markupFixedCents(p, c) == s.markupFixedCents(p, 0);
            }
            if (uniform) {
                if (s.markupBp(p, 0) != 0 || s.markupFixedCents(p, 0) != 0) {
                    out.add(new HotelContract.PlanMarkup(n.planCodes()[p], HotelContract.ALL, s.markupBp(p, 0), s.markupFixedCents(p, 0)));
                }
                return;
            }
            for (int c = 0; c < Limits.MAX_CHANNELS; c++) {
                if (s.markupBp(p, c) != 0 || s.markupFixedCents(p, c) != 0) {
                    out.add(new HotelContract.PlanMarkup(n.planCodes()[p], String.valueOf(c), s.markupBp(p, c), s.markupFixedCents(p, c)));
                }
            }
        }

        // ------------------------------------------------------------ prices

        private List<HotelContract.PricePeriod> prices() {
            List<HotelContract.PricePeriod> out = new ArrayList<>();
            Board[] boards = Board.values();
            for (int p = 0; p < s.plans(); p++) {
                int slots = s.slots(p);
                for (int r = 0; r < s.rooms(); r++) {
                    for (int b = 0; b < s.boards(); b++) {
                        int start = 0;
                        int[] current = slots(p, r, b, 0, slots);
                        for (int d = 1; d <= days; d++) {
                            int[] next = d < days ? slots(p, r, b, d, slots) : null;
                            if (next != null && Arrays.equals(next, current)) {
                                continue;
                            }
                            if (!allZero(current)) {
                                out.add(new HotelContract.PricePeriod(n.planCodes()[p], n.roomCodes()[r], boards[b].name(),
                                        date(start), date(d - 1), current));
                            }
                            start = d;
                            current = next;
                        }
                    }
                }
            }
            return out;
        }

        private int[] slots(int p, int r, int b, int d, int slots) {
            int[] v = new int[slots];
            for (int k = 0; k < slots; k++) {
                v[k] = s.price(p, r, b, d, k);
            }
            return v;
        }

        private static boolean allZero(int[] v) {
            for (int x : v) {
                if (x != 0) {
                    return false;
                }
            }
            return true;
        }

        // ------------------------------------------------------------ inventory

        private List<HotelContract.AllotmentPeriod> allotments() {
            List<HotelContract.AllotmentPeriod> out = new ArrayList<>();
            for (int r = 0; r < s.rooms(); r++) {
                final int room = r;
                for (Run run : runs(d -> s.allotment(room, d))) {
                    out.add(new HotelContract.AllotmentPeriod(n.roomCodes()[r], date(run.from()), date(run.to() - 1), (int) run.value()));
                }
            }
            return out;
        }

        private List<HotelContract.InventoryModePeriod> inventoryModes() {
            List<HotelContract.InventoryModePeriod> out = new ArrayList<>();
            for (int r = 0; r < s.rooms(); r++) {
                final int room = r;
                for (Run run : runs(d -> s.inventoryMode(room, d).ordinal())) {
                    out.add(new HotelContract.InventoryModePeriod(n.roomCodes()[r], date(run.from()), date(run.to() - 1),
                            InventoryMode.values()[(int) run.value()]));
                }
            }
            return out;
        }

        private List<HotelContract.Dates> stopSales() {
            List<HotelContract.Dates> out = new ArrayList<>();
            for (Run run : runs(d -> s.stopSales(d) ? 1 : 0)) {
                out.add(new HotelContract.Dates(date(run.from()), date(run.to() - 1)));
            }
            return out;
        }

        private List<HotelContract.RoomDates> roomStopSales() {
            List<HotelContract.RoomDates> out = new ArrayList<>();
            for (int r = 0; r < s.rooms(); r++) {
                final int room = r;
                for (Run run : runs(d -> s.roomStopSales(room, d) ? 1 : 0)) {
                    out.add(new HotelContract.RoomDates(n.roomCodes()[r], date(run.from()), date(run.to() - 1)));
                }
            }
            return out;
        }

        // ------------------------------------------------------------ restrictions

        private List<HotelContract.RestrictionPeriod> restrictions() {
            List<HotelContract.RestrictionPeriod> out = new ArrayList<>();
            for (RestrictionKind kind : RestrictionKind.values()) {
                // runs per plan and room, then grouped: same runs in every room -> "*", same in every plan -> "*"
                List<List<List<Run>>> byPlan = new ArrayList<>();
                for (int p = 0; p < s.plans(); p++) {
                    List<List<Run>> byRoom = new ArrayList<>();
                    for (int r = 0; r < s.rooms(); r++) {
                        final int plan = p;
                        final int room = r;
                        byRoom.add(runs(d -> restriction(kind, plan, room, d)));
                    }
                    byPlan.add(byRoom);
                }
                boolean roomsUniform = true;
                for (List<List<Run>> byRoom : byPlan) {
                    roomsUniform &= allEqual(byRoom);
                }
                boolean plansUniform = roomsUniform && allEqual(byPlan.stream().map(l -> l.get(0)).toList());
                if (plansUniform) {
                    emit(out, kind, HotelContract.ALL, HotelContract.ALL, byPlan.get(0).get(0));
                    continue;
                }
                for (int p = 0; p < s.plans(); p++) {
                    if (allEqual(byPlan.get(p))) {
                        emit(out, kind, n.planCodes()[p], HotelContract.ALL, byPlan.get(p).get(0));
                    } else {
                        for (int r = 0; r < s.rooms(); r++) {
                            emit(out, kind, n.planCodes()[p], n.roomCodes()[r], byPlan.get(p).get(r));
                        }
                    }
                }
            }
            return out;
        }

        private long restriction(RestrictionKind kind, int p, int r, int d) {
            return switch (kind) {
                case CLOSED -> s.closed(p, r, d) ? 1 : 0;
                case CLOSED_TO_ARRIVAL -> s.closedToArrival(p, r, d) ? 1 : 0;
                case CLOSED_TO_DEPARTURE -> s.closedToDeparture(p, r, d) ? 1 : 0;
                case CLOSED_CHANNELS -> s.closedChannels(p, r, d);
                case MIN_LOS_ARRIVAL -> s.minLosArrival(p, r, d);
                case MAX_LOS_ARRIVAL -> s.maxLosArrival(p, r, d);
                case LOS_NOT_AVAILABLE -> s.losNotAvailable(p, r, d);
                case MIN_STAY_THROUGH -> s.minStayThrough(p, r, d);
                case MAX_STAY_THROUGH -> s.maxStayThrough(p, r, d);
                case MIN_ADVANCE -> s.minAdvance(p, r, d);
                case MAX_ADVANCE -> s.maxAdvance(p, r, d);
            };
        }

        private void emit(List<HotelContract.RestrictionPeriod> out, RestrictionKind kind, String plan, String room, List<Run> runs) {
            for (Run run : runs) {
                out.add(new HotelContract.RestrictionPeriod(plan, room, date(run.from()), date(run.to() - 1), kind, run.value()));
            }
        }

        private static <T> boolean allEqual(List<T> lists) {
            for (T l : lists) {
                if (!Objects.equals(l, lists.get(0))) {
                    return false;
                }
            }
            return true;
        }

        // ------------------------------------------------------------ packages and offers

        private List<HotelContract.Package> packages() {
            List<HotelContract.Package> out = new ArrayList<>();
            for (int i = 0; i < s.packages(); i++) {
                HotelSnapshotBuilder.PackageDef k = s.packageDef(i);
                out.add(new HotelContract.Package(codes(k.plans(), n.planCodes()), codes(k.rooms(), n.roomCodes()),
                        boards(k.boards()), from(k.from()), toInclusive(k.to()), k.rhythm(),
                        k.rhythm() == PostingRhythm.WEEKDAYS ? k.weekdays() : 0x7F,
                        k.perRoom(), k.perAdult(), k.perChild(), k.flat()));
            }
            return out;
        }

        private List<HotelContract.Offer> offers() {
            List<HotelContract.Offer> out = new ArrayList<>();
            for (int i = 0; i < s.offers(); i++) {
                HotelSnapshotBuilder.OfferDef o = s.offerDef(i);
                out.add(new HotelContract.Offer(o.type(), o.effect(), o.value(), o.stayNights(), o.payNights(), o.combinable(),
                        o.priority(), codes(o.plans(), n.planCodes()), codes(o.rooms(), n.roomCodes()), boards(o.boards()),
                        numbers(o.channels()), from(o.bookFrom()), toInclusive(o.bookTo()), from(o.travelFrom()),
                        toInclusive(o.travelTo()), o.minNights(), o.maxNights(), o.minAdvance(), o.maxAdvance()));
            }
            return out;
        }

        // ------------------------------------------------------------ helpers

        private List<Run> runs(IntToLongFunction valueOfDay) {
            List<Run> out = new ArrayList<>();
            int start = 0;
            long current = valueOfDay.applyAsLong(0);
            for (int d = 1; d <= days; d++) {
                long next = d < days ? valueOfDay.applyAsLong(d) : Long.MIN_VALUE;
                if (d < days && next == current) {
                    continue;
                }
                if (current != 0) {
                    out.add(new Run(start, d, current));
                }
                start = d;
                current = next;
            }
            return out;
        }

        private LocalDate date(int day) {
            return LocalDate.ofEpochDay(s.firstDay() + (long) day);
        }

        private static LocalDate from(int epochDay) {
            return epochDay == HotelSnapshotBuilder.OPEN_START ? null : LocalDate.ofEpochDay(epochDay);
        }

        private static LocalDate toInclusive(int epochDayExclusive) {
            return epochDayExclusive == HotelSnapshotBuilder.OPEN_END ? null : LocalDate.ofEpochDay(epochDayExclusive - 1L);
        }

        private static String codes(long mask, String[] codes) {
            if (mask == -1L) {
                return HotelContract.ALL;
            }
            List<String> out = new ArrayList<>();
            for (int i = 0; i < codes.length; i++) {
                if ((mask & (1L << i)) != 0) {
                    out.add(codes[i]);
                }
            }
            return String.join(",", out);
        }

        private static String boards(int mask) {
            if ((mask & 0xFF) == 0xFF) {
                return HotelContract.ALL;
            }
            List<String> out = new ArrayList<>();
            for (Board b : Board.values()) {
                if ((mask & (1 << b.ordinal())) != 0) {
                    out.add(b.name());
                }
            }
            return String.join(",", out);
        }

        static String numbers(long mask) {
            if (mask == -1L) {
                return HotelContract.ALL;
            }
            List<String> out = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                if ((mask & (1L << i)) != 0) {
                    out.add(String.valueOf(i));
                }
            }
            return String.join(",", out);
        }
    }
}
