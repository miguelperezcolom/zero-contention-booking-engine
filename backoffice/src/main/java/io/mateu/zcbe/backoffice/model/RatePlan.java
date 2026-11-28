package io.mateu.zcbe.backoffice.model;

import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.PricingMode;

import java.time.LocalDate;

/** Rate plan: pricing mode, commercial model, channels, markets, sell window and occupancy factors. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class RatePlan implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @Min(0)
    @Label("Order")
    int idx;

    @NotEmpty
    @Label("Code")
    String code;

    @NotEmpty
    @Label("Name")
    String name;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Pricing mode")
    PricingMode pricingMode;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Commercial model")
    CommercialModel commercial;

    @NotEmpty
    @Label("Channels (\"*\" or \"0,1,2\")")
    String channels;

    @NotEmpty
    @Label("Markets (\"*\" or \"0,1\")")
    String markets;

    @Label("Sell from")
    LocalDate sellFrom;

    @Label("Sell to (inclusive)")
    LocalDate sellTo;

    @Min(0)
    @Label("Commission (bp)")
    int commissionBp;

    @Label("% of extra adult by band (bp, \"5000,7000\")")
    String childPct;

    @Min(0)
    @Label("Infant % (bp)")
    int infantPct;

    @Label("Adult factors: single,1st,2nd,3rd,4th (bp)")
    String adultFactors;

    @Label("Child factors by band: 1st/others;… (bp)")
    String childFactors;

    @Min(0)
    @Label("Infant factor (bp)")
    int infantFactor;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return code + " · " + name;
    }
}
