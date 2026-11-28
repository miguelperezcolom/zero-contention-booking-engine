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

/** Markup of a net plan for a channel. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class PlanMarkup implements Child {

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
    @Label("Channel (\"*\" = all)")
    String channel;

    @Min(0)
    @Label("Markup (bp)")
    int bp;

    @Min(0)
    @Label("Fixed per room and stay (cents)")
    int fixedCents;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return planCode + " / " + channel;
    }
}
