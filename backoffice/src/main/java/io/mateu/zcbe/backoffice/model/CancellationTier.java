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
    @Label("Rate plan")
    String planCode;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Deadline relative to")
    DeadlineFrom deadlineFrom;

    @Min(0)
    @Label("Days")
    int days;

    @Label("Date (if absolute)")
    LocalDate deadlineDate;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Label("Penalty")
    CancellationBasis basis;

    @Min(0)
    @Label("Value (nights, bp or cents)")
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
