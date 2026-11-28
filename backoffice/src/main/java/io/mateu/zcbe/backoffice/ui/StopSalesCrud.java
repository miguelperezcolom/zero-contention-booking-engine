package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.StopSales;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.StopSalesRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/stop-sales")
@Title("Hotel stop sales")
public class StopSalesCrud extends ContractCrud<StopSales> {

    private final StopSalesRepository repository;

    public StopSalesCrud(StopSalesRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<StopSales> repository() {
        return repository;
    }
}
