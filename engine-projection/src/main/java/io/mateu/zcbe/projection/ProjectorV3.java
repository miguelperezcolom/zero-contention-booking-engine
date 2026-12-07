package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.Money;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.projection.HotelContract.RestrictionPeriod;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.mateu.zcbe.core.HotelSnapshotBuilder.POS_INFANT;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.POS_SINGLE;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.POS_UNIT;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.posAdult;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.posChild;

/**
 * Projects the v3 part of a contract ({@link ContractV3}) into the builder, after the v2 part.
 *
 * <p>Prices: a plan with room or board supplements, position rules or a derived plan gets a full
 * price table (room × board × day × slot), built from its price periods, then room supplements,
 * board supplements and position rules in that order (derived plans start from their parent's
 * resolved table); the table is then written over the builder's prices. Amounts are rounded half up
 * to the cent at every step.
 */
final class ProjectorV3 {

    private final HotelProjector.Projection p;
    private final HotelContract c;
    private final ContractV3 v;
    private final HotelSnapshotBuilder b;
    private final int days;
    private final int boards = Board.values().length;
    private final List<String> pools = new ArrayList<>();
    private final List<String> uses = new ArrayList<>();
    private final Map<Integer, int[][][][]> tables = new HashMap<>();

    ProjectorV3(HotelProjector.Projection projection) {
        this.p = projection;
        this.c = projection.c;
        this.v = projection.c.v3();
        this.b = projection.b;
        this.days = projection.end - projection.first;
        pools.add("HOUSE");
        uses.add(HotelContract.ALL);
        v.pools().forEach(x -> pools.add(x.code()));
        v.uses().forEach(x -> uses.add(x.code()));
    }

    void run() {
        positionalPlans();
        audiences();
        inventory();
        prices();
        offers();
        extras();
        money();
    }

    // ---------------------------------------------------------------- plans

    private void positionalPlans() {
        for (ContractV3.PositionalPlan pp : v.positionalPlans()) {
            int plan = p.plan(pp.plan());
            b.positional(plan, pp.perUnit(), pp.singleUse());
            if (pp.bandToAges() != null && pp.bandToAges().length > 0) {
                b.planBands(plan, pp.infantMaxAge() == null ? -1 : pp.infantMaxAge(), pp.bandToAges());
            }
        }
    }

    private void audiences() {
        for (ContractV3.PlanAudience a : v.audiences()) {
            int plan = p.plan(a.plan());
            b.audience(plan, a.client(), a.clientGroup(), mask(a.agentTypes()), mask(a.saleScopes()));
            if (a.markets() != null && !HotelContract.ALL.equals(a.markets().trim())) {
                b.markets(plan, numbers(a.markets()));
            }
            if (a.sellFrom() != null || a.sellTo() != null) {
                b.sellWindowMinutes(plan, a.sellFrom() == null ? HotelSnapshotBuilder.OPEN_START : minute(a.sellFrom()),
                        a.sellTo() == null ? HotelSnapshotBuilder.OPEN_END : minute(a.sellTo()));
            }
        }
    }

    // ---------------------------------------------------------------- inventory

    private void inventory() {
        for (ContractV3.Pool pool : v.pools()) {
            b.pool(pools.indexOf(pool.code()), pool.boundToHouse());
        }
        for (ContractV3.Use use : v.uses()) {
            b.use(uses.indexOf(use.code()), occupancies(use.occupancies()));
        }
        for (ContractV3.Distribution d : v.distributions()) {
            b.distribution(pool(d.pool()), p.room(d.room()), use(d.use()));
        }
        for (ContractV3.Distribution d : v.distributions()) {
            if (d.fallbackRoom() != null) {
                b.fallback(pool(d.pool()), p.room(d.room()), use(d.use()), p.room(d.fallbackRoom()),
                        use(d.fallbackUse() == null ? HotelContract.ALL : d.fallbackUse()));
            }
        }
        for (ContractV3.PoolAllotment a : v.poolAllotments()) {
            if (a.max() > 0 && a.units() > a.max()) {
                throw new IllegalArgumentException("allotment of " + a.pool() + "/" + a.room() + " above its max: "
                        + a.units() + " > " + a.max());
            }
            if (p.clip(a.from(), a.to())) {
                b.allotment(pool(a.pool()), p.room(a.room()), use(a.use()), p.from, p.to, a.units());
            }
        }
        for (ContractV3.PoolMode m : v.poolModes()) {
            if (p.clip(m.from(), m.to())) {
                b.inventoryMode(pool(m.pool()), p.room(m.room()), use(m.use()), p.from, p.to, m.mode());
            }
        }
        for (ContractV3.PlanPool pp : v.planPools()) {
            b.planPool(p.plan(pp.plan()), pool(pp.pool()), pp.shareBp());
        }
        for (ContractV3.DerivedPlan d : v.derivedPlans()) {
            if (d.inheritInventory()) {
                for (ContractV3.PlanPool pp : v.planPools()) {
                    if (pp.plan().equals(d.parent())) {
                        b.planPool(p.plan(d.plan()), pool(pp.pool()), pp.shareBp());
                    }
                }
            }
            if (d.inheritRestrictions()) {
                for (RestrictionPeriod r : c.restrictions()) {
                    if (d.parent().equals(r.plan()) && p.clip(r.from(), r.to())) {
                        p.restriction(new RestrictionPeriod(d.plan(), r.room(), r.from(), r.to(), r.kind(), r.value()));
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- prices

    private void prices() {
        List<Integer> resolved = new ArrayList<>();
        for (ContractV3.RoomSupplement s : v.roomSupplements()) {
            add(resolved, p.plan(s.plan()));
        }
        for (ContractV3.BoardSupplement s : v.boardSupplements()) {
            add(resolved, p.plan(s.plan()));
        }
        for (ContractV3.PositionRule r : v.positionRules()) {
            add(resolved, p.plan(r.plan()));
        }
        for (ContractV3.DerivedPlan d : v.derivedPlans()) {
            add(resolved, p.plan(d.plan()));
        }
        for (int plan : resolved) {
            int[][][][] t = table(plan);
            write(plan, t);
        }
    }

    private static void add(List<Integer> list, int plan) {
        if (!list.contains(plan)) {
            list.add(plan);
        }
    }

    /** Resolved prices of a plan: [room][board][day][slot]. */
    private int[][][][] table(int plan) {
        int[][][][] t = tables.get(plan);
        if (t != null) {
            return t;
        }
        String code = c.plans().get(plan).code();
        ContractV3.DerivedPlan derived = v.derivedPlans().stream().filter(d -> d.plan().equals(code)).findFirst().orElse(null);
        if (derived != null) {
            int parent = p.plan(derived.parent());
            if (mode(parent) != mode(plan)) {
                throw new IllegalArgumentException("derived plan " + code + " must have the pricing mode of " + derived.parent());
            }
            if (parent == plan) {
                throw new IllegalArgumentException("plan " + code + " cannot derive from itself");
            }
            t = derive(table(parent), derived, mainSlots(plan));
        } else {
            t = fromPeriods(plan);
        }
        int rooms = c.rooms().size();
        for (ContractV3.RoomSupplement s : v.roomSupplements()) {
            if (p.plan(s.plan()) == plan) {
                int room = p.room(s.room());
                int base = p.room(s.baseRoom());
                for (int bo = 0; bo < boards; bo++) {
                    for (int d = 0; d < days; d++) {
                        int[] from = t[base][bo][d];
                        int[] to = t[room][bo][d];
                        for (int k = 0; k < to.length; k++) {
                            to[k] = percent(from[k], s.bp());
                        }
                        for (int k : mainSlots(plan)) {
                            if (to[k] > 0) {
                                to[k] += s.cents();
                            }
                        }
                    }
                }
            }
        }
        for (ContractV3.BoardSupplement s : v.boardSupplements()) {
            if (p.plan(s.plan()) == plan) {
                int board = p.boardIndex(s.board());
                int base = p.boardIndex(s.baseBoard());
                for (int r = 0; r < rooms; r++) {
                    int included = c.rooms().get(r).includedAdults();
                    for (int d = 0; d < days; d++) {
                        int[] from = t[r][base][d];
                        int[] to = t[r][board][d];
                        for (int k = 0; k < to.length; k++) {
                            to[k] = percent(from[k], s.bp());
                        }
                        boardSupplement(plan, to, included, s.perAdult(), s.perChild());
                    }
                }
            }
        }
        for (ContractV3.PositionRule rule : v.positionRules()) {
            if (p.plan(rule.plan()) != plan) {
                continue;
            }
            if (mode(plan) != PricingMode.POSITIONAL) {
                throw new IllegalArgumentException("position rules need a positional plan: " + rule.plan());
            }
            if (!p.clip(rule.from(), rule.to())) {
                continue;
            }
            int slot = position(rule.position());
            int ref = rule.reference() == null ? POS_UNIT : position(rule.reference());
            long roomMask = p.roomMask(rule.rooms());
            int boardMask = p.boardMask(rule.boards());
            for (int r = 0; r < rooms; r++) {
                if ((roomMask & (1L << r)) == 0) {
                    continue;
                }
                for (int bo = 0; bo < boards; bo++) {
                    if ((boardMask & (1 << bo)) == 0) {
                        continue;
                    }
                    for (int d = p.from - p.first; d < p.to - p.first; d++) {
                        int[] s = t[r][bo][d];
                        if (rule.cents() != null) {
                            s[slot] = rule.cents();
                        } else if (rule.bp() != null) {
                            s[slot] = (int) (((long) s[ref] * rule.bp() + Money.BP / 2) / Money.BP);
                        }
                    }
                }
            }
        }
        tables.put(plan, t);
        return t;
    }

    private int[][][][] fromPeriods(int plan) {
        int rooms = c.rooms().size();
        int slots = slots(plan);
        int[][][][] t = new int[rooms][boards][days][slots];
        String code = c.plans().get(plan).code();
        for (HotelContract.PricePeriod pp : c.prices()) {
            if (!(HotelContract.ALL.equals(pp.plan()) || code.equals(pp.plan())) || !p.clip(pp.from(), pp.to())) {
                continue;
            }
            long roomMask = HotelContract.ALL.equals(pp.room()) ? -1L : 1L << p.room(pp.room());
            for (int r = 0; r < rooms; r++) {
                if ((roomMask & (1L << r)) == 0) {
                    continue;
                }
                for (int bo : p.boards(pp.board())) {
                    for (int d = p.from - p.first; d < p.to - p.first; d++) {
                        int[] s = t[r][bo][d];
                        for (int k = 0; k < slots; k++) {
                            s[k] = k < pp.slots().length ? pp.slots()[k] : 0;
                        }
                    }
                }
            }
        }
        return t;
    }

    private int[][][][] derive(int[][][][] parent, ContractV3.DerivedPlan d, int[] main) {
        int[][][][] t = new int[parent.length][boards][days][];
        for (int r = 0; r < parent.length; r++) {
            for (int bo = 0; bo < boards; bo++) {
                for (int day = 0; day < days; day++) {
                    int[] from = parent[r][bo][day];
                    int[] to = new int[from.length];
                    for (int k = 0; k < from.length; k++) {
                        if (from[k] == 0) {
                            continue;
                        }
                        long x = switch (d.op()) {
                            case '+' -> (long) from[k] + d.value();
                            case '-' -> (long) from[k] - d.value();
                            case '*', 'x' -> ((long) from[k] * d.value() + Money.BP / 2) / Money.BP;
                            case '/' -> ((long) from[k] * Money.BP + d.value() / 2) / d.value();
                            default -> throw new IllegalArgumentException("derived plan operation must be + - * /: " + d.op());
                        };
                        if (contains(main, k)) {
                            if (d.floorCents() > 0) {
                                x = Math.max(x, d.floorCents());
                            }
                            if (d.ceilingCents() > 0) {
                                x = Math.min(x, d.ceilingCents());
                            }
                        }
                        to[k] = (int) Math.max(0, Math.min(Limits.MAX_PRICE_CENTS, x));
                    }
                    t[r][bo][day] = to;
                }
            }
        }
        return t;
    }

    /** Writes a resolved table over the builder's prices, as runs of equal slots per room and board. */
    private void write(int plan, int[][][][] t) {
        for (int r = 0; r < t.length; r++) {
            for (int bo = 0; bo < boards; bo++) {
                int start = 0;
                for (int d = 1; d <= days; d++) {
                    if (d == days || !java.util.Arrays.equals(t[r][bo][d], t[r][bo][start])) {
                        b.price(plan, r, bo, p.first + start, p.first + d, t[r][bo][start]);
                        start = d;
                    }
                }
            }
        }
    }

    private void boardSupplement(int plan, int[] s, int included, int perAdult, int perChild) {
        PricingMode mode = mode(plan);
        switch (mode) {
            case PER_ROOM -> {
                requireNoChild(perChild, plan);
                s[0] += s[0] > 0 ? perAdult * included : 0;
                s[1] += s[1] > 0 ? perAdult : 0;
            }
            case PER_PERSON -> {
                requireNoChild(perChild, plan);
                s[0] += s[0] > 0 ? perAdult : 0;
            }
            case OCCUPANCY_TABLE -> {
                for (int k = 0; k < 5; k++) {
                    s[k] += s[k] > 0 ? perAdult * (k + 1) : 0;
                }
                s[5] += s[5] > 0 ? perAdult : 0;
                for (int k = 6; k < s.length; k++) {
                    s[k] += perChild;
                }
            }
            case POSITIONAL -> {
                boolean perUnit = v.positionalPlans().stream()
                        .filter(x -> p.plan(x.plan()) == plan).map(ContractV3.PositionalPlan::perUnit).findFirst().orElse(true);
                if (perUnit) {
                    s[POS_UNIT] += s[POS_UNIT] > 0 ? perAdult * included : 0;
                    s[POS_SINGLE] += s[POS_SINGLE] > 0 ? perAdult : 0;
                    for (int a = included + 1; a <= Limits.POS_ADULTS; a++) {
                        s[posAdult(a)] += perAdult;
                    }
                } else {
                    for (int a = 1; a <= Limits.POS_ADULTS; a++) {
                        s[posAdult(a)] += perAdult;
                    }
                    s[POS_SINGLE] += s[POS_SINGLE] > 0 ? perAdult : 0;
                }
                for (int k = posChild(0, 1); k < POS_INFANT; k++) {
                    s[k] += perChild;
                }
            }
        }
    }

    private void requireNoChild(int perChild, int plan) {
        if (perChild != 0) {
            throw new IllegalArgumentException("a board supplement per child needs a positional or occupancy-table plan: "
                    + c.plans().get(plan).code());
        }
    }

    private int[] mainSlots(int plan) {
        return switch (mode(plan)) {
            case PER_ROOM, PER_PERSON -> new int[]{0};
            case OCCUPANCY_TABLE -> new int[]{0, 1, 2, 3, 4};
            case POSITIONAL -> {
                boolean perUnit = v.positionalPlans().stream()
                        .filter(x -> p.plan(x.plan()) == plan).map(ContractV3.PositionalPlan::perUnit).findFirst().orElse(true);
                yield perUnit ? new int[]{POS_UNIT, POS_SINGLE} : new int[]{posAdult(1), posAdult(2), posAdult(3), posAdult(4)};
            }
        };
    }

    private PricingMode mode(int plan) {
        return c.plans().get(plan).mode();
    }

    private int slots(int plan) {
        return switch (mode(plan)) {
            case PER_ROOM -> 2;
            case PER_PERSON -> 1;
            case OCCUPANCY_TABLE -> 6 + Limits.MAX_BANDS;
            case POSITIONAL -> Limits.MAX_SLOTS;
        };
    }

    private static boolean contains(int[] a, int k) {
        for (int x : a) {
            if (x == k) {
                return true;
            }
        }
        return false;
    }

    private static int percent(int v, int bp) {
        return bp == 0 ? v : (int) (((long) v * (Money.BP + bp) + Money.BP / 2) / Money.BP);
    }

    /** Slot of a position name: UNIT, SINGLE, ADULT1..4, CHILD<band>.<position>, INFANT. */
    static int position(String name) {
        String n = name.trim().toUpperCase();
        if (n.equals("UNIT")) {
            return POS_UNIT;
        }
        if (n.equals("SINGLE")) {
            return POS_SINGLE;
        }
        if (n.equals("INFANT")) {
            return POS_INFANT;
        }
        if (n.startsWith("ADULT")) {
            return posAdult(Integer.parseInt(n.substring(5)));
        }
        if (n.startsWith("CHILD")) {
            String[] bp = n.substring(5).split("\\.");
            return posChild(Integer.parseInt(bp[0]), Integer.parseInt(bp[1]));
        }
        throw new IllegalArgumentException("unknown position " + name);
    }

    // ---------------------------------------------------------------- offers, extras, money

    private void offers() {
        int group = 1_000;                              // groups of v3 offers (v2 offers have none)
        for (ContractV3.Offer o : v.offers()) {
            group++;
            long offerRooms = p.roomMask(o.rooms());
            int offerBoards = p.boardMask(o.boards());
            for (ContractV3.Benefit x : o.benefits()) {
                HotelSnapshotBuilder.OfferDef def = switch (x.effect()) {
                    case FREE_NIGHTS -> HotelSnapshotBuilder.OfferDef.freeNights(x.stayNights(), x.payNights());
                    case ROOM_UPGRADE -> HotelSnapshotBuilder.OfferDef.roomUpgrade(p.room(x.target()));
                    case BOARD_UPGRADE -> HotelSnapshotBuilder.OfferDef.boardUpgrade(p.boardIndex(x.target()));
                    case POINTS -> HotelSnapshotBuilder.OfferDef.points(x.value());
                    default -> new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, x.effect(), x.value());
                };
                def.group(group).combinable(o.combinable()).priority(o.priority())
                        .plans(p.planMask(o.plans()))
                        .rooms(offerRooms & p.roomMask(x.rooms()))
                        .boards(offerBoards & p.boardMask(x.boards()))
                        .channels(HotelProjector.Projection.numberMask(o.channels()))
                        .bookingWindow(p.start(o.bookFrom()), p.endExclusive(o.bookTo()))
                        .travelWindow(p.start(x.travelFrom()), p.endExclusive(x.travelTo()))
                        .minNights(o.minNights()).maxNights(o.maxNights())
                        .minAdvance(o.minAdvance()).maxAdvance(o.maxAdvance())
                        .audience(o.client(), o.clientGroup(), mask(o.agentTypes()), mask(o.saleScopes()))
                        .promo(o.promo()).loyalty(mask(o.loyaltyTiers()))
                        .requestRooms(o.minRooms(), o.maxRooms()).guestsPerRoom(o.minGuests(), o.maxGuests())
                        .guestType(o.guestType())
                        .occupancy(o.use() == null || HotelContract.ALL.equals(o.use()) ? 0 : useMask(o.use()))
                        .weekdays(x.weekdays() == 0 ? 0x7F : x.weekdays());
                if (o.markets() != null && !HotelContract.ALL.equals(o.markets().trim())) {
                    def.markets(numbers(o.markets()));
                }
                b.add(def);
            }
        }
    }

    private void extras() {
        for (ContractV3.Extra e : v.extras()) {
            HotelSnapshotBuilder.PackageDef def = new HotelSnapshotBuilder.PackageDef()
                    .plans(p.planMask(e.plans())).rooms(p.roomMask(e.rooms())).boards(p.boardMask(e.boards()))
                    .nights(p.start(e.from()), p.endExclusive(e.to()))
                    .rhythm(e.rhythm() == null ? PostingRhythm.EVERY_NIGHT : e.rhythm())
                    .perRoom(e.perRoom()).perAdult(e.perAdult()).perChild(e.perChild()).flat(e.flat())
                    .perInfant(e.perInfant()).perGuestAndStay(e.perGuestAndStay()).extra(e.extraCode())
                    .occupancy(e.use() == null || HotelContract.ALL.equals(e.use()) ? 0 : useMask(e.use()));
            if (e.perBand() != null) {
                def.perBand(e.perBand());
            }
            if (e.rhythm() == PostingRhythm.WEEKDAYS) {
                def.weekdays(e.weekdays());
            }
            b.add(def);
        }
    }

    private void money() {
        for (ContractV3.PlanMoney m : v.planMoney()) {
            int plan = p.plan(m.plan());
            b.markupLimits(plan, m.markupMinCents(), m.markupMaxCents());
            if (m.ratePpm() > 0) {
                b.exchangeRate(plan, m.ratePpm());
            } else if (m.currency() != null && !m.currency().equals(c.currency())) {
                throw new IllegalArgumentException("plan " + m.plan() + " is priced in " + m.currency()
                        + ": it needs its exchange rate to " + c.currency());
            }
            b.vat(plan, m.vatBp());
        }
    }

    // ---------------------------------------------------------------- helpers

    private int pool(String code) {
        if (code == null || code.equals("HOUSE")) {
            return 0;
        }
        int i = pools.indexOf(code);
        if (i < 0) {
            throw new IllegalArgumentException("unknown pool " + code);
        }
        return i;
    }

    private int use(String code) {
        if (code == null || HotelContract.ALL.equals(code)) {
            return 0;
        }
        int i = uses.indexOf(code);
        if (i < 0) {
            throw new IllegalArgumentException("unknown room use " + code);
        }
        return i;
    }

    private long useMask(String code) {
        for (ContractV3.Use u : v.uses()) {
            if (u.code().equals(code)) {
                return occupancies(u.occupancies());
            }
        }
        throw new IllegalArgumentException("unknown room use " + code);
    }

    /** {@code "1+0,2+1"} → bits {@code 8*adults + children}. */
    static long occupancies(String list) {
        long m = 0;
        for (String pair : list.split(",")) {
            String[] ac = pair.trim().split("\\+");
            m |= HotelSnapshotBuilder.occupancyBit(Integer.parseInt(ac[0].trim()), Integer.parseInt(ac[1].trim()));
        }
        return m;
    }

    private static long mask(String list) {
        return HotelProjector.Projection.numberMask(list);
    }

    private static int[] numbers(String list) {
        String[] parts = list.split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Integer.parseInt(parts[i].trim());
        }
        return out;
    }

    private static int minute(LocalDateTime t) {
        return (int) (t.toEpochSecond(ZoneOffset.UTC) / 60);
    }
}
