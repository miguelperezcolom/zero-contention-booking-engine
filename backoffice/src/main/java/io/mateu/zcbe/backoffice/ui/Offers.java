package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.Offer;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.OfferRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/offers")
@Title("Ofertas")
public class Offers extends ContractCrud<Offer> {

    private final OfferRepository repository;

    public Offers(OfferRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<Offer> repository() {
        return repository;
    }
}
