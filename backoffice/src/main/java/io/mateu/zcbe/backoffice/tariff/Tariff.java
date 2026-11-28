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
                return slot == 0 ? "habitación" : "adulto extra";
            case PER_PERSON:
                return "por persona";
            default:
                if (slot < 5) {
                    return (slot + 1) + (slot == 0 ? " adulto" : " adultos");
                }
                return slot == 5 ? "adulto extra" : "niño " + bandLabels.get(slot - 6);
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Season {
        @ReadOnly
        @Label("Id")
        String id;
        @Label("Temporada")
        String name;
        @Label("Desde")
        LocalDate dateFrom;
        @Label("Hasta (incluido)")
        LocalDate dateTo;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChildSupplement {
        @ReadOnly
        @Label("Franja (años)")
        String band;
        @Label("Por habitación: % del adulto extra")
        double extraAdultPct;
        @Label("Por persona: 1.er niño %")
        double firstChildPct;
        @Label("Por persona: resto %")
        double otherChildPct;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AdultFactor {
        @ReadOnly
        @Label("Adulto")
        String position;
        @Label("% del precio por persona")
        double pct;
    }

    /** A mandatory supplement of this tariff only (gala dinner, resort fee...), in euros. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Supplement {
        @Label("Habitaciones (\"*\" o \"DBL,TPL\")")
        String rooms;
        @Label("Regímenes (\"*\" o \"MP,PC\")")
        String boards;
        @Label("Desde")
        LocalDate dateFrom;
        @Label("Hasta")
        LocalDate dateTo;
        @Label("Cuándo")
        PostingRhythm rhythm;
        @Label("Días (bits, lunes = 1)")
        int weekdays;
        @Label("€ por habitación")
        double perRoom;
        @Label("€ por adulto")
        double perAdult;
        @Label("€ por niño")
        double perChild;
        @Label("€ por estancia")
        double flat;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Restriction {
        @Label("Habitación (\"*\" = todas)")
        String room;
        @Label("Desde")
        LocalDate dateFrom;
        @Label("Hasta")
        LocalDate dateTo;
        @Label("Restricción")
        RestrictionKind kind;
        @Label("Valor")
        long value;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Tier {
        @Label("Plazo desde")
        DeadlineFrom deadlineFrom;
        @Label("Días")
        int days;
        @Label("Fecha (si es absoluta)")
        LocalDate deadlineDate;
        @Label("Penalización")
        CancellationBasis basis;
        @Label("Valor (noches, pb o céntimos)")
        int value;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Markup {
        @Label("Canal (\"*\" = todos)")
        String channel;
        @Label("%")
        double pct;
        @Label("€ fijos")
        double fixed;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Inherited {
        @ReadOnly
        @Label("Tipo")
        String kind;
        @ReadOnly
        @Label("Detalle")
        String detail;
    }
}
