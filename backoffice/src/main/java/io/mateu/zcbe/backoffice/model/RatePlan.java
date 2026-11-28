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
    @Label("Orden")
    int idx;

    @NotEmpty
    @Label("Código")
    String code;

    @NotEmpty
    @Label("Nombre")
    String name;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Modo de precio")
    PricingMode pricingMode;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Modelo comercial")
    CommercialModel commercial;

    @NotEmpty
    @Label("Canales (\"*\" o \"0,1,2\")")
    String channels;

    @NotEmpty
    @Label("Mercados (\"*\" o \"0,1\")")
    String markets;

    @Label("Venta desde")
    LocalDate sellFrom;

    @Label("Venta hasta (incluido)")
    LocalDate sellTo;

    @Min(0)
    @Label("Comisión (pb)")
    int commissionBp;

    @Label("% adulto extra por franja (pb, \"5000,7000\")")
    String childPct;

    @Min(0)
    @Label("% bebé (pb)")
    int infantPct;

    @Label("Factores adulto: individual,1º,2º,3º,4º (pb)")
    String adultFactors;

    @Label("Factores niño por franja: 1º/otros;… (pb)")
    String childFactors;

    @Min(0)
    @Label("Factor bebé (pb)")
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
