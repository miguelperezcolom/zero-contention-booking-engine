package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.RestrictionPeriod;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.RestrictionPeriodRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/restrictions")
@Title("Restricciones")
public class RestrictionPeriods extends ContractCrud<RestrictionPeriod> {

    private final RestrictionPeriodRepository repository;

    public RestrictionPeriods(RestrictionPeriodRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<RestrictionPeriod> repository() {
        return repository;
    }
}
