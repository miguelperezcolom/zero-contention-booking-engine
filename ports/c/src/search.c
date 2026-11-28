/*
 * The hot path: SearchEngine.java + the Rules.java it uses, rule for rule and in the same order
 * (same discards, same pruning, same integer money, same tie-breaks). No allocation, no locks.
 * Snapshots are validated at decode time (codec.c), so indexes need no checks here.
 */
#include "zcbe.h"

#include <stdlib.h>

#define UNAVAILABLE (-1)
#define AVAILABLE 0
#define AVAILABLE_ON_REQUEST 1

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

static int inventory(const zc_hotel *h, int r, int d0, int nights, int units) {
    const uint64_t *bits = h->bits;
    int w = r * h->words, end = d0 + nights;
    if (any_set(bits, h->bits_room_stop + w, d0, end)) {
        return UNAVAILABLE;
    }
    const int16_t *allot = h->allotment + r * h->days + d0;
    int free_sale = any_set(bits, h->bits_free_sale + w, d0, end);
    int on_request = any_set(bits, h->bits_on_request + w, d0, end);
    if (!free_sale && !on_request) {
        for (int i = 0; i < nights; i++) {       /* the common case: plain allotment */
            if (allot[i] < units) {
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
        if (allot[i] < units) {
            return UNAVAILABLE;
        }
    }
    return status;
}

/* ================================================================ plan level */

static int plan_sellable(const zc_hotel *h, int p, const zc_request *q) {
    const int32_t *o = h->hdr + h->plan_base + p * PLAN_STRIDE;
    return (h->masks[h->mask_plan_channels + p] & (1ULL << q->channel)) != 0
           && (h->masks[h->mask_plan_markets + p] & (1ULL << q->market)) != 0
           && q->booking_day >= o[PL_SELL_FROM] && q->booking_day < o[PL_SELL_TO];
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
    const int32_t *o = h->hdr + h->plan_base + p * PLAN_STRIDE;
    int64_t *w = q->weights;
    int slots = o[PL_SLOTS];
    for (int k = 0; k < slots; k++) {
        w[k] = 0;
    }
    int adults = q->eff_adults, children = q->eff_children, infants = q->eff_infants;
    const int *bands = q->child_bands;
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
    const int32_t *o = h->hdr + h->plan_base + p * PLAN_STRIDE;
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

static void prepare_packages(const zc_hotel *h, zc_request *q) {
    for (int k = 0; k < h->pkg_plans_n; k++) {
        int count = 0;
        for (int i = 0; i < q->nights; i++) {
            count += package_on_night(h, k, q->check_in + i, i, q->nights);
        }
        q->package_nights[k] = count;
    }
}

static int64_t package_units(const zc_hotel *h, const zc_request *q, int p, int r, int b) {
    int64_t total = 0;
    for (int k = 0; k < h->pkg_plans_n; k++) {
        int count = q->package_nights[k];
        if (count == 0 || !((h->pkg_plans[k] >> p) & 1) || !((h->pkg_rooms[k] >> r) & 1) || !(h->pkg_boards[k] & (1 << b))) {
            continue;
        }
        int64_t per_night = h->pkg_per_room[k] + (int64_t) q->eff_adults * h->pkg_per_adult[k]
                            + (int64_t) q->eff_children * h->pkg_per_child[k];
        total += per_night * count + h->pkg_flat[k];
    }
    return total * ZC_BP;
}

/* ================================================================ offers */

static void prepare_offers(const zc_hotel *h, zc_request *q, int lead) {
    int n = q->nights, count = 0;
    int64_t best_single_bp = 0, best_single_fixed = 0, combo_remaining = ZC_BP, combo_fixed = 0;
    for (int o = 0; o < h->off_type_n; o++) {
        if (!((h->off_channels[o] >> q->channel) & 1)
                || q->booking_day < h->off_book_from[o] || q->booking_day >= h->off_book_to[o]
                || n < h->off_min_nights[o] || (h->off_max_nights[o] != 0 && n > h->off_max_nights[o])
                || lead < h->off_min_advance[o] || (h->off_max_advance[o] >= 0 && lead > h->off_max_advance[o])) {
            continue;
        }
        int64_t from = (int64_t) h->off_travel_from[o] - q->check_in;
        int64_t to = (int64_t) h->off_travel_to[o] - q->check_in;
        from = from > 0 ? from : 0;
        to = to < n ? to : n;
        if (from >= to) {
            continue;
        }
        int i0 = (int) from, i1 = (int) to;
        q->eligible_offers[count] = o;
        q->offer_first_night[count] = i0;
        q->offer_end_night[count] = i1;
        count++;
        int64_t bp = 0, fixed = 0;
        switch (h->off_effect[o]) {
            case 0:
                bp = h->off_value[o];
                break;
            case 1: {
                int window = i1 - i0;
                int free = window / h->off_stay[o] * (h->off_stay[o] - h->off_pay[o]);
                bp = (int64_t) free * ZC_BP / window;
                break;
            }
            case 2:
                fixed = (int64_t) h->off_value[o] * ZC_BP * (i1 - i0);
                break;
            default:
                fixed = (int64_t) h->off_value[o] * ZC_BP;
        }
        if (h->off_combinable[o]) {
            combo_remaining = combo_remaining * (ZC_BP - bp) / ZC_BP;
            combo_fixed += fixed;
        } else {
            best_single_bp = bp > best_single_bp ? bp : best_single_bp;
            best_single_fixed = fixed > best_single_fixed ? fixed : best_single_fixed;
        }
    }
    q->eligible_count = count;
    q->bound_bp = best_single_bp > ZC_BP - combo_remaining ? best_single_bp : ZC_BP - combo_remaining;
    q->bound_fixed = best_single_fixed > combo_fixed ? best_single_fixed : combo_fixed;
}

/* One offer on nights [i0, i1) of work; returns its per-stay discount (units). */
static int64_t apply_offer(const zc_hotel *h, int o, int64_t *work, int i0, int i1) {
    switch (h->off_effect[o]) {
        case 0: {   /* PERCENT, rounded at 10^-4 cent */
            int64_t bp = h->off_value[o];
            for (int i = i0; i < i1; i++) {
                work[i] -= (work[i] * bp + ZC_BP / 2) / ZC_BP;
            }
            return 0;
        }
        case 1: {   /* FREE_NIGHTS: the cheapest nights of the window, ties -> the latest */
            int stay = h->off_stay[o];
            int free = (i1 - i0) / stay * (stay - h->off_pay[o]);
            uint64_t freed = 0;
            for (int k = 0; k < free; k++) {
                int pick = -1;
                for (int i = i0; i < i1; i++) {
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
            for (int i = i0; i < i1; i++) {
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

static int offer_applies(const zc_hotel *h, int o, int p, int r, int b) {
    return ((h->off_plans[o] >> p) & 1) && ((h->off_rooms[o] >> r) & 1) && (h->off_boards[o] & (1 << b)) != 0;
}

/* Every non-combinable offer alone and all combinable ones in cascade; keeps the cheapest. */
static int64_t apply_offers(const zc_hotel *h, zc_request *q, int p, int r, int b, int64_t base_total) {
    int n = q->nights;
    const int64_t *u = q->night_units;
    int64_t *work = q->work;
    int64_t best = base_total, best_stay = 0;
    uint64_t best_mask = 0;
    int any_combinable = 0;
    for (int e = 0; e < q->eligible_count; e++) {
        int o = q->eligible_offers[e];
        if (!offer_applies(h, o, p, r, b)) {
            continue;
        }
        if (h->off_combinable[o]) {
            any_combinable = 1;
            continue;
        }
        for (int i = 0; i < n; i++) {
            work[i] = u[i];
        }
        int64_t stay = apply_offer(h, o, work, q->offer_first_night[e], q->offer_end_night[e]);
        int64_t total = sum(work, n) - stay;
        total = total > 0 ? total : 0;
        if (total < best) {
            best = total;
            best_mask = 1ULL << o;
            best_stay = stay;
        }
    }
    if (any_combinable) {
        for (int i = 0; i < n; i++) {
            work[i] = u[i];
        }
        int64_t stay = 0;
        uint64_t mask = 0;
        for (int e = 0; e < q->eligible_count; e++) {
            int o = q->eligible_offers[e];
            if (!h->off_combinable[o] || !offer_applies(h, o, p, r, b)) {
                continue;
            }
            stay += apply_offer(h, o, work, q->offer_first_night[e], q->offer_end_night[e]);
            mask |= 1ULL << o;
        }
        int64_t total = sum(work, n) - stay;
        total = total > 0 ? total : 0;
        if (total < best) {
            best = total;
            best_mask = mask;
            best_stay = stay;
        }
    }
    q->offer_mask = best_mask;
    q->stay_discount = best_stay;
    return best;
}

/* ================================================================ money */

static inline int64_t to_cents(int64_t units) {  /* half up for non-negative; C and Java both truncate */
    return (units + ZC_BP / 2) / ZC_BP;
}

static inline int64_t selling(const zc_hotel *h, int p, int channel, int64_t net_cents, int rooms) {
    if (h->hdr[h->plan_base + p * PLAN_STRIDE + PL_COMMERCIAL] != 0 || channel >= ZC_MAX_CHANNELS) {
        return net_cents;                        /* commissionable: price is retail */
    }
    int k = p * ZC_MAX_CHANNELS + channel;
    return net_cents + (net_cents * h->markup_bp[k] + ZC_BP / 2) / ZC_BP + (int64_t) h->markup_fixed[k] * rooms;
}

static int64_t tourist_tax(const zc_hotel *h, const zc_request *q) {
    if (h->tax_cents == 0) {
        return 0;
    }
    int nights = h->tax_max_nights == 0 || q->nights < h->tax_max_nights ? q->nights : h->tax_max_nights;
    return (int64_t) h->tax_cents * q->tax_payers * nights * q->rooms;
}

/* ================================================================ search */

static void search_hotel(const zc_hotel *h, int hi, zc_request *q, int lead, zc_result *out) {
    const int nights = q->nights;
    const int d0 = open_day_index(h, q->check_in, nights);
    if (d0 < 0) {
        return;
    }
    classify(h, q);
    const int units = q->rooms;

    /* rooms: occupancy and shared inventory, once for every plan */
    uint64_t rooms_ok = 0, rooms_on_request = 0;
    for (int r = 0; r < h->rooms; r++) {
        if (!occupancy_fits(h, r, q->eff_adults, q->eff_children, q->eff_infants)) {
            continue;
        }
        int status = inventory(h, r, d0, nights, units);
        if (status == UNAVAILABLE) {
            continue;
        }
        rooms_ok |= 1ULL << r;
        if (status == AVAILABLE_ON_REQUEST) {
            rooms_on_request |= 1ULL << r;
        }
    }
    if (rooms_ok == 0) {
        return;
    }
    if (h->off_type_n > 0) {
        prepare_offers(h, q, lead);
    } else {
        q->eligible_count = 0;
    }
    const int packages = h->pkg_plans_n > 0;
    if (packages) {
        prepare_packages(h, q);
    }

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
    const int64_t keep_bp = offers ? ZC_BP - q->bound_bp : ZC_BP;
    const int64_t minus_fixed = offers ? q->bound_fixed : 0;

    int64_t best_selling = INT64_MAX, best_net = 0;
    uint64_t best_offers = 0;
    int best_key = INT32_MAX;                    /* (plan, room, board): ties keep catalog order */

    /* cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest */
    for (int po = 0; po < h->plans; po++) {
        const int p = hdr[h->plan_order_base + po];
        if (!plan_sellable(h, p, q)) {
            continue;
        }
        const int32_t *plan = hdr + h->plan_base + p * PLAN_STRIDE;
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
                if (selling(h, p, q->channel, to_cents(lower * units), units) > best_selling) {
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
                if (offers) {
                    /* offers only if the best they could do might beat the current winner */
                    int64_t lower = accommodation * keep_bp / ZC_BP - minus_fixed;
                    lower = lower > 0 ? lower : 0;
                    if (selling(h, p, q->channel, to_cents((lower + pkg) * units), units) <= best_selling) {
                        accommodation = apply_offers(h, q, p, r, b, accommodation);
                        mask = q->offer_mask;
                    }
                }
                const int64_t net = to_cents((accommodation + pkg) * units);
                const int64_t sell = selling(h, p, q->channel, net, units);
                const int key = (p * ZC_MAX_ROOM_TYPES + r) * 8 + b;
                if (sell < best_selling || (sell == best_selling && key < best_key)) {
                    best_selling = sell;         /* cheapest wins; ties keep the lower plan, room, board */
                    best_net = net;
                    best_offers = mask;
                    best_key = key;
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
    int flags = ((rooms_on_request >> best_room) & 1) ? ZC_ON_REQUEST : 0;
    if (hdr[h->plan_base + best_plan * PLAN_STRIDE + PL_REFUNDABLE] != 0) {
        flags |= ZC_REFUNDABLE;
    }
    int i = out->size++;                         /* capacity >= hotels of the destination */
    out->hotel_index[i] = hi;
    out->hotel_id[i] = h->hotel_id;
    out->plan[i] = (int8_t) best_plan;
    out->room[i] = (int8_t) best_room;
    out->board[i] = (int8_t) best_board;
    out->offers[i] = best_offers;
    out->net_cents[i] = best_net;
    out->selling_cents[i] = best_selling;
    out->tax_cents[i] = tourist_tax(h, q);
    out->flags[i] = (int8_t) flags;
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
    for (int32_t k = 0; k < n; k++) {
        search_hotel(cat->hotels[hs[k]], hs[k], req, lead, out);
    }
    return out->size;
}

/* ================================================================ request / result */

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
    r->adults = adults;
    r->child_count = 0;
    r->rooms = 1;
    r->channel = 0;
    r->market = 0;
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
    if (rooms < 1 || rooms > ZC_MAX_ROOMS) {
        return -1;
    }
    r->rooms = rooms;
    return 0;
}

int zc_request_channel(zc_request *r, int32_t channel, int32_t market) {
    if (channel < 0 || channel > 63 || market < 0 || market > 63) {
        return -1;
    }
    r->channel = channel;
    r->market = market;
    return 0;
}

int zc_result_init(zc_result *r, int32_t capacity) {
    size_t n = capacity > 0 ? (size_t) capacity : 1;
    r->capacity = capacity;
    r->size = 0;
    r->hotel_index = malloc(n * sizeof(int32_t));
    r->hotel_id = malloc(n * sizeof(int32_t));
    r->plan = malloc(n);
    r->room = malloc(n);
    r->board = malloc(n);
    r->flags = malloc(n);
    r->offers = malloc(n * sizeof(uint64_t));
    r->net_cents = malloc(n * sizeof(int64_t));
    r->selling_cents = malloc(n * sizeof(int64_t));
    r->tax_cents = malloc(n * sizeof(int64_t));
    if (!r->hotel_index || !r->hotel_id || !r->plan || !r->room || !r->board || !r->flags || !r->offers
            || !r->net_cents || !r->selling_cents || !r->tax_cents) {
        zc_result_free(r);
        return -1;
    }
    return 0;
}

void zc_result_free(zc_result *r) {
    free(r->hotel_index); free(r->hotel_id); free(r->plan); free(r->room); free(r->board); free(r->flags);
    free(r->offers); free(r->net_cents); free(r->selling_cents); free(r->tax_cents);
    r->capacity = r->size = 0;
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
