package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.zcbe.backoffice.model.RoomType;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import io.mateu.zcbe.backoffice.persistence.Repositories.RoomTypeRepository;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

@Service
@Scope("prototype")
@UI("/room-types")
@Title("Tipos de habitación")
public class RoomTypes extends ContractCrud<RoomType> {

    private final RoomTypeRepository repository;

    public RoomTypes(RoomTypeRepository repository) {
        this.repository = repository;
    }

    @Override
    protected ChildRepository<RoomType> repository() {
        return repository;
    }
}
