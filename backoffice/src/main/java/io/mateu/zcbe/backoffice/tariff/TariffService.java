package io.mateu.zcbe.backoffice.tariff;

import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.tariff.Tariff.AdultFactor;
import io.mateu.zcbe.backoffice.tariff.Tariff.ChildSupplement;
import io.mateu.zcbe.backoffice.tariff.Tariff.Inherited;
import io.mateu.zcbe.backoffice.tariff.Tariff.Markup;
import io.mateu.zcbe.backoffice.tariff.Tariff.Restriction;
import io.mateu.zcbe.backoffice.tariff.Tariff.Season;
import io.mateu.zcbe.backoffice.tariff.Tariff.Supplement;
import io.mateu.zcbe.backoffice.tariff.Tariff.Tier;
import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.projection.HotelContract;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;
import io.mateu.zcbe.projection.HotelProjector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Loads a tariff from the write model, keeps drafts, validates and publishes it.
 *
 * <p>Validation and publication run the same code: write the tariff into the write model inside a
 * transaction, project the whole hotel into its binary snapshot (exactly what the search nodes will
 * load) and then roll back (validate) or commit and bump the hotel's contract version (publish). A
 * tariff the projector rejects is never published.
 */
@Service
public class TariffService {

    private static final String[] MONTHS = {"ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic"};

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ContractRepository contracts;
    private final ContractEvents events;
    private final JsonMapper json = JsonMapper.builder().build();
    private final LocalDate horizonFrom;
    private final int horizonDays;

    public TariffService(JdbcTemplate jdbc, TransactionTemplate tx, ContractRepository contracts, ContractEvents events,
                         @Value("${zcbe.horizon.from:2027-01-01}") String horizonFrom,
                         @Value("${zcbe.horizon.days:365}") int horizonDays) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.contracts = contracts;
        this.events = events;
        this.horizonFrom = LocalDate.parse(horizonFrom);
        this.horizonDays = horizonDays;
    }

    /** Outcome of a validation or a publication. */
    public record Report(boolean ok, List<String> errors, List<String> warnings, long snapshotBytes, long version,
                         int priceRows) {
    }

    // ================================================================ drafts

    /** The draft if there is one, else the published tariff. */
    public Tariff load(long ratePlanId) {
        List<String> body = jdbc.queryForList("select body from tariff_draft where rate_plan_id = ?", String.class, ratePlanId);
        return body.isEmpty() ? published(ratePlanId) : json.readValue(body.get(0), Tariff.class);
    }

    public LocalDateTime draftSavedAt(long ratePlanId) {
        List<Timestamp> at = jdbc.queryForList("select saved_at from tariff_draft where rate_plan_id = ?", Timestamp.class, ratePlanId);
        return at.isEmpty() ? null : at.get(0).toLocalDateTime();
    }

    public LocalDateTime saveDraft(Tariff t) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        String body = json.writeValueAsString(t);
        tx.executeWithoutResult(s -> {
            jdbc.update("delete from tariff_draft where rate_plan_id = ?", t.getRatePlanId());
            jdbc.update("insert into tariff_draft (rate_plan_id, body, saved_at) values (?, ?, ?)",
                    t.getRatePlanId(), body, Timestamp.valueOf(now));
        });
        return now;
    }

    public void discardDraft(long ratePlanId) {
        jdbc.update("delete from tariff_draft where rate_plan_id = ?", ratePlanId);
    }

    // ================================================================ validate / publish

    public Report validate(Tariff t) {
        return run(t, false);
    }

    public Report publish(Tariff t) {
        return run(t, true);
    }

    private Report run(Tariff t, boolean publish) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        check(t, errors, warnings);
        if (!errors.isEmpty()) {
            return new Report(false, errors, warnings, 0, 0, 0);
        }
        Report report = tx.execute(status -> {
            int rows = write(t);
            long version = jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, t.getHotelId())
                    + (publish ? 1 : 0);
            long bytes;
            try {
                HotelContract contract = contracts.load(t.getHotelId());
                HotelSnapshot snapshot = HotelProjector.project(contract, (int) horizonFrom.toEpochDay(), horizonDays);
                bytes = SnapshotCodec.encode(snapshot, version).length;
            } catch (RuntimeException e) {
                status.setRollbackOnly();
                return new Report(false, List.of("El motor rechaza la tarifa: " + e.getMessage()), warnings, 0, 0, rows);
            }
            if (publish) {
                jdbc.update("update hotel set contract_version = ? where id = ?", version, t.getHotelId());
                events.contractPublished(t.getHotelId(), version);   // outbox: the search nodes get the new snapshot
                jdbc.update("delete from tariff_draft where rate_plan_id = ?", t.getRatePlanId());
            } else {
                status.setRollbackOnly();
            }
            return new Report(true, List.of(), warnings, bytes, version, rows);
        });
        return report;
    }

    void check(Tariff t, List<String> errors, List<String> warnings) {
        if (t.getName() == null || t.getName().isBlank()) {
            errors.add("La tarifa necesita un nombre.");
        }
        if (t.getSellFrom() != null && t.getSellTo() != null && t.getSellFrom().isAfter(t.getSellTo())) {
            errors.add("La ventana de venta termina antes de empezar.");
        }
        List<Season> seasons = sortedSeasons(t);
        if (seasons.isEmpty()) {
            errors.add("La tarifa no tiene temporadas.");
        }
        for (int i = 0; i < seasons.size(); i++) {
            Season s = seasons.get(i);
            String n = s.getName() == null || s.getName().isBlank() ? s.getId() : s.getName();
            if (s.getDateFrom() == null || s.getDateTo() == null) {
                errors.add("Temporada " + n + ": faltan fechas.");
                continue;
            }
            if (s.getDateFrom().isAfter(s.getDateTo())) {
                errors.add("Temporada " + n + ": termina antes de empezar.");
            }
            if (i > 0 && seasons.get(i - 1).getDateTo() != null && !s.getDateFrom().isAfter(seasons.get(i - 1).getDateTo())) {
                errors.add("Las temporadas " + seasons.get(i - 1).getName() + " y " + n + " se solapan.");
            }
            if (i > 0 && seasons.get(i - 1).getDateTo() != null && s.getDateFrom().isAfter(seasons.get(i - 1).getDateTo().plusDays(1))) {
                warnings.add("Hueco sin precio entre " + seasons.get(i - 1).getName() + " y " + n + ".");
            }
            boolean any = false;
            for (Map.Entry<String, Integer> e : t.getPrices().entrySet()) {
                if (e.getKey().endsWith("|" + s.getId()) && e.getValue() != null && e.getValue() > 0) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                warnings.add("Temporada " + n + " sin ningún precio: no se venderá.");
            }
        }
        for (Map.Entry<String, Integer> e : t.getPrices().entrySet()) {
            if (e.getValue() != null && (e.getValue() < 0 || e.getValue() > Limits.MAX_PRICE_CENTS)) {
                errors.add("Precio fuera de rango en " + e.getKey().replace('|', ' ') + ".");
            }
        }
        for (Restriction r : t.getRestrictions()) {
            if (r.getKind() == null || r.getDateFrom() == null || r.getDateTo() == null || r.getDateFrom().isAfter(r.getDateTo())) {
                errors.add("Restricción incompleta o con fechas al revés.");
            }
        }
        for (Tier c : t.getCancellation()) {
            if (c.getBasis() == null || c.getDeadlineFrom() == null) {
                errors.add("Tramo de cancelación incompleto.");
            } else if (c.getDeadlineFrom() == DeadlineFrom.ABSOLUTE && c.getDeadlineDate() == null) {
                errors.add("Tramo de cancelación con plazo absoluto sin fecha.");
            }
        }
        if (!t.getMarkups().isEmpty() && t.getCommercial() == CommercialModel.COMMISSIONABLE) {
            warnings.add("Los markups solo se aplican a tarifas netas; esta es comisionable.");
        }
        for (Supplement s : t.getSupplements()) {
            if (s.getRhythm() == null) {
                errors.add("Suplemento sin indicar cuándo se cobra.");
            }
        }
    }

    // ================================================================ read the published tariff

    Tariff published(long ratePlanId) {
        Map<String, Object> plan = jdbc.queryForMap("select * from rate_plan where id = ?", ratePlanId);
        long hotelId = ((Number) plan.get("hotel_id")).longValue();
        String code = (String) plan.get("code");
        Map<String, Object> hotel = jdbc.queryForMap("select name, currency from hotel where id = ?", hotelId);

        Tariff t = new Tariff();
        t.setRatePlanId(ratePlanId);
        t.setHotelId(hotelId);
        t.setHotelName((String) hotel.get("name"));
        t.setCurrency((String) hotel.get("currency"));
        t.setCode(code);
        t.setName((String) plan.get("name"));
        t.setPricingMode(PricingMode.valueOf((String) plan.get("pricing_mode")));
        t.setCommercial(CommercialModel.valueOf((String) plan.get("commercial")));
        t.setChannels((String) plan.get("channels"));
        t.setMarkets((String) plan.get("markets"));
        t.setSellFrom(date(plan.get("sell_from")));
        t.setSellTo(date(plan.get("sell_to")));
        t.setCommissionBp(((Number) plan.get("commission_bp")).intValue());
        t.setInfantPct(((Number) plan.get("infant_pct")).intValue());
        t.setInfantFactor(((Number) plan.get("infant_factor")).intValue());

        jdbc.query("select code, name from room_type where hotel_id = ? order by idx", rs -> {
            t.getRoomCodes().add(rs.getString(1));
            t.getRoomNames().add(rs.getString(2));
        }, hotelId);
        jdbc.query("select from_age, to_age from child_band where hotel_id = ? order by from_age",
                rs -> {
                    t.getBandLabels().add(rs.getInt(1) + "–" + rs.getInt(2));
                }, hotelId);

        // occupancy supplements
        int[] childPct = ContractRepository.ints((String) plan.get("child_pct"));
        String cf = (String) plan.get("child_factors");
        int[][] childFactors = cf == null ? new int[0][2] : ContractRepository.pairs(cf);
        for (int b = 0; b < t.getBandLabels().size(); b++) {
            t.getChildren().add(new ChildSupplement(t.getBandLabels().get(b),
                    pct(b < childPct.length ? childPct[b] : 0),
                    pct(b < childFactors.length ? childFactors[b][0] : 0),
                    pct(b < childFactors.length ? childFactors[b][1] : 0)));
        }
        String af = (String) plan.get("adult_factors");
        int[] adultFactors = af == null ? new int[]{10000, 10000, 10000, 10000, 10000} : ContractRepository.ints(af);
        String[] positions = {"uso individual", "1.º", "2.º", "3.º", "4.º y siguientes"};
        for (int i = 0; i < positions.length; i++) {
            t.getAdultFactors().add(new AdultFactor(positions[i], pct(i < adultFactors.length ? adultFactors[i] : 10000)));
        }

        // seasons and prices: one season per distinct date range of the plan's price periods
        record Row(String room, String board, LocalDate from, LocalDate to, int[] slots) {
        }
        List<Row> rows = jdbc.query("select room_code, board, date_from, date_to, slots from price_period"
                        + " where hotel_id = ? and plan_code = ? order by id",
                (rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                        ContractRepository.ints(rs.getString(5))), hotelId, code);
        TreeMap<LocalDate, LocalDate> ranges = new TreeMap<>();
        for (Row r : rows) {
            ranges.merge(r.from(), r.to(), (a, b) -> a.isAfter(b) ? a : b);
        }
        Map<String, String> seasonOf = new LinkedHashMap<>();
        int n = 0;
        for (Map.Entry<LocalDate, LocalDate> e : ranges.entrySet()) {
            String id = "S" + (++n);
            t.getSeasons().add(new Season(id, seasonName(e.getKey(), e.getValue()), e.getKey(), e.getValue()));
            seasonOf.put(e.getKey().toString(), id);
        }
        for (Row r : rows) {         // id order: a later period overrides an earlier one, as in the projector
            String season = seasonOf.get(r.from().toString());
            for (String room : expand(r.room(), t.getRoomCodes())) {
                for (String board : expand(r.board(), boardCodes())) {
                    for (int s = 0; s < r.slots().length; s++) {
                        if (r.slots()[s] > 0) {
                            t.getPrices().put(Tariff.key(room, board, s, season), r.slots()[s]);
                        } else {
                            t.getPrices().remove(Tariff.key(room, board, s, season));
                        }
                    }
                }
            }
        }

        // the tariff's own rules, and the hotel's that also apply to it
        jdbc.query("select plan_code, room_code, date_from, date_to, kind, restriction_value from restriction_period"
                + " where hotel_id = ? and plan_code in (?, '*') order by id", rs -> {
            Restriction r = new Restriction(rs.getString(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                    RestrictionKind.valueOf(rs.getString(5)), rs.getLong(6));
            if (code.equals(rs.getString(1))) {
                t.getRestrictions().add(r);
            } else {
                t.getInherited().add(new Inherited("Restricción", r.getKind() + " = " + r.getValue() + " · habitación "
                        + r.getRoom() + " · " + r.getDateFrom() + " a " + r.getDateTo()));
            }
        }, hotelId, code);
        jdbc.query("select plan_code, deadline_from, days, deadline_date, basis, tier_value from cancellation_tier"
                + " where hotel_id = ? and plan_code in (?, '*') order by id", rs -> {
            Tier c = new Tier(DeadlineFrom.valueOf(rs.getString(2)), rs.getInt(3), date(rs.getDate(4)),
                    CancellationBasis.valueOf(rs.getString(5)), rs.getInt(6));
            if (code.equals(rs.getString(1))) {
                t.getCancellation().add(c);
            } else {
                t.getInherited().add(new Inherited("Cancelación", c.getBasis() + " " + c.getValue() + " · "
                        + c.getDays() + " días desde " + c.getDeadlineFrom()));
            }
        }, hotelId, code);
        jdbc.query("select plan_code, channel, bp, fixed_cents from plan_markup where hotel_id = ? and plan_code in (?, '*') order by id", rs -> {
            Markup m = new Markup(rs.getString(2), pct(rs.getInt(3)), rs.getInt(4) / 100.0);
            if (code.equals(rs.getString(1))) {
                t.getMarkups().add(m);
            } else {
                t.getInherited().add(new Inherited("Markup", m.getPct() + " % + " + m.getFixed() + " € · canal " + m.getChannel()));
            }
        }, hotelId, code);
        jdbc.query("select plans, rooms, boards, date_from, date_to, rhythm, weekdays, per_room, per_adult, per_child, flat"
                + " from hotel_package where hotel_id = ? order by id", rs -> {
            String plans = rs.getString(1);
            Supplement s = new Supplement(rs.getString(2), rs.getString(3), date(rs.getDate(4)), date(rs.getDate(5)),
                    PostingRhythm.valueOf(rs.getString(6)), rs.getInt(7), rs.getInt(8) / 100.0, rs.getInt(9) / 100.0,
                    rs.getInt(10) / 100.0, rs.getInt(11) / 100.0);
            if (code.equals(plans)) {
                t.getSupplements().add(s);
            } else if (appliesTo(plans, code)) {
                t.getInherited().add(new Inherited("Suplemento", describe(s) + " · tarifas " + plans));
            }
        }, hotelId);
        jdbc.query("select type, effect, offer_value, plans, book_from, book_to, travel_from, travel_to from offer"
                + " where hotel_id = ? order by priority, id", rs -> {
            if (appliesTo(rs.getString(4), code)) {
                t.getInherited().add(new Inherited("Oferta", rs.getString(1) + " · " + rs.getString(2) + " " + rs.getInt(3)
                        + " · reserva " + range(rs.getDate(5), rs.getDate(6)) + " · estancia " + range(rs.getDate(7), rs.getDate(8))));
            }
        }, hotelId);
        return t;
    }

    // ================================================================ write the tariff

    /** Replaces the tariff in the write model; returns the number of price rows written. */
    int write(Tariff t) {
        long hotel = t.getHotelId();
        String code = t.getCode();
        int[] childPct = new int[t.getChildren().size()];
        StringBuilder childFactors = new StringBuilder();
        for (int b = 0; b < childPct.length; b++) {
            ChildSupplement c = t.getChildren().get(b);
            childPct[b] = bp(c.getExtraAdultPct());
            childFactors.append(b == 0 ? "" : ";").append(bp(c.getFirstChildPct())).append('/').append(bp(c.getOtherChildPct()));
        }
        int[] adult = t.getAdultFactors().stream().mapToInt(a -> bp(a.getPct())).toArray();
        boolean perPerson = t.getPricingMode() == PricingMode.PER_PERSON;
        jdbc.update("update rate_plan set name = ?, commercial = ?, channels = ?, markets = ?, sell_from = ?, sell_to = ?,"
                        + " commission_bp = ?, child_pct = ?, infant_pct = ?, adult_factors = ?, child_factors = ?, infant_factor = ?"
                        + " where id = ?",
                t.getName(), t.getCommercial().name(), blankToAll(t.getChannels()), blankToAll(t.getMarkets()),
                sql(t.getSellFrom()), sql(t.getSellTo()), t.getCommissionBp(), ContractRepository.csv(childPct), t.getInfantPct(),
                perPerson ? ContractRepository.csv(adult) : null, perPerson ? childFactors.toString() : null,
                t.getInfantFactor(), t.getRatePlanId());

        jdbc.update("delete from price_period where hotel_id = ? and plan_code = ?", hotel, code);
        List<Object[]> prices = new ArrayList<>();
        // every slot the write model can hold, not only the ones the editor shows: prices of child
        // slots without an age band are kept as they were (the engine ignores them)
        int slots = t.getPricingMode() == PricingMode.OCCUPANCY_TABLE ? 6 + Limits.MAX_BANDS : t.slots();
        for (Season s : sortedSeasons(t)) {
            for (String room : t.getRoomCodes()) {
                for (String board : boardCodes()) {
                    int[] v = new int[slots];
                    int last = -1;
                    for (int k = 0; k < slots; k++) {
                        Integer cents = t.getPrices().get(Tariff.key(room, board, k, s.getId()));
                        v[k] = cents == null ? 0 : cents;
                        if (v[k] > 0) {
                            last = k;
                        }
                    }
                    if (last < 0 || v[t.getPricingMode() == PricingMode.OCCUPANCY_TABLE ? first(v) : 0] <= 0) {
                        continue;                       // not for sale in this season
                    }
                    prices.add(new Object[]{hotel, code, room, board, sql(s.getDateFrom()), sql(s.getDateTo()),
                            ContractRepository.csv(Arrays.copyOf(v, last + 1))});
                }
            }
        }
        jdbc.batchUpdate("insert into price_period (hotel_id, plan_code, room_code, board, date_from, date_to, slots)"
                + " values (?, ?, ?, ?, ?, ?, ?)", prices);

        jdbc.update("delete from restriction_period where hotel_id = ? and plan_code = ?", hotel, code);
        for (Restriction r : t.getRestrictions()) {
            jdbc.update("insert into restriction_period (hotel_id, plan_code, room_code, date_from, date_to, kind, restriction_value)"
                            + " values (?, ?, ?, ?, ?, ?, ?)", hotel, code, blankToAll(r.getRoom()), sql(r.getDateFrom()),
                    sql(r.getDateTo()), r.getKind().name(), r.getValue());
        }
        jdbc.update("delete from cancellation_tier where hotel_id = ? and plan_code = ?", hotel, code);
        for (Tier c : t.getCancellation()) {
            jdbc.update("insert into cancellation_tier (hotel_id, plan_code, deadline_from, days, deadline_date, basis, tier_value)"
                            + " values (?, ?, ?, ?, ?, ?, ?)", hotel, code, c.getDeadlineFrom().name(), c.getDays(),
                    sql(c.getDeadlineDate()), c.getBasis().name(), c.getValue());
        }
        jdbc.update("delete from plan_markup where hotel_id = ? and plan_code = ?", hotel, code);
        for (Markup m : t.getMarkups()) {
            jdbc.update("insert into plan_markup (hotel_id, plan_code, channel, bp, fixed_cents) values (?, ?, ?, ?, ?)",
                    hotel, code, blankToAll(m.getChannel()), bp(m.getPct()), cents(m.getFixed()));
        }
        jdbc.update("delete from hotel_package where hotel_id = ? and plans = ?", hotel, code);
        for (Supplement s : t.getSupplements()) {
            jdbc.update("insert into hotel_package (hotel_id, plans, rooms, boards, date_from, date_to, rhythm, weekdays,"
                            + " per_room, per_adult, per_child, flat) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    hotel, code, blankToAll(s.getRooms()), blankToAll(s.getBoards()), sql(s.getDateFrom()), sql(s.getDateTo()),
                    s.getRhythm().name(), s.getWeekdays(), cents(s.getPerRoom()), cents(s.getPerAdult()),
                    cents(s.getPerChild()), cents(s.getFlat()));
        }
        return prices.size();
    }

    // ================================================================ helpers

    public static List<String> boardCodes() {
        return Arrays.stream(Board.values()).map(Enum::name).toList();
    }

    static List<Season> sortedSeasons(Tariff t) {
        List<Season> s = new ArrayList<>(t.getSeasons());
        s.sort(Comparator.comparing(Season::getDateFrom, Comparator.nullsLast(Comparator.naturalOrder())));
        return s;
    }

    static String seasonName(LocalDate from, LocalDate to) {
        String a = MONTHS[from.getMonthValue() - 1];
        String b = MONTHS[to.getMonthValue() - 1];
        boolean wholeMonths = from.getDayOfMonth() == 1 && to.plusDays(1).getDayOfMonth() == 1;
        if (!wholeMonths) {
            return from.getDayOfMonth() + " " + a + " – " + to.getDayOfMonth() + " " + b;
        }
        return a.equals(b) && from.getYear() == to.getYear() ? cap(a) : cap(a) + "–" + b;
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static int first(int[] v) {
        for (int k = 0; k < v.length; k++) {
            if (v[k] > 0) {
                return k;
            }
        }
        return 0;
    }

    private static List<String> expand(String code, List<String> all) {
        return code == null || HotelContract.ALL.equals(code) ? all : List.of(code);
    }

    private static boolean appliesTo(String plans, String code) {
        return HotelContract.ALL.equals(plans) || Arrays.asList(plans.split(",")).contains(code);
    }

    private static String describe(Supplement s) {
        return s.getRhythm() + " · " + s.getPerAdult() + " €/adulto · regímenes " + s.getBoards() + " · "
                + range(s.getDateFrom(), s.getDateTo());
    }

    private static String range(Object from, Object to) {
        return (from == null ? "…" : from.toString()) + " a " + (to == null ? "…" : to.toString());
    }

    private static String blankToAll(String s) {
        return s == null || s.isBlank() ? HotelContract.ALL : s.trim();
    }

    private static LocalDate date(Object o) {
        return o == null ? null : o instanceof Date d ? d.toLocalDate() : (LocalDate) o;
    }

    private static Date sql(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    static double pct(int bp) {
        return bp / 100.0;
    }

    static int bp(double pct) {
        return (int) Math.round(pct * 100);
    }

    static int cents(double euros) {
        return (int) Math.round(euros * 100);
    }
}
