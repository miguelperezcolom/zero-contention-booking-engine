package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.DiscardReason;
import io.mateu.zcbe.core.Diagnostics;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;

/**
 * Plausibility of a dataset for a request mix: share of hotels with an option, average price per
 * night of the winners, and why rooms are discarded. Uses {@link Diagnostics}, so it is slow.
 */
public final class DatasetStats {

    public final int searches;
    public final long hotelsSearched;
    public final long hotelsWithOption;
    public final long nightsPriced;
    public final long centsPriced;
    /** Discarded (plan, room) options by first failing rule, indexed by {@link DiscardReason#ordinal()}. */
    public final long[] roomDiscards;

    private DatasetStats(int searches, long hotelsSearched, long hotelsWithOption, long nightsPriced, long centsPriced, long[] roomDiscards) {
        this.searches = searches;
        this.hotelsSearched = hotelsSearched;
        this.hotelsWithOption = hotelsWithOption;
        this.nightsPriced = nightsPriced;
        this.centsPriced = centsPriced;
        this.roomDiscards = roomDiscards;
    }

    public static DatasetStats of(Catalog catalog, SearchRequest[] requests) {
        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        SearchResult out = new SearchResult(catalog.maxHotelsPerDestination());
        long searched = 0;
        long withOption = 0;
        long nights = 0;
        long cents = 0;
        long[] discards = new long[DiscardReason.values().length];
        for (SearchRequest req : requests) {
            int found = engine.search(req, out);
            withOption += found;
            for (int i = 0; i < found; i++) {
                cents += out.sellingCents(i) / req.rooms();
                nights += req.nights();
            }
            for (int hi = 0; hi < catalog.size(); hi++) {
                if (catalog.hotel(hi).destinationId() != req.destinationId()) {
                    continue;
                }
                searched++;
                for (int plan = 0; plan < catalog.hotel(hi).plans(); plan++) {
                    for (int room = 0; room < catalog.hotel(hi).rooms(); room++) {
                        discards[Diagnostics.option(catalog, hi, plan, room, req).ordinal()]++;
                    }
                }
            }
        }
        return new DatasetStats(requests.length, searched, withOption, nights, cents, discards);
    }

    public double availability() {
        return hotelsSearched == 0 ? 0 : (double) hotelsWithOption / hotelsSearched;
    }

    public double averageNightEuros() {
        return nightsPriced == 0 ? 0 : centsPriced / 100.0 / nightsPriced;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("searches=%d hotelSearches=%d withOption=%.1f%% avgNight=%.2f EUR%n",
                searches, hotelsSearched, availability() * 100, averageNightEuros()));
        long total = 0;
        for (long n : roomDiscards) {
            total += n;
        }
        for (DiscardReason r : DiscardReason.values()) {
            sb.append(String.format("  %-18s %6.2f%%%n", r, total == 0 ? 0 : roomDiscards[r.ordinal()] * 100.0 / total));
        }
        return sb.toString();
    }
}
