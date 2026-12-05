package io.mateu.zcbe.core;

/**
 * The model v3 conditions of a request (buyer, promo code, loyalty tier, extras) as the optional
 * suffix of a rate id, so that re-valuating an option (valuation, prebook) prices it for the same
 * buyer: {@code ~c<client>.g<clientGroup>.t<agentType>.s<saleScope>.p<promo>.l<loyalty>.x<code>-<qty>...},
 * only the non-zero parts, nothing at all for a v2-style request (v2 rate ids are unchanged).
 */
public final class RateConditions {

    public static final char SEPARATOR = '~';

    private RateConditions() {
    }

    /** Appends the suffix (with its separator) if the request has any v3 condition; no allocation. */
    public static void append(StringBuilder sb, SearchRequest req) {
        if (req.client() == 0 && req.clientGroup() == 0 && req.agentType() == 0 && req.saleScope() == 0
                && req.promo() == 0 && req.loyaltyTier() == 0 && req.extraCount() == 0) {
            return;
        }
        sb.append(SEPARATOR);
        int start = sb.length();
        part(sb, start, 'c', req.client());
        part(sb, start, 'g', req.clientGroup());
        part(sb, start, 't', req.agentType());
        part(sb, start, 's', req.saleScope());
        part(sb, start, 'p', req.promo());
        part(sb, start, 'l', req.loyaltyTier());
        for (int i = 0; i < req.extraCount(); i++) {
            if (sb.length() > start) {
                sb.append('.');
            }
            sb.append('x').append(req.extraCode(i)).append('-').append(req.extraQuantity(i));
        }
    }

    private static void part(StringBuilder sb, int start, char key, int value) {
        if (value != 0) {
            if (sb.length() > start) {
                sb.append('.');
            }
            sb.append(key).append(value);
        }
    }

    /** The rate id without its suffix. */
    public static String base(String rateId) {
        int at = rateId.indexOf(SEPARATOR);
        return at < 0 ? rateId : rateId.substring(0, at);
    }

    /**
     * Applies the suffix of {@code rateId} (if any) to a request already {@code set}.
     *
     * @throws IllegalArgumentException if the suffix is malformed or out of range
     */
    public static SearchRequest apply(String rateId, SearchRequest req) {
        int at = rateId.indexOf(SEPARATOR);
        if (at < 0) {
            return req;
        }
        int client = 0;
        int group = 0;
        int agentType = 0;
        int saleScope = 0;
        for (String part : rateId.substring(at + 1).split("\\.")) {
            if (part.length() < 2) {
                throw new IllegalArgumentException("malformed rate conditions");
            }
            String v = part.substring(1);
            char key = part.charAt(0);
            if (key == 'c') {
                client = Integer.parseInt(v);
            } else if (key == 'g') {
                group = Integer.parseInt(v);
            } else if (key == 't') {
                agentType = Integer.parseInt(v);
            } else if (key == 's') {
                saleScope = Integer.parseInt(v);
            } else if (key == 'p') {
                req.promo(Integer.parseInt(v));
            } else if (key == 'l') {
                req.loyalty(Integer.parseInt(v));
            } else if (key == 'x') {
                int dash = v.indexOf('-');
                if (dash < 1) {
                    throw new IllegalArgumentException("malformed extra in rate conditions");
                }
                req.extra(Integer.parseInt(v.substring(0, dash)), Integer.parseInt(v.substring(dash + 1)));
            } else {
                throw new IllegalArgumentException("unknown rate condition " + key);
            }
        }
        return req.buyer(client, group, agentType, saleScope);
    }
}
