package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.AllotmentPeriod;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.AllotmentPeriodRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/allotments")
@Title("Allotments")
public class AllotmentPeriods extends ContractCrud<AllotmentPeriod> {

    private final AllotmentPeriodRepository repository;

    public AllotmentPeriods(AllotmentPeriodRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<AllotmentPeriod> repository() {
        return repository;
    }
}
