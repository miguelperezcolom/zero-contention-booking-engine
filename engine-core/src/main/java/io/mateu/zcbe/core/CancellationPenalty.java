package io.mateu.zcbe.core;

/**
 * What cancelling a booking costs, from the tiers of its rate plan (model v2 §11). Write-side code
 * (phase 5): it runs once per cancellation, never on the search path.
 *
 * <p>A tier's deadline is a day: {@code ARRIVAL} = check-in minus {@code days}, {@code BOOKING} = booking
 * day plus {@code days}, {@code ABSOLUTE} = its date. A tier applies when the booking is cancelled on
 * its deadline day or later. The penalty is the largest of the applicable tiers:
 * <ul>
 *   <li>{@code NIGHTS}: the share of the selling price of the first {@code value} nights, weighted by
 *       each night's accommodation amount (so a cheap night costs less than an expensive one);</li>
 *   <li>{@code PERCENT}: {@code value} basis points of the selling price, rounded half up;</li>
 *   <li>{@code FLAT}: {@code value} cents;</li>
 *   <li>{@code FULL}: the whole selling price.</li>
 * </ul>
 * Never more than the selling price; the tourist tax is never a penalty (it is not owed if the guest
 * does not stay). No tiers = free cancellation.
 *
 * <p>Model v3 §12: a tier has a type (cancellation, no-show, modification) and the payment methods
 * it applies to; {@link #cents(PenaltyType, int, HotelSnapshotBuilder.CancellationTier[], int, int, int, long, long[])}
 * considers only the tiers of that type and method. The v2 entry point is cancellation, any method.
 */
public final class CancellationPenalty {

    private CancellationPenalty() {
    }

    /** Epoch day from which the tier applies. */
    public static int deadline(HotelSnapshotBuilder.CancellationTier t, int checkIn, int bookingDay) {
        switch (t.from()) {       // classic switch: the core also builds with --release 11 (Raspberry Pi)
            case ARRIVAL:
                return checkIn - t.days();
            case BOOKING:
                return bookingDay + t.days();
            default:
                return t.date();
        }
    }

    /**
     * @param nightUnits accommodation per night (any unit: only the proportions matter), for {@code NIGHTS}
     * @return the penalty in cents, 0..sellingCents
     */
    public static long cents(HotelSnapshotBuilder.CancellationTier[] tiers, int checkIn, int bookingDay, int cancelDay,
                             long sellingCents, long[] nightUnits) {
        return cents(PenaltyType.CANCELLATION, -1, tiers, checkIn, bookingDay, cancelDay, sellingCents, nightUnits);
    }

    /**
     * Penalty of {@code type} for a booking paid with {@code paymentMethod} (0..63; -1 = any tier
     * regardless of its methods), on {@code day} (the cancellation, modification or no-show day).
     */
    public static long cents(PenaltyType type, int paymentMethod, HotelSnapshotBuilder.CancellationTier[] tiers,
                             int checkIn, int bookingDay, int day, long sellingCents, long[] nightUnits) {
        long penalty = 0;
        for (HotelSnapshotBuilder.CancellationTier t : tiers) {
            if (t.type() != type || (paymentMethod >= 0 && (t.paymentMethods() & (1L << paymentMethod)) == 0)
                    || day < deadline(t, checkIn, bookingDay)) {
                continue;
            }
            long p;
            switch (t.basis()) {
                case FULL:
                    p = sellingCents;
                    break;
                case FLAT:
                    p = t.value();
                    break;
                case PERCENT:
                    p = (sellingCents * t.value() + Money.BP / 2) / Money.BP;
                    break;
                default:
                    p = nights(sellingCents, nightUnits, t.value());
            }
            penalty = Math.max(penalty, p);
        }
        return Math.max(0, Math.min(sellingCents, penalty));
    }

    private static long nights(long sellingCents, long[] nightUnits, int n) {
        long all = 0;
        long first = 0;
        for (int i = 0; i < nightUnits.length; i++) {
            all += nightUnits[i];
            if (i < n) {
                first += nightUnits[i];
            }
        }
        if (all <= 0) {
            return nightUnits.length == 0 ? 0 : sellingCents * Math.min(n, nightUnits.length) / nightUnits.length;
        }
        // sellingCents * first / all without overflow (amounts are bounded by Limits, but be safe)
        return java.math.BigInteger.valueOf(sellingCents).multiply(java.math.BigInteger.valueOf(first))
                .add(java.math.BigInteger.valueOf(all / 2))
                .divide(java.math.BigInteger.valueOf(all)).longValue();
    }
}
