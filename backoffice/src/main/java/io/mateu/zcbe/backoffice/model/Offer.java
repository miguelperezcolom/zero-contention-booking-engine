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
    @Label("Type")
    OfferType type;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Effect")
    OfferEffect effect;

    @Min(0)
    @Label("Value (bp or cents)")
    int offerValue;

    @Min(0)
    @Label("Free nights: stay")
    int stayNights;

    @Min(0)
    @Label("Free nights: pay")
    int payNights;

    @Label("Combinable")
    boolean combinable;

    @Label("Priority")
    int priority;

    @NotEmpty
    @Label("Rate plans")
    String plans;

    @NotEmpty
    @Label("Rooms")
    String rooms;

    @NotEmpty
    @Label("Boards")
    String boards;

    @NotEmpty
    @Label("Channels")
    String channels;

    @Label("Booking from")
    LocalDate bookFrom;

    @Label("Booking to")
    LocalDate bookTo;

    @Label("Stay from")
    LocalDate travelFrom;

    @Label("Stay to")
    LocalDate travelTo;

    @Min(0)
    @Label("Min. nights")
    int minNights;

    @Min(0)
    @Label("Max. nights (0 = no limit)")
    int maxNights;

    @Min(0)
    @Label("Min. lead time (days)")
    int minAdvance;

    @Label("Max. lead time (days, -1 = no limit)")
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
