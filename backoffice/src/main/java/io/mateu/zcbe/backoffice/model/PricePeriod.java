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
    @Label("Rate plan")
    String planCode;

    @NotEmpty
    @Label("Room (\"*\" = all)")
    String roomCode;

    @NotEmpty
    @Label("Board (\"*\" = all)")
    String board;

    @NotNull
    @Label("From")
    LocalDate dateFrom;

    @NotNull
    @Label("To (inclusive)")
    LocalDate dateTo;

    @NotEmpty
    @Label("Prices (cents: per room \"rate,extra\"; per person \"pp\"; table \"1p,2p,3p,4p,5p,extra,child…\")")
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
