package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.CancellationTier;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.CancellationTierRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/cancellation")
@Title("Condiciones de cancelación")
public class CancellationTiers extends ContractCrud<CancellationTier> {

    private final CancellationTierRepository repository;

    public CancellationTiers(CancellationTierRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<CancellationTier> repository() {
        return repository;
    }
}
