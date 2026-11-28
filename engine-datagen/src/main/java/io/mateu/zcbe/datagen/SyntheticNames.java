package io.mateu.zcbe.datagen;

import java.util.SplittableRandom;

/** Invented, stable names for synthetic destinations, hotels, rooms, boards and plans. */
public final class SyntheticNames {

    public static final String[] BOARD_NAMES = {"Solo alojamiento", "Alojamiento y desayuno", "Media pensión", "Pensión completa"};

    private static final String[] BEACH = {"Bahía Lumen", "Cala Serena", "Puerto Arena", "Costa Brava Azul", "Isla Marea"};
    private static final String[] CITY = {"Ciudad Alta", "Villa Mercado", "Puerta Norte", "Plaza Mayor Nueva", "Barrio Lumbre"};
    private static final String[] SKI = {"Valle Blanco", "Pico Escarcha", "Collado Nevero", "Sierra Albor", "Cumbre Helada"};

    private static final String[] PREFIX = {"Hotel", "Gran Hotel", "Resort", "Apartahotel", "Hostal", "Suites"};
    private static final String[] WORD_A = {"Brisa", "Sol", "Luna", "Mar", "Faro", "Olivo", "Coral", "Alba", "Roble", "Jardín",
            "Cielo", "Duna", "Ancla", "Palma", "Mirador", "Cumbre", "Arce", "Lago", "Nube", "Piedra"};
    private static final String[] WORD_B = {"Dorada", "Azul", "Serena", "Clara", "Real", "Antigua", "del Puerto", "Verde",
            "de Plata", "Bella", "del Valle", "Alta", "Marina", "Norte", "del Sur"};

    private SyntheticNames() {
    }

    public static String destinationName(int destination) {
        DestinationProfile p = DestinationProfile.of(destination);
        String[] names = p == DestinationProfile.BEACH ? BEACH : p == DestinationProfile.CITY ? CITY : SKI;
        int round = destination / 3;
        String base = names[round % names.length];
        return round < names.length ? base : base + " " + (round / names.length + 1);
    }

    public static String hotelName(DatasetSpec spec, int hotelId) {
        SplittableRandom rnd = new SplittableRandom(spec.seed() * 31 + hotelId);
        return PREFIX[rnd.nextInt(PREFIX.length)] + " " + WORD_A[rnd.nextInt(WORD_A.length)] + " "
                + WORD_B[rnd.nextInt(WORD_B.length)];
    }

    public static String roomCode(int room) {
        return SyntheticCatalog.ROOM_NAMES[room % SyntheticCatalog.ROOM_NAMES.length][0];
    }

    public static String roomName(int room) {
        return SyntheticCatalog.ROOM_NAMES[room % SyntheticCatalog.ROOM_NAMES.length][1];
    }

    public static String planName(int kind) {
        return SyntheticCatalog.PLAN_NAMES[kind];
    }
}
