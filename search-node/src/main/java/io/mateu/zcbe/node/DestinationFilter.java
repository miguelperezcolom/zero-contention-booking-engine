package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.EventPartitions;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;

import java.util.BitSet;
import java.util.stream.IntStream;

/**
 * The destinations a shard serves ({@code -Dzcbe.destinations}): a comma-separated list of ids
 * and inclusive ranges, e.g. {@code 0-17}, {@code 3,7,20-29}. Immutable; {@link #contains} is
 * one bit test, no allocation. {@code null} / blank / {@code *} means every destination.
 */
final class DestinationFilter {

    static final DestinationFilter ALL = new DestinationFilter(null, "*");

    private final BitSet ids;      // null = all
    private final String text;

    private DestinationFilter(BitSet ids, String text) {
        this.ids = ids;
        this.text = text;
    }

    static DestinationFilter parse(String spec) {
        if (spec == null || spec.isBlank() || spec.trim().equals("*")) {
            return ALL;
        }
        BitSet ids = new BitSet();
        for (String part : spec.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            int dash = p.indexOf('-', 1);
            int from = Integer.parseInt((dash < 0 ? p : p.substring(0, dash)).trim());
            int to = dash < 0 ? from : Integer.parseInt(p.substring(dash + 1).trim());
            if (from < 0 || to < from) {
                throw new IllegalArgumentException("bad destination range: " + p);
            }
            ids.set(from, to + 1);
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("no destinations in: " + spec);
        }
        return new DestinationFilter(ids, spec.trim());
    }

    boolean all() {
        return ids == null;
    }

    /** Highest destination id listed (-1 for {@link #ALL}). */
    int maxId() {
        return ids == null ? -1 : ids.length() - 1;
    }

    /**
     * Partitions of the event topics (of {@code partitions}) that hold these destinations' events:
     * {@code {d mod partitions}} ({@link EventPartitions}); every partition for {@link #ALL}.
     */
    BitSet partitions(int partitions) {
        if (ids == null) {
            BitSet all = new BitSet(partitions);
            all.set(0, partitions);
            return all;
        }
        return EventPartitions.of(ids, partitions);
    }

    boolean contains(int destination) {
        return ids == null ? destination >= 0 : destination >= 0 && ids.get(destination);
    }

    /**
     * The synthetic catalog of {@code spec} restricted to these destinations. Hotels keep the ids
     * (and therefore the data) they have in the full catalog; built in parallel (every hotel is
     * generated from its own seed, so the result does not depend on the order).
     */
    Catalog synthetic(DatasetSpec spec) {
        if (all()) {
            int[] dest = new int[spec.totalHotels()];
            for (int d = 0, id = 0; d < spec.destinations(); d++) {
                for (int k = 0; k < spec.hotelsIn(d); k++) {
                    dest[id++] = d;
                }
            }
            return new Catalog(IntStream.range(0, dest.length).parallel()
                    .mapToObj(id -> SyntheticCatalog.hotel(spec, id, dest[id])).toArray(HotelSnapshot[]::new));
        }
        int n = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            if (contains(d)) {
                n += spec.hotelsIn(d);
            }
        }
        int[] ids = new int[n];
        int[] dest = new int[n];
        for (int d = 0, k = 0; d < spec.destinations(); d++) {
            if (contains(d)) {
                int first = spec.firstHotelId(d);
                for (int h = 0; h < spec.hotelsIn(d); h++, k++) {
                    ids[k] = first + h;
                    dest[k] = d;
                }
            }
        }
        return new Catalog(IntStream.range(0, n).parallel()
                .mapToObj(k -> SyntheticCatalog.hotel(spec, ids[k], dest[k])).toArray(HotelSnapshot[]::new));
    }

    @Override
    public String toString() {
        return text;
    }
}
