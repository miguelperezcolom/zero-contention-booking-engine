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
    @Label("Rate plans (\"*\" or \"FLEX,NRF\")")
    String plans;

    @NotEmpty
    @Label("Rooms (\"*\" or codes)")
    String rooms;

    @NotEmpty
    @Label("Boards (\"*\" or \"MP,PC\")")
    String boards;

    @Label("From (empty = no limit)")
    LocalDate dateFrom;

    @Label("To (inclusive, empty = no limit)")
    LocalDate dateTo;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Rhythm")
    PostingRhythm rhythm;

    @Min(0)
    @Label("Days (mask, Monday = 1)")
    int weekdays;

    @Min(0)
    @Label("Per room and night (cents)")
    int perRoom;

    @Min(0)
    @Label("Per adult and night (cents)")
    int perAdult;

    @Min(0)
    @Label("Per child and night (cents)")
    int perChild;

    @Min(0)
    @Label("Fixed per stay (cents)")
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
