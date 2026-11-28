package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.HotelSnapshotBuilder.CancellationTier;
import io.mateu.zcbe.core.HotelSnapshotBuilder.OfferDef;
import io.mateu.zcbe.core.HotelSnapshotBuilder.PackageDef;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.SplittableRandom;

/**
 * Realistic, reproducible synthetic hotels (model v2, docs/design/model-v2.md).
 *
 * <p>Every hotel draws from its own {@link SplittableRandom} seeded with {@code mix(seed, hotelId)}:
 * a hotel is identical whether it is generated alone, in another order, or as part of a shard.
 * Doubles shape the data; every stored value is an integer (whole euros, in cents).
 *
 * <p>Per hotel: 2 to 4 rate plans (flexible, non-refundable, wholesale net with markup, domestic
 * market), one pricing mode (per room 50 %, per person 30 %, occupancy table 20 %), restrictions
 * per plan, shared inventory with free sale / on request, packages, offers, tourist tax and
 * cancellation policies.
 */
public final class SyntheticCatalog {

    /** Sales channels and markets used by the generated rate plans. */
    public static final int CHANNEL_WEB = 0;
    public static final int CHANNEL_MOBILE = 1;
    public static final int CHANNEL_OTA = 2;
    public static final int CHANNEL_B2B = 3;
    public static final int MARKET_INTERNATIONAL = 0;
    public static final int MARKET_DOMESTIC = 1;

    /** Plan kinds, in the order they are numbered within a hotel. */
    public static final String[] PLAN_NAMES = {"Flexible", "No reembolsable", "Mayorista", "Residentes"};

    /**
     * Room ladder: minAdults, maxAdults, maxChildren, maxInfants, minOccupancy, maxOccupancy,
     * includedAdults, price multiplier x100, max allotment.
     */
    private static final int[][] ROOMS = {
            {1, 1, 1, 1, 1, 2, 1, 75, 6},     // single
            {1, 2, 2, 1, 1, 3, 2, 100, 20},   // double
            {1, 2, 2, 1, 1, 3, 2, 120, 12},   // superior double
            {1, 3, 1, 1, 2, 3, 2, 125, 6},    // triple
            {2, 4, 3, 2, 3, 5, 2, 145, 8},    // family
            {1, 2, 2, 1, 1, 4, 2, 160, 4},    // junior suite
            {1, 3, 2, 1, 1, 4, 2, 220, 2},    // suite
            {2, 4, 2, 1, 3, 4, 2, 160, 4},    // quadruple
    };

    /** Code and display name of each room of the ladder, same order as the generated rooms. */
    public static final String[][] ROOM_NAMES = {
            {"SGL", "Individual"},
            {"DBL", "Doble"},
            {"DBS", "Doble superior"},
            {"TPL", "Triple"},
            {"FAM", "Familiar"},
            {"JSU", "Junior suite"},
            {"SUI", "Suite"},
            {"QUA", "Cuádruple"},
    };

    /** Tuning knob: likelihood of whole-hotel sell-outs at peak demand. */
    static final double FULL_HOTEL = 1.5;

    private SyntheticCatalog() {
    }

    public static Catalog generate(DatasetSpec spec) {
        HotelSnapshot[] hotels = new HotelSnapshot[spec.totalHotels()];
        int id = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            for (int k = 0, n = spec.hotelsIn(d); k < n; k++, id++) {
                hotels[id] = hotel(spec, id, d);
            }
        }
        return new Catalog(hotels);
    }

    public static HotelSnapshot hotel(DatasetSpec spec, int hotelId, int destinationId) {
        return new Generator(spec, hotelId, destinationId).build();
    }

    /** Category (2..5 stars) the generator drew for a hotel; it also shaped its prices. */
    public static int stars(DatasetSpec spec, int hotelId, int destinationId) {
        Generator g = new Generator(spec, hotelId, destinationId);
        g.build();
        return g.stars;
    }

    /** Kind of each plan of a hotel (index into {@link #PLAN_NAMES}). */
    public static int[] planKinds(DatasetSpec spec, int hotelId, int destinationId) {
        Generator g = new Generator(spec, hotelId, destinationId);
        g.build();
        return g.planKinds.clone();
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
        private final int hotelId;
        private final int destinationId;
        private final int days;
        private final int[] month;
        private final boolean[] weekendNight;
        private final DayOfWeek[] dow;
        private final double[] demand;     // hotel occupancy pressure per day, 0..1
        private final boolean[] hotelFull; // whole hotel sold out (correlated with demand)
        int stars;
        int[] planKinds;

        Generator(DatasetSpec spec, int hotelId, int destinationId) {
            this.spec = spec;
            this.rnd = new SplittableRandom(mix(spec.seed(), hotelId));
            this.profile = DestinationProfile.of(destinationId);
            this.hotelId = hotelId;
            this.destinationId = destinationId;
            this.days = spec.days();
            this.month = new int[days];
            this.weekendNight = new boolean[days];
            this.dow = new DayOfWeek[days];
            this.demand = new double[days];
            double popularity = 0.6 + rnd.nextDouble() * 0.5;      // 0.6 .. 1.1
            for (int d = 0; d < days; d++) {
                LocalDate date = LocalDate.ofEpochDay(spec.firstDay() + d);
                dow[d] = date.getDayOfWeek();
                month[d] = date.getMonthValue() - 1;
                weekendNight[d] = dow[d] == DayOfWeek.FRIDAY || dow[d] == DayOfWeek.SATURDAY;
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
            stars = pickStars();
            double basePerNight = (stars == 2 ? 45 : stars == 3 ? 65 : stars == 4 ? 95 : 160) * uniform(0.8, 1.25);
            double[] boardMult = {1.0, uniform(1.10, 1.15), uniform(1.25, 1.35), uniform(1.40, 1.50)};
            boolean noHalf = rnd.nextDouble() < profile.noHalfBoard;
            boolean noFull = noHalf || rnd.nextDouble() < profile.noFullBoard;
            double extraPct = uniform(0.25, 0.40);
            double modeDraw = rnd.nextDouble();
            PricingMode mode = modeDraw < 0.5 ? PricingMode.PER_ROOM : modeDraw < 0.8 ? PricingMode.PER_PERSON : PricingMode.OCCUPANCY_TABLE;
            boolean wholesale = rnd.nextDouble() < 0.5;
            boolean domestic = rnd.nextDouble() < 0.3;
            int plans = 2 + (wholesale ? 1 : 0) + (domestic ? 1 : 0);
            planKinds = new int[plans];
            double[] planFactor = new double[plans];
            planKinds[0] = 0;
            planFactor[0] = 1.0;
            planKinds[1] = 1;
            planFactor[1] = uniform(0.88, 0.92);
            int next = 2;
            if (wholesale) {
                planKinds[next] = 2;
                planFactor[next++] = uniform(0.75, 0.82);
            }
            if (domestic) {
                planKinds[next] = 3;
                planFactor[next] = uniform(0.93, 0.96);
            }

            HotelSnapshotBuilder b = new HotelSnapshotBuilder(hotelId, destinationId, spec.firstDay(), days,
                    spec.rooms(), spec.boards(), plans).infants(1);
            int bandVariant = childBands(b);
            for (int p = 0; p < plans; p++) {
                declarePlan(b, p, planKinds[p], mode, bandVariant);
            }
            rooms(b, plans, planFactor, mode, basePerNight, boardMult, noHalf, noFull, extraPct);
            restrictions(b, plans);
            packages(b);
            offers(b, plans);
            taxesAndCancellation(b, plans);
            return b.build();
        }

        // ------------------------------------------------------------ plans and prices

        private int childBands(HotelSnapshotBuilder b) {
            double p = rnd.nextDouble();
            if (p < 0.5) {
                b.childBand(2, 11);
                return 0;
            } else if (p < 0.8) {
                b.childBand(2, 6).childBand(7, 12);
                return 1;
            }
            b.childBand(2, 12);
            return 2;
        }

        /** Percentage (bp) a child of {@code band} pays, by band variant. */
        private static int childBp(int variant, int band) {
            if (variant == 0) {
                return 5_000;
            }
            if (variant == 1) {
                return band == 0 ? 0 : 5_000;
            }
            return 3_000;
        }

        private void declarePlan(HotelSnapshotBuilder b, int p, int kind, PricingMode mode, int bandVariant) {
            CommercialModel commercial = kind == 2 ? CommercialModel.NET : CommercialModel.COMMISSIONABLE;
            b.plan(p, mode, commercial);
            long direct = (1L << CHANNEL_WEB) | (1L << CHANNEL_MOBILE);
            switch (kind) {
                case 0:
                case 1:
                    b.channels(p, direct | (1L << CHANNEL_OTA), -1L).commission(p, 1_500);
                    break;
                case 2:
                    b.channels(p, 1L << CHANNEL_B2B, -1L).markup(p, CHANNEL_B2B, 1_500 + 100 * rnd.nextInt(11), 0);
                    break;
                default:
                    b.channels(p, direct, 1L << MARKET_DOMESTIC);
            }
            int bands = bandVariant == 1 ? 2 : 1;
            for (int band = 0; band < bands; band++) {
                int bp = childBp(bandVariant, band);
                b.childPct(p, band, bp);
                if (mode == PricingMode.PER_PERSON) {
                    b.childFactor(p, band, 0, bp).childFactor(p, band, 1, Math.min(10_000, bp + 2_000));
                }
            }
            if (mode == PricingMode.PER_PERSON) {
                b.adultFactor(p, 0, 13_000 + 1_000 * rnd.nextInt(4))     // single use +30..60 %
                        .adultFactor(p, 3, 7_000 + 500 * rnd.nextInt(4)) // third adult -15..30 %
                        .adultFactor(p, 4, 7_000);
            }
        }

        private void rooms(HotelSnapshotBuilder b, int plans, double[] planFactor, PricingMode mode, double basePerNight,
                           double[] boardMult, boolean noHalf, boolean noFull, double extraPct) {
            double single = uniform(0.78, 0.85);
            double third = uniform(1.25, 1.35);
            double fourth = uniform(1.50, 1.65);
            for (int r = 0; r < spec.rooms(); r++) {
                int[] t = ROOMS[r % ROOMS.length];
                b.room(r, t[0], t[1], t[2], t[3], t[4], t[5], t[6]);
                double roomBase = basePerNight * t[7] / 100.0 * uniform(0.95, 1.05);
                for (int board = 0; board < spec.boards(); board++) {
                    boolean offered = !(board == 2 && noHalf) && !(board == 3 && noFull);
                    double mult = boardMult[Math.min(board, boardMult.length - 1)];
                    int start = 0;
                    // contract periods: one price per month and weekday/weekend, contiguous runs
                    for (int d = 1; d <= days; d++) {
                        if (d < days && month[d] == month[start] && weekendNight[d] == weekendNight[start]) {
                            continue;
                        }
                        double night = roomBase * mult * profile.monthly[month[start]]
                                * (weekendNight[start] ? 1 + profile.weekendUplift : 1);
                        for (int p = 0; p < plans; p++) {
                            int from = spec.firstDay() + start;
                            int to = spec.firstDay() + d;
                            if (!offered) {
                                b.price(p, r, board, from, to, 0);
                                continue;
                            }
                            double n = night * planFactor[p];
                            switch (mode) {
                                case PER_ROOM:
                                    b.price(p, r, board, from, to, euros(n), euros(n * extraPct));
                                    break;
                                case PER_PERSON:
                                    b.price(p, r, board, from, to, euros(n / 2));
                                    break;
                                default:
                                    b.price(p, r, board, from, to, euros(n * single), euros(n), euros(n * third),
                                            euros(n * fourth), euros(n * (fourth + 0.25)), euros(n * extraPct),
                                            euros(n * 0.15), euros(n * 0.25));
                            }
                        }
                        start = d;
                    }
                }
                allotment(b, r, t[8]);
            }
        }

        private void allotment(HotelSnapshotBuilder b, int room, int maxUnits) {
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
                    b.allotment(room, day(d), day(d + 1), 1 + rnd.nextInt(maxUnits));
                    d++;
                }
            }
        }

        // ------------------------------------------------------------ restrictions and inventory

        private void restrictions(HotelSnapshotBuilder b, int plans) {
            final int all = HotelSnapshotBuilder.ALL;
            boolean usesMinStay = rnd.nextDouble() < 0.7;
            int peakMinStay = profile == DestinationProfile.CITY ? 2 : 3 + rnd.nextInt(5);   // 3..7
            boolean strictRelease = rnd.nextDouble() < 0.5;
            int baseRelease = rnd.nextInt(4);                                               // 0..3
            int peakRelease = strictRelease ? 7 + rnd.nextInt(8) : baseRelease;            // 7..14
            boolean ctaSaturdays = rnd.nextDouble() < 0.25;
            boolean ctdSundays = profile == DestinationProfile.SKI && rnd.nextDouble() < 0.2;
            boolean weekStays = profile == DestinationProfile.BEACH && rnd.nextDouble() < 0.2;
            boolean noOneNight = rnd.nextDouble() < 0.3;
            int maxStay = rnd.nextDouble() < 0.1 ? 21 : 28;
            boolean parity = rnd.nextDouble() < 0.15;
            boolean suitesOnRequest = rnd.nextDouble() < 0.3;
            boolean doublesFreeSale = rnd.nextDouble() < 0.1;

            b.maxStayThrough(all, all, day(0), day(days), maxStay);
            for (int d = 0; d < days; d++) {
                double pressure = profile.pressure(month[d]);
                boolean peak = pressure > 0.7;
                int minStay = 1;
                if (usesMinStay && peak) {
                    minStay = peakMinStay;
                } else if (usesMinStay && profile == DestinationProfile.CITY && weekendNight[d]) {
                    minStay = 2;
                }
                int release = peak ? peakRelease : baseRelease;
                for (int p = 0; p < plans; p++) {
                    boolean wholesale = planKinds[p] == 2;
                    b.minStayThrough(p, all, day(d), day(d + 1), wholesale ? Math.min(minStay, 3) : minStay);
                    b.minAdvance(p, all, day(d), day(d + 1), wholesale ? release + 7 : release);
                }
                if (ctaSaturdays && dow[d] == DayOfWeek.SATURDAY && pressure > 0.5) {
                    b.closedToArrival(all, all, day(d), day(d + 1), true);
                }
                if (ctdSundays && dow[d] == DayOfWeek.SUNDAY && peak) {
                    b.closedToDeparture(all, all, day(d), day(d + 1), true);
                }
                if (weekStays && dow[d] == DayOfWeek.SATURDAY && peak) {
                    b.minLosArrival(0, all, day(d), day(d + 1), 7).minLosArrival(1, all, day(d), day(d + 1), 7);
                }
                if (noOneNight && peak) {
                    b.losNotAvailable(all, all, day(d), day(d + 1), 0b1);
                }
                if (parity && peak && weekendNight[d]) {
                    b.closedChannels(0, all, day(d), day(d + 1), 1L << CHANNEL_OTA);
                }
                if (suitesOnRequest && peak && spec.rooms() > 6) {
                    b.inventoryMode(6, day(d), day(d + 1), InventoryMode.ON_REQUEST);
                }
                if (doublesFreeSale && pressure < 0.2 && spec.rooms() > 1) {
                    b.inventoryMode(1, day(d), day(d + 1), InventoryMode.FREE_SALE);
                }
            }
            for (int p = 0; p < plans; p++) {
                if (planKinds[p] == 1) {
                    b.maxAdvance(p, all, day(0), day(days), 330);
                } else if (planKinds[p] == 3) {
                    b.maxAdvance(p, all, day(0), day(days), 180);
                }
            }
            for (int blocks = rnd.nextInt(4); blocks > 0; blocks--) {                     // ~1-2 % of days
                int start = rnd.nextInt(days);
                b.stopSales(day(start), day(Math.min(days, start + 1 + rnd.nextInt(4))), true);
            }
            if (rnd.nextDouble() < 0.2) {
                int start = rnd.nextInt(days);
                b.roomStopSales(rnd.nextInt(spec.rooms()), day(start), day(Math.min(days, start + 3 + rnd.nextInt(10))), true);
            }
        }

        // ------------------------------------------------------------ packages, offers, taxes, cancellation

        private void packages(HotelSnapshotBuilder b) {
            if (profile != DestinationProfile.CITY && stars >= 4) {
                int adult = 6_000 + 1_000 * rnd.nextInt(7);
                for (int dayOfDecember : new int[]{24, 31}) {
                    int d = (int) LocalDate.ofEpochDay(spec.firstDay()).withMonth(12).withDayOfMonth(dayOfDecember).toEpochDay();
                    if (d >= spec.firstDay() && d < spec.firstDay() + days) {
                        b.add(new PackageDef().nights(d, d + 1).boards(0b1100).perAdult(adult).perChild(adult / 2));
                    }
                }
            }
            if (profile == DestinationProfile.CITY && rnd.nextDouble() < 0.2) {
                b.add(new PackageDef().perRoom(500));                                   // resort fee
            }
            if (rnd.nextDouble() < 0.1) {
                b.add(new PackageDef().flat(1_500).rhythm(PostingRhythm.ARRIVAL_NIGHT)); // cleaning fee
            }
        }

        private void offers(HotelSnapshotBuilder b, int plans) {
            long retail = 0;
            for (int p = 0; p < plans; p++) {
                if (planKinds[p] != 2) {
                    retail |= 1L << p;
                }
            }
            if (rnd.nextDouble() < 0.6) {
                int threshold = new int[]{60, 90, 120}[rnd.nextInt(3)];
                OfferDef eb = new OfferDef(OfferType.EARLY_BOOKING, OfferEffect.PERCENT, 500 + 100 * rnd.nextInt(16))
                        .minAdvance(threshold).plans(retail).combinable(rnd.nextBoolean()).priority(1);
                if (rnd.nextDouble() < 0.5) {
                    eb.travelWindow(day(rnd.nextInt(days / 2)), day(days));
                }
                b.add(eb);
            }
            if (rnd.nextDouble() < 0.5) {
                int threshold = new int[]{7, 10, 14}[rnd.nextInt(3)];
                b.add(new OfferDef(OfferType.LONG_STAY, OfferEffect.PERCENT, 500 + 100 * rnd.nextInt(11))
                        .minNights(threshold).plans(retail));
            }
            if (rnd.nextDouble() < 0.3) {
                b.add(new OfferDef(OfferType.LAST_MINUTE, OfferEffect.PERCENT, 1_000 + 100 * rnd.nextInt(6))
                        .maxAdvance(7).plans(retail));
            }
            if (rnd.nextDouble() < 0.25) {
                b.add(OfferDef.freeNights(7, 6).plans(retail).combinable(true).priority(2));
            }
            if (rnd.nextDouble() < 0.05) {
                b.add(new OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 3_000).minNights(5).plans(retail));
            }
        }

        private void taxesAndCancellation(HotelSnapshotBuilder b, int plans) {
            if (profile == DestinationProfile.CITY) {
                b.touristTax(250, 16, 7);
            } else if (profile == DestinationProfile.BEACH) {
                b.touristTax(150, 16, 7);
            }
            for (int p = 0; p < plans; p++) {
                switch (planKinds[p]) {
                    case 1:
                        b.cancellation(p, CancellationTier.nonRefundable());
                        break;
                    case 2:
                        b.cancellation(p, CancellationTier.beforeArrival(7, CancellationBasis.PERCENT, 5_000),
                                CancellationTier.beforeArrival(2, CancellationBasis.PERCENT, 10_000));
                        break;
                    default:
                        b.cancellation(p, CancellationTier.beforeArrival(3, CancellationBasis.NIGHTS, 1),
                                CancellationTier.beforeArrival(1, CancellationBasis.PERCENT, 10_000));
                }
            }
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
