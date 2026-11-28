package io.mateu.zcbe.backoffice.persistence;

import io.mateu.uidl.interfaces.CrudStore;
import io.mateu.zcbe.backoffice.model.Destination;
import io.mateu.zcbe.backoffice.model.Hotel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** Stores of destinations and hotels (the roots of the write model). */
public final class HotelStores {

    private HotelStores() {
    }

    public interface DestinationRepository extends JpaRepository<Destination, Long> {
    }

    public interface HotelRepository extends JpaRepository<Hotel, Long> {
    }

    @Service
    public static class DestinationStore implements CrudStore<Destination> {
        private final DestinationRepository repository;

        public DestinationStore(DestinationRepository repository) {
            this.repository = repository;
        }

        @Override
        public Optional<Destination> findById(String id) {
            return repository.findById(Long.valueOf(id));
        }

        @Override
        public String save(Destination entity) {
            if (entity.getId() == null) {
                entity.setId(repository.findAll().stream().mapToLong(Destination::getId).max().orElse(-1) + 1);
            }
            return repository.save(entity).id();
        }

        @Override
        public List<Destination> findAll() {
            return repository.findAll();
        }

        @Override
        public void deleteAllById(List<String> selectedIds) {
            repository.deleteAllById(selectedIds.stream().map(Long::valueOf).toList());
        }
    }

    @Service
    public static class HotelStore implements CrudStore<Hotel> {
        private final HotelRepository repository;

        public HotelStore(HotelRepository repository) {
            this.repository = repository;
        }

        private static Hotel bind(Hotel h) {
            h.setDestination(h.getDestinationId() == null ? null : String.valueOf(h.getDestinationId()));
            return h;
        }

        @Override
        public Optional<Hotel> findById(String id) {
            return repository.findById(Long.valueOf(id)).map(HotelStore::bind);
        }

        @Override
        public String save(Hotel entity) {
            entity.setDestinationId(Long.valueOf(entity.getDestination()));
            if (entity.getId() == null) {
                entity.setId(repository.findAll().stream().mapToLong(Hotel::getId).max().orElse(-1) + 1);
            }
            return repository.save(entity).id();
        }

        @Override
        public List<Hotel> findAll() {
            return repository.findAll().stream().map(HotelStore::bind).toList();
        }

        @Override
        public void deleteAllById(List<String> selectedIds) {
            repository.deleteAllById(selectedIds.stream().map(Long::valueOf).toList());
        }
    }
}
