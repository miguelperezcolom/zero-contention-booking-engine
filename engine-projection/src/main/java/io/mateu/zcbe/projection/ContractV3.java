package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.PenaltyType;
import io.mateu.zcbe.core.PostingRhythm;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The model v3 part of a hotel's write model (docs/design/model-v3.md): what a contracting team
 * states, in their terms. {@link HotelProjector} resolves it into the engine's integers; in
 * particular <b>percentages never reach the engine</b>: room and board supplements, position rules
 * and derived plans are turned into amounts per night, room, board and position.
 *
 * <p>Conventions as {@link HotelContract}: inclusive date ranges ({@code null} = unbounded), codes,
 * {@code "*"} = all, comma-separated lists, cents and basis points. Date-times are half-open
 * {@code [from, to)}.
 */
public record ContractV3(
        List<PlanAudience> audiences,
        List<Pool> pools,
        List<Use> uses,
        List<Distribution> distributions,
        List<PoolAllotment> poolAllotments,
        List<PoolMode> poolModes,
        List<PlanPool> planPools,
        List<PositionalPlan> positionalPlans,
        List<RoomSupplement> roomSupplements,
        List<BoardSupplement> boardSupplements,
        List<PositionRule> positionRules,
        List<DerivedPlan> derivedPlans,
        List<Offer> offers,
        List<Extra> extras,
        List<PlanMoney> planMoney,
        List<Penalty> penalties) {

    public static final ContractV3 EMPTY = new ContractV3(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

    /** Lists never null. */
    public ContractV3 {
        audiences = nn(audiences);
        pools = nn(pools);
        uses = nn(uses);
        distributions = nn(distributions);
        poolAllotments = nn(poolAllotments);
        poolModes = nn(poolModes);
        planPools = nn(planPools);
        positionalPlans = nn(positionalPlans);
        roomSupplements = nn(roomSupplements);
        boardSupplements = nn(boardSupplements);
        positionRules = nn(positionRules);
        derivedPlans = nn(derivedPlans);
        offers = nn(offers);
        extras = nn(extras);
        planMoney = nn(planMoney);
        penalties = nn(penalties);
    }

    private static <T> List<T> nn(List<T> l) {
        return l == null ? List.of() : l;
    }

    // ---------------------------------------------------------------- §4 audience

    /**
     * Who can buy a plan: client and client group ids (0 = any), agent types and sale scopes
     * ({@code "*"} or a list of 0..63), markets ({@code "*"} or a list of 0..255; overrides the v2
     * plan's markets), sell window with time ({@code null} = open).
     */
    public record PlanAudience(String plan, int client, int clientGroup, String agentTypes, String saleScopes,
                               String markets, LocalDateTime sellFrom, LocalDateTime sellTo) {
    }

    // ---------------------------------------------------------------- §3, §5 pools and uses

    /** A contract's allotment; the house (the hotel's own inventory) is implicit. */
    public record Pool(String code, boolean boundToHouse) {
    }

    /** A room use: allowed occupancies as {@code "adults+children"} pairs, e.g. {@code "1+0"} (single use). */
    public record Use(String code, String occupancies) {
    }

    /**
     * A distribution of a pool: room and use ({@code "*"} = any use); when exhausted, its stay may
     * be sold from {@code fallbackRoom}/{@code fallbackUse} of the same pool (null = none).
     */
    public record Distribution(String pool, String room, String use, String fallbackRoom, String fallbackUse) {
    }

    /** Units of a distribution; {@code max} is the ceiling the contract allows (units ≤ max). */
    public record PoolAllotment(String pool, String room, String use, LocalDate from, LocalDate to, int units, int max) {
    }

    public record PoolMode(String pool, String room, String use, LocalDate from, LocalDate to, InventoryMode mode) {
    }

    /** The plan sells from {@code pool}, limited to {@code shareBp} of its units (10,000 = all). */
    public record PlanPool(String plan, String pool, int shareBp) {
    }

    // ---------------------------------------------------------------- §2, §6 positional prices

    /**
     * A plan priced by position (its mode must be POSITIONAL): per unit or per person, a single-use
     * price or not, and optionally its own child bands for prices ({@code infantMaxAge} and the last
     * age of each band; null = the hotel's).
     */
    public record PositionalPlan(String plan, boolean perUnit, boolean singleUse, Integer infantMaxAge, int[] bandToAges) {
    }

    /**
     * Prices of {@code room} derived from {@code baseRoom}'s: every slot × (1 + bp) and, on the
     * main slots (unit and single use, or each adult when per person), + cents.
     */
    public record RoomSupplement(String plan, String room, String baseRoom, int bp, int cents) {
    }

    /**
     * Prices of {@code board} derived from {@code baseBoard}'s: every slot × (1 + bp), then each
     * adult + perAdult (a unit price covers the room's included adults) and each child + perChild.
     */
    public record BoardSupplement(String plan, String board, String baseBoard, int bp, int perAdult, int perChild) {
    }

    /**
     * Sets one position of the tariff over a range: {@code cents}, or {@code bp} of the
     * {@code reference} position of the same night, room and board. Positions: {@code UNIT},
     * {@code SINGLE}, {@code ADULT1..ADULT4}, {@code CHILD<band>.<position>} (e.g. {@code CHILD0.2}),
     * {@code INFANT}. Applied in list order, after room and board supplements.
     */
    public record PositionRule(String plan, String rooms, String boards, LocalDate from, LocalDate to, String position,
                               Integer cents, Integer bp, String reference) {
    }

    // ---------------------------------------------------------------- §13 derived plans

    /**
     * A plan priced from another: each non-zero slot of the parent {@code op} {@code value}
     * ({@code +}/{@code -}: cents; {@code *}/{@code /}: bp, 10,000 = 1), then the main prices
     * (unit and single use, or each adult) are clamped to [floor, ceiling] (0 = none). With {@code inheritInventory} it sells from the parent's pool;
     * with {@code inheritRestrictions} it takes the parent's restrictions.
     */
    public record DerivedPlan(String plan, String parent, char op, int value, int floorCents, int ceilingCents,
                              boolean inheritInventory, boolean inheritRestrictions) {
    }

    // ---------------------------------------------------------------- §9 offers

    /**
     * An offer: conditions and benefits. Lists as {@link HotelContract}; {@code loyaltyTiers} a list
     * of 0..63 (0 = not a member); {@code guestType} 0 = any, 1 = with children, 2 = adults only;
     * {@code use} a use code or {@code "*"}; promo code as its index (0 = none needed).
     */
    public record Offer(String code, boolean combinable, int priority, String plans, String rooms, String boards,
                        String channels, LocalDate bookFrom, LocalDate bookTo, int minNights, int maxNights,
                        int minAdvance, int maxAdvance, int client, int clientGroup, String agentTypes,
                        String saleScopes, String markets, int promo, String loyaltyTiers, int minRooms, int maxRooms,
                        int minGuests, int maxGuests, int guestType, String use, List<Benefit> benefits) {
    }

    /**
     * One benefit: its effect and value (bp, cents or points), free nights (stay/pay), travel
     * window, weekdays (bit 0 = Monday), narrower rooms and boards, and the target room or board
     * code of an upgrade.
     */
    public record Benefit(OfferEffect effect, int value, int stayNights, int payNights, LocalDate travelFrom,
                          LocalDate travelTo, int weekdays, String rooms, String boards, String target) {
    }

    // ---------------------------------------------------------------- §8 supplements and extras

    /**
     * A supplement ({@code extraCode} 0: mandatory) or an optional extra (code ≥ 1, charged when
     * asked for). Amounts per room, adult, child (+ per band), infant per night of its rhythm; per
     * guest once; flat once. {@code use}: only for that room use.
     */
    public record Extra(int extraCode, String name, String plans, String rooms, String boards, LocalDate from, LocalDate to,
                        PostingRhythm rhythm, int weekdays, int perRoom, int perAdult, int perChild, int[] perBand,
                        int perInfant, int perGuestAndStay, int flat, String use) {
    }

    // ---------------------------------------------------------------- §10, §11 money

    /**
     * Markup limits per stay (0 = none), the plan's currency and its rate to the hotel's (parts per
     * million), VAT on top (0 = prices include taxes).
     */
    public record PlanMoney(String plan, int markupMinCents, int markupMaxCents, String currency, int ratePpm, int vatBp) {
    }

    // ---------------------------------------------------------------- §12 penalties

    /** A penalty tier with its type and payment methods ({@code "*"} or a list of 0..63). */
    public record Penalty(String plan, PenaltyType type, String paymentMethods, DeadlineFrom from, int days, LocalDate date,
                          CancellationBasis basis, int value) {
    }
}
