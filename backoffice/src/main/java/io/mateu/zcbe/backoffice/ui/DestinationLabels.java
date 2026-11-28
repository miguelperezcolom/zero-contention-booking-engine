package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.LookupLabelSupplier;
import io.mateu.zcbe.backoffice.persistence.HotelStores.DestinationRepository;
import org.springframework.stereotype.Service;

@Service
public class DestinationLabels implements LookupLabelSupplier {

    private final DestinationRepository destinations;

    public DestinationLabels(DestinationRepository destinations) {
        this.destinations = destinations;
    }

    @Override
    public String label(String fieldName, Object id, HttpRequest httpRequest) {
        if (id == null || String.valueOf(id).isBlank()) {
            return "";
        }
        return destinations.findById(Long.valueOf(String.valueOf(id))).map(d -> d.getName()).orElse(String.valueOf(id));
    }
}
