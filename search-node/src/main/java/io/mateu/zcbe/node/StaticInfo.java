package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.datagen.SyntheticNames;

/**
 * Names and descriptive data, pre-encoded as JSON fragments at startup so responses only copy bytes.
 * Indexed like the catalog (hotel index) and the room ladder.
 */
final class StaticInfo {

    final byte[][] hotelName;
    final int[] stars;
    final byte[][] destinationName;
    final byte[][] roomCode;
    final byte[][] roomName;
    final byte[][] boardCode;
    final byte[][] boardName;
    /** Plan names per hotel: planName[hotelIndex][plan]. */
    final byte[][][] planName;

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
        destinationName = new byte[spec.destinations()][];
        for (int d = 0; d < spec.destinations(); d++) {
            destinationName[d] = JsonWriter.string(SyntheticNames.destinationName(d));
        }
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
}
