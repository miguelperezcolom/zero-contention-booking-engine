package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.datagen.SyntheticNames;

import java.util.ArrayList;
import java.util.List;

/**
 * Synthetic hotels as write-model contracts (periods), with invented names. Projecting them gives
 * back exactly the snapshots of {@link SyntheticCatalog}.
 */
public final class SyntheticContracts {

    /** Codes of the plan kinds of the generator (same order as {@link SyntheticCatalog#PLAN_NAMES}). */
    public static final String[] PLAN_CODES = {"FLEX", "NRF", "B2B", "RES"};

    private SyntheticContracts() {
    }

    public static ContractExtractor.Names names(DatasetSpec spec, HotelSnapshot s) {
        String[] roomCodes = new String[s.rooms()];
        String[] roomNames = new String[s.rooms()];
        for (int r = 0; r < s.rooms(); r++) {
            roomCodes[r] = SyntheticNames.roomCode(r);
            roomNames[r] = SyntheticNames.roomName(r);
        }
        int[] kinds = SyntheticCatalog.planKinds(spec, s.hotelId(), s.destinationId());
        String[] planCodes = new String[kinds.length];
        String[] planNames = new String[kinds.length];
        for (int p = 0; p < kinds.length; p++) {
            planCodes[p] = PLAN_CODES[kinds[p]];
            planNames[p] = SyntheticNames.planName(kinds[p]);
        }
        return new ContractExtractor.Names(SyntheticNames.hotelName(spec, s.hotelId()),
                SyntheticCatalog.stars(spec, s.hotelId(), s.destinationId()), roomCodes, roomNames, planCodes, planNames);
    }

    public static HotelContract hotel(DatasetSpec spec, int hotelId, int destinationId) {
        HotelSnapshot s = SyntheticCatalog.hotel(spec, hotelId, destinationId);
        return ContractExtractor.extract(s, names(spec, s));
    }

    public static List<HotelContract> generate(DatasetSpec spec) {
        List<HotelContract> all = new ArrayList<>(spec.totalHotels());
        int id = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            for (int k = 0, n = spec.hotelsIn(d); k < n; k++, id++) {
                all.add(hotel(spec, id, d));
            }
        }
        return all;
    }
}
