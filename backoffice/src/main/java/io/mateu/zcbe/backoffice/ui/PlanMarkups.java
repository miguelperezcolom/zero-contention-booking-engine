package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.PlanMarkup;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.PlanMarkupRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/markups")
@Title("Markups")
public class PlanMarkups extends ContractCrud<PlanMarkup> {

    private final PlanMarkupRepository repository;

    public PlanMarkups(PlanMarkupRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<PlanMarkup> repository() {
        return repository;
    }
}
