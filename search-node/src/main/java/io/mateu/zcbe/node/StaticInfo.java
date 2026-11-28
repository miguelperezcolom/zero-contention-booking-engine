package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.datagen.SyntheticNames;

import java.util.Map;

/**
 * Names and descriptive data, pre-encoded as JSON fragments so responses only copy bytes. Indexed
 * like the catalog (hotel index) and the room ladder. Immutable: a node fed by events builds a new
 * one for each catalog that adds hotels or changes their names ({@link #of}) and publishes it
 * before the catalog, so a reader always finds an entry for every index of the catalog it read.
 */
final class StaticInfo {

    private static final byte[][] NO_PLANS = new byte[0][];

    final byte[][] hotelName;
    final int[] stars;
    final byte[][] destinationName;
    final byte[][] roomCode;
    final byte[][] roomName;
    final byte[][] boardCode;
    final byte[][] boardName;
    /** Plan names per hotel: planName[hotelIndex][plan]. */
    final byte[][][] planName;

    /** Synthetic names of a generated catalog. */
    StaticInfo(DatasetSpec spec, Catalog catalog) {
        int n = catalog.size();
        hotelName = new byte[n][];
        stars = new int[n];
        planName = new byte[n][][];
        for (int i = 0; i < n; i++) {
            HotelSnapshot h = catalog.hotel(i);
            hotelName[i] = JsonWriter.string(SyntheticNames.hotelName(spec, h.hotelId()));
            stars[i] = SyntheticCatalog.stars(spec, h.hotelId(), h.destinationId());
            int[] kinds = SyntheticCatalog.planKinds(spec, h.hotelId(), h.destinationId());
            planName[i] = new byte[kinds.length][];
            for (int p = 0; p < kinds.length; p++) {
                planName[i][p] = JsonWriter.string(SyntheticNames.planName(kinds[p]));
            }
        }
        destinationName = destinationNames(spec.destinations());
        roomCode = new byte[SyntheticCatalog.ROOM_NAMES.length][];
        roomName = new byte[SyntheticCatalog.ROOM_NAMES.length][];
        for (int r = 0; r < roomCode.length; r++) {
            roomCode[r] = JsonWriter.string(SyntheticCatalog.ROOM_NAMES[r][0]);
            roomName[r] = JsonWriter.string(SyntheticCatalog.ROOM_NAMES[r][1]);
        }
        Board[] boards = Board.values();
        boardCode = new byte[boards.length][];
        boardName = new byte[boards.length][];
        for (int b = 0; b < boards.length; b++) {
            boardCode[b] = JsonWriter.string(boards[b].name());
            boardName[b] = JsonWriter.string(SyntheticNames.BOARD_NAMES[b]);
        }
    }

    private StaticInfo(StaticInfo base, byte[][] hotelName, int[] stars, byte[][][] planName, byte[][] destinationName) {
        this.hotelName = hotelName;
        this.stars = stars;
        this.planName = planName;
        this.destinationName = destinationName;
        this.roomCode = base.roomCode;
        this.roomName = base.roomName;
        this.boardCode = base.boardCode;
        this.boardName = base.boardName;
    }

    /**
     * Names for {@code catalog} taken from the labels the write side sends with each snapshot
     * (hotels without labels get a neutral placeholder). O(hotels) reference copies.
     */
    StaticInfo of(Catalog catalog, Map<Integer, Labels> labels) {
        int n = catalog.size();
        byte[][] names = new byte[n][];
        int[] st = new int[n];
        byte[][][] plans = new byte[n][][];
        int maxDestination = -1;                      // destinations of the fed catalog
        for (int i = 0; i < n; i++) {
            HotelSnapshot h = catalog.hotel(i);
            Labels l = labels.get(h.hotelId());
            if (l == null) {
                l = Labels.placeholder(h.hotelId());
            }
            names[i] = l.name;
            st[i] = l.stars;
            plans[i] = l.plans;
            maxDestination = Math.max(maxDestination, h.destinationId());
        }
        byte[][] destinations = maxDestination + 1 == destinationName.length ? destinationName : destinationNames(maxDestination + 1);
        return new StaticInfo(this, names, st, plans, destinations);
    }

    /** Name of a hotel's plan (a placeholder if the plan is newer than these names). */
    byte[] planName(int hotelIndex, int plan) {
        byte[][] p = hotelIndex < planName.length ? planName[hotelIndex] : NO_PLANS;
        return plan < p.length ? p[plan] : Labels.planPlaceholder(plan);
    }

    byte[] hotelName(int hotelIndex) {
        return hotelIndex < hotelName.length ? hotelName[hotelIndex] : JsonWriter.string("Hotel");
    }

    int stars(int hotelIndex) {
        return hotelIndex < stars.length ? stars[hotelIndex] : 0;
    }

    private static byte[][] destinationNames(int n) {
        byte[][] names = new byte[n][];
        for (int d = 0; d < n; d++) {
            names[d] = JsonWriter.string(SyntheticNames.destinationName(d));
        }
        return names;
    }

    /** Descriptive data of one hotel as the write side sends it (headers of its snapshot), pre-encoded. */
    static final class Labels {
        final byte[] name;
        final int stars;
        final byte[][] plans;

        Labels(String name, int stars, String[] planNames) {
            this.name = JsonWriter.string(name);
            this.stars = stars;
            this.plans = new byte[planNames.length][];
            for (int p = 0; p < planNames.length; p++) {
                plans[p] = JsonWriter.string(planNames[p]);
            }
        }

        static Labels placeholder(int hotelId) {
            return new Labels("Hotel " + hotelId, 0, new String[0]);
        }

        static byte[] planPlaceholder(int plan) {
            return JsonWriter.string("Plan " + (plan + 1));
        }
    }
}
