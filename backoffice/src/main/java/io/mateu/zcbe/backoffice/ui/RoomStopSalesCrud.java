package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.RoomStopSales;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.RoomStopSalesRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/room-stop-sales")
@Title("Paros por habitación")
public class RoomStopSalesCrud extends ContractCrud<RoomStopSales> {

    private final RoomStopSalesRepository repository;

    public RoomStopSalesCrud(RoomStopSalesRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<RoomStopSales> repository() {
        return repository;
    }
}
