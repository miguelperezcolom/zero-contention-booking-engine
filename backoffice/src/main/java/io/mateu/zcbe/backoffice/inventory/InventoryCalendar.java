package io.mateu.zcbe.backoffice.inventory;

import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.persistence.InventoryUsage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * The inventory of a hotel as a calendar: per-day allotment, inventory mode and stop sales, read
 * from and written to the period tables of the write model.
 *
 * <p>Reading applies the periods exactly like {@code HotelProjector}: allotment and mode periods in
 * id order (a later row overrides an earlier one, room {@code '*'} = every room; defaults 0 units and
 * {@link InventoryMode#ALLOTMENT}); stop sales are a union (any covering row stops the day).
 *
 * <p>Writing does not append a row per edit. A change to room R rewrites R's own rows: the days R's
 * rows currently decide (they win over every {@code '*'} row) plus the edited range are re-encoded as
 * the minimal runs of equal value, inserted with fresh ids. Rows of other rooms and {@code '*'} rows
 * are left alone, except that reopening a stop covered by a {@code '*'} stop row splits that row into
 * one row per room (stop sales are a union, so the order of rows does not matter there).
 */
@Service
public class InventoryCalendar {

    /** No row of the room decides the day (a {@code '*'} row or the default does). */
    private static final int NOT_OWNED = Integer.MIN_VALUE;
    private static final String ALL = "*";

    private final JdbcTemplate jdbc;
    private final ContractEvents events;
    private final InventoryUsage usage;

    public InventoryCalendar(JdbcTemplate jdbc, ContractEvents events, InventoryUsage usage) {
        this.jdbc = jdbc;
        this.events = events;
        this.usage = usage;
    }

    /**
     * Units taken by bookings (phase 5) over {@code [from, to]}: {@code [0][room][day]} sold,
     * {@code [1][room][day]} held, rooms in {@link #roomCodes} order. Available = allotment − sold − held.
     */
    public int[][][] usage(long hotelId, LocalDate from, LocalDate to) {
        return usage.view(hotelId, roomCodes(hotelId), from, (int) ChronoUnit.DAYS.between(from, to) + 1);
    }

    /** In the same transaction as the edit: the new inventory goes to the search nodes (outbox). */
    private void changed(long hotelId) {
        Long version = jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotelId);
        events.inventoryChanged(hotelId, version == null ? 0 : version);
    }

    /** Per-day inventory of a hotel over {@code [from, to]} (both inclusive). */
    public record View(LocalDate from, LocalDate to, List<String> roomCodes, List<String> roomNames,
                       int[][] allotment, InventoryMode[][] mode, boolean[][] roomStop, boolean[] hotelStop) {

        public int days() {
            return hotelStop.length;
        }

        public int room(String code) {
            return roomCodes.indexOf(code);
        }

        public int day(LocalDate d) {
            return (int) ChronoUnit.DAYS.between(from, d);
        }
    }

    private record Period(long id, String room, LocalDate from, LocalDate to, int value) {
    }

    // ================================================================ read

    public record Room(String code, String name) {
    }

    public List<Room> rooms(long hotelId) {
        return jdbc.query("select code, name from room_type where hotel_id = ? order by idx",
                (rs, i) -> new Room(rs.getString(1), rs.getString(2)), hotelId);
    }

    /** First day with allotment for sale (units &gt; 0), or null. */
    public LocalDate firstAllotmentDay(long hotelId) {
        return jdbc.query("select min(date_from) from allotment_period where hotel_id = ? and units > 0",
                rs -> rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null, hotelId);
    }

    public List<String> roomCodes(long hotelId) {
        return jdbc.queryForList("select code from room_type where hotel_id = ? order by idx", String.class, hotelId);
    }

    @Transactional(readOnly = true)
    public View view(long hotelId, LocalDate from, LocalDate to) {
        require(!to.isBefore(from), "el rango de fechas está invertido");
        List<String> codes = new ArrayList<>();
        List<String> names = new ArrayList<>();
        jdbc.query("select code, name from room_type where hotel_id = ? order by idx", rs -> {
            codes.add(rs.getString(1));
            names.add(rs.getString(2));
        }, hotelId);
        int days = (int) ChronoUnit.DAYS.between(from, to) + 1;
        int rooms = codes.size();
        int[][] allotment = new int[rooms][days];
        int[][] modes = new int[rooms][days];
        boolean[][] roomStop = new boolean[rooms][days];
        boolean[] hotelStop = new boolean[days];
        for (int[] m : modes) {
            Arrays.fill(m, InventoryMode.ALLOTMENT.ordinal());
        }
        for (Period p : periods("allotment_period", "units", hotelId, null, from, to)) {
            apply(p, codes, from, days, allotment);
        }
        for (Period p : periods("inventory_mode_period", "mode", hotelId, null, from, to)) {
            apply(p, codes, from, days, modes);
        }
        for (Period p : periods("room_stop_sales", null, hotelId, null, from, to)) {
            for (int r : rooms(p.room(), codes)) {
                fill(roomStop[r], p, from, days);
            }
        }
        for (Period p : periods("stop_sales", null, hotelId, null, from, to)) {
            fill(hotelStop, p, from, days);
        }
        InventoryMode[][] mode = new InventoryMode[rooms][days];
        for (int r = 0; r < rooms; r++) {
            for (int d = 0; d < days; d++) {
                mode[r][d] = InventoryMode.values()[modes[r][d]];
            }
        }
        return new View(from, to, List.copyOf(codes), List.copyOf(names), allotment, mode, roomStop, hotelStop);
    }

    // ================================================================ write

    /** Sets the allotment of a room ({@code '*'} = every room) on {@code [from, to]}. */
    @Transactional
    public void setAllotment(long hotelId, String room, LocalDate from, LocalDate to, int units) {
        require(units >= 0 && units <= Limits.MAX_ALLOTMENT, "el cupo debe estar entre 0 y " + Limits.MAX_ALLOTMENT);
        for (String code : targets(hotelId, room)) {
            rewriteOverriding("allotment_period", "units", hotelId, code, from, to, units);
        }
        changed(hotelId);
    }

    /** Sets the inventory mode of a room ({@code '*'} = every room) on {@code [from, to]}. */
    @Transactional
    public void setMode(long hotelId, String room, LocalDate from, LocalDate to, InventoryMode mode) {
        Objects.requireNonNull(mode);
        for (String code : targets(hotelId, room)) {
            rewriteOverriding("inventory_mode_period", "mode", hotelId, code, from, to, mode.ordinal());
        }
        changed(hotelId);
    }

    /** Stops or reopens the sales of a room ({@code '*'} = every room) on {@code [from, to]}. */
    @Transactional
    public void setRoomStop(long hotelId, String room, LocalDate from, LocalDate to, boolean stopped) {
        checkRange(from, to);
        List<String> all = roomCodes(hotelId);
        if (!stopped) {
            // a '*' row cannot be reopened for one room: split it into one row per room
            for (Period p : periods("room_stop_sales", null, hotelId, ALL, from, to)) {
                jdbc.update("delete from room_stop_sales where id = ?", p.id());
                for (String code : all) {
                    jdbc.update("insert into room_stop_sales (hotel_id, room_code, date_from, date_to) values (?, ?, ?, ?)",
                            hotelId, code, Date.valueOf(p.from()), Date.valueOf(p.to()));
                }
            }
        }
        for (String code : targets(hotelId, room)) {
            rewriteUnion("room_stop_sales", hotelId, code, from, to, stopped);
        }
        changed(hotelId);
    }

    /** Stops or reopens the whole hotel on {@code [from, to]}. */
    @Transactional
    public void setHotelStop(long hotelId, LocalDate from, LocalDate to, boolean stopped) {
        checkRange(from, to);
        rewriteUnion("stop_sales", hotelId, null, from, to, stopped);
        changed(hotelId);
    }

    // ================================================================ rewriting

    /** Last-row-wins periods (allotment, mode): re-encodes the room's own rows with the edit applied. */
    private void rewriteOverriding(String table, String column, long hotelId, String room, LocalDate from, LocalDate to,
                                   int value) {
        checkRange(from, to);
        List<Period> rows = new ArrayList<>();
        for (Period p : periods(table, column, hotelId, null, null, null)) {
            if (p.room().equals(room) || p.room().equals(ALL)) {
                rows.add(p);
            }
        }
        LocalDate start = from;
        LocalDate end = to;
        for (Period p : rows) {
            if (p.room().equals(room)) {
                start = min(start, p.from());
                end = max(end, p.to());
            }
        }
        int days = (int) ChronoUnit.DAYS.between(start, end) + 1;
        int[] owner = new int[days];
        Arrays.fill(owner, NOT_OWNED);
        for (Period p : rows) {   // id order: the last covering row decides the day
            int v = p.room().equals(room) ? p.value() : NOT_OWNED;
            int a = Math.max(0, (int) ChronoUnit.DAYS.between(start, p.from()));
            int e = Math.min(days, (int) ChronoUnit.DAYS.between(start, p.to()) + 1);
            if (a < e) {
                Arrays.fill(owner, a, e, v);
            }
        }
        Arrays.fill(owner, (int) ChronoUnit.DAYS.between(start, from), (int) ChronoUnit.DAYS.between(start, to) + 1, value);
        jdbc.update("delete from " + table + " where hotel_id = ? and room_code = ?", hotelId, room);
        List<Object[]> inserts = new ArrayList<>();
        for (int d = 0; d < days; ) {
            int v = owner[d];
            int e = d + 1;
            while (e < days && owner[e] == v) {
                e++;
            }
            if (v != NOT_OWNED) {
                Object stored = column.equals("mode") ? InventoryMode.values()[v].name() : (Object) v;
                inserts.add(new Object[]{hotelId, room, Date.valueOf(start.plusDays(d)), Date.valueOf(start.plusDays(e - 1)), stored});
            }
            d = e;
        }
        jdbc.batchUpdate("insert into " + table + " (hotel_id, room_code, date_from, date_to, " + column + ") values (?, ?, ?, ?, ?)",
                inserts);
    }

    /** Union periods (stop sales): re-encodes the room's (or hotel's) own stopped days with the edit applied. */
    private void rewriteUnion(String table, long hotelId, String room, LocalDate from, LocalDate to, boolean stopped) {
        List<Period> rows = periods(table, null, hotelId, room, null, null);
        if (!stopped && rows.stream().noneMatch(p -> !p.to().isBefore(from) && !p.from().isAfter(to))) {
            return;   // nothing stopped there: nothing to reopen
        }
        LocalDate start = from;
        LocalDate end = to;
        for (Period p : rows) {
            start = min(start, p.from());
            end = max(end, p.to());
        }
        int days = (int) ChronoUnit.DAYS.between(start, end) + 1;
        boolean[] on = new boolean[days];
        for (Period p : rows) {
            fill(on, p, start, days);
        }
        Arrays.fill(on, (int) ChronoUnit.DAYS.between(start, from), (int) ChronoUnit.DAYS.between(start, to) + 1, stopped);
        if (room == null) {
            jdbc.update("delete from " + table + " where hotel_id = ?", hotelId);
        } else {
            jdbc.update("delete from " + table + " where hotel_id = ? and room_code = ?", hotelId, room);
        }
        List<Object[]> inserts = new ArrayList<>();
        for (int d = 0; d < days; ) {
            int e = d + 1;
            while (e < days && on[e] == on[d]) {
                e++;
            }
            if (on[d]) {
                Date a = Date.valueOf(start.plusDays(d));
                Date b = Date.valueOf(start.plusDays(e - 1));
                inserts.add(room == null ? new Object[]{hotelId, a, b} : new Object[]{hotelId, room, a, b});
            }
            d = e;
        }
        jdbc.batchUpdate(room == null
                ? "insert into " + table + " (hotel_id, date_from, date_to) values (?, ?, ?)"
                : "insert into " + table + " (hotel_id, room_code, date_from, date_to) values (?, ?, ?, ?)", inserts);
    }

    // ================================================================ helpers

    /**
     * Rows of a period table in id order. {@code room} filters by room code (null = any);
     * {@code from}/{@code to} keep only rows overlapping that range (null = all).
     */
    private List<Period> periods(String table, String valueColumn, long hotelId, String room, LocalDate from, LocalDate to) {
        boolean hasRoom = !table.equals("stop_sales");
        StringBuilder sql = new StringBuilder("select id, ")
                .append(hasRoom ? "room_code" : "null")
                .append(", date_from, date_to, ")
                .append(valueColumn == null ? "0" : valueColumn)
                .append(" from ").append(table).append(" where hotel_id = ?");
        List<Object> args = new ArrayList<>(List.of(hotelId));
        if (room != null) {
            sql.append(" and room_code = ?");
            args.add(room);
        }
        if (from != null) {
            sql.append(" and date_to >= ? and date_from <= ?");
            args.add(Date.valueOf(from));
            args.add(Date.valueOf(to));
        }
        sql.append(" order by id");
        boolean mode = "mode".equals(valueColumn);
        return jdbc.query(sql.toString(), (rs, i) -> new Period(rs.getLong(1), rs.getString(2),
                rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                mode ? InventoryMode.valueOf(rs.getString(5)).ordinal() : rs.getInt(5)), args.toArray());
    }

    private static void apply(Period p, List<String> codes, LocalDate from, int days, int[][] target) {
        int a = Math.max(0, (int) ChronoUnit.DAYS.between(from, p.from()));
        int e = Math.min(days, (int) ChronoUnit.DAYS.between(from, p.to()) + 1);
        if (a >= e) {
            return;
        }
        for (int r : rooms(p.room(), codes)) {
            Arrays.fill(target[r], a, e, p.value());
        }
    }

    private static void fill(boolean[] target, Period p, LocalDate from, int days) {
        int a = Math.max(0, (int) ChronoUnit.DAYS.between(from, p.from()));
        int e = Math.min(days, (int) ChronoUnit.DAYS.between(from, p.to()) + 1);
        if (a < e) {
            Arrays.fill(target, a, e, true);
        }
    }

    private static int[] rooms(String code, List<String> codes) {
        if (code == null || ALL.equals(code)) {
            int[] all = new int[codes.size()];
            for (int i = 0; i < all.length; i++) {
                all[i] = i;
            }
            return all;
        }
        int r = codes.indexOf(code);
        return r < 0 ? new int[0] : new int[]{r};
    }

    private List<String> targets(long hotelId, String room) {
        List<String> all = roomCodes(hotelId);
        if (room == null || room.isBlank() || ALL.equals(room)) {
            return all;
        }
        require(all.contains(room), "habitación desconocida: " + room);
        return List.of(room);
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        require(from != null && to != null, "indica las fechas desde y hasta");
        require(!to.isBefore(from), "la fecha hasta es anterior a la fecha desde");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }
}
