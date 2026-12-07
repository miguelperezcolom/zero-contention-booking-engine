package io.mateu.zcbe.backoffice.simulator;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.DiscardReason;
import io.mateu.zcbe.core.Diagnostics;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.Money;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.core.ValuationGrid;
import io.mateu.zcbe.core.Valuator;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The price simulator (backoffice-v3.md, screen 8): a request as a contracting team states it, and
 * what the engine answers for one hotel, with the reasons and the breakdown. It runs the same
 * engine as the search nodes on the hotel's current projection, so what it shows is what sells.
 *
 * <p>Rooms are written {@code "2; 2+5,7; 1"}: one room per {@code ;}, adults, then {@code +} and
 * the children's ages. Extras {@code "3:1, 5:2"}: extra code and quantity.
 */
public final class PriceSimulation {

    private PriceSimulation() {
    }

    /** What is asked. Ids (client, market, ...) are the engine's; 0 = none / any. */
    public record Input(LocalDate checkIn, int nights, LocalDate bookingDay, String rooms, int channel, int market,
                        int client, int clientGroup, int agentType, int saleScope, int promo, int loyalty, String extras) {
    }

    /** One plan, room and board: its price, or why it is not sold. */
    public record Option(String plan, String room, String board, boolean available, String reason, String soldRoom,
                         String soldBoard, long netCents, long markupCents, long sellingCents, long taxCents, long vatCents,
                         long totalCents, int offers, boolean onRequest, boolean refundable, long points, boolean cheapest) {
    }

    /** One night of the cheapest option (amounts in cents, fractional: 10^-4 cent precision kept). */
    public record Night(LocalDate date, double base, double extraAdults, double children, double packages, double offers,
                        double total) {
    }

    /**
     * One room of a booking with different occupancies, valued alone ({@code Valuator.valuateRoom}):
     * its net, its nights and its stay-level amounts.
     */
    public record RoomPart(String guests, String room, String pricedRoom, String board, long netCents,
                           List<Night> nights, double stayPackages, double stayOffers) {
    }

    /**
     * The engine's answer: the cheapest option (null if none), every option of the hotel, the
     * nights of the cheapest, its stay-level amounts, the rooms of a mixed booking and the
     * penalties of its plan.
     */
    public record Result(Option cheapest, List<Option> options, List<Night> nights, double stayPackages,
                         double stayOffers, List<RoomPart> rooms, List<String> penalties, String hotelReason) {

        /**
         * A booking with different occupancies per room: the engine's answer only (the option list
         * is per hotel, plan, room and board, and a mixed booking takes one room per occupancy).
         */
        public boolean mixed() {
            return !rooms.isEmpty();
        }

        /** Options sold: the listed ones, or the single answer of a mixed booking. */
        public long availableOptions() {
            return mixed() ? (cheapest == null ? 0 : 1) : options.stream().filter(Option::available).count();
        }
    }

    // ---------------------------------------------------------------- request

    /** Parses {@code "2; 2+5,7"} into (adults, ages) per room. */
    static List<int[]> rooms(String spec) {
        List<int[]> out = new ArrayList<>();
        String s = spec == null || spec.isBlank() ? "2" : spec;
        for (String room : s.split(";")) {
            String r = room.trim();
            if (r.isEmpty()) {
                continue;
            }
            String[] parts = r.split("\\+", 2);
            int adults = Integer.parseInt(parts[0].trim());
            int[] ages = parts.length < 2 || parts[1].isBlank() ? new int[0]
                    : java.util.Arrays.stream(parts[1].split(",")).map(String::trim).mapToInt(Integer::parseInt).toArray();
            int[] a = new int[1 + ages.length];
            a[0] = adults;
            System.arraycopy(ages, 0, a, 1, ages.length);
            out.add(a);
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("at least one room");
        }
        return out;
    }

    static SearchRequest request(HotelSnapshot h, Input in) {
        List<int[]> rooms = rooms(in.rooms());
        int[] first = rooms.get(0);
        SearchRequest req = new SearchRequest().set(h.destinationId(), (int) in.checkIn().toEpochDay(), in.nights(),
                (int) in.bookingDay().toEpochDay(), first[0]);
        for (int i = 1; i < first.length; i++) {
            req.addChild(first[i]);
        }
        for (int k = 1; k < rooms.size(); k++) {
            int[] r = rooms.get(k);
            req.room(r[0], java.util.Arrays.copyOfRange(r, 1, r.length));
        }
        req.channel(in.channel(), in.market()).buyer(in.client(), in.clientGroup(), in.agentType(), in.saleScope());
        if (in.promo() > 0) {
            req.promo(in.promo());
        }
        if (in.loyalty() > 0) {
            req.loyalty(in.loyalty());
        }
        if (in.extras() != null && !in.extras().isBlank()) {
            for (String e : in.extras().split(",")) {
                String[] cq = e.trim().split(":");
                req.extra(Integer.parseInt(cq[0].trim()), cq.length > 1 ? Integer.parseInt(cq[1].trim()) : 1);
            }
        }
        return req;
    }

    // ---------------------------------------------------------------- simulation

    /** Runs the request against one projected hotel; codes name its plans and rooms. */
    public static Result simulate(HotelSnapshot h, List<String> planCodes, List<String> roomCodes, Input in) {
        if (in.checkIn() == null || in.bookingDay() == null || in.nights() < 1) {
            throw new IllegalArgumentException("enter the arrival, the nights and the booking day");
        }
        Catalog catalog = new Catalog(h);
        SearchRequest req = request(h, in);
        SearchResult found = new SearchResult(4);
        new SearchEngine(new CatalogRef(catalog)).search(req, found);
        DiscardReason hotelReason = Diagnostics.hotel(catalog, 0, request(h, in));

        boolean mixed = found.size() > 0 && found.mixedRooms(0) > 0;
        List<Option> options = new ArrayList<>();
        ValuationGrid g = new ValuationGrid();
        if (!mixed) {
            for (int p = 0; p < h.plans(); p++) {
                for (int r = 0; r < h.rooms(); r++) {
                    boolean any = false;
                    for (int b = 0; b < h.boards(); b++) {
                        if (Valuator.valuate(catalog, 0, p, r, b, request(h, in), g)) {
                            any = true;
                            options.add(option(planCodes, roomCodes, p, r, b, g, found));
                        }
                    }
                    if (!any) {
                        DiscardReason why = Diagnostics.option(catalog, 0, p, r, request(h, in));
                        options.add(new Option(planCodes.get(p), roomCodes.get(r), "", false, reason(why), "", "",
                                0, 0, 0, 0, 0, 0, 0, false, false, 0, false));
                    }
                }
            }
        }
        options.sort(Comparator.comparing((Option o) -> !o.available())
                .thenComparingLong(o -> o.available() ? o.totalCents() : 0)
                .thenComparing(Option::plan).thenComparing(Option::room));

        Option cheapest = null;
        List<Night> nights = new ArrayList<>();
        List<RoomPart> parts = new ArrayList<>();
        List<String> penalties = new ArrayList<>();
        double stayPackages = 0;
        double stayOffers = 0;
        if (found.size() > 0 && mixed) {
            // the booking's amounts are the search's (markup and VAT apply once, to the sum of the rooms)
            cheapest = new Option(planCodes.get(found.plan(0)), roomCodes.get(found.pricedRoom(0)),
                    Board.values()[found.pricedBoard(0)].name(), true, "", roomCodes.get(found.room(0)),
                    Board.values()[found.board(0)].name(), found.netCents(0), found.sellingCents(0) - found.netCents(0),
                    found.sellingCents(0), found.taxCents(0), 0, found.sellingCents(0) + found.taxCents(0),
                    Long.bitCount(found.offers(0)), found.onRequest(0), found.refundable(0), 0, true);
        } else if (found.size() > 0) {
            Valuator.valuate(req, found, 0, g);
            cheapest = option(planCodes, roomCodes, found.plan(0), found.pricedRoom(0), found.pricedBoard(0), g, found);
        }
        if (found.size() > 0) {
            if (mixed) {
                // each room valued alone, as the search did (markup and VAT apply to the booking)
                List<int[]> rooms = rooms(in.rooms());
                ValuationGrid rg = new ValuationGrid();
                for (int k = 0; k < found.mixedRooms(0); k++) {
                    Valuator.valuateRoom(req, found, 0, k, rg);
                    parts.add(new RoomPart(guests(rooms.get(k)), roomCodes.get(found.room(0, k)),
                            roomCodes.get(found.pricedRoom(0, k)), Board.values()[found.board(0, k)].name(), rg.netCents(),
                            nights(rg), cents(rg.stayPackagesUnits()), cents(rg.stayOfferUnits())));
                }
            } else {
                nights = nights(g);
                stayPackages = cents(g.stayPackagesUnits());
                stayOffers = cents(g.stayOfferUnits());
            }
            penalties = penalties(h, found.plan(0));
        }
        return new Result(cheapest, options, nights, stayPackages, stayOffers, parts, penalties,
                found.size() == 0 ? reason(hotelReason) : null);
    }

    private static List<Night> nights(ValuationGrid g) {
        List<Night> nights = new ArrayList<>();
        for (int n = 0; n < g.nights(); n++) {
            nights.add(new Night(LocalDate.ofEpochDay(g.day(n)), cents(g.baseUnits(n)), cents(g.extraAdultsUnits(n)),
                    cents(g.childrenUnits(n)), cents(g.packagesUnits(n)), cents(g.offerUnits(n)), cents(g.nightUnits(n))));
        }
        return nights;
    }

    private static Option option(List<String> planCodes, List<String> roomCodes, int p, int r, int b, ValuationGrid g,
                                 SearchResult found) {
        boolean cheapest = found.size() > 0 && found.plan(0) == p && found.pricedRoom(0) == r && found.pricedBoard(0) == b;
        return new Option(planCodes.get(p), roomCodes.get(r), Board.values()[b].name(), true, "",
                roomCodes.get(g.room()), Board.values()[g.board()].name(), g.netCents(), g.markupCents(), g.sellingCents(),
                g.taxCents(), g.vatCents(), g.totalCents(), Long.bitCount(g.offers()), g.onRequest(), g.refundable(),
                g.points(), cheapest);
    }

    private static List<String> penalties(HotelSnapshot h, int plan) {
        List<String> out = new ArrayList<>();
        for (int t = 0; t < h.cancellationTiers(plan); t++) {
            HotelSnapshotBuilder.CancellationTier tier = h.cancellationTier(plan, t);
            String when = switch (tier.from()) {
                case ARRIVAL -> tier.days() == 0 ? "on arrival" : "from " + tier.days() + " days before arrival";
                case BOOKING -> tier.days() == 0 ? "from booking" : tier.days() + " days after booking";
                case ABSOLUTE -> "from " + LocalDate.ofEpochDay(tier.date());
            };
            String amount = switch (tier.basis()) {
                case PERCENT -> (tier.value() / 100.0) + " %";
                case NIGHTS -> tier.value() + (tier.value() == 1 ? " night" : " nights");
                case FLAT -> money(tier.value());
                case FULL -> "the whole stay";
            };
            String pay = tier.paymentMethods() == -1L ? "" : " (payment methods " + bits(tier.paymentMethods()) + ")";
            out.add(tier.type().name().replace('_', ' ').toLowerCase() + " " + when + ": " + amount + pay);
        }
        if (out.isEmpty()) {
            out.add("free cancellation");
        }
        return out;
    }

    // ---------------------------------------------------------------- text

    static String reason(DiscardReason r) {
        return switch (r) {
            case NONE -> "";
            case OUT_OF_HORIZON -> "dates outside the loaded horizon";
            case STOP_SALES -> "stop sales";
            case OCCUPANCY -> "the guests do not fit";
            case NO_INVENTORY -> "no units left";
            case PLAN_NOT_SOLD -> "tariff not sold to this buyer, channel, market or date";
            case CLOSED -> "closed";
            case CLOSED_TO_ARRIVAL -> "closed to arrival";
            case CLOSED_TO_DEPARTURE -> "closed to departure";
            case LENGTH_OF_STAY -> "length of stay not allowed";
            case ADVANCE -> "booked too early or too late";
            case NOT_FOR_SALE -> "no price for these dates";
            case NO_EXTRA -> "cannot provide the extras asked for";
            default -> r.name().replace('_', ' ').toLowerCase();
        };
    }

    static String guests(int[] room) {
        StringBuilder s = new StringBuilder(room[0] + (room[0] == 1 ? " adult" : " adults"));
        if (room.length > 1) {
            s.append(" + ages ");
            for (int i = 1; i < room.length; i++) {
                s.append(i > 1 ? ", " : "").append(room[i]);
            }
        }
        return s.toString();
    }

    public static String money(long cents) {
        return String.format(java.util.Locale.ROOT, "%,.2f", cents / 100.0);
    }

    private static double cents(long units) {
        return units / (double) Money.BP;
    }

    private static String bits(long mask) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            if ((mask & (1L << i)) != 0) {
                s.append(s.isEmpty() ? "" : ", ").append(i);
            }
        }
        return s.toString();
    }
}
