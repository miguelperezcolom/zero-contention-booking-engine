package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;

import java.time.LocalDate;
import java.util.List;

/**
 * Write model of one hotel (model v2, plus the model v3 part in {@link ContractV3}), as a
 * contracting team thinks about it: periods, not days.
 *
 * <p>Conventions:
 * <ul>
 *   <li>date ranges are <b>inclusive</b> on both ends; a {@code null} end is unbounded;</li>
 *   <li>rooms and plans are referenced by code; {@code "*"} means all;</li>
 *   <li>sets of plans, rooms, boards or channels are comma-separated lists ({@code "FLEX,NRF"},
 *       {@code "MP,PC"}, {@code "0,2"}), {@code "*"} = all;</li>
 *   <li>periods of the same kind are applied in list order: a later one overrides an earlier one;</li>
 *   <li>money in cents, percentages in basis points.</li>
 * </ul>
 */
public record HotelContract(
        int hotelId,
        int destinationId,
        String name,
        int stars,
        String currency,
        int infantMaxAge,
        List<AgeBand> childBands,
        List<RoomType> rooms,
        List<RatePlan> plans,
        List<PlanMarkup> markups,
        List<CancellationTier> cancellation,
        List<PricePeriod> prices,
        List<AllotmentPeriod> allotments,
        List<InventoryModePeriod> inventoryModes,
        List<Dates> stopSales,
        List<RoomDates> roomStopSales,
        List<RestrictionPeriod> restrictions,
        List<Package> packages,
        List<Offer> offers,
        TouristTax touristTax,
        ContractV3 v3) {

    public static final String ALL = "*";

    public HotelContract {
        v3 = v3 == null ? ContractV3.EMPTY : v3;
    }

    /** A v2 contract (no v3 part). */
    public HotelContract(int hotelId, int destinationId, String name, int stars, String currency, int infantMaxAge,
                         List<AgeBand> childBands, List<RoomType> rooms, List<RatePlan> plans, List<PlanMarkup> markups,
                         List<CancellationTier> cancellation, List<PricePeriod> prices, List<AllotmentPeriod> allotments,
                         List<InventoryModePeriod> inventoryModes, List<Dates> stopSales, List<RoomDates> roomStopSales,
                         List<RestrictionPeriod> restrictions, List<Package> packages, List<Offer> offers,
                         TouristTax touristTax) {
        this(hotelId, destinationId, name, stars, currency, infantMaxAge, childBands, rooms, plans, markups, cancellation,
                prices, allotments, inventoryModes, stopSales, roomStopSales, restrictions, packages, offers, touristTax,
                ContractV3.EMPTY);
    }

    /** The same contract with another v3 part. */
    public HotelContract withV3(ContractV3 part) {
        return new HotelContract(hotelId, destinationId, name, stars, currency, infantMaxAge, childBands, rooms, plans,
                markups, cancellation, prices, allotments, inventoryModes, stopSales, roomStopSales, restrictions, packages,
                offers, touristTax, part);
    }

    public record AgeBand(int fromAge, int toAge) {
    }

    public record RoomType(String code, String name, int minAdults, int maxAdults, int maxChildren, int maxInfants,
                           int minOccupancy, int maxOccupancy, int includedAdults, long allowedOccupancies) {
    }

    /**
     * A rate plan. {@code childPct}/{@code infantPct}: per-room plans, share of the extra adult.
     * {@code adultFactors} [single use, 1st, 2nd, 3rd, 4th+], {@code childFactors} [band][first, others]
     * and {@code infantFactor}: per-person plans.
     */
    public record RatePlan(String code, String name, PricingMode mode, CommercialModel commercial,
                           String channels, String markets, LocalDate sellFrom, LocalDate sellTo, int commissionBp,
                           int[] childPct, int infantPct, int[] adultFactors, int[][] childFactors, int infantFactor) {
    }

    /** Markup of a net plan for a channel ({@code "*"} = every channel). */
    public record PlanMarkup(String plan, String channel, int bp, int fixedCents) {
    }

    public record CancellationTier(String plan, DeadlineFrom from, int days, LocalDate date, CancellationBasis basis, int value) {
    }

    /** Price slots (cents) of a plan, room and board; meaning by the plan's pricing mode. */
    public record PricePeriod(String plan, String room, String board, LocalDate from, LocalDate to, int[] slots) {
    }

    public record AllotmentPeriod(String room, LocalDate from, LocalDate to, int units) {
    }

    public record InventoryModePeriod(String room, LocalDate from, LocalDate to, InventoryMode mode) {
    }

    public record Dates(LocalDate from, LocalDate to) {
    }

    public record RoomDates(String room, LocalDate from, LocalDate to) {
    }

    /** Kinds of restriction (docs/design/model-v2.md §6). Flags use value 1 (on) / 0 (off). */
    public enum RestrictionKind {
        CLOSED, CLOSED_TO_ARRIVAL, CLOSED_TO_DEPARTURE, CLOSED_CHANNELS, MIN_LOS_ARRIVAL, MAX_LOS_ARRIVAL,
        LOS_NOT_AVAILABLE, MIN_STAY_THROUGH, MAX_STAY_THROUGH, MIN_ADVANCE, MAX_ADVANCE
    }

    /** {@code CLOSED_CHANNELS}: value is a channel bitmask; {@code LOS_NOT_AVAILABLE}: bit n-1 per length. */
    public record RestrictionPeriod(String plan, String room, LocalDate from, LocalDate to, RestrictionKind kind, long value) {
    }

    /** Mandatory package; {@code weekdays}: bit 0 = Monday, used with rhythm WEEKDAYS. */
    public record Package(String plans, String rooms, String boards, LocalDate from, LocalDate to, PostingRhythm rhythm,
                          int weekdays, int perRoom, int perAdult, int perChild, int flat) {
    }

    /** Offer; windows inclusive, {@code null} = unbounded; {@code maxAdvance} -1 = no maximum. */
    public record Offer(OfferType type, OfferEffect effect, int value, int stayNights, int payNights, boolean combinable,
                        int priority, String plans, String rooms, String boards, String channels,
                        LocalDate bookFrom, LocalDate bookTo, LocalDate travelFrom, LocalDate travelTo,
                        int minNights, int maxNights, int minAdvance, int maxAdvance) {
    }

    public record TouristTax(int cents, int minAge, int maxNights) {
    }
}
