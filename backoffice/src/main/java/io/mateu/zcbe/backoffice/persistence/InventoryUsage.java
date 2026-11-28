package io.mateu.zcbe.backoffice.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Units taken by bookings per room and night ({@code inventory_usage}): available = allotment − sold − held.
 *
 * <p>Locking protocol (phase 5), the only place where the write side serialises bookings:
 * <ol>
 *   <li>{@link #lockNights} makes sure every night of the stay has a row (insert-if-missing, in day
 *       order) and locks them {@code FOR UPDATE} in day order. Every transaction that changes usage
 *       goes through it for a single room type, so locks are always taken in (room, day) order and two
 *       bookings can never deadlock; two bookings that share no night never wait for each other here.</li>
 *   <li>Afterwards the event of the change locks the hotel row ({@code ContractEvents}: the per-hotel
 *       event sequence). Nothing takes a night lock after the hotel row, so the order is global.</li>
 * </ol>
 */
@Repository
public class InventoryUsage {

    /** Locked usage of the nights of a stay: index i = check-in + i. */
    public record Nights(int[] sold, int[] held) {
    }

    private final JdbcTemplate jdbc;

    public InventoryUsage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the missing rows of {@code [from, from + nights)} and locks them in day order (call inside a transaction). */
    public Nights lockNights(long hotelId, String room, LocalDate from, int nights) {
        List<Object[]> rows = new ArrayList<>(nights);
        for (int i = 0; i < nights; i++) {
            rows.add(new Object[]{hotelId, room, Date.valueOf(from.plusDays(i))});
        }
        jdbc.batchUpdate("insert into inventory_usage (hotel_id, room_code, night, sold, held) values (?, ?, ?, 0, 0)"
                + " on conflict do nothing", rows);
        int[] sold = new int[nights];
        int[] held = new int[nights];
        jdbc.query("select night, sold, held from inventory_usage where hotel_id = ? and room_code = ? and night >= ? and night < ?"
                        + " order by night for update", rs -> {
                    int i = (int) (rs.getDate(1).toLocalDate().toEpochDay() - from.toEpochDay());
                    sold[i] = rs.getInt(2);
                    held[i] = rs.getInt(3);
                }, hotelId, room, Date.valueOf(from), Date.valueOf(from.plusDays(nights)));
        return new Nights(sold, held);
    }

    /** Adds {@code soldDelta} / {@code heldDelta} to every night of the stay (rows locked by {@link #lockNights}). */
    public void add(long hotelId, String room, LocalDate from, int nights, int soldDelta, int heldDelta) {
        int n = jdbc.update("update inventory_usage set sold = sold + ?, held = held + ? where hotel_id = ? and room_code = ?"
                        + " and night >= ? and night < ?", soldDelta, heldDelta, hotelId, room, Date.valueOf(from),
                Date.valueOf(from.plusDays(nights)));
        if (n != nights) {
            throw new IllegalStateException("usage rows missing: " + n + " of " + nights);
        }
    }

    /**
     * Units used (sold + held) of every room and day of the horizon, as {@code used[room * days + day]}
     * in the order of {@code roomCodes}; what {@code HotelSnapshot.minusUsage} takes.
     */
    public int[] used(long hotelId, List<String> roomCodes, int firstDay, int days) {
        int[] used = new int[roomCodes.size() * days];
        jdbc.query("select room_code, night, sold + held from inventory_usage where hotel_id = ? and sold + held > 0", rs -> {
            int r = roomCodes.indexOf(rs.getString(1));
            int d = (int) (rs.getDate(2).toLocalDate().toEpochDay() - firstDay);
            if (r >= 0 && d >= 0 && d < days) {
                used[r * days + d] += rs.getInt(3);
            }
        }, hotelId);
        return used;
    }

    /** Sold and held per room and day over {@code [from, from + days)}: {@code [0]} sold, {@code [1]} held, by [room][day]. */
    public int[][][] view(long hotelId, List<String> roomCodes, LocalDate from, int days) {
        int[][] sold = new int[roomCodes.size()][days];
        int[][] held = new int[roomCodes.size()][days];
        jdbc.query("select room_code, night, sold, held from inventory_usage where hotel_id = ? and night >= ? and night < ?", rs -> {
            int r = roomCodes.indexOf(rs.getString(1));
            int d = (int) (rs.getDate(2).toLocalDate().toEpochDay() - from.toEpochDay());
            if (r >= 0) {
                sold[r][d] = rs.getInt(3);
                held[r][d] = rs.getInt(4);
            }
        }, hotelId, Date.valueOf(from), Date.valueOf(from.plusDays(days)));
        return new int[][][]{sold, held};
    }
}
