package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.SearchRequest;

import java.util.SplittableRandom;

/**
 * Reproducible search requests for a destination. Generated up front (allocation happens here,
 * never in the measured loop); a benchmark cycles over the array.
 *
 * <p>Arrival is uniform over the horizon (leaving room for the stay); booking lead time follows a
 * typical leisure curve: 20 % last minute (0-7 days), 30 % 8-30, 30 % 31-90, 20 % 91-180.
 */
public final class RequestMix {

    private RequestMix() {
    }

    public static SearchRequest[] generate(DatasetSpec spec, int destination, int nights, Occupancy occupancy, int count) {
        SplittableRandom rnd = new SplittableRandom(SyntheticCatalog.mix(spec.seed() ^ 0x5EA2C4L,
                ((long) destination << 40) ^ ((long) nights << 20) ^ ((long) occupancy.ordinal() << 8)));
        SearchRequest[] requests = new SearchRequest[count];
        int span = spec.days() - nights;
        for (int i = 0; i < count; i++) {
            int checkIn = spec.firstDay() + rnd.nextInt(span + 1);
            SearchRequest req = new SearchRequest().set(destination, checkIn, nights, checkIn - lead(rnd), occupancy.adults);
            for (int c = 0; c < occupancy.children; c++) {
                req.addChild(2 + rnd.nextInt(10));
            }
            requests[i] = req;
        }
        return requests;
    }

    private static int lead(SplittableRandom rnd) {
        double p = rnd.nextDouble();
        if (p < 0.2) {
            return rnd.nextInt(8);
        }
        if (p < 0.5) {
            return 8 + rnd.nextInt(23);
        }
        if (p < 0.8) {
            return 31 + rnd.nextInt(60);
        }
        return 91 + rnd.nextInt(90);
    }
}
