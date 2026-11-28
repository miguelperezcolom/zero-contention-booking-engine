package io.mateu.zcbe.backoffice.ui;

import io.mateu.core.infra.declarative.orchestrators.crud.AutoCrud;
import io.mateu.uidl.data.ListingData;
import io.mateu.uidl.data.Pageable;
import io.mateu.uidl.interfaces.CrudStore;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.zcbe.backoffice.model.Child;
import io.mateu.zcbe.backoffice.persistence.Repositories.ChildRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;

/**
 * CRUD of one part of the hotel contracts (prices, allotments, restrictions...).
 *
 * <p>Two uses: as a module of the menu it lists every hotel's rows (type a hotel id in the search box
 * to filter); embedded in the contract page with {@link #withHotelId} it is scoped to one hotel and
 * new rows belong to it. Rows are always paged in the database, in id order (the order periods are
 * applied in): a hotel has thousands of periods, the chain millions.
 */
public abstract class ContractCrud<E extends Child> extends AutoCrud<E> {

    private static final int DEFAULT_PAGE = 50;

    String hotelId;

    protected abstract ChildRepository<E> repository();

    @SuppressWarnings("unchecked")
    public <T extends ContractCrud<E>> T withHotelId(String hotelId) {
        this.hotelId = hotelId;
        return (T) this;
    }

    @Override
    public CrudStore<E> store() {
        ChildRepository<E> repository = repository();
        return new CrudStore<>() {
            @Override
            public Optional<E> findById(String id) {
                return repository.findById(Long.valueOf(id));
            }

            @Override
            public String save(E entity) {
                if (entity.getHotelId() == null && hotelId != null) {
                    entity.setHotelId(Long.valueOf(hotelId));
                }
                return repository.save(entity).id();
            }

            @Override
            public List<E> findAll() {
                return List.of();   // never load whole tables: listings go through fetchRows
            }

            @Override
            public void deleteAllById(List<String> selectedIds) {
                repository.deleteAllById(selectedIds.stream().map(Long::valueOf).toList());
            }
        };
    }

    @Override
    @SuppressWarnings("unchecked")
    public ListingData<E> fetchRows(String searchText, E filters, Pageable pageable, HttpRequest httpRequest) {
        int size = pageable != null && pageable.size() > 0 ? pageable.size() : DEFAULT_PAGE;
        int page = pageable != null ? pageable.page() : 0;
        PageRequest request = PageRequest.of(page, size, Sort.by("id"));
        String hotel = hotelId != null ? hotelId
                : searchText != null && searchText.trim().matches("\\d+") ? searchText.trim() : null;
        var rows = hotel != null ? repository().findByHotelId(Long.valueOf(hotel), request) : repository().findAll(request);
        return new ListingData<>(new io.mateu.uidl.data.Page<>(searchText == null ? "" : searchText, size, page,
                rows.getTotalElements(), rows.getContent()));
    }
}
