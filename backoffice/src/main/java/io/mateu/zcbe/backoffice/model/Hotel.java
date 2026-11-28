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
 * ({@code HotelContractPage}).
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
    @Label("Nombre")
    String name;

    @Hidden
    Long destinationId;

    /** Lookup bound to {@link #destinationId} by the store (ids travel as text in the UI). */
    @Transient
    @NotEmpty
    @Label("Destino")
    @Lookup(search = DestinationOptions.class, label = DestinationLabels.class)
    String destination;

    @Min(1)
    @Max(5)
    @Label("Estrellas")
    int stars;

    @NotEmpty
    @Label("Moneda")
    String currency = "EUR";

    @Min(-1)
    @Max(5)
    @Label("Edad máxima de bebé (-1 = sin bebés)")
    int infantMaxAge = 1;

    @Min(0)
    @Label("Tasa turística por persona y noche (cént.)")
    int taxCents;

    @Min(0)
    @Label("Tasa: edad mínima")
    int taxMinAge;

    @Min(0)
    @Label("Tasa: máximo de noches (0 = todas)")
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
