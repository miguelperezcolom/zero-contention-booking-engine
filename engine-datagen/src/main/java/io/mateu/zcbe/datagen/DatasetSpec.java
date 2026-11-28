package io.mateu.zcbe.datagen;

import java.time.LocalDate;
import java.util.Arrays;

/**
 * What to generate. The same spec always produces the same catalog, bit for bit.
 *
 * <p>Hotel ids are assigned sequentially across destinations; destination {@code d} has
 * {@code hotelsPerDestination[d]} hotels and the profile {@code DestinationProfile.of(d)}.
 */
public record DatasetSpec(long seed, int firstDay, int days, int[] hotelsPerDestination, int rooms, int boards) {

    public static final long DEFAULT_SEED = 20_271_128L;
    public static final int DEFAULT_FIRST_DAY = (int) LocalDate.of(2027, 1, 1).toEpochDay();

    /** Benchmark destinations: 10, 50, 100, 500 and 1000 hotels (destination ids 0..4). */
    public static DatasetSpec benchmark() {
        return new DatasetSpec(DEFAULT_SEED, DEFAULT_FIRST_DAY, 365, new int[]{10, 50, 100, 500, 1000}, 8, 4);
    }

    /** {@code hotels} hotels split in destinations of up to 500, for memory measurements. */
    public static DatasetSpec large(int hotels) {
        int destinations = (hotels + 499) / 500;
        int[] sizes = new int[destinations];
        Arrays.fill(sizes, 500);
        sizes[destinations - 1] = hotels - 500 * (destinations - 1);
        return new DatasetSpec(DEFAULT_SEED, DEFAULT_FIRST_DAY, 365, sizes, 8, 4);
    }

    public int destinations() {
        return hotelsPerDestination.length;
    }

    public int totalHotels() {
        int total = 0;
        for (int n : hotelsPerDestination) {
            total += n;
        }
        return total;
    }

    /** Id of the first hotel of destination {@code d}. */
    public int firstHotelId(int destination) {
        int id = 0;
        for (int d = 0; d < destination; d++) {
            id += hotelsPerDestination[d];
        }
        return id;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DatasetSpec s && seed == s.seed && firstDay == s.firstDay && days == s.days
                && rooms == s.rooms && boards == s.boards && Arrays.equals(hotelsPerDestination, s.hotelsPerDestination);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(seed) * 31 + Arrays.hashCode(hotelsPerDestination);
    }

    @Override
    public String toString() {
        return "DatasetSpec[seed=" + seed + ", firstDay=" + LocalDate.ofEpochDay(firstDay) + ", days=" + days
                + ", hotelsPerDestination=" + Arrays.toString(hotelsPerDestination) + ", rooms=" + rooms + ", boards=" + boards + "]";
    }
}
