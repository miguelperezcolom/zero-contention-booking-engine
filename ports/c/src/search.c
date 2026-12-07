/*
 * The hot path: SearchEngine.java + the Rules.java and Valuator.java it uses, rule for rule and in
 * the same order (same discards, same pruning, same integer money, same tie-breaks). No allocation,
 * no locks. Snapshots are validated at decode time (codec.c), so indexes need no checks here.
 *
 * Money that can exceed the int64 range with hostile (but valid) snapshots, such as an exchange
 * rate of 10^9 ppm or the sum of the rooms of a mixed booking, uses wrapping arithmetic (wadd,
 * wmul): Java's long wraps there, so the results stay equal and C has no undefined behaviour.
 */
#include "zcbe.h"

#include <stdlib.h>
#include <string.h>

#define UNAVAILABLE (-1)
#define AVAILABLE 0
#define AVAILABLE_ON_REQUEST 1

/* ================================================================ integer helpers */

static inline int64_t wadd(int64_t a, int64_t b) {
    return (int64_t) ((uint64_t) a + (uint64_t) b);
}

static inline int64_t wmul(int64_t a, int64_t b) {
    return (int64_t) ((uint64_t) a * (uint64_t) b);
}

static inline int64_t floor_div(int64_t x, int64_t d) {      /* Math.floorDiv, d > 0 */
    int64_t q = x / d;
    return (x % d != 0 && x < 0) ? q - 1 : q;
}

static inline int ctz64(uint64_t v) {
    return __builtin_ctzll(v);
}

static inline int popcount64(uint64_t v) {
    return __builtin_popcountll(v);
}

/* ================================================================ bits (Bits.java) */

static inline int bit_get(const uint64_t *w, int base, int i) {
    return (w[base + (i >> 6)] >> (i & 63)) & 1;
}

/* Any bit set in [from, to), from < to. */
static inline int any_set(const uint64_t *w, int base, int from, int to) {
    int fw = from >> 6, lw = (to - 1) >> 6;
    uint64_t first = ~0ULL << (from & 63);
    uint64_t last = ~0ULL >> (63 - ((to - 1) & 63));
    if (fw == lw) {
        return (w[base + fw] & first & last) != 0;
    }
    if (w[base + fw] & first) {
        return 1;
    }
    for (int i = fw + 1; i < lw; i++) {
        if (w[base + i]) {
            return 1;
        }
    }
    return (w[base + lw] & last) != 0;
}

static inline uint64_t occupancy_bit(int adults, int children) {
    return adults < 8 && children < 8 ? 1ULL << (8 * adults + children) : 0;
}

static inline const int32_t *plan_of(const zc_hotel *h, int p) {
    return h->hdr + h->plan_base + p * PLAN_STRIDE;
}

/* ================================================================ hotel level */

static int open_day_index(const zc_hotel *h, int check_in, int nights) {
    int d0 = check_in - h->first_day;            /* both bounded (|.| < 2^24): no wrap */
    if (d0 < 0 || d0 + nights > h->days) {
        return -1;
    }
    return any_set(h->bits, 0, d0, d0 + nights) ? -1 : d0;
}

static int age_class(const zc_hotel *h, int age) {
    if (age <= h->infant_max_age) {
        return -1;
    }
    for (int i = 0; i < h->band_from_age_n; i++) {
        if (age >= h->band_from_age[i] && age <= h->band_to_age[i]) {
            return i;
        }
    }
    return -2;
}

/* Prices use the hotel's classification (plans without their own bands). */
static void hotel_price_classes(zc_request *q) {
    q->price_adults = q->eff_adults;
    q->price_children = q->eff_children;
    q->price_infants = q->eff_infants;
    memcpy(q->price_bands, q->child_bands, (size_t) q->eff_children * sizeof q->child_bands[0]);
    q->price_class_of = -1;
}

static void classify(const zc_hotel *h, zc_request *q) {
    int adults = q->adults, children = 0, infants = 0, payers = q->adults;
    int *bands = q->child_bands;
    for (int i = 0; i < q->child_count; i++) {
        int age = q->child_ages[i];
        if (age >= h->tax_min_age) {
            payers++;
        }
        int c = age_class(h, age);
        if (c == -2) {
            adults++;
        } else if (c == -1) {
            infants++;
        } else {
            int j = children++;                  /* keep oldest (highest band) first */
            while (j > 0 && bands[j - 1] < c) {
                bands[j] = bands[j - 1];
                j--;
            }
            bands[j] = c;
        }
    }
    q->eff_adults = adults;
    q->eff_children = children;
    q->eff_infants = infants;
    q->tax_payers = payers;
    hotel_price_classes(q);
}

/* Classification for the prices of plan p: its own bands if it has them, else the hotel's. */
static void price_classes(const zc_hotel *h, int p, zc_request *q) {
    const int32_t *o = plan_of(h, p);
    int own = o[PL_OWN_BANDS];
    if (own == 0) {
        if (q->price_class_of != -1) {
            hotel_price_classes(q);
        }
        return;
    }
    if (q->price_class_of == p) {
        return;
    }
    int infant_max = o[PL_INFANT_MAX];
    int adults = q->adults, children = 0, infants = 0;
    int *bands = q->price_bands;
    for (int i = 0; i < q->child_count; i++) {
        int age = q->child_ages[i];
        int c = -2;
        if (age <= infant_max) {
            c = -1;
        } else {
            for (int k = 0; k < own; k++) {
                if (age <= o[PL_BAND_TO + k]) {
                    c = k;
                    break;
                }
            }
        }
        if (c == -2) {
            adults++;
        } else if (c == -1) {
            infants++;
        } else {
            int j = children++;
            while (j > 0 && bands[j - 1] < c) {
                bands[j] = bands[j - 1];
                j--;
            }
            bands[j] = c;
        }
    }
    q->price_adults = adults;
    q->price_children = children;
    q->price_infants = infants;
    q->price_class_of = p;
}

/* ================================================================ room level */

static int occupancy_fits(const zc_hotel *h, int r, int adults, int children, int infants) {
    const int32_t *o = h->hdr + r * ROOM_STRIDE;
    if (adults < o[RM_MIN_ADULTS] || adults > o[RM_MAX_ADULTS] || children > o[RM_MAX_CHILDREN]
            || infants > o[RM_MAX_INFANTS]) {
        return 0;
    }
    int occupancy = adults + children;
    if (occupancy < o[RM_MIN_OCC] || occupancy > o[RM_MAX_OCC]) {
        return 0;
    }
    uint64_t allowed = h->masks[r];
    return allowed == 0 || (adults < 8 && children < 8 && (allowed & (1ULL << (8 * adults + children))) != 0);
}

/* One line over the stay for units rooms; a plan limited to a share sees units * share / BP. */
static int line_inventory(const zc_hotel *h, int line, int d0, int nights, int units, int share_bp) {
    const uint64_t *bits = h->bits;
    int w = line * h->words, end = d0 + nights;
    const int16_t *allot = h->allotment + line * h->days + d0;
    int free_sale = any_set(bits, h->bits_free_sale + w, d0, end);
    int on_request = any_set(bits, h->bits_on_request + w, d0, end);
    int share = share_bp < ZC_BP;
    if (!free_sale && !on_request) {
        for (int i = 0; i < nights; i++) {       /* the common case: plain allotment */
            int a = share ? (int) (allot[i] * share_bp / ZC_BP) : allot[i];
            if (a < units) {
                return UNAVAILABLE;
            }
        }
        return AVAILABLE;
    }
    int status = AVAILABLE;
    for (int i = 0; i < nights; i++) {
        int d = d0 + i;
        if (free_sale && bit_get(bits, h->bits_free_sale + w, d)) {
            continue;
        }
        if (on_request && bit_get(bits, h->bits_on_request + w, d)) {
            status = AVAILABLE_ON_REQUEST;
            continue;
        }
        int a = share ? (int) (allot[i] * share_bp / ZC_BP) : allot[i];
        if (a < units) {
            return UNAVAILABLE;
        }
    }
    return status;
}

/* First line of (pool, room) whose use allows the occupancy, or -1. */
static int matching_line(const zc_hotel *h, int pool, int r, int adults, int children) {
    uint64_t bit = occupancy_bit(adults, children);
    int at = pool * h->rooms + r;
    for (int k = h->pool_room_start[at], end = h->pool_room_start[at + 1]; k < end; k++) {
        int line = h->line_order[k];
        uint64_t mask = h->use_masks[h->line_use[line]];
        if (mask == 0 || (mask & bit) != 0) {
            return line;
        }
    }
    return -1;
}

/* The line of pool that sells room r (its fallbacks in turn), or -1; its status in q->line_status. */
static int pool_room_line(const zc_hotel *h, int pool, int r, zc_request *q, int d0, int nights, int units, int share_bp) {
    if (any_set(h->bits, h->bits_room_stop + r * h->words, d0, d0 + nights)) {
        q->line_status = UNAVAILABLE;
        return -1;
    }
    int line = matching_line(h, pool, r, q->eff_adults, q->eff_children);
    for (int hop = 0; line >= 0 && hop <= ZC_MAX_FALLBACK_HOPS; hop++) {
        int status = line_inventory(h, line, d0, nights, units, share_bp);
        if (status != UNAVAILABLE) {
            if (pool != 0 && (h->pool_flags[pool] & POOL_BOUND_TO_HOUSE) != 0) {
                int house = matching_line(h, 0, r, q->eff_adults, q->eff_children);
                int house_status = house < 0 ? UNAVAILABLE : line_inventory(h, house, d0, nights, units, (int) ZC_BP);
                if (house_status == UNAVAILABLE) {
                    break;
                }
                status = status > house_status ? status : house_status;
            }
            q->line_status = status;
            return line;
        }
        line = h->line_fallback[line];
    }
    q->line_status = UNAVAILABLE;
    return -1;
}

static int plan_room_line(const zc_hotel *h, int p, int r, zc_request *q, int d0, int nights, int units) {
    const int32_t *o = plan_of(h, p);
    return pool_room_line(h, o[PL_POOL], r, q, d0, nights, units, o[PL_SHARE]);
}

/* ================================================================ plan level */

static int plan_sellable(const zc_hotel *h, int p, const zc_request *q) {
    const int32_t *o = plan_of(h, p);
    const uint64_t *masks = h->masks;
    int client = o[PL_CLIENT], group = o[PL_CLIENT_GROUP];
    return (masks[h->mask_plan_channels + p] & (1ULL << q->channel)) != 0
           && (masks[h->mask_plan_markets + p * ZC_MARKET_WORDS + (q->market >> 6)] & (1ULL << (q->market & 63))) != 0
           && (client == 0 || client == q->client) && (group == 0 || group == q->client_group)
           && (masks[h->mask_plan_agent_types + p] & (1ULL << q->agent_type)) != 0
           && (masks[h->mask_plan_sale_scopes + p] & (1ULL << q->sale_scope)) != 0
           && q->booking_minute >= o[PL_SELL_FROM] && q->booking_minute < o[PL_SELL_TO];
}

static int restrictions_ok(const zc_hotel *h, int p, int r, int d0, int nights, int lead, int channel) {
    const int16_t *cal = h->cal;
    const int32_t *rs = h->hdr + h->rs_base;
    int at = ((p * h->rooms + r) * h->days + d0) * 2 + 1;
    int arrival = cal[at];
    if (arrival != 0) {
        const int32_t *o = rs + arrival * RS_STRIDE;
        if (o[RS_FLAGS] & RS_CTA) {
            return 0;
        }
        int max = o[RS_MAX_LOS_ARRIVAL];
        if (nights < o[RS_MIN_LOS_ARRIVAL] || (max != 0 && nights > max)) {
            return 0;
        }
        if (nights <= 8 && (o[RS_LOS_MASK] & (1 << (nights - 1))) != 0) {
            return 0;
        }
        int max_adv = o[RS_MAX_ADVANCE];
        if (max_adv != 0 && lead > max_adv) {
            return 0;
        }
    }
    uint64_t channel_bit = 1ULL << channel;
    int previous = -1;
    for (int i = 0; i < nights; i++, at += 2) {
        int s = cal[at];
        if (s == previous || s == 0) {
            previous = s;
            continue;                            /* same set as the night before, or fully open */
        }
        previous = s;
        const int32_t *o = rs + s * RS_STRIDE;
        int flags = o[RS_FLAGS];
        if ((flags & RS_CLOSED)
                || ((flags & RS_HAS_CHANNELS) && (h->masks[h->mask_closed_channels + s] & channel_bit))) {
            return 0;
        }
        int max = o[RS_MAX_THROUGH];
        if (nights < o[RS_MIN_THROUGH] || (max != 0 && nights > max)) {
            return 0;
        }
        if (lead + i < o[RS_MIN_ADVANCE]) {
            return 0;
        }
    }
    int departure = d0 + nights;
    if (departure < h->days) {
        int s = cal[((p * h->rooms + r) * h->days + departure) * 2 + 1];
        if (rs[s * RS_STRIDE + RS_FLAGS] & RS_CTD) {
            return 0;
        }
    }
    return 1;
}

/* ================================================================ prices */

static int weights(const zc_hotel *h, int p, int r, zc_request *q) {
    price_classes(h, p, q);
    const int32_t *o = plan_of(h, p);
    int64_t *w = q->weights;
    int slots = o[PL_SLOTS];
    for (int k = 0; k < slots; k++) {
        w[k] = 0;
    }
    int adults = q->price_adults, children = q->price_children, infants = q->price_infants;
    const int *bands = q->price_bands;
    int main;
    switch (o[PL_MODE]) {
        case 0: {   /* PER_ROOM */
            main = 0;
            w[0] = ZC_BP;
            int extra_adults = adults - h->hdr[r * ROOM_STRIDE + RM_INCLUDED];
            int64_t extra = (int64_t) (extra_adults > 0 ? extra_adults : 0) * ZC_BP;
            for (int c = 0; c < children; c++) {
                extra += o[PL_CHILD_PCT + bands[c]];
            }
            extra += (int64_t) infants * o[PL_INFANT_PCT];
            w[1] = extra;
            break;
        }
        case 1: {   /* PER_PERSON */
            main = 0;
            int64_t f = 0;
            if (adults == 1) {
                f += o[PL_ADULT_FACTOR];
            } else {
                for (int a = 1; a <= adults; a++) {
                    f += o[PL_ADULT_FACTOR + (a < 4 ? a : 4)];
                }
            }
            for (int c = 0; c < children; c++) {
                f += o[PL_CHILD_FACTOR + bands[c] * 2 + (c == 0 ? 0 : 1)];
            }
            f += (int64_t) infants * o[PL_INFANT_FACTOR];
            w[0] = f;
            break;
        }
        case 3: {   /* POSITIONAL: every occupied position weighs 1 */
            int flags = o[PL_POS_FLAGS];
            if ((flags & POS_SINGLE_USE) && adults == 1 && children == 0) {
                main = 1;                        /* a lone adult pays the single-use price */
                w[1] = ZC_BP;
            } else {
                main = (flags & POS_PER_UNIT) ? 0 : 2;
                if (main == 0) {
                    w[0] = ZC_BP;
                }
                for (int a = 1; a <= adults; a++) {
                    w[1 + (a < ZC_POS_ADULTS ? a : ZC_POS_ADULTS)] += ZC_BP;
                }
                for (int c = 0; c < children; c++) {
                    w[2 + ZC_POS_ADULTS + bands[c] * ZC_POS_CHILDREN + (c < ZC_POS_CHILDREN - 1 ? c : ZC_POS_CHILDREN - 1)] += ZC_BP;
                }
            }
            if (infants > 0) {
                w[slots - 1] += (int64_t) infants * ZC_BP;
            }
            break;
        }
        default: {  /* OCCUPANCY_TABLE */
            main = (adults < 5 ? adults : 5) - 1;
            w[main] = ZC_BP;
            if (adults > 5) {
                w[5] = (int64_t) (adults - 5) * ZC_BP;
            }
            for (int c = 0; c < children; c++) {
                w[6 + bands[c]] += ZC_BP;
            }
            break;
        }
    }
    int n = 0;
    for (int k = 0; k < slots; k++) {
        if (w[k] != 0) {
            q->non_zero_slots[n++] = k;
        }
    }
    q->non_zero_count = n;
    return main;
}

static void night_offsets(const zc_hotel *h, int p, int r, int d0, int nights, zc_request *q) {
    const int32_t *o = plan_of(h, p);
    int tariffs = o[PL_TARIFFS];
    int width = h->boards * o[PL_SLOTS];
    const int16_t *cal = h->cal + ((p * h->rooms + r) * h->days + d0) * 2;
    for (int i = 0; i < nights; i++) {
        q->night_offsets[i] = tariffs + cal[2 * i] * width;
    }
}

static int weekday(int epoch_day) {              /* Monday = 0, Math.floorMod */
    int m = (epoch_day + 3) % 7;
    return m < 0 ? m + 7 : m;
}

static int package_on_night(const zc_hotel *h, int k, int date, int i, int nights) {
    if (date < h->pkg_from[k] || date >= h->pkg_to[k]) {
        return 0;
    }
    switch (h->pkg_rhythm[k]) {
        case 1: return i == 0;                   /* ARRIVAL_NIGHT */
        case 2: return i == nights - 1;          /* LAST_NIGHT */
        case 3: return (h->pkg_weekdays[k] & (1 << weekday(date))) != 0;
        default: return 1;                       /* EVERY_NIGHT */
    }
}

/* Per package: nights charged, times (0 = not, 1 = mandatory, n = extra asked n times), amounts. */
static void prepare_packages(const zc_hotel *h, zc_request *q) {
    int n = q->nights;
    uint64_t occ_bit = occupancy_bit(q->eff_adults, q->eff_children);
    for (int k = 0; k < h->pkg_plans_n; k++) {
        int qty = 1;
        int extra = h->pkg_extra[k];
        if (extra != 0) {
            qty = 0;
            for (int i = 0; i < q->extra_count; i++) {
                if (q->extra_codes[i] == extra) {
                    qty = q->extra_quantities[i];
                }
            }
        }
        int count = 0;
        if (qty > 0 && (h->pkg_occupancy[k] == 0 || (h->pkg_occupancy[k] & occ_bit) != 0)) {
            for (int i = 0; i < n; i++) {
                count += package_on_night(h, k, q->check_in + i, i, n);
            }
        }
        q->package_nights[k] = count;
        q->package_qty[k] = qty;
        int64_t per_night = h->pkg_per_room[k] + (int64_t) q->eff_adults * h->pkg_per_adult[k]
                            + (int64_t) q->eff_children * h->pkg_per_child[k] + (int64_t) q->eff_infants * h->pkg_per_infant[k];
        for (int c = 0; c < q->eff_children; c++) {
            per_night += h->pkg_per_band[k * ZC_MAX_BANDS + q->child_bands[c]];
        }
        q->package_per_night[k] = per_night;
        q->package_per_stay[k] = h->pkg_flat[k] + (int64_t) (q->eff_adults + q->eff_children) * h->pkg_flat_per_guest[k];
    }
}

static inline int package_applies(const zc_hotel *h, int k, int p, int r, int b) {
    return ((h->pkg_plans[k] >> p) & 1) && ((h->pkg_rooms[k] >> r) & 1) && (h->pkg_boards[k] & (1 << b)) != 0;
}

static inline int package_active(const zc_hotel *h, const zc_request *q, int k, int p, int r, int b) {
    return q->package_nights[k] > 0 && package_applies(h, k, p, r, b);
}

/* Every extra the request asks for can be provided with (plan, room, board). */
static int extras_available(const zc_hotel *h, const zc_request *q, int p, int r, int b) {
    for (int i = 0; i < q->extra_count; i++) {
        int code = q->extra_codes[i];
        int found = 0;
        for (int k = 0; k < h->pkg_plans_n && !found; k++) {
            found = h->pkg_extra[k] == code && package_active(h, q, k, p, r, b);
        }
        if (!found) {
            return 0;
        }
    }
    return 1;
}

/* Package amount for one room of the stay, in units of 10^-4 cent (bounded: < 7.2e17). */
static int64_t package_units(const zc_hotel *h, const zc_request *q, int p, int r, int b) {
    int64_t total = 0;
    for (int k = 0; k < h->pkg_plans_n; k++) {
        if (!package_active(h, q, k, p, r, b)) {
            continue;
        }
        total += (q->package_per_night[k] * q->package_nights[k] + q->package_per_stay[k]) * q->package_qty[k];
    }
    return total * ZC_BP;
}

/* ================================================================ offers */

/* Request-level conditions of an offer (model-v3 §9). */
static int offer_conditions(const zc_hotel *h, int o, const zc_request *q, int lead) {
    int n = q->nights;
    int guests = q->eff_adults + q->eff_children;
    int kids = q->eff_children + q->eff_infants > 0;
    uint64_t occ_bit = occupancy_bit(q->eff_adults, q->eff_children);
    return ((h->off_channels[o] >> q->channel) & 1)
           && q->booking_day >= h->off_book_from[o] && q->booking_day < h->off_book_to[o]
           && n >= h->off_min_nights[o] && (h->off_max_nights[o] == 0 || n <= h->off_max_nights[o])
           && lead >= h->off_min_advance[o] && (h->off_max_advance[o] < 0 || lead <= h->off_max_advance[o])
           && q->rooms_in_request >= h->off_min_rooms[o] && (h->off_max_rooms[o] == 0 || q->rooms_in_request <= h->off_max_rooms[o])
           && guests >= h->off_min_guests[o] && (h->off_max_guests[o] == 0 || guests <= h->off_max_guests[o])
           && !(h->off_guest_type[o] == 1 && !kids) && !(h->off_guest_type[o] == 2 && kids)
           && (h->off_occupancy[o] == 0 || (h->off_occupancy[o] & occ_bit) != 0)
           && (h->off_client[o] == 0 || h->off_client[o] == q->client)
           && (h->off_client_group[o] == 0 || h->off_client_group[o] == q->client_group)
           && ((h->off_agent_types[o] >> q->agent_type) & 1)
           && ((h->off_sale_scopes[o] >> q->sale_scope) & 1)
           && ((h->off_markets[o * ZC_MARKET_WORDS + (q->market >> 6)] >> (q->market & 63)) & 1)
           && (h->off_promo[o] == 0 || h->off_promo[o] == q->promo)
           && ((h->off_loyalty[o] >> q->loyalty_tier) & 1);
}

static void prepare_offers(const zc_hotel *h, zc_request *q, int lead) {
    int n = q->nights, count = 0;
    int64_t best_single_bp = 0, best_single_fixed = 0, combo_remaining = ZC_BP, combo_fixed = 0;
    int start_weekday = weekday(q->check_in);
    int64_t group_bp = 0, group_fixed = 0;      /* the non-combinable group being summed */
    int group = -1;
    for (int o = 0; o < h->off_type_n; o++) {
        if (!offer_conditions(h, o, q, lead)) {
            continue;
        }
        int64_t from = (int64_t) h->off_travel_from[o] - q->check_in;
        int64_t to = (int64_t) h->off_travel_to[o] - q->check_in;
        from = from > 0 ? from : 0;
        to = to < n ? to : n;
        if (from >= to) {
            continue;
        }
        uint64_t nights_mask = (to - from == 64 ? ~0ULL : (1ULL << (to - from)) - 1) << from;
        int weekdays = h->off_weekdays[o];
        if (weekdays != 0x7F) {
            for (uint64_t left = nights_mask; left != 0; left &= left - 1) {
                int i = ctz64(left);
                if ((weekdays & (1 << ((start_weekday + i) % 7))) == 0) {
                    nights_mask &= ~(1ULL << i);
                }
            }
            if (nights_mask == 0) {
                continue;
            }
        }
        int effect = h->off_effect[o];
        if (effect == 6) {                       /* POINTS: informative, only the valuation reads it */
            continue;
        }
        q->eligible_offers[count] = o;
        q->offer_nights[count] = nights_mask;
        count++;
        int64_t bp = 0, fixed = 0;
        int window = popcount64(nights_mask);
        switch (effect) {
            case 0:
                bp = h->off_value[o];
                break;
            case 1: {
                int free = window / h->off_stay[o] * (h->off_stay[o] - h->off_pay[o]);
                bp = ((int64_t) free * ZC_BP + window - 1) / window;   /* rounded up: a bound never above the price */
                break;
            }
            case 2:
                fixed = (int64_t) h->off_value[o] * ZC_BP * window;
                break;
            case 3:
                fixed = (int64_t) h->off_value[o] * ZC_BP;
                break;
            default:                             /* upgrades do not change the price */
                break;
        }
        if (h->off_combinable[o]) {
            combo_remaining = combo_remaining * (ZC_BP - bp) / ZC_BP;
            combo_fixed += fixed;
        } else {
            /* the benefits of one offer add up: bound the group by the sum of its benefits */
            if (h->off_group[o] != group) {
                group = h->off_group[o];
                group_bp = 0;
                group_fixed = 0;
            }
            group_bp = group_bp + bp < ZC_BP ? group_bp + bp : ZC_BP;
            group_fixed += fixed;
            best_single_bp = group_bp > best_single_bp ? group_bp : best_single_bp;
            best_single_fixed = group_fixed > best_single_fixed ? group_fixed : best_single_fixed;
        }
    }
    q->eligible_count = count;
    q->bound_bp = best_single_bp > ZC_BP - combo_remaining ? best_single_bp : ZC_BP - combo_remaining;
    /* apply rounds each night's percentage discount half up: one unit per night and offer of slack */
    q->bound_fixed = (best_single_fixed > combo_fixed ? best_single_fixed : combo_fixed) + (int64_t) n * count;
}

/* One offer on the nights of work in the mask; returns its per-stay discount (units). */
static int64_t apply_offer(const zc_hotel *h, int o, int64_t *work, uint64_t nights) {
    switch (h->off_effect[o]) {
        case 0: {   /* PERCENT, rounded at 10^-4 cent */
            int64_t bp = h->off_value[o];
            for (uint64_t left = nights; left != 0; left &= left - 1) {
                int i = ctz64(left);
                work[i] -= (work[i] * bp + ZC_BP / 2) / ZC_BP;
            }
            return 0;
        }
        case 1: {   /* FREE_NIGHTS: the cheapest nights of the window, ties -> the latest */
            int stay = h->off_stay[o];
            int free = popcount64(nights) / stay * (stay - h->off_pay[o]);
            uint64_t freed = 0;
            for (int k = 0; k < free; k++) {
                int pick = -1;
                for (uint64_t left = nights; left != 0; left &= left - 1) {
                    int i = ctz64(left);
                    if (!((freed >> i) & 1) && (pick < 0 || work[i] <= work[pick])) {
                        pick = i;
                    }
                }
                freed |= 1ULL << pick;
                work[pick] = 0;
            }
            return 0;
        }
        case 2: {   /* FIXED_PER_NIGHT */
            int64_t off = (int64_t) h->off_value[o] * ZC_BP;
            for (uint64_t left = nights; left != 0; left &= left - 1) {
                int i = ctz64(left);
                work[i] = work[i] - off > 0 ? work[i] - off : 0;
            }
            return 0;
        }
        default:    /* FIXED_PER_STAY */
            return (int64_t) h->off_value[o] * ZC_BP;
    }
}

static int64_t sum(const int64_t *a, int n) {
    int64_t s = 0;
    for (int i = 0; i < n; i++) {
        s += a[i];
    }
    return s;
}

/*
 * Every non-combinable offer alone (all its benefits together) and all combinable ones in cascade;
 * keeps the cheapest (on a tie, the one with more upgrades). A room upgrade needs its room in
 * q->offer_rooms_ok.
 */
static int64_t apply_offers(const zc_hotel *h, zc_request *q, int p, int r, int b, int64_t base_total) {
    int n = q->nights;
    const int64_t *u = q->night_units;
    int64_t *work = q->work;
    int64_t best = base_total, best_stay = 0;
    uint64_t best_mask = 0;
    int best_upgrades = 0, best_room = -1, best_board = -1;
    const uint64_t plan_bit = 1ULL << p, room_bit = 1ULL << r;
    const int board_bit = 1 << b;
    int any_combinable = 0;
    const int count = q->eligible_count;
    for (int e = 0; e < count;) {
        int o = q->eligible_offers[e];
        if (h->off_combinable[o]) {
            any_combinable = 1;
            e++;
            continue;
        }
        /* one non-combinable offer: its eligible benefits are consecutive entries of one group */
        int group = h->off_group[o];
        memcpy(work, u, (size_t) n * sizeof *work);
        int64_t stay = 0;
        uint64_t mask = 0;
        int upgrades = 0, room = -1, board = -1;
        for (; e < count && h->off_group[q->eligible_offers[e]] == group; e++) {
            int k = q->eligible_offers[e];
            if (!(h->off_plans[k] & plan_bit) || !(h->off_rooms[k] & room_bit) || !(h->off_boards[k] & board_bit)) {
                continue;
            }
            int effect = h->off_effect[k];
            if (effect == 4) {
                if (room >= 0 || h->off_target[k] == r || !((q->offer_rooms_ok >> h->off_target[k]) & 1)) {
                    continue;
                }
                room = h->off_target[k];
                upgrades++;
            } else if (effect == 5) {
                if (board >= 0 || h->off_target[k] == b) {
                    continue;
                }
                board = h->off_target[k];
                upgrades++;
            } else {
                stay += apply_offer(h, k, work, q->offer_nights[e]);
            }
            mask |= 1ULL << k;
        }
        if (mask == 0) {
            continue;
        }
        int64_t total = sum(work, n) - stay;
        total = total > 0 ? total : 0;
        if (total < best || (total == best && upgrades > best_upgrades)) {
            best = total;
            best_mask = mask;
            best_stay = stay;
            best_upgrades = upgrades;
            best_room = room;
            best_board = board;
        }
    }
    if (any_combinable) {
        memcpy(work, u, (size_t) n * sizeof *work);
        int64_t stay = 0;
        uint64_t mask = 0;
        int upgrades = 0, room = -1, board = -1;
        for (int e = 0; e < count; e++) {
            int o = q->eligible_offers[e];
            if (!h->off_combinable[o] || !(h->off_plans[o] & plan_bit) || !(h->off_rooms[o] & room_bit)
                    || !(h->off_boards[o] & board_bit)) {
                continue;
            }
            int effect = h->off_effect[o];
            if (effect == 4) {
                if (room >= 0 || h->off_target[o] == r || !((q->offer_rooms_ok >> h->off_target[o]) & 1)) {
                    continue;
                }
                room = h->off_target[o];
                upgrades++;
            } else if (effect == 5) {
                if (board >= 0 || h->off_target[o] == b) {
                    continue;
                }
                board = h->off_target[o];
                upgrades++;
            } else {
                stay += apply_offer(h, o, work, q->offer_nights[e]);
            }
            mask |= 1ULL << o;
        }
        int64_t total = sum(work, n) - stay;
        total = total > 0 ? total : 0;
        if (mask != 0 && (total < best || (total == best && upgrades > best_upgrades))) {
            best = total;
            best_mask = mask;
            best_stay = stay;
            best_upgrades = upgrades;
            best_room = room;
            best_board = board;
        }
    }
    q->offer_mask = best_mask;
    q->stay_discount = best_stay;
    q->upgrade_room = best_room;
    q->upgrade_board = best_board;
    return best;
}

/* ================================================================ money */

/* 10^-4 cent units to cents, half up (also below zero: floor division, as Java's Math.floorDiv). */
static inline int64_t to_cents(int64_t units) {
    return floor_div(wadd(units, ZC_BP / 2), ZC_BP);
}

/* Net of the stay in the hotel's currency: units of the plan's currency to cents, then the rate. */
static inline int64_t net_cents(const zc_hotel *h, int p, int64_t units) {
    int64_t cents = to_cents(units);
    int64_t ppm = plan_of(h, p)[PL_FX_PPM];
    return ppm == 1000000 ? cents : wadd(wmul(cents, ppm), 500000) / 1000000;
}

static inline int64_t selling(const zc_hotel *h, int p, int channel, int64_t net, int rooms) {
    const int32_t *o = plan_of(h, p);
    if (o[PL_COMMERCIAL] != 0 || channel >= ZC_MAX_CHANNELS) {
        return net;                              /* commissionable: price is retail */
    }
    int k = p * ZC_MAX_CHANNELS + channel;
    int64_t markup = wadd(wadd(wmul(net, h->markup_bp[k]), ZC_BP / 2) / ZC_BP, (int64_t) h->markup_fixed[k] * rooms);
    int64_t min = o[PL_MARKUP_MIN], max = o[PL_MARKUP_MAX];
    if (markup < min) {                          /* limits per stay */
        markup = min;
    }
    if (max != 0 && markup > max) {
        markup = max;
    }
    return wadd(net, markup);
}

/* VAT on top of the selling price for plans priced without taxes (0 when included). */
static inline int64_t vat(const zc_hotel *h, int p, int64_t selling_cents) {
    int64_t bp = plan_of(h, p)[PL_VAT_BP];
    return bp == 0 ? 0 : wadd(wmul(selling_cents, bp), ZC_BP / 2) / ZC_BP;
}

static int64_t tourist_tax(const zc_hotel *h, const zc_request *q) {
    if (h->tax_cents == 0) {
        return 0;
    }
    int nights = h->tax_max_nights == 0 || q->nights < h->tax_max_nights ? q->nights : h->tax_max_nights;
    return (int64_t) h->tax_cents * q->tax_payers * nights * q->rooms;
}

/* ================================================================ valuation (Valuator.valuate) */

typedef struct grid {
    int64_t net_cents, tourist_tax;
    uint64_t offers;
    int line, room, board, on_request;
} grid;

/* One option alone, as Valuator.valuate (only what the mixed search reads). 0 if not available. */
static int valuate(const zc_hotel *h, int plan, int room, int board, zc_request *q, grid *g) {
    const int nights = q->nights;
    const int lead = q->check_in - q->booking_day;
    if (lead < 0 || plan < 0 || plan >= h->plans || room < 0 || room >= h->rooms || board < 0 || board >= h->boards) {
        return 0;
    }
    const int d0 = open_day_index(h, q->check_in, nights);
    if (d0 < 0) {
        return 0;
    }
    classify(h, q);
    if (!occupancy_fits(h, room, q->eff_adults, q->eff_children, q->eff_infants)) {
        return 0;
    }
    /* rooms the plan can sell (a room upgrade needs its room available), then the requested one */
    uint64_t rooms_ok = 0;
    if (h->off_type_n > 0) {
        for (int t = 0; t < h->rooms; t++) {
            if (occupancy_fits(h, t, q->eff_adults, q->eff_children, q->eff_infants)
                    && plan_room_line(h, plan, t, q, d0, nights, q->rooms) >= 0) {
                rooms_ok |= 1ULL << t;
            }
        }
    }
    int line = plan_room_line(h, plan, room, q, d0, nights, q->rooms);
    int inventory = q->line_status;
    if (line < 0 || !plan_sellable(h, plan, q) || !restrictions_ok(h, plan, room, d0, nights, lead, q->channel)) {
        return 0;
    }
    const int main = weights(h, plan, room, q);
    if (main < 0) {
        return 0;
    }
    const int64_t *w = q->weights;
    const int slots = plan_of(h, plan)[PL_SLOTS];
    const int units = q->rooms;
    night_offsets(h, plan, room, d0, nights, q);
    int64_t accommodation = 0;
    for (int n = 0; n < nights; n++) {
        const int32_t *v = h->hdr + q->night_offsets[n] + board * slots;
        if (v[main] <= 0) {
            return 0;
        }
        int64_t night = 0;                       /* = base + extra adults + children of the grid */
        for (int k = 0; k < slots; k++) {
            night += w[k] * v[k];
        }
        q->night_units[n] = night;
        accommodation += night;
    }
    prepare_offers(h, q, lead);
    prepare_packages(h, q);
    if (!extras_available(h, q, plan, room, board)) {
        return 0;
    }
    int64_t after = accommodation;
    uint64_t mask = 0;
    int sold_room = room, sold_board = board;
    if (q->eligible_count > 0) {
        q->offer_rooms_ok = rooms_ok;
        after = apply_offers(h, q, plan, room, board, accommodation);
        mask = q->offer_mask;
        if (q->upgrade_room >= 0) {
            sold_room = q->upgrade_room;
            line = plan_room_line(h, plan, sold_room, q, d0, nights, q->rooms);
            inventory = q->line_status;
        }
        if (q->upgrade_board >= 0) {
            sold_board = q->upgrade_board;
        }
    }
    int64_t packages = package_units(h, q, plan, room, board);
    g->net_cents = net_cents(h, plan, (after + packages) * units);
    g->tourist_tax = tourist_tax(h, q);
    g->offers = mask;
    g->line = line;
    g->room = sold_room;
    g->board = sold_board;
    g->on_request = inventory == AVAILABLE_ON_REQUEST;
    return 1;
}

/* ================================================================ mixed occupancies */

#define MR (ZC_MAX_ROOMS * ZC_MAX_ROOM_TYPES)

typedef struct zc_mixed {
    zc_request rooms[ZC_MAX_ROOMS];             /* one request per room (rooms of one unit) */
    grid g;
    int64_t net[MR], tax[MR];
    uint64_t offers[MR];
    int16_t line[MR], house_line[MR];
    int8_t sold[MR], sold_board[MR];
    uint8_t on_request[MR];
    uint8_t order[MR];                           /* per room: room types that can take it, cheapest first */
    int32_t count[ZC_MAX_ROOMS];
    int64_t rest_min[ZC_MAX_ROOMS + 1];          /* cheapest net of the rooms from k on */
    int32_t pick[ZC_MAX_ROOMS], best[ZC_MAX_ROOMS];
    int64_t best_net;
    int32_t used_line[2 * ZC_MAX_ROOMS], used_count[2 * ZC_MAX_ROOMS];
    int32_t used;
    int32_t win_room[ZC_MAX_ROOMS], win_priced[ZC_MAX_ROOMS], win_board[ZC_MAX_ROOMS], win_line[ZC_MAX_ROOMS];
} zc_mixed;

static int mixed_occupancies(const zc_request *q) {
    for (int k = 0; k < q->extra_room_count; k++) {
        if (q->extra_room_adults[k] != q->adults || q->extra_room_children[k] != q->child_count) {
            return 1;
        }
        for (int age = 0; age <= 17; age++) {
            int a = 0, b = 0;
            for (int i = 0; i < q->child_count; i++) {
                a += q->child_ages[i] == age;
                b += q->extra_room_ages[k * ZC_MAX_CHILDREN + i] == age;
            }
            if (a != b) {
                return 1;
            }
        }
    }
    return 0;
}

static void prepare_rooms(zc_request *q) {
    for (int k = 0; k < q->rooms; k++) {
        zc_request *r = &q->mixed->rooms[k];
        int adults = k == 0 ? q->adults : q->extra_room_adults[k - 1];
        zc_request_set(r, q->destination_id, q->check_in, q->nights, q->booking_day, adults);
        int n = k == 0 ? q->child_count : q->extra_room_children[k - 1];
        for (int i = 0; i < n; i++) {
            r->child_ages[r->child_count++] = k == 0 ? q->child_ages[i] : q->extra_room_ages[(k - 1) * ZC_MAX_CHILDREN + i];
        }
        r->booking_minute = q->booking_minute;
        r->channel = q->channel;
        r->market = q->market;
        r->client = q->client;
        r->client_group = q->client_group;
        r->agent_type = q->agent_type;
        r->sale_scope = q->sale_scope;
        r->promo = q->promo;
        r->loyalty_tier = q->loyalty_tier;
        for (int i = 0; i < q->extra_count; i++) {
            r->extra_codes[i] = q->extra_codes[i];
            r->extra_quantities[i] = q->extra_quantities[i];
        }
        r->extra_count = q->extra_count;
        r->rooms_in_request = q->rooms;
    }
}

/* One more unit of line: fine for the first room (it was valued alone), checked from the second. */
static int take(const zc_hotel *h, zc_mixed *m, int line, int share_bp, int d0, int nights) {
    for (int i = 0; i < m->used; i++) {
        if (m->used_line[i] == line) {
            if (line_inventory(h, line, d0, nights, m->used_count[i] + 1, share_bp) == UNAVAILABLE) {
                return 0;
            }
            m->used_count[i]++;
            return 1;
        }
    }
    m->used_line[m->used] = line;
    m->used_count[m->used] = 1;
    m->used++;
    return 1;
}

static void release(zc_mixed *m, int line) {
    for (int i = 0; i < m->used; i++) {
        if (m->used_line[i] == line) {
            if (--m->used_count[i] == 0) {
                m->used_line[i] = m->used_line[m->used - 1];
                m->used_count[i] = m->used_count[m->used - 1];
                m->used--;
            }
            return;
        }
    }
}

/* Depth-first: room k onwards, cheapest room types first, pruned by the best net found. */
static void assign(const zc_hotel *h, int share_bp, zc_mixed *m, int rooms, int k, int64_t net, int d0, int nights) {
    if (k == rooms) {
        if (net < m->best_net) {
            m->best_net = net;
            memcpy(m->best, m->pick, (size_t) rooms * sizeof m->pick[0]);
        }
        return;
    }
    const int base = k * ZC_MAX_ROOM_TYPES;
    for (int c = 0; c < m->count[k]; c++) {
        int r = m->order[base + c];
        int at = base + r;
        int64_t next = wadd(net, m->net[at]);
        if (wadd(next, m->rest_min[k + 1]) >= m->best_net) {
            return;                              /* cheapest first: no later type can do better */
        }
        int line = m->line[at];
        int house = m->house_line[at];
        if (!take(h, m, line, share_bp, d0, nights)) {
            continue;
        }
        if (house >= 0 && !take(h, m, house, (int) ZC_BP, d0, nights)) {
            release(m, line);
            continue;
        }
        m->pick[k] = r;
        assign(h, share_bp, m, rooms, k + 1, next, d0, nights);
        if (house >= 0) {
            release(m, house);
        }
        release(m, line);
    }
}

/*
 * Mixed occupancies: one plan and board for the booking, a room type per room. Per (plan, board)
 * every room is valued alone in every room type; a depth-first search picks the cheapest assignment
 * whose rooms fit the inventory together. Markup and VAT are applied once to the booking's net.
 */
static void search_mixed(const zc_hotel *h, int hi, zc_request *q, zc_result *out) {
    const int nights = q->nights;
    const int d0 = open_day_index(h, q->check_in, nights);
    if (d0 < 0) {
        return;
    }
    zc_mixed *m = q->mixed;
    const int rooms = q->rooms;
    const int types = h->rooms;
    grid *g = &m->g;
    int64_t best_total = INT64_MAX, best_selling = 0, best_net = 0, best_tax = 0;
    uint64_t best_offers = 0;
    int best_on_request = 0, best_plan = -1, best_board = -1;
    for (int p = 0; p < h->plans; p++) {
        if (!plan_sellable(h, p, q)) {
            continue;
        }
        const int32_t *plan = plan_of(h, p);
        const int pool = plan[PL_POOL];
        const int bound = pool != 0 && (h->pool_flags[pool] & POOL_BOUND_TO_HOUSE) != 0;
        for (int b = 0; b < h->boards; b++) {
            int every = 1;
            for (int k = 0; k < rooms && every; k++) {
                zc_request *one = &m->rooms[k];
                int c = 0;
                const int base = k * ZC_MAX_ROOM_TYPES;
                for (int r = 0; r < types; r++) {
                    if (!valuate(h, p, r, b, one, g)) {
                        continue;
                    }
                    int at = base + r;
                    m->net[at] = g->net_cents;
                    m->tax[at] = g->tourist_tax;
                    m->offers[at] = g->offers;
                    m->line[at] = (int16_t) g->line;
                    m->sold[at] = (int8_t) g->room;
                    m->sold_board[at] = (int8_t) g->board;
                    m->on_request[at] = (uint8_t) g->on_request;
                    m->house_line[at] = (int16_t) (bound ? matching_line(h, 0, g->room, one->eff_adults, one->eff_children) : -1);
                    int j = c++;                 /* keep the room types of room k cheapest first */
                    while (j > 0 && m->net[base + m->order[base + j - 1]] > m->net[at]) {
                        m->order[base + j] = m->order[base + j - 1];
                        j--;
                    }
                    m->order[base + j] = (uint8_t) r;
                }
                m->count[k] = c;
                every = c > 0;
            }
            if (!every) {
                continue;
            }
            m->rest_min[rooms] = 0;
            for (int k = rooms - 1; k >= 0; k--) {
                m->rest_min[k] = wadd(m->rest_min[k + 1], m->net[k * ZC_MAX_ROOM_TYPES + m->order[k * ZC_MAX_ROOM_TYPES]]);
            }
            m->best_net = INT64_MAX;
            m->used = 0;
            assign(h, plan[PL_SHARE], m, rooms, 0, 0, d0, nights);
            if (m->best_net == INT64_MAX) {
                continue;
            }
            int64_t sell = selling(h, p, q->channel, m->best_net, rooms);
            int64_t v = vat(h, p, sell);
            if (wadd(sell, v) < best_total) {    /* ties keep the lower plan, then board */
                best_total = wadd(sell, v);
                best_selling = sell;
                best_net = m->best_net;
                best_plan = p;
                best_board = b;
                best_offers = 0;
                best_on_request = 0;
                best_tax = v;
                for (int k = 0; k < rooms; k++) {
                    int at = k * ZC_MAX_ROOM_TYPES + m->best[k];
                    m->win_room[k] = m->sold[at];
                    m->win_priced[k] = m->best[k];
                    m->win_board[k] = m->sold_board[at];
                    m->win_line[k] = m->line[at];
                    best_offers |= m->offers[at];
                    best_on_request |= m->on_request[at];
                    best_tax = wadd(best_tax, m->tax[at]);
                }
            }
        }
    }
    if (best_plan < 0) {
        return;
    }
    int flags = best_on_request ? ZC_ON_REQUEST : 0;
    if (plan_of(h, best_plan)[PL_REFUNDABLE] != 0) {
        flags |= ZC_REFUNDABLE;
    }
    int i = out->size++;                         /* capacity >= hotels of the destination */
    out->hotel_index[i] = hi;
    out->hotel_id[i] = h->hotel_id;
    out->plan[i] = (int8_t) best_plan;
    out->room[i] = (int8_t) m->win_room[0];
    out->board[i] = (int8_t) m->win_board[0];
    out->priced_room[i] = (int8_t) m->win_priced[0];
    out->priced_board[i] = (int8_t) best_board;
    out->line[i] = (int16_t) m->win_line[0];
    out->offers[i] = best_offers;
    out->net_cents[i] = best_net;
    out->selling_cents[i] = best_selling;
    out->tax_cents[i] = best_tax;
    out->flags[i] = (int8_t) flags;
    out->room_count[i] = (int8_t) rooms;
    for (int k = 0; k < rooms; k++) {
        out->rooms_sold[i * ZC_MAX_ROOMS + k] = (int8_t) m->win_room[k];
        out->rooms_priced[i * ZC_MAX_ROOMS + k] = (int8_t) m->win_priced[k];
        out->rooms_board[i * ZC_MAX_ROOMS + k] = (int8_t) m->win_board[k];
        out->rooms_line[i * ZC_MAX_ROOMS + k] = (int16_t) m->win_line[k];
    }
}

/* ================================================================ search */

/* Rooms of rooms_fit that pool can sell for the stay, memoized in the request for this hotel. */
static void pool_inventory(const zc_hotel *h, int pool, uint64_t rooms_fit, zc_request *q, int d0, int nights,
                           int units, uint32_t stamp) {
    uint64_t ok = 0, on_request = 0;
    const int base = pool * ZC_MAX_ROOM_TYPES;
    for (uint64_t left = rooms_fit; left != 0; left &= left - 1) {
        int r = ctz64(left);
        int line = pool_room_line(h, pool, r, q, d0, nights, units, (int) ZC_BP);
        if (line >= 0) {
            ok |= 1ULL << r;
            q->pool_line[base + r] = (int16_t) line;
            if (q->line_status == AVAILABLE_ON_REQUEST) {
                on_request |= 1ULL << r;
            }
        }
    }
    q->pool_ok[pool] = ok;
    q->pool_on_request[pool] = on_request;
    q->pool_stamp[pool] = stamp;
}

static void search_hotel(const zc_hotel *h, int hi, zc_request *q, int lead, zc_result *out) {
    const int nights = q->nights;
    const int d0 = open_day_index(h, q->check_in, nights);
    if (d0 < 0) {
        return;
    }
    classify(h, q);
    const int units = q->rooms;

    /* rooms whose occupancy fits, then the house inventory (pool 0), once for every plan */
    uint64_t rooms_fit = 0;
    for (int r = 0; r < h->rooms; r++) {
        if (occupancy_fits(h, r, q->eff_adults, q->eff_children, q->eff_infants)) {
            rooms_fit |= 1ULL << r;
        }
    }
    if (rooms_fit == 0) {
        return;
    }
    uint32_t stamp = ++q->hotel_stamp;
    if (stamp == 0) {                            /* wrapped: forget every memo */
        memset(q->pool_stamp, 0, sizeof q->pool_stamp);
        stamp = ++q->hotel_stamp;
    }
    pool_inventory(h, 0, rooms_fit, q, d0, nights, units, stamp);
    if (q->pool_ok[0] == 0 && h->pools == 1) {
        return;
    }
    if (h->off_type_n > 0) {
        prepare_offers(h, q, lead);
    } else {
        q->eligible_count = 0;
    }
    if (h->pkg_plans_n > 0) {
        prepare_packages(h, q);
    } else if (q->extra_count > 0) {
        return;                                  /* extras asked for and none offered */
    }
    const int extras = q->extra_count > 0;

    /* nights of the stay per 28-day block of the price lower bounds */
    const int first_block = d0 / ZC_BOUND_BLOCK;
    const int last_block = (d0 + nights - 1) / ZC_BOUND_BLOCK;
    int *block_nights = q->block_nights;
    for (int k = first_block; k <= last_block; k++) {
        int from = d0 > k * ZC_BOUND_BLOCK ? d0 : k * ZC_BOUND_BLOCK;
        int to = d0 + nights < (k + 1) * ZC_BOUND_BLOCK ? d0 + nights : (k + 1) * ZC_BOUND_BLOCK;
        block_nights[k - first_block] = to - from;
    }
    const int block_count = last_block - first_block + 1;

    const int boards = h->boards;
    const int32_t *hdr = h->hdr;
    const int64_t *w = q->weights;
    const int32_t *nz = q->non_zero_slots;
    const int32_t *offsets = q->night_offsets;
    int64_t *night_units = q->night_units;
    const int offers = q->eligible_count > 0;
    const int packages = h->pkg_plans_n > 0;
    const int64_t keep_bp = offers ? ZC_BP - q->bound_bp : ZC_BP;
    const int64_t minus_fixed = offers ? q->bound_fixed : 0;

    int64_t best_selling = INT64_MAX, best_total = INT64_MAX, best_vat = 0, best_net = 0;
    uint64_t best_offers = 0;
    int best_line = -1, best_on_request = 0, best_sold_room = -1, best_sold_board = -1;
    int best_key = INT32_MAX;                    /* (plan, room, board): ties keep catalog order */

    /* cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest */
    for (int po = 0; po < h->plans; po++) {
        const int p = hdr[h->plan_order_base + po];
        if (!plan_sellable(h, p, q)) {
            continue;
        }
        const int32_t *plan = plan_of(h, p);
        /* inventory of the plan's pool: memoized per pool, or for this plan alone if it has a share */
        const int pool = plan[PL_POOL];
        const int share = plan[PL_SHARE];
        uint64_t rooms_ok, rooms_on_request;
        const int16_t *line_of;
        if (share == ZC_BP) {
            if (q->pool_stamp[pool] != stamp) {
                pool_inventory(h, pool, rooms_fit, q, d0, nights, units, stamp);
            }
            rooms_ok = q->pool_ok[pool];
            rooms_on_request = q->pool_on_request[pool];
            line_of = q->pool_line + pool * ZC_MAX_ROOM_TYPES;
        } else {
            uint64_t ok = 0, on_request = 0;
            for (uint64_t left = rooms_fit; left != 0; left &= left - 1) {
                int r = ctz64(left);
                int line = pool_room_line(h, pool, r, q, d0, nights, units, share);
                if (line >= 0) {
                    ok |= 1ULL << r;
                    q->share_line[r] = (int16_t) line;
                    if (q->line_status == AVAILABLE_ON_REQUEST) {
                        on_request |= 1ULL << r;
                    }
                }
            }
            rooms_ok = ok;
            rooms_on_request = on_request;
            line_of = q->share_line;
        }
        if (rooms_ok == 0) {
            continue;
        }
        const int slots = plan[PL_SLOTS];
        const int32_t *room_order = hdr + plan[PL_ROOM_ORDER];
        const int32_t *board_order = hdr + plan[PL_BOARD_ORDER];
        const int32_t *block_min = hdr + plan[PL_BLOCK_MIN];
        for (int ro = 0; ro < h->rooms; ro++) {
            const int r = room_order[ro];
            if (!((rooms_ok >> r) & 1)) {
                continue;
            }
            const int main = weights(h, p, r, q);
            if (main < 0) {
                continue;
            }
            /* lower bound per board: no night can cost less than the cheapest main slot of its block */
            const int64_t w_main = w[main];
            int boards_to_price = 0;
            for (int bo = 0; bo < boards; bo++) {
                const int b = board_order[bo];
                const int32_t *mins = block_min + (r * boards + b) * h->bound_blocks + first_block;
                int64_t bound = 0;
                int sellable = 1;
                for (int k = 0; k < block_count; k++) {
                    if (mins[k] == ZC_NOT_SELLABLE) {
                        sellable = 0;
                        break;
                    }
                    bound += (int64_t) mins[k] * block_nights[k];
                }
                if (!sellable) {
                    continue;
                }
                int64_t lower = bound * w_main * keep_bp / ZC_BP - minus_fixed;
                lower = lower > 0 ? lower : 0;
                const int64_t lower_selling = selling(h, p, q->channel, net_cents(h, p, lower * units), units);
                if (wadd(lower_selling, vat(h, p, lower_selling)) > best_total) {
                    continue;                    /* cannot win, not even with the best offer */
                }
                boards_to_price |= 1 << bo;
            }
            if (boards_to_price == 0 || !restrictions_ok(h, p, r, d0, nights, lead, q->channel)) {
                continue;
            }
            night_offsets(h, p, r, d0, nights, q);   /* tariff of each night, read once for every board */
            const int nz_count = q->non_zero_count;
            const int s0 = nz[0];
            const int64_t w0 = w[s0];
            const int s1 = nz_count > 1 ? nz[1] : 0;
            const int64_t w1 = nz_count > 1 ? w[s1] : 0;
            for (int bo = 0; bo < boards; bo++) {
                if (!(boards_to_price & (1 << bo))) {
                    continue;
                }
                const int b = board_order[bo];
                if (extras && !extras_available(h, q, p, r, b)) {
                    continue;                    /* cannot provide an extra the client asked for */
                }
                const int board_offset = b * slots;
                int64_t accommodation = 0;
                int i = 0;
                for (; i < nights; i++) {
                    const int32_t *v = hdr + offsets[i] + board_offset;
                    if (v[main] <= 0) {
                        break;                   /* not for sale on this night */
                    }
                    int64_t night;
                    if (nz_count == 1) {
                        night = w0 * v[s0];
                    } else if (nz_count == 2) {
                        night = w0 * v[s0] + w1 * v[s1];
                    } else {
                        night = 0;
                        for (int z = 0; z < nz_count; z++) {
                            night += w[nz[z]] * v[nz[z]];
                        }
                    }
                    night_units[i] = night;
                    accommodation += night;
                }
                if (i < nights) {
                    continue;
                }
                const int64_t pkg = packages ? package_units(h, q, p, r, b) : 0;
                uint64_t mask = 0;
                int sold_room = r, sold_board = b;
                if (offers) {
                    /* offers only if the best they could do might beat the current winner */
                    int64_t lower = accommodation * keep_bp / ZC_BP - minus_fixed;
                    lower = lower > 0 ? lower : 0;
                    const int64_t lower_selling = selling(h, p, q->channel, net_cents(h, p, (lower + pkg) * units), units);
                    if (wadd(lower_selling, vat(h, p, lower_selling)) <= best_total) {
                        q->offer_rooms_ok = rooms_ok;
                        accommodation = apply_offers(h, q, p, r, b, accommodation);
                        mask = q->offer_mask;
                        if (q->upgrade_room >= 0) {
                            sold_room = q->upgrade_room;
                        }
                        if (q->upgrade_board >= 0) {
                            sold_board = q->upgrade_board;
                        }
                    }
                }
                const int64_t net = net_cents(h, p, (accommodation + pkg) * units);
                const int64_t sell = selling(h, p, q->channel, net, units);
                const int64_t v = vat(h, p, sell);
                const int64_t total = wadd(sell, v);
                const int key = (p * ZC_MAX_ROOM_TYPES + r) * 8 + b;
                if (total < best_total || (total == best_total && key < best_key)) {
                    best_total = total;          /* cheapest wins; ties keep the lower plan, room, board */
                    best_selling = sell;
                    best_vat = v;
                    best_net = net;
                    best_offers = mask;
                    best_key = key;
                    best_line = line_of[sold_room];
                    best_on_request = (int) ((rooms_on_request >> sold_room) & 1);
                    best_sold_room = sold_room;
                    best_sold_board = sold_board;
                }
            }
        }
    }
    if (best_key == INT32_MAX) {
        return;
    }
    const int best_plan = best_key / (ZC_MAX_ROOM_TYPES * 8);
    const int best_room = (best_key / 8) % ZC_MAX_ROOM_TYPES;
    const int best_board = best_key % 8;
    int flags = best_on_request ? ZC_ON_REQUEST : 0;
    if (plan_of(h, best_plan)[PL_REFUNDABLE] != 0) {
        flags |= ZC_REFUNDABLE;
    }
    int i = out->size++;                         /* capacity >= hotels of the destination */
    out->hotel_index[i] = hi;
    out->hotel_id[i] = h->hotel_id;
    out->plan[i] = (int8_t) best_plan;
    out->room[i] = (int8_t) best_sold_room;
    out->board[i] = (int8_t) best_sold_board;
    out->priced_room[i] = (int8_t) best_room;
    out->priced_board[i] = (int8_t) best_board;
    out->line[i] = (int16_t) best_line;
    out->offers[i] = best_offers;
    out->net_cents[i] = best_net;
    out->selling_cents[i] = best_selling;
    out->tax_cents[i] = wadd(tourist_tax(h, q), best_vat);
    out->flags[i] = (int8_t) flags;
    out->room_count[i] = 0;
}

int32_t zc_search(const zc_catalog *cat, zc_request *req, zc_result *out) {
    out->size = 0;
    const int lead = req->check_in - req->booking_day;
    if (lead < 0) {
        return 0;                                /* arrival in the past */
    }
    if (req->destination_id < 0 || req->destination_id >= cat->destinations) {
        return 0;
    }
    const int32_t *hs = cat->dest_hotels + cat->dest_start[req->destination_id];
    const int32_t n = cat->dest_start[req->destination_id + 1] - cat->dest_start[req->destination_id];
    if (n > out->capacity) {
        return -1;                               /* Java throws: size it with max_per_destination */
    }
    if (req->extra_room_count > 0 && mixed_occupancies(req)) {
        prepare_rooms(req);                      /* rooms with different occupancies: the slower path */
        for (int32_t k = 0; k < n; k++) {
            search_mixed(cat->hotels[hs[k]], hs[k], req, out);
        }
        return out->size;
    }
    for (int32_t k = 0; k < n; k++) {
        search_hotel(cat->hotels[hs[k]], hs[k], req, lead, out);
    }
    return out->size;
}

/* ================================================================ request / result */

void zc_request_init(zc_request *r) {
    memset(r, 0, sizeof *r);
    r->rooms = r->rooms_in_request = 1;
    r->price_class_of = -1;
}

void zc_request_free(zc_request *r) {
    free(r->mixed);
    r->mixed = NULL;
    r->extra_room_count = 0;
}

int zc_request_set(zc_request *r, int32_t destination, int32_t check_in, int32_t nights, int32_t booking_day,
                   int32_t adults) {
    if (nights < 1 || nights > ZC_MAX_NIGHTS || adults < 1 || adults > ZC_MAX_ADULTS) {
        return -1;
    }
    /* epoch days bounded so that check_in - booking_day and check_in - first_day cannot wrap */
    if (check_in < -(1 << 24) || check_in > (1 << 24) || booking_day < -(1 << 24) || booking_day > (1 << 24)) {
        return -1;
    }
    r->destination_id = destination;
    r->check_in = check_in;
    r->nights = nights;
    r->booking_day = booking_day;
    r->booking_minute = (int32_t) ((uint32_t) booking_day * ZC_MINUTES_PER_DAY);   /* Java's int product wraps */
    r->adults = adults;
    r->child_count = 0;
    r->rooms = 1;
    r->rooms_in_request = 1;
    r->extra_room_count = 0;
    r->channel = 0;
    r->market = 0;
    r->client = 0;
    r->client_group = 0;
    r->agent_type = 0;
    r->sale_scope = 0;
    r->promo = 0;
    r->loyalty_tier = 0;
    r->extra_count = 0;
    return 0;
}

int zc_request_add_child(zc_request *r, int32_t age) {
    if (r->child_count == ZC_MAX_CHILDREN || age < 0 || age > 17) {
        return -1;
    }
    r->child_ages[r->child_count++] = age;
    return 0;
}

int zc_request_rooms(zc_request *r, int32_t rooms) {
    if (rooms < 1 || rooms > ZC_MAX_ROOMS || r->extra_room_count > 0) {
        return -1;
    }
    r->rooms = rooms;
    r->rooms_in_request = rooms;
    return 0;
}

int zc_request_room(zc_request *r, int32_t adults, const int32_t *child_ages, int32_t children) {
    if (r->rooms != 1 + r->extra_room_count || r->rooms == ZC_MAX_ROOMS) {
        return -1;
    }
    if (adults < 1 || adults > ZC_MAX_ADULTS || children < 0 || children > ZC_MAX_CHILDREN) {
        return -1;
    }
    for (int i = 0; i < children; i++) {
        if (child_ages[i] < 0 || child_ages[i] > 17) {
            return -1;
        }
    }
    if (!r->mixed) {                             /* building the request, not searching: may allocate */
        r->mixed = calloc(1, sizeof *r->mixed);
        if (!r->mixed) {
            return -1;
        }
    }
    int k = r->extra_room_count++;
    r->extra_room_adults[k] = adults;
    r->extra_room_children[k] = children;
    for (int i = 0; i < children; i++) {
        r->extra_room_ages[k * ZC_MAX_CHILDREN + i] = child_ages[i];
    }
    r->rooms++;
    r->rooms_in_request++;
    return 0;
}

int zc_request_channel(zc_request *r, int32_t channel, int32_t market) {
    if (channel < 0 || channel > 63 || market < 0 || market >= ZC_MAX_MARKETS) {
        return -1;
    }
    r->channel = channel;
    r->market = market;
    return 0;
}

int zc_request_booking_time(zc_request *r, int32_t epoch_minute) {
    int32_t day = (int32_t) floor_div(epoch_minute, ZC_MINUTES_PER_DAY);   /* |day| < 1.5e6: in the bounds of set */
    r->booking_minute = epoch_minute;
    r->booking_day = day;
    return 0;
}

int zc_request_buyer(zc_request *r, int32_t client, int32_t client_group, int32_t agent_type, int32_t sale_scope) {
    if (client < 0 || client_group < 0 || agent_type < 0 || agent_type > 63 || sale_scope < 0 || sale_scope > 63) {
        return -1;
    }
    r->client = client;
    r->client_group = client_group;
    r->agent_type = agent_type;
    r->sale_scope = sale_scope;
    return 0;
}

int zc_request_promo(zc_request *r, int32_t code) {
    if (code < 0) {
        return -1;
    }
    r->promo = code;
    return 0;
}

int zc_request_loyalty(zc_request *r, int32_t tier) {
    if (tier < 0 || tier > 63) {
        return -1;
    }
    r->loyalty_tier = tier;
    return 0;
}

int zc_request_extra(zc_request *r, int32_t code, int32_t quantity) {
    if (code < 1 || quantity < 1 || quantity > 99) {
        return -1;
    }
    for (int i = 0; i < r->extra_count; i++) {
        if (r->extra_codes[i] == code) {
            r->extra_quantities[i] = quantity;
            return 0;
        }
    }
    if (r->extra_count == ZC_MAX_REQUESTED_EXTRAS) {
        return -1;
    }
    r->extra_codes[r->extra_count] = code;
    r->extra_quantities[r->extra_count] = quantity;
    r->extra_count++;
    return 0;
}

int zc_result_init(zc_result *r, int32_t capacity) {
    size_t n = capacity > 0 ? (size_t) capacity : 1;
    memset(r, 0, sizeof *r);
    r->capacity = capacity;
    r->hotel_index = malloc(n * sizeof(int32_t));
    r->hotel_id = malloc(n * sizeof(int32_t));
    r->plan = malloc(n);
    r->room = malloc(n);
    r->board = malloc(n);
    r->flags = malloc(n);
    r->priced_room = malloc(n);
    r->priced_board = malloc(n);
    r->line = malloc(n * sizeof(int16_t));
    r->offers = malloc(n * sizeof(uint64_t));
    r->net_cents = malloc(n * sizeof(int64_t));
    r->selling_cents = malloc(n * sizeof(int64_t));
    r->tax_cents = malloc(n * sizeof(int64_t));
    r->room_count = malloc(n);
    r->rooms_sold = malloc(n * ZC_MAX_ROOMS);
    r->rooms_priced = malloc(n * ZC_MAX_ROOMS);
    r->rooms_board = malloc(n * ZC_MAX_ROOMS);
    r->rooms_line = malloc(n * ZC_MAX_ROOMS * sizeof(int16_t));
    if (!r->hotel_index || !r->hotel_id || !r->plan || !r->room || !r->board || !r->flags || !r->priced_room
            || !r->priced_board || !r->line || !r->offers || !r->net_cents || !r->selling_cents || !r->tax_cents
            || !r->room_count || !r->rooms_sold || !r->rooms_priced || !r->rooms_board || !r->rooms_line) {
        zc_result_free(r);
        return -1;
    }
    return 0;
}

void zc_result_free(zc_result *r) {
    free(r->hotel_index); free(r->hotel_id); free(r->plan); free(r->room); free(r->board); free(r->flags);
    free(r->priced_room); free(r->priced_board); free(r->line);
    free(r->offers); free(r->net_cents); free(r->selling_cents); free(r->tax_cents);
    free(r->room_count); free(r->rooms_sold); free(r->rooms_priced); free(r->rooms_board); free(r->rooms_line);
    memset(r, 0, sizeof *r);
}

/* Days since 1970-01-01, proleptic Gregorian (H. Hinnant's days_from_civil), as Query.epochDay. */
int32_t zc_epoch_day(int32_t y, int32_t m, int32_t d) {
    y -= m <= 2 ? 1 : 0;
    int32_t era = (y >= 0 ? y : y - 399) / 400;
    int32_t yoe = y - era * 400;
    int32_t doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
    int32_t doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    return era * 146097 + doe - 719468;
}
