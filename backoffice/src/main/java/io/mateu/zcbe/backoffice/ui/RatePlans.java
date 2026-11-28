package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.RowRoute;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.RatePlan;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.RatePlanRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/rate-plans")
@Title("Rate plans")
@RowRoute("/tariffs/${row.id}")
public class RatePlans extends ContractCrud<RatePlan> {

    private final RatePlanRepository repository;

    public RatePlans(RatePlanRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<RatePlan> repository() {
        return repository;
    }
}
