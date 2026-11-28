package io.mateu.zcbe.backoffice.model;

import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Lookup;
import io.mateu.uidl.interfaces.Named;
import io.mateu.zcbe.backoffice.ui.DestinationLabels;
import io.mateu.zcbe.backoffice.ui.DestinationOptions;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;


/**
 * A hotel (catalog data). Its contract is edited in the contract page, one tab per part
 * ({@code HotelOverview}).
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class Hotel implements Named {

    @Id
    @Hidden
    Long id;

    @NotEmpty
    @Label("Name")
    String name;

    @Hidden
    Long destinationId;

    /** Lookup bound to {@link #destinationId} by the store (ids travel as text in the UI). */
    @Transient
    @NotEmpty
    @Label("Destination")
    @Lookup(search = DestinationOptions.class, label = DestinationLabels.class)
    String destination;

    @Min(1)
    @Max(5)
    @Label("Stars")
    int stars;

    @NotEmpty
    @Label("Currency")
    String currency = "EUR";

    @Min(-1)
    @Max(5)
    @Label("Max. infant age (-1 = no infants)")
    int infantMaxAge = 1;

    @Min(0)
    @Label("Tourist tax per person and night (cents)")
    int taxCents;

    @Min(0)
    @Label("Tax: min. age")
    int taxMinAge;

    @Min(0)
    @Label("Tax: max. nights (0 = all)")
    int taxMaxNights;

    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return name;
    }
}
