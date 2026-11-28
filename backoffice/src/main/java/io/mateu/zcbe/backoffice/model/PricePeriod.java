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

/** Price slots of a plan, room and board for a period (meaning by the plan's pricing mode). */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class PricePeriod implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @NotEmpty
    @Label("Tarifa")
    String planCode;

    @NotEmpty
    @Label("Habitación (\"*\" = todas)")
    String roomCode;

    @NotEmpty
    @Label("Régimen (\"*\" = todos)")
    String board;

    @NotNull
    @Label("Desde")
    LocalDate dateFrom;

    @NotNull
    @Label("Hasta (incluido)")
    LocalDate dateTo;

    @NotEmpty
    @Label("Precios (cént.: por habitación \"tarifa,extra\"; por persona \"pp\"; tabla \"1p,2p,3p,4p,5p,extra,niño…\")")
    String slots;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return planCode + " " + roomCode + " " + board + " " + dateFrom + "…" + dateTo;
    }
}
