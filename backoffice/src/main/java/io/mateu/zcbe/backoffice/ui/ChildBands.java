package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.ChildBand;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildBandRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/child-bands")
@Title("Franjas de edad")
public class ChildBands extends ContractCrud<ChildBand> {

    private final ChildBandRepository repository;

    public ChildBands(ChildBandRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<ChildBand> repository() {
        return repository;
    }
}
