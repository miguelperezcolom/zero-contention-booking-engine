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
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;

import java.time.LocalDate;

/** Offer: conditions, effect and combinability. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class Offer implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Tipo")
    OfferType type;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Efecto")
    OfferEffect effect;

    @Min(0)
    @Label("Valor (pb o cént.)")
    int offerValue;

    @Min(0)
    @Label("Noches gratis: quédate")
    int stayNights;

    @Min(0)
    @Label("Noches gratis: paga")
    int payNights;

    @Label("Combinable")
    boolean combinable;

    @Label("Prioridad")
    int priority;

    @NotEmpty
    @Label("Tarifas")
    String plans;

    @NotEmpty
    @Label("Habitaciones")
    String rooms;

    @NotEmpty
    @Label("Regímenes")
    String boards;

    @NotEmpty
    @Label("Canales")
    String channels;

    @Label("Reservas desde")
    LocalDate bookFrom;

    @Label("Reservas hasta")
    LocalDate bookTo;

    @Label("Estancias desde")
    LocalDate travelFrom;

    @Label("Estancias hasta")
    LocalDate travelTo;

    @Min(0)
    @Label("Mín. noches")
    int minNights;

    @Min(0)
    @Label("Máx. noches (0 = sin límite)")
    int maxNights;

    @Min(0)
    @Label("Antelación mínima (días)")
    int minAdvance;

    @Label("Antelación máxima (días, -1 = sin límite)")
    int maxAdvance;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return type + " " + effect + " " + offerValue;
    }
}
