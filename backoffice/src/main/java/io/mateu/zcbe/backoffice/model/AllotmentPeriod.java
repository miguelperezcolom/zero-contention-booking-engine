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

import java.time.LocalDate;

/** Rooms for sale per night (shared by every rate plan). */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class AllotmentPeriod implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @NotEmpty
    @Label("Habitación")
    String roomCode;

    @NotNull
    @Label("Desde")
    LocalDate dateFrom;

    @NotNull
    @Label("Hasta (incluido)")
    LocalDate dateTo;

    @Min(0)
    @Label("Cupo")
    int units;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return roomCode + " " + dateFrom + "…" + dateTo + ": " + units;
    }
}
