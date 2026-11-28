package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.data.ListingData;
import io.mateu.uidl.data.Option;
import io.mateu.uidl.data.Pageable;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.LookupOptionsSupplier;
import io.mateu.zcbe.backoffice.persistence.HotelStores.DestinationRepository;
import org.springframework.stereotype.Service;

@Service
public class DestinationOptions implements LookupOptionsSupplier {

    private final DestinationRepository destinations;

    public DestinationOptions(DestinationRepository destinations) {
        this.destinations = destinations;
    }

    @Override
    public ListingData<Option> search(String fieldName, String searchText, Pageable pageable, HttpRequest httpRequest) {
        String s = searchText == null ? "" : searchText.toLowerCase();
        return ListingData.of(destinations.findAll().stream()
                .filter(d -> s.isBlank() || d.getName().toLowerCase().contains(s))
                .map(d -> new Option(d.id(), d.getName()))
                .toList());
    }
}
