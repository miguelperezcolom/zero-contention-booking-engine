package io.mateu.zcbe.backoffice.ui;

import io.mateu.core.infra.declarative.orchestrators.crud.AutoCrud;
import io.mateu.uidl.annotations.RowRoute;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.uidl.interfaces.CrudStore;
import io.mateu.zcbe.backoffice.model.Hotel;
import io.mateu.zcbe.backoffice.persistence.HotelStores.HotelStore;
import org.springframework.stereotype.Service;

/** Hotels whose row opens the hotel's contract page. */
@Service
@UI("/contracts")
@Title("Contratos")
@RowRoute("/contracts/${row.id}")
public class Contracts extends AutoCrud<Hotel> {

    private final HotelStore store;

    public Contracts(HotelStore store) {
        this.store = store;
    }

    @Override
    public CrudStore<Hotel> store() {
        return store;
    }
}
