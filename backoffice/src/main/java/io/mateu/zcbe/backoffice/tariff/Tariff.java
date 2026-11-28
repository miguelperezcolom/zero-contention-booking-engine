package io.mateu.zcbe.backoffice.tariff;

import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tariff: one rate plan with everything that prices it (seasons, the price of every room and board
 * per season, occupancy supplements, mandatory supplements, restrictions, cancellation and markups).
 * It is edited as one unit, saved as a draft and published at once.
 *
 * <p>Money is kept in cents and percentages in basis points, as in the write model; rows shown to
 * people carry euros and percent.
 */
@Data
@NoArgsConstructor
public class Tariff {

    long ratePlanId;
    long hotelId;
    String hotelName;
    String currency;

    String code;
    String name;
    PricingMode pricingMode;
    CommercialModel commercial;
    String channels;
    String markets;
    LocalDate sellFrom;
    LocalDate sellTo;
    int commissionBp;
    int infantPct;
    int infantFactor;

    /** The hotel's rooms (reference, not edited here). */
    List<String> roomCodes = new ArrayList<>();
    List<String> roomNames = new ArrayList<>();
    /** The hotel's child age bands, e.g. "2–6" (reference). */
    List<String> bandLabels = new ArrayList<>();

    List<Season> seasons = new ArrayList<>();
    /** Price in cents by {@link #key}; absent = not for sale. */
    Map<String, Integer> prices = new LinkedHashMap<>();
    List<ChildSupplement> children = new ArrayList<>();
    List<AdultFactor> adultFactors = new ArrayList<>();
    List<Supplement> supplements = new ArrayList<>();
    List<Restriction> restrictions = new ArrayList<>();
    List<Tier> cancellation = new ArrayList<>();
    List<Markup> markups = new ArrayList<>();
    /** Rules of the hotel that also apply to this tariff (read-only here). */
    List<Inherited> inherited = new ArrayList<>();

    public static String key(String room, String board, int slot, String seasonId) {
        return room + "|" + board + "|" + slot + "|" + seasonId;
    }

    /** Number of price slots per room and board, by pricing mode. */
    public int slots() {
        switch (pricingMode) {
            case PER_ROOM:
                return 2;
            case PER_PERSON:
                return 1;
            default:
                return 6 + bandLabels.size();
        }
    }

    public String slotLabel(int slot) {
        switch (pricingMode) {
            case PER_ROOM:
                return slot == 0 ? "room" : "extra adult";
            case PER_PERSON:
                return "per person";
            default:
                if (slot < 5) {
                    return (slot + 1) + (slot == 0 ? " adult" : " adults");
                }
                return slot == 5 ? "extra adult" : "child " + bandLabels.get(slot - 6);
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Season {
        @ReadOnly
        @Label("Id")
        String id;
        @Label("Season")
        String name;
        @Label("From")
        LocalDate dateFrom;
        @Label("To (inclusive)")
        LocalDate dateTo;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChildSupplement {
        @ReadOnly
        @Label("Band (years)")
        String band;
        @Label("Per room: % of extra adult")
        double extraAdultPct;
        @Label("Per person: 1st child %")
        double firstChildPct;
        @Label("Per person: other children %")
        double otherChildPct;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AdultFactor {
        @ReadOnly
        @Label("Adult")
        String position;
        @Label("% of the per-person price")
        double pct;
    }

    /** A mandatory supplement of this tariff only (gala dinner, resort fee...), in euros. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Supplement {
        @Label("Rooms (\"*\" or \"DBL,TPL\")")
        String rooms;
        @Label("Boards (\"*\" or \"MP,PC\")")
        String boards;
        @Label("From")
        LocalDate dateFrom;
        @Label("To")
        LocalDate dateTo;
        @Label("When")
        PostingRhythm rhythm;
        @Label("Days (bits, Monday = 1)")
        int weekdays;
        @Label("€ per room")
        double perRoom;
        @Label("€ per adult")
        double perAdult;
        @Label("€ per child")
        double perChild;
        @Label("€ per stay")
        double flat;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Restriction {
        @Label("Room (\"*\" = all)")
        String room;
        @Label("From")
        LocalDate dateFrom;
        @Label("To")
        LocalDate dateTo;
        @Label("Restriction")
        RestrictionKind kind;
        @Label("Value")
        long value;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Tier {
        @Label("Deadline from")
        DeadlineFrom deadlineFrom;
        @Label("Days")
        int days;
        @Label("Date (if absolute)")
        LocalDate deadlineDate;
        @Label("Penalty")
        CancellationBasis basis;
        @Label("Value (nights, bp or cents)")
        int value;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Markup {
        @Label("Channel (\"*\" = all)")
        String channel;
        @Label("%")
        double pct;
        @Label("Fixed €")
        double fixed;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Inherited {
        @ReadOnly
        @Label("Type")
        String kind;
        @ReadOnly
        @Label("Detail")
        String detail;
    }
}
