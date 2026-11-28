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
    @Label("Orden")
    int idx;

    @NotEmpty
    @Label("Código")
    String code;

    @NotEmpty
    @Label("Nombre")
    String name;

    @Label("Mín. adultos")
    int minAdults;

    @Label("Máx. adultos")
    int maxAdults;

    @Min(0)
    @Label("Máx. niños")
    int maxChildren;

    @Min(0)
    @Label("Máx. bebés (cunas)")
    int maxInfants;

    @Label("Ocupación mínima")
    int minOccupancy;

    @Label("Ocupación máxima")
    int maxOccupancy;

    @Label("Adultos incluidos")
    int includedAdults;

    @Label("Combinaciones permitidas (máscara, 0 = todas)")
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
