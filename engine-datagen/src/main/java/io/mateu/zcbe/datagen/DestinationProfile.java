package io.mateu.zcbe.datagen;

/**
 * Seasonality of a destination: monthly price multipliers, weekend uplift and how often its
 * hotels skip the bigger boards. Demand pressure (0 = lowest month, 1 = peak) derives from prices.
 */
public enum DestinationProfile {

    BEACH(new double[]{0.75, 0.75, 0.80, 0.90, 1.00, 1.25, 1.60, 1.75, 1.30, 1.00, 0.80, 0.85},
            0.00, 0.03, 0.15),
    CITY(new double[]{0.90, 0.90, 1.00, 1.10, 1.15, 1.10, 1.00, 0.95, 1.15, 1.15, 1.00, 1.05},
            0.15, 0.40, 0.60),
    SKI(new double[]{1.50, 1.60, 1.40, 1.10, 0.70, 0.70, 0.75, 0.75, 0.70, 0.70, 1.00, 1.40},
            0.05, 0.05, 0.20);

    private static final DestinationProfile[] ALL = values();

    final double[] monthly;
    final double weekendUplift;
    final double noHalfBoard;
    final double noFullBoard;
    private final double min;
    private final double max;

    DestinationProfile(double[] monthly, double weekendUplift, double noHalfBoard, double noFullBoard) {
        this.monthly = monthly;
        this.weekendUplift = weekendUplift;
        this.noHalfBoard = noHalfBoard;
        this.noFullBoard = noFullBoard;
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (double m : monthly) {
            lo = Math.min(lo, m);
            hi = Math.max(hi, m);
        }
        this.min = lo;
        this.max = hi;
    }

    /** Profile of destination {@code d}: beach, city, ski, beach, ... */
    public static DestinationProfile of(int destination) {
        return ALL[destination % ALL.length];
    }

    double pressure(int month0) {
        return (monthly[month0] - min) / (max - min);
    }
}
