package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.OfferType;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.SplittableRandom;

/**
 * Realistic, reproducible synthetic hotels.
 *
 * <p>Every hotel draws from its own {@link SplittableRandom} seeded with {@code mix(seed, hotelId)}:
 * a hotel is identical whether it is generated alone, in another order, or as part of a shard.
 * Doubles shape the data; every stored value is an integer (whole euros, in cents).
 */
public final class SyntheticCatalog {

    /** Room ladder: maxAdults, maxChildren, maxOccupancy, includedAdults, price multiplier x100, max allotment. */
    private static final int[][] ROOMS = {
            {1, 1, 2, 1, 75, 6},     // single
            {2, 2, 3, 2, 100, 20},   // double
            {2, 2, 3, 2, 120, 12},   // superior double
            {3, 1, 3, 2, 125, 6},    // triple
            {4, 3, 5, 2, 145, 8},    // family
            {2, 2, 4, 2, 160, 4},    // junior suite
            {3, 2, 4, 2, 220, 2},    // suite
            {4, 2, 4, 2, 160, 4},    // quadruple
    };

    /** Tuning knob: likelihood of whole-hotel sell-outs at peak demand. */
    static final double FULL_HOTEL = 1.5;

    private SyntheticCatalog() {
    }

    public static Catalog generate(DatasetSpec spec) {
        HotelSnapshot[] hotels = new HotelSnapshot[spec.totalHotels()];
        int id = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            for (int k = 0; k < spec.hotelsPerDestination()[d]; k++, id++) {
                hotels[id] = hotel(spec, id, d);
            }
        }
        return new Catalog(hotels);
    }

    public static HotelSnapshot hotel(DatasetSpec spec, int hotelId, int destinationId) {
        return new Generator(spec, hotelId, destinationId).build();
    }

    static long mix(long seed, long id) {
        long z = seed + id * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static final class Generator {

        private final DatasetSpec spec;
        private final SplittableRandom rnd;
        private final DestinationProfile profile;
        private final HotelSnapshotBuilder b;
        private final int days;
        private final int[] month;
        private final boolean[] weekendNight;
        private final boolean[] saturday;
        private final double[] demand;     // hotel occupancy pressure per day, 0..1
        private final boolean[] hotelFull; // whole hotel sold out (correlated with demand)

        Generator(DatasetSpec spec, int hotelId, int destinationId) {
            this.spec = spec;
            this.rnd = new SplittableRandom(mix(spec.seed(), hotelId));
            this.profile = DestinationProfile.of(destinationId);
            this.days = spec.days();
            this.b = new HotelSnapshotBuilder(hotelId, destinationId, spec.firstDay(), days, spec.rooms(), spec.boards());
            this.month = new int[days];
            this.weekendNight = new boolean[days];
            this.saturday = new boolean[days];
            this.demand = new double[days];
            double popularity = 0.6 + rnd.nextDouble() * 0.5;      // 0.6 .. 1.1
            for (int d = 0; d < days; d++) {
                LocalDate date = LocalDate.ofEpochDay(spec.firstDay() + d);
                DayOfWeek dow = date.getDayOfWeek();
                month[d] = date.getMonthValue() - 1;
                weekendNight[d] = dow == DayOfWeek.FRIDAY || dow == DayOfWeek.SATURDAY;
                saturday[d] = dow == DayOfWeek.SATURDAY;
                double p = profile.pressure(month[d]) * popularity + (rnd.nextDouble() - 0.5) * 0.15;
                demand[d] = Math.max(0, Math.min(1, p));
            }
            this.hotelFull = new boolean[days];
            for (int d = 0; d < days; d++) {
                if (rnd.nextDouble() < Math.pow(demand[d], 4) * FULL_HOTEL / 3) {
                    int end = Math.min(days, d + 1 + rnd.nextInt(5));
                    for (; d < end; d++) {
                        hotelFull[d] = true;
                    }
                }
            }
        }

        HotelSnapshot build() {
            int stars = pickStars();
            double basePerNight = switch (stars) {
                case 2 -> 45;
                case 3 -> 65;
                case 4 -> 95;
                default -> 160;
            } * uniform(0.8, 1.25);
            double[] boardMult = {1.0, uniform(1.10, 1.15), uniform(1.25, 1.35), uniform(1.40, 1.50)};
            boolean noHalf = rnd.nextDouble() < profile.noHalfBoard;
            boolean noFull = noHalf || rnd.nextDouble() < profile.noFullBoard;
            double extraPct = uniform(0.25, 0.40);

            rooms(basePerNight, boardMult, noHalf, noFull, extraPct);
            childBands();
            rules();
            offers();
            return b.build();
        }

        private void rooms(double basePerNight, double[] boardMult, boolean noHalf, boolean noFull, double extraPct) {
            for (int r = 0; r < spec.rooms(); r++) {
                int[] t = ROOMS[r % ROOMS.length];
                b.room(r, t[0], t[1], t[2], t[3]);
                double roomBase = basePerNight * t[4] / 100.0 * uniform(0.95, 1.05);
                for (int board = 0; board < spec.boards(); board++) {
                    boolean offered = !(board == 2 && noHalf) && !(board == 3 && noFull);
                    double mult = boardMult[Math.min(board, boardMult.length - 1)];
                    int start = 0;
                    // contract periods: one price per month and weekday/weekend
                    for (int d = 0; d <= days; d++) {
                        if (d == days || month[d] != month[start] || weekendNight[d] != weekendNight[start]) {
                            int rate = 0;
                            int extra = 0;
                            if (offered) {
                                double night = roomBase * mult * profile.monthly[month[start]]
                                        * (weekendNight[start] ? 1 + profile.weekendUplift : 1);
                                rate = euros(night);
                                extra = euros(night * extraPct);
                            }
                            for (int k = start; k < d; k++) {
                                // ranges may be non contiguous (weekends), so set day by day
                                b.rate(r, board, day(k), day(k + 1), rate);
                                b.extraAdult(r, board, day(k), day(k + 1), extra);
                            }
                            start = d;
                        }
                    }
                }
                allotment(r, t[5]);
            }
        }

        private void allotment(int room, int maxUnits) {
            double scarcity = maxUnits <= 4 ? 1.3 : 1.0;
            int d = 0;
            while (d < days) {
                if (hotelFull[d]) {
                    b.allotment(room, day(d), day(d + 1), 0);
                    d++;
                    continue;
                }
                double soldOut = Math.pow(demand[d], 3) * 0.45 * scarcity;
                if (rnd.nextDouble() < soldOut / 2.5) {
                    int len = 1 + rnd.nextInt(4);
                    int end = Math.min(days, d + len);
                    b.allotment(room, day(d), day(end), 0);
                    d = end;
                } else {
                    int units = 1 + rnd.nextInt(maxUnits);
                    b.allotment(room, day(d), day(d + 1), units);
                    d++;
                }
            }
        }

        private void childBands() {
            double p = rnd.nextDouble();
            if (p < 0.5) {
                b.childBand(0, 1, 0).childBand(2, 11, 5_000);
            } else if (p < 0.8) {
                b.childBand(0, 5, 0).childBand(6, 12, 5_000);
            } else {
                b.childBand(0, 1, 0).childBand(2, 6, 3_000).childBand(7, 13, 6_000);
            }
        }

        private void rules() {
            boolean usesMinStay = rnd.nextDouble() < 0.7;
            int peakMinStay = profile == DestinationProfile.CITY ? 2 : 3 + rnd.nextInt(5);   // 3..7
            boolean strictRelease = rnd.nextDouble() < 0.5;
            int baseRelease = rnd.nextInt(4);                                               // 0..3
            int peakRelease = strictRelease ? 7 + rnd.nextInt(8) : baseRelease;            // 7..14
            boolean ctaSaturdays = rnd.nextDouble() < 0.25;

            for (int r = 0; r < spec.rooms(); r++) {
                for (int d = 0; d < days; d++) {
                    double pressure = profile.pressure(month[d]);
                    int minStay = 1;
                    if (usesMinStay && pressure > 0.7) {
                        minStay = peakMinStay;
                    } else if (usesMinStay && profile == DestinationProfile.CITY && weekendNight[d]) {
                        minStay = 2;
                    }
                    b.minStay(r, day(d), day(d + 1), minStay);
                    b.release(r, day(d), day(d + 1), pressure > 0.7 ? peakRelease : baseRelease);
                    if (ctaSaturdays && saturday[d] && pressure > 0.5) {
                        b.closedToArrival(r, day(d), day(d + 1), true);
                    }
                }
            }
            for (int blocks = rnd.nextInt(4); blocks > 0; blocks--) {                     // ~1-2 % of days
                int start = rnd.nextInt(days);
                b.stopSales(day(start), day(Math.min(days, start + 1 + rnd.nextInt(4))), true);
            }
        }

        private void offers() {
            if (rnd.nextDouble() >= 0.6) {
                return;
            }
            if (rnd.nextDouble() < 0.7) {
                int threshold = new int[]{60, 90, 120}[rnd.nextInt(3)];
                b.offer(OfferType.EARLY_BOOKING, threshold, 500 + 100 * rnd.nextInt(16), window(), Integer.MAX_VALUE);
            }
            if (rnd.nextDouble() < 0.5) {
                int threshold = new int[]{7, 10, 14}[rnd.nextInt(3)];
                b.offer(OfferType.LONG_STAY, threshold, 500 + 100 * rnd.nextInt(11), window(), Integer.MAX_VALUE);
            }
        }

        /** Half the offers only apply from some point of the season onwards. */
        private int window() {
            return rnd.nextDouble() < 0.5 ? Integer.MIN_VALUE : day(rnd.nextInt(days / 2));
        }

        private int pickStars() {
            double p = rnd.nextDouble();
            return p < 0.15 ? 2 : p < 0.55 ? 3 : p < 0.90 ? 4 : 5;
        }

        private double uniform(double lo, double hi) {
            return lo + rnd.nextDouble() * (hi - lo);
        }

        private int day(int index) {
            return spec.firstDay() + index;
        }

        private static int euros(double amount) {
            return (int) Math.min(Limits.MAX_PRICE_CENTS, Math.max(1, Math.round(amount)) * 100L);
        }
    }
}
