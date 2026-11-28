package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.PricePeriod;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.PricePeriodRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/prices")
@Title("Precios")
public class PricePeriods extends ContractCrud<PricePeriod> {

    private final PricePeriodRepository repository;

    public PricePeriods(PricePeriodRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<PricePeriod> repository() {
        return repository;
    }
}
