package io.mateu.zcbe.backoffice.ui;

import io.mateu.core.infra.declarative.orchestrators.crud.AutoCrud;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.uidl.interfaces.CrudStore;
import io.mateu.zcbe.backoffice.model.Destination;
import io.mateu.zcbe.backoffice.persistence.HotelStores.DestinationStore;
import org.springframework.stereotype.Service;

@Service
@UI("/destinations")
@Title("Destinations")
public class Destinations extends AutoCrud<Destination> {

    private final DestinationStore store;

    public Destinations(DestinationStore store) {
        this.store = store;
    }

    @Override
    public CrudStore<Destination> store() {
        return store;
    }
}
