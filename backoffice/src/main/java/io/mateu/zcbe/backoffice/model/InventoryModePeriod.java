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
import io.mateu.zcbe.core.InventoryMode;

import java.time.LocalDate;

/** Inventory mode of a room for a period. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class InventoryModePeriod implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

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
    @Label("Modo")
    InventoryMode mode;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return roomCode + " " + mode;
    }
}
