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
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;

import java.time.LocalDate;

/** Restriction of a plan and room for a period. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class RestrictionPeriod implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @NotEmpty
    @Label("Tarifa (\"*\" = todas)")
    String planCode;

    @NotEmpty
    @Label("Habitación (\"*\" = todas)")
    String roomCode;

    @NotNull
    @Label("Desde")
    LocalDate dateFrom;

    @NotNull
    @Label("Hasta (incluido)")
    LocalDate dateTo;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Restricción")
    RestrictionKind kind;

    @Label("Valor (1/0, noches, días o máscara)")
    long restrictionValue;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return kind + " " + planCode + "/" + roomCode;
    }
}
