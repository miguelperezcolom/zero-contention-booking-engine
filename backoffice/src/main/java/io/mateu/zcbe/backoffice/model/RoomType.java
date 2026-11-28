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

/** Room type: capacities and adults included in per-room prices. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class RoomType implements Child {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Hidden
    Long id;

    @Label("Hotel")
    @io.mateu.uidl.annotations.ReadOnly
    Long hotelId;

    @Min(0)
    @Label("Order")
    int idx;

    @NotEmpty
    @Label("Code")
    String code;

    @NotEmpty
    @Label("Name")
    String name;

    @Label("Min. adults")
    int minAdults;

    @Label("Max. adults")
    int maxAdults;

    @Min(0)
    @Label("Max. children")
    int maxChildren;

    @Min(0)
    @Label("Max. infants (cots)")
    int maxInfants;

    @Label("Min. occupancy")
    int minOccupancy;

    @Label("Max. occupancy")
    int maxOccupancy;

    @Label("Included adults")
    int includedAdults;

    @Label("Allowed combinations (mask, 0 = all)")
    long allowedOccupancies;


    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return code + " · " + name;
    }
}
