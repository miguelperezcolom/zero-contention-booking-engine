package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.InventoryModePeriod;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.InventoryModePeriodRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/inventory-modes")
@Title("Free sale y bajo petición")
public class InventoryModePeriods extends ContractCrud<InventoryModePeriod> {

    private final InventoryModePeriodRepository repository;

    public InventoryModePeriods(InventoryModePeriodRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<InventoryModePeriod> repository() {
        return repository;
    }
}
