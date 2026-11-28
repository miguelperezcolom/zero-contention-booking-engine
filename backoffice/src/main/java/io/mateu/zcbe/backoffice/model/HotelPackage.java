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
import io.mateu.zcbe.core.PostingRhythm;

import java.time.LocalDate;

/** Mandatory package (gala dinner, resort fee...): not discounted by offers. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class HotelPackage implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @NotEmpty
    @Label("Tarifas (\"*\" o \"FLEX,NRF\")")
    String plans;

    @NotEmpty
    @Label("Habitaciones (\"*\" o códigos)")
    String rooms;

    @NotEmpty
    @Label("Regímenes (\"*\" o \"MP,PC\")")
    String boards;

    @Label("Desde (vacío = sin límite)")
    LocalDate dateFrom;

    @Label("Hasta (incluido, vacío = sin límite)")
    LocalDate dateTo;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Ritmo")
    PostingRhythm rhythm;

    @Min(0)
    @Label("Días (máscara, lunes = 1)")
    int weekdays;

    @Min(0)
    @Label("Por habitación y noche (cént.)")
    int perRoom;

    @Min(0)
    @Label("Por adulto y noche (cént.)")
    int perAdult;

    @Min(0)
    @Label("Por niño y noche (cént.)")
    int perChild;

    @Min(0)
    @Label("Fijo por estancia (cént.)")
    int flat;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return rhythm + " " + boards;
    }
}
