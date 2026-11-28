package io.mateu.zcbe.backoffice.booking;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Everything that makes these bookings impossible to mistake for real ones: the notice every
 * response, confirmation and screen carries, references that read {@code TEST-...}, and guest data
 * rules that refuse real-looking contact details. Nothing is reserved, nothing is charged, no email
 * is ever sent.
 */
public final class TestBookings {

    public static final String NOTICE =
            "Demo only — fictional hotels, test bookings. Nothing is reserved and nothing is charged.";

    /** Holder name that makes the simulated payment fail (to exercise the saga's compensation). */
    public static final String DECLINE_TRIGGER = "decline";

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern NAME = Pattern.compile("[\\p{L} .'-]{1,80}");
    /** Reserved example domains (RFC 2606) and the .test TLD only: never a real mailbox. */
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]{1,64}@(example\\.(com|org|net)|[A-Za-z0-9.-]+\\.(test|example))");

    private TestBookings() {
    }

    /** {@code TEST-} plus six characters, e.g. {@code TEST-7F3K9Q}. */
    public static String reference() {
        StringBuilder sb = new StringBuilder("TEST-");
        for (int i = 0; i < 6; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String validName(String name) {
        String n = name == null ? "" : name.trim();
        if (!NAME.matcher(n).matches()) {
            throw new BookingException(400, "holder.name: a fictional name, letters and spaces only (e.g. Jane Doe)");
        }
        return n;
    }

    /** Optional; when given it must be an example address (example.com / example.org / example.net / *.test). */
    public static String validEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String e = email.trim();
        if (!EMAIL.matcher(e).matches()) {
            throw new BookingException(400, "holder.email: use a fictional address such as jane@example.com"
                    + " (example.com, example.org, example.net or *.test); it is never contacted");
        }
        return e;
    }

    public static boolean declines(String holderName) {
        return holderName != null && holderName.toLowerCase(java.util.Locale.ROOT).contains(DECLINE_TRIGGER);
    }
}
