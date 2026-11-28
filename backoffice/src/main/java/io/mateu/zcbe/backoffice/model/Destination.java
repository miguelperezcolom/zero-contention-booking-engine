package io.mateu.zcbe.backoffice.model;

import io.mateu.uidl.annotations.Filterable;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.interfaces.Named;
import io.mateu.zcbe.datagen.DestinationProfile;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@NoArgsConstructor
public class Destination implements Named {

    @Id
    @Hidden
    Long id;

    @NotEmpty
    @Label("Nombre")
    String name;

    @NotNull
    @Filterable
    @Enumerated(EnumType.STRING)
    @Label("Tipo")
    DestinationProfile profile;

    @Override
    public String id() {
        return id == null ? null : String.valueOf(id);
    }

    @Override
    public String name() {
        return name;
    }
}
