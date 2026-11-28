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
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.DeadlineFrom;

import java.time.LocalDate;

/** Cancellation tier of a plan. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class CancellationTier implements Child {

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

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Plazo respecto a")
    DeadlineFrom deadlineFrom;

    @Min(0)
    @Label("Días")
    int days;

    @Label("Fecha (si absoluto)")
    LocalDate deadlineDate;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Penalización")
    CancellationBasis basis;

    @Min(0)
    @Label("Valor (noches, pb o cént.)")
    int tierValue;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return planCode + " " + deadlineFrom + " " + days;
    }
}
