package io.mateu.zcbe.backoffice.persistence;

import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.projection.ContractV3;
import io.mateu.zcbe.projection.HotelContract;
import tools.jackson.databind.json.JsonMapper;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Reads and writes whole hotel contracts (the write model) with plain JDBC: a contract is tens of
 * thousands of period rows, loaded in id order (later rows override earlier ones on projection).
 */
@Repository
public class ContractRepository {

    private static final int BATCH = 2_000;

    private final JdbcTemplate jdbc;

    public ContractRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Long> hotelIds() {
        return jdbc.queryForList("select id from hotel order by id", Long.class);
    }

    // ================================================================ load

    @Transactional(readOnly = true)
    public HotelContract load(long hotelId) {
        var hotel = jdbc.queryForMap("select * from hotel where id = ?", hotelId);
        List<HotelContract.AgeBand> bands = jdbc.query(
                "select from_age, to_age from child_band where hotel_id = ? order by from_age",
                (rs, i) -> new HotelContract.AgeBand(rs.getInt(1), rs.getInt(2)), hotelId);
        List<HotelContract.RoomType> rooms = jdbc.query(
                "select * from room_type where hotel_id = ? order by idx",
                (rs, i) -> new HotelContract.RoomType(rs.getString("code"), rs.getString("name"), rs.getInt("min_adults"),
                        rs.getInt("max_adults"), rs.getInt("max_children"), rs.getInt("max_infants"),
                        rs.getInt("min_occupancy"), rs.getInt("max_occupancy"), rs.getInt("included_adults"),
                        rs.getLong("allowed_occupancies")), hotelId);
        List<HotelContract.RatePlan> plans = jdbc.query(
                "select * from rate_plan where hotel_id = ? order by idx",
                (rs, i) -> new HotelContract.RatePlan(rs.getString("code"), rs.getString("name"),
                        PricingMode.valueOf(rs.getString("pricing_mode")), CommercialModel.valueOf(rs.getString("commercial")),
                        rs.getString("channels"), rs.getString("markets"), date(rs, "sell_from"), date(rs, "sell_to"),
                        rs.getInt("commission_bp"), ints(rs.getString("child_pct")), rs.getInt("infant_pct"),
                        rs.getString("adult_factors") == null ? null : ints(rs.getString("adult_factors")),
                        rs.getString("child_factors") == null ? null : pairs(rs.getString("child_factors")),
                        rs.getInt("infant_factor")), hotelId);
        List<HotelContract.PlanMarkup> markups = jdbc.query(
                "select plan_code, channel, bp, fixed_cents from plan_markup where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.PlanMarkup(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4)), hotelId);
        List<HotelContract.CancellationTier> cancellation = jdbc.query(
                "select * from cancellation_tier where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.CancellationTier(rs.getString("plan_code"),
                        DeadlineFrom.valueOf(rs.getString("deadline_from")), rs.getInt("days"), date(rs, "deadline_date"),
                        CancellationBasis.valueOf(rs.getString("basis")), rs.getInt("tier_value")), hotelId);
        List<HotelContract.PricePeriod> prices = jdbc.query(
                "select plan_code, room_code, board, date_from, date_to, slots from price_period where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.PricePeriod(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getDate(4).toLocalDate(), rs.getDate(5).toLocalDate(), ints(rs.getString(6))), hotelId);
        List<HotelContract.AllotmentPeriod> allotments = jdbc.query(
                "select room_code, date_from, date_to, units from allotment_period where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.AllotmentPeriod(rs.getString(1), rs.getDate(2).toLocalDate(),
                        rs.getDate(3).toLocalDate(), rs.getInt(4)), hotelId);
        List<HotelContract.InventoryModePeriod> modes = jdbc.query(
                "select room_code, date_from, date_to, mode from inventory_mode_period where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.InventoryModePeriod(rs.getString(1), rs.getDate(2).toLocalDate(),
                        rs.getDate(3).toLocalDate(), InventoryMode.valueOf(rs.getString(4))), hotelId);
        List<HotelContract.Dates> stopSales = jdbc.query(
                "select date_from, date_to from stop_sales where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.Dates(rs.getDate(1).toLocalDate(), rs.getDate(2).toLocalDate()), hotelId);
        List<HotelContract.RoomDates> roomStopSales = jdbc.query(
                "select room_code, date_from, date_to from room_stop_sales where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.RoomDates(rs.getString(1), rs.getDate(2).toLocalDate(), rs.getDate(3).toLocalDate()), hotelId);
        List<HotelContract.RestrictionPeriod> restrictions = jdbc.query(
                "select plan_code, room_code, date_from, date_to, kind, restriction_value from restriction_period where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.RestrictionPeriod(rs.getString(1), rs.getString(2), rs.getDate(3).toLocalDate(),
                        rs.getDate(4).toLocalDate(), RestrictionKind.valueOf(rs.getString(5)), rs.getLong(6)), hotelId);
        List<HotelContract.Package> packages = jdbc.query(
                "select * from hotel_package where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.Package(rs.getString("plans"), rs.getString("rooms"), rs.getString("boards"),
                        date(rs, "date_from"), date(rs, "date_to"), PostingRhythm.valueOf(rs.getString("rhythm")),
                        rs.getInt("weekdays"), rs.getInt("per_room"), rs.getInt("per_adult"), rs.getInt("per_child"),
                        rs.getInt("flat")), hotelId);
        List<HotelContract.Offer> offers = jdbc.query(
                "select * from offer where hotel_id = ? order by id",
                (rs, i) -> new HotelContract.Offer(OfferType.valueOf(rs.getString("type")), OfferEffect.valueOf(rs.getString("effect")),
                        rs.getInt("offer_value"), rs.getInt("stay_nights"), rs.getInt("pay_nights"), rs.getBoolean("combinable"),
                        rs.getInt("priority"), rs.getString("plans"), rs.getString("rooms"), rs.getString("boards"),
                        rs.getString("channels"), date(rs, "book_from"), date(rs, "book_to"), date(rs, "travel_from"),
                        date(rs, "travel_to"), rs.getInt("min_nights"), rs.getInt("max_nights"), rs.getInt("min_advance"),
                        rs.getInt("max_advance")), hotelId);
        int taxCents = ((Number) hotel.get("tax_cents")).intValue();
        ContractV3 v3 = loadV3(hotelId);
        return new HotelContract((int) hotelId, ((Number) hotel.get("destination_id")).intValue(),
                (String) hotel.get("name"), ((Number) hotel.get("stars")).intValue(), (String) hotel.get("currency"),
                ((Number) hotel.get("infant_max_age")).intValue(), bands, rooms, plans, markups, cancellation, prices,
                allotments, modes, stopSales, roomStopSales, restrictions, packages, offers,
                taxCents == 0 ? null : new HotelContract.TouristTax(taxCents, ((Number) hotel.get("tax_min_age")).intValue(),
                        ((Number) hotel.get("tax_max_nights")).intValue()), v3);
    }

    // ================================================================ model v3 part

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The hotel's v3 part, {@link ContractV3#EMPTY} if it has none. */
    @Transactional(readOnly = true)
    public ContractV3 loadV3(long hotelId) {
        List<String> doc = jdbc.queryForList("select document from contract_v3 where hotel_id = ?", String.class, hotelId);
        return doc.isEmpty() ? ContractV3.EMPTY : fromJson(doc.get(0));
    }

    /** Replaces the hotel's v3 part (in the caller's transaction; publishing is the caller's). */
    @Transactional
    public void saveV3(long hotelId, ContractV3 v3) {
        jdbc.update("delete from contract_v3 where hotel_id = ?", hotelId);
        jdbc.update("insert into contract_v3 (hotel_id, document, updated_at) values (?, ?, ?)", hotelId, toJson(v3),
                java.sql.Timestamp.from(java.time.Instant.now()));
    }

    public static String toJson(ContractV3 v3) {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(v3);
    }

    /** @throws IllegalArgumentException if the document is not a v3 contract part */
    public static ContractV3 fromJson(String json) {
        try {
            return JSON.readValue(json, ContractV3.class);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalArgumentException("not a valid v3 contract: " + e.getOriginalMessage());
        }
    }

    // ================================================================ insert (seed)

    @Transactional
    public void insertDestination(long id, String name, String profile) {
        jdbc.update("insert into destination (id, name, profile) values (?, ?, ?)", id, name, profile);
    }

    @Transactional
    public void insert(HotelContract c) {
        long h = c.hotelId();
        HotelContract.TouristTax tax = c.touristTax();
        jdbc.update("insert into hotel (id, destination_id, name, stars, currency, infant_max_age, tax_cents, tax_min_age, tax_max_nights)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                h, c.destinationId(), c.name(), c.stars(), c.currency(), c.infantMaxAge(),
                tax == null ? 0 : tax.cents(), tax == null ? 0 : tax.minAge(), tax == null ? 0 : tax.maxNights());
        batch("insert into child_band (hotel_id, from_age, to_age) values (?, ?, ?)", c.childBands(),
                b -> new Object[]{h, b.fromAge(), b.toAge()});
        List<Object[]> rooms = new ArrayList<>();
        for (int i = 0; i < c.rooms().size(); i++) {
            HotelContract.RoomType r = c.rooms().get(i);
            rooms.add(new Object[]{h, i, r.code(), r.name(), r.minAdults(), r.maxAdults(), r.maxChildren(), r.maxInfants(),
                    r.minOccupancy(), r.maxOccupancy(), r.includedAdults(), r.allowedOccupancies()});
        }
        jdbc.batchUpdate("insert into room_type (hotel_id, idx, code, name, min_adults, max_adults, max_children, max_infants,"
                + " min_occupancy, max_occupancy, included_adults, allowed_occupancies) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rooms);
        List<Object[]> plans = new ArrayList<>();
        for (int i = 0; i < c.plans().size(); i++) {
            HotelContract.RatePlan p = c.plans().get(i);
            plans.add(new Object[]{h, i, p.code(), p.name(), p.mode().name(), p.commercial().name(), p.channels(), p.markets(),
                    sqlDate(p.sellFrom()), sqlDate(p.sellTo()), p.commissionBp(), csv(p.childPct()), p.infantPct(),
                    p.adultFactors() == null ? null : csv(p.adultFactors()),
                    p.childFactors() == null ? null : pairsCsv(p.childFactors()), p.infantFactor()});
        }
        jdbc.batchUpdate("insert into rate_plan (hotel_id, idx, code, name, pricing_mode, commercial, channels, markets, sell_from,"
                + " sell_to, commission_bp, child_pct, infant_pct, adult_factors, child_factors, infant_factor)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", plans);
        batch("insert into plan_markup (hotel_id, plan_code, channel, bp, fixed_cents) values (?, ?, ?, ?, ?)", c.markups(),
                m -> new Object[]{h, m.plan(), m.channel(), m.bp(), m.fixedCents()});
        batch("insert into cancellation_tier (hotel_id, plan_code, deadline_from, days, deadline_date, basis, tier_value)"
                        + " values (?, ?, ?, ?, ?, ?, ?)", c.cancellation(),
                t -> new Object[]{h, t.plan(), t.from().name(), t.days(), sqlDate(t.date()), t.basis().name(), t.value()});
        batch("insert into price_period (hotel_id, plan_code, room_code, board, date_from, date_to, slots) values (?, ?, ?, ?, ?, ?, ?)",
                c.prices(), p -> new Object[]{h, p.plan(), p.room(), p.board(), sqlDate(p.from()), sqlDate(p.to()), csv(p.slots())});
        batch("insert into allotment_period (hotel_id, room_code, date_from, date_to, units) values (?, ?, ?, ?, ?)",
                c.allotments(), a -> new Object[]{h, a.room(), sqlDate(a.from()), sqlDate(a.to()), a.units()});
        batch("insert into inventory_mode_period (hotel_id, room_code, date_from, date_to, mode) values (?, ?, ?, ?, ?)",
                c.inventoryModes(), m -> new Object[]{h, m.room(), sqlDate(m.from()), sqlDate(m.to()), m.mode().name()});
        batch("insert into stop_sales (hotel_id, date_from, date_to) values (?, ?, ?)",
                c.stopSales(), d -> new Object[]{h, sqlDate(d.from()), sqlDate(d.to())});
        batch("insert into room_stop_sales (hotel_id, room_code, date_from, date_to) values (?, ?, ?, ?)",
                c.roomStopSales(), d -> new Object[]{h, d.room(), sqlDate(d.from()), sqlDate(d.to())});
        batch("insert into restriction_period (hotel_id, plan_code, room_code, date_from, date_to, kind, restriction_value)"
                        + " values (?, ?, ?, ?, ?, ?, ?)", c.restrictions(),
                r -> new Object[]{h, r.plan(), r.room(), sqlDate(r.from()), sqlDate(r.to()), r.kind().name(), r.value()});
        batch("insert into hotel_package (hotel_id, plans, rooms, boards, date_from, date_to, rhythm, weekdays, per_room,"
                        + " per_adult, per_child, flat) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", c.packages(),
                k -> new Object[]{h, k.plans(), k.rooms(), k.boards(), sqlDate(k.from()), sqlDate(k.to()), k.rhythm().name(),
                        k.weekdays(), k.perRoom(), k.perAdult(), k.perChild(), k.flat()});
        batch("insert into offer (hotel_id, type, effect, offer_value, stay_nights, pay_nights, combinable, priority, plans, rooms,"
                        + " boards, channels, book_from, book_to, travel_from, travel_to, min_nights, max_nights, min_advance, max_advance)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", c.offers(),
                o -> new Object[]{h, o.type().name(), o.effect().name(), o.value(), o.stayNights(), o.payNights(), o.combinable(),
                        o.priority(), o.plans(), o.rooms(), o.boards(), o.channels(), sqlDate(o.bookFrom()), sqlDate(o.bookTo()),
                        sqlDate(o.travelFrom()), sqlDate(o.travelTo()), o.minNights(), o.maxNights(), o.minAdvance(), o.maxAdvance()});
    }

    private <T> void batch(String sql, List<T> rows, Function<T, Object[]> mapper) {
        List<Object[]> args = new ArrayList<>(Math.min(rows.size(), BATCH));
        for (T row : rows) {
            args.add(mapper.apply(row));
            if (args.size() == BATCH) {
                jdbc.batchUpdate(sql, args);
                args.clear();
            }
        }
        if (!args.isEmpty()) {
            jdbc.batchUpdate(sql, args);
        }
    }

    // ================================================================ helpers

    private static LocalDate date(ResultSet rs, String column) throws SQLException {
        Date d = rs.getDate(column);
        return d == null ? null : d.toLocalDate();
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    public static String csv(int[] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            sb.append(i == 0 ? "" : ",").append(v[i]);
        }
        return sb.toString();
    }

    public static int[] ints(String csv) {
        if (csv == null || csv.isBlank()) {
            return new int[0];
        }
        String[] p = csv.split(",");
        int[] v = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            v[i] = Integer.parseInt(p[i].trim());
        }
        return v;
    }

    static String pairsCsv(int[][] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            sb.append(i == 0 ? "" : ";").append(v[i][0]).append('/').append(v[i][1]);
        }
        return sb.toString();
    }

    public static int[][] pairs(String s) {
        if (s.isBlank()) {
            return new int[0][2];
        }
        String[] bands = s.split(";");
        int[][] v = new int[bands.length][2];
        for (int i = 0; i < bands.length; i++) {
            String[] p = bands[i].split("/");
            v[i][0] = Integer.parseInt(p[0].trim());
            v[i][1] = Integer.parseInt(p[1].trim());
        }
        return v;
    }
}
