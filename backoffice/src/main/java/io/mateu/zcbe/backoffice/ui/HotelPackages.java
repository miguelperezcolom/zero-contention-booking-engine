package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.HotelPackage;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.HotelPackageRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/packages")
@Title("Supplements")
public class HotelPackages extends ContractCrud<HotelPackage> {

    private final HotelPackageRepository repository;

    public HotelPackages(HotelPackageRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<HotelPackage> repository() {
        return repository;
    }
}
