package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.projection.HotelContract.RestrictionPeriod;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Projects the write model into the read model: periods become per-day arrays in the builder,
 * which then dictionary-encodes them. Periods are clipped to the horizon
 * {@code [firstDay, firstDay + days)}.
 */
public final class HotelProjector {

    private HotelProjector() {
    }

    public static HotelSnapshot project(HotelContract c, int firstDay, int days) {
        return new Projection(c, firstDay, days).run();
    }

    static final class Projection {
        final HotelContract c;
        final int first;
        final int end;
        final HotelSnapshotBuilder b;
        final List<String> roomCodes = new ArrayList<>();
        final List<String> planCodes = new ArrayList<>();
        int from;
        int to;

        Projection(HotelContract c, int firstDay, int days) {
            this.c = c;
            this.first = firstDay;
            this.end = firstDay + days;
            this.b = new HotelSnapshotBuilder(c.hotelId(), c.destinationId(), firstDay, days, c.rooms().size(),
                    Board.values().length, c.plans().size());
            c.rooms().forEach(r -> roomCodes.add(r.code()));
            c.plans().forEach(p -> planCodes.add(p.code()));
        }

        HotelSnapshot run() {
            b.currency(c.currency()).infants(c.infantMaxAge());
            c.childBands().forEach(band -> b.childBand(band.fromAge(), band.toAge()));
            for (int r = 0; r < c.rooms().size(); r++) {
                HotelContract.RoomType t = c.rooms().get(r);
                b.room(r, t.minAdults(), t.maxAdults(), t.maxChildren(), t.maxInfants(), t.minOccupancy(), t.maxOccupancy(),
                        t.includedAdults());
                b.allowedOccupancies(r, t.allowedOccupancies());
            }
            for (int p = 0; p < c.plans().size(); p++) {
                plan(p, c.plans().get(p));
            }
            for (HotelContract.PlanMarkup m : c.markups()) {
                b.markup(plan(m.plan()), HotelContract.ALL.equals(m.channel()) ? HotelSnapshotBuilder.ALL : Integer.parseInt(m.channel()),
                        m.bp(), m.fixedCents());
            }
            for (int p = 0; p < c.plans().size(); p++) {
                String code = c.plans().get(p).code();
                List<HotelSnapshotBuilder.CancellationTier> tiers = new ArrayList<>();
                for (HotelContract.CancellationTier t : c.cancellation()) {
                    if (t.plan().equals(code)) {
                        tiers.add(new HotelSnapshotBuilder.CancellationTier(t.from(), t.days(),
                                t.date() == null ? 0 : (int) t.date().toEpochDay(), t.basis(), t.value()));
                    }
                }
                for (ContractV3.Penalty t : c.v3().penalties()) {
                    if (t.plan().equals(code)) {
                        tiers.add(new HotelSnapshotBuilder.CancellationTier(t.from(), t.days(),
                                t.date() == null ? 0 : (int) t.date().toEpochDay(), t.basis(), t.value())
                                .type(t.type()).paymentMethods(numberMask(t.paymentMethods())));
                    }
                }
                b.cancellation(p, tiers.toArray(new HotelSnapshotBuilder.CancellationTier[0]));
            }
            for (HotelContract.PricePeriod pp : c.prices()) {
                if (clip(pp.from(), pp.to())) {
                    for (int board : boards(pp.board())) {
                        b.price(plan(pp.plan()), room(pp.room()), board, from, to, pp.slots());
                    }
                }
            }
            for (HotelContract.AllotmentPeriod a : c.allotments()) {
                if (clip(a.from(), a.to())) {
                    b.allotment(room(a.room()), from, to, a.units());
                }
            }
            for (HotelContract.InventoryModePeriod m : c.inventoryModes()) {
                if (clip(m.from(), m.to())) {
                    b.inventoryMode(room(m.room()), from, to, m.mode());
                }
            }
            for (HotelContract.Dates d : c.stopSales()) {
                if (clip(d.from(), d.to())) {
                    b.stopSales(from, to, true);
                }
            }
            for (HotelContract.RoomDates d : c.roomStopSales()) {
                if (clip(d.from(), d.to())) {
                    b.roomStopSales(room(d.room()), from, to, true);
                }
            }
            for (RestrictionPeriod r : c.restrictions()) {
                if (clip(r.from(), r.to())) {
                    restriction(r);
                }
            }
            for (HotelContract.Package k : c.packages()) {
                HotelSnapshotBuilder.PackageDef def = new HotelSnapshotBuilder.PackageDef()
                        .plans(planMask(k.plans())).rooms(roomMask(k.rooms())).boards(boardMask(k.boards()))
                        .nights(start(k.from()), endExclusive(k.to()))
                        .rhythm(k.rhythm())
                        .perRoom(k.perRoom()).perAdult(k.perAdult()).perChild(k.perChild()).flat(k.flat());
                if (k.rhythm() == PostingRhythm.WEEKDAYS) {
                    def.weekdays(k.weekdays());
                }
                b.add(def);
            }
            for (HotelContract.Offer o : c.offers()) {
                b.add(new HotelSnapshotBuilder.OfferDef(o.type(), o.effect(), o.value())
                        .stayPay(o.stayNights(), o.payNights())
                        .combinable(o.combinable()).priority(o.priority())
                        .plans(planMask(o.plans())).rooms(roomMask(o.rooms())).boards(boardMask(o.boards()))
                        .channels(numberMask(o.channels()))
                        .bookingWindow(start(o.bookFrom()), endExclusive(o.bookTo()))
                        .travelWindow(start(o.travelFrom()), endExclusive(o.travelTo()))
                        .minNights(o.minNights()).maxNights(o.maxNights())
                        .minAdvance(o.minAdvance()).maxAdvance(o.maxAdvance()));
            }
            if (c.touristTax() != null) {
                b.touristTax(c.touristTax().cents(), c.touristTax().minAge(), c.touristTax().maxNights());
            }
            new ProjectorV3(this).run();
            return b.build();
        }

        private void plan(int p, HotelContract.RatePlan rp) {
            b.plan(p, rp.mode(), rp.commercial())
                    .channels(p, numberMask(rp.channels()), numberMask(rp.markets()));
            if (rp.sellFrom() != null || rp.sellTo() != null) {
                b.sellWindow(p, start(rp.sellFrom()), endExclusive(rp.sellTo()));
            }
            b.commission(p, rp.commissionBp());
            for (int band = 0; band < rp.childPct().length; band++) {
                b.childPct(p, band, rp.childPct()[band]);
            }
            b.infantPct(p, rp.infantPct());
            if (rp.adultFactors() != null) {
                for (int pos = 0; pos < rp.adultFactors().length; pos++) {
                    b.adultFactor(p, pos, rp.adultFactors()[pos]);
                }
            }
            if (rp.childFactors() != null) {
                for (int band = 0; band < rp.childFactors().length; band++) {
                    b.childFactor(p, band, 0, rp.childFactors()[band][0]).childFactor(p, band, 1, rp.childFactors()[band][1]);
                }
            }
            b.infantFactor(p, rp.infantFactor());
        }

        void restriction(RestrictionPeriod r) {
            int p = plan(r.plan());
            int room = room(r.room());
            int v = (int) r.value();
            switch (r.kind()) {
                case CLOSED -> b.closed(p, room, from, to, v != 0);
                case CLOSED_TO_ARRIVAL -> b.closedToArrival(p, room, from, to, v != 0);
                case CLOSED_TO_DEPARTURE -> b.closedToDeparture(p, room, from, to, v != 0);
                case CLOSED_CHANNELS -> b.closedChannels(p, room, from, to, r.value());
                case MIN_LOS_ARRIVAL -> b.minLosArrival(p, room, from, to, v);
                case MAX_LOS_ARRIVAL -> b.maxLosArrival(p, room, from, to, v);
                case LOS_NOT_AVAILABLE -> b.losNotAvailable(p, room, from, to, v);
                case MIN_STAY_THROUGH -> b.minStayThrough(p, room, from, to, v);
                case MAX_STAY_THROUGH -> b.maxStayThrough(p, room, from, to, v);
                case MIN_ADVANCE -> b.minAdvance(p, room, from, to, v);
                case MAX_ADVANCE -> b.maxAdvance(p, room, from, to, v);
            }
        }

        boolean clip(LocalDate fromInclusive, LocalDate toInclusive) {
            from = Math.max(first, fromInclusive == null ? first : (int) fromInclusive.toEpochDay());
            to = Math.min(end, toInclusive == null ? end : (int) toInclusive.toEpochDay() + 1);
            return from < to;
        }

        int plan(String code) {
            if (code == null || HotelContract.ALL.equals(code)) {
                return HotelSnapshotBuilder.ALL;
            }
            int p = planCodes.indexOf(code);
            if (p < 0) {
                throw new IllegalArgumentException("unknown rate plan " + code);
            }
            return p;
        }

        int room(String code) {
            if (code == null || HotelContract.ALL.equals(code)) {
                return HotelSnapshotBuilder.ALL;
            }
            int r = roomCodes.indexOf(code);
            if (r < 0) {
                throw new IllegalArgumentException("unknown room type " + code);
            }
            return r;
        }

        int[] boards(String code) {
            if (code == null || HotelContract.ALL.equals(code)) {
                int[] all = new int[Board.values().length];
                for (int i = 0; i < all.length; i++) {
                    all[i] = i;
                }
                return all;
            }
            return new int[]{Board.valueOf(code).ordinal()};
        }

        long planMask(String list) {
            return mask(list, this::plan);
        }

        long roomMask(String list) {
            return mask(list, this::room);
        }

        int boardMask(String list) {
            return (int) mask(list, code -> Board.valueOf(code).ordinal());
        }

        static long numberMask(String list) {
            return mask(list, Integer::parseInt);
        }

        private static long mask(String list, java.util.function.ToIntFunction<String> index) {
            if (list == null || list.isBlank() || HotelContract.ALL.equals(list.trim())) {
                return -1L;
            }
            long m = 0;
            for (String s : list.split(",")) {
                m |= 1L << index.applyAsInt(s.trim());
            }
            return m;
        }

        int boardIndex(String code) {
            return Board.valueOf(code).ordinal();
        }

        int start(LocalDate d) {
            return d == null ? HotelSnapshotBuilder.OPEN_START : (int) d.toEpochDay();
        }

        int endExclusive(LocalDate d) {
            return d == null ? HotelSnapshotBuilder.OPEN_END : (int) d.toEpochDay() + 1;
        }
    }
}
