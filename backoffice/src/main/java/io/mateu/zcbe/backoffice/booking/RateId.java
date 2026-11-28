package io.mateu.zcbe.backoffice.booking;

import io.mateu.zcbe.core.SearchRequest;

import java.util.Arrays;

/**
 * The option a search result points at, as the search node writes it ({@code SearchNode.rateId}):
 * {@code h<hotelId>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<bookingDay>.<rooms>.<channel>.<market>.<adults>[.<childAge>]*}
 * with days as epoch days and plan / room / board as indexes in the hotel's snapshot.
 */
public record RateId(long hotelId, int plan, int room, int board, int checkIn, int nights, int bookingDay, int rooms,
                     int channel, int market, int adults, int[] childAges) {

    public static RateId parse(String id) {
        if (id == null || id.isBlank()) {
            throw new BookingException(400, "rateId required");
        }
        String[] p = id.trim().split("\\.");
        try {
            if (p.length < 11 || p[0].charAt(0) != 'h' || p[1].charAt(0) != 'p' || p[2].charAt(0) != 'r' || p[3].charAt(0) != 'b') {
                throw new NumberFormatException();
            }
            int[] ages = new int[p.length - 11];
            for (int k = 11; k < p.length; k++) {
                ages[k - 11] = Integer.parseInt(p[k]);
            }
            RateId r = new RateId(Long.parseLong(p[0].substring(1)), Integer.parseInt(p[1].substring(1)),
                    Integer.parseInt(p[2].substring(1)), Integer.parseInt(p[3].substring(1)), Integer.parseInt(p[4]),
                    Integer.parseInt(p[5]), Integer.parseInt(p[6]), Integer.parseInt(p[7]), Integer.parseInt(p[8]),
                    Integer.parseInt(p[9]), Integer.parseInt(p[10]), ages);
            if (r.nights < 1 || r.nights > 60 || r.rooms < 1 || r.rooms > 9 || r.adults < 1 || r.adults > 9 || ages.length > 8) {
                throw new BookingException(400, "rateId out of range");
            }
            return r;
        } catch (NumberFormatException | StringIndexOutOfBoundsException e) {
            throw new BookingException(400, "malformed rateId");
        }
    }

    /** The search request this option answers, on {@code bookingDay} (the day the booking is made). */
    public SearchRequest request(int destinationId, int bookingDay) {
        SearchRequest req = new SearchRequest().set(destinationId, checkIn, nights, bookingDay, adults);
        req.rooms(rooms).channel(channel, market);
        for (int age : childAges) {
            req.addChild(age);
        }
        return req;
    }

    public String childAgesCsv() {
        return String.join(",", Arrays.stream(childAges).mapToObj(String::valueOf).toList());
    }
}
