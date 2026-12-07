/*
 * ZCBS / ZCBI decoder (SnapshotCodec.java, HotelSnapshot.writeTo field order).
 *
 * Input is untrusted. Two passes over the bytes: the first only measures (array lengths checked
 * against the bytes left), the second copies every array into ONE 64-byte aligned block per
 * snapshot (contract) plus one for the inventory (allotment + bits, replaced by inventory events).
 * Then validate() checks every offset, index and value range the search uses, so that the hot path
 * needs no bounds checks and no int64 product can overflow (see the bounds at validate()).
 */
#include "zcbe.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SNAPSHOT_MAGIC 0x5342435A   /* "ZCBS" little-endian */
#define INVENTORY_MAGIC 0x4942435A  /* "ZCBI" */
#define FORMAT_VERSION 2

/* ------------------------------------------------------------------ memory blocks */

typedef struct zc_block {
    int refs;
    size_t size;
} zc_block;

#define BLOCK_HEADER 64

static zc_block *block_new(size_t size) {
    void *p = NULL;
    if (posix_memalign(&p, 64, BLOCK_HEADER + (size ? size : 1)) != 0) {
        return NULL;
    }
    zc_block *b = p;
    b->refs = 1;
    b->size = size;
    return b;
}

static uint8_t *block_data(zc_block *b) {
    return (uint8_t *) b + BLOCK_HEADER;
}

static void block_release(zc_block *b) {
    if (b && --b->refs == 0) {
        free(b);
    }
}

/* ------------------------------------------------------------------ little-endian reader */

typedef struct {
    const uint8_t *p;
    size_t len, pos;
    zc_status err;
} reader;

typedef struct {
    uint8_t *base;     /* NULL while measuring */
    size_t used;
} arena;

static uint64_t le(const uint8_t *p, int n) {
    uint64_t v = 0;
    for (int i = n - 1; i >= 0; i--) {
        v = (v << 8) | p[i];
    }
    return v;
}

static int32_t rd_i32(reader *r) {
    if (r->err || r->len - r->pos < 4) {
        r->err = r->err ? r->err : ZC_E_TRUNCATED;
        return 0;
    }
    uint32_t v = (uint32_t) le(r->p + r->pos, 4);
    r->pos += 4;
    return (int32_t) v;    /* two's complement: implementation-defined, exact on every C11 target we build */
}

static int64_t rd_i64(reader *r) {
    if (r->err || r->len - r->pos < 8) {
        r->err = r->err ? r->err : ZC_E_TRUNCATED;
        return 0;
    }
    uint64_t v = le(r->p + r->pos, 8);
    r->pos += 8;
    return (int64_t) v;
}

/* u32 length + elements; Java rejects negative lengths: so do we. Booleans are normalised to 0/1. */
static int32_t rd_array(reader *r, arena *a, size_t elem, int boolean, void **dst) {
    int32_t n = rd_i32(r);
    *dst = NULL;
    if (r->err) {
        return 0;
    }
    if (n < 0 || (uint64_t) n * elem > r->len - r->pos) {
        r->err = ZC_E_LENGTH;
        return 0;
    }
    size_t bytes = (size_t) n * elem;
    size_t at = (a->used + 63) & ~(size_t) 63;
    a->used = at + bytes;
    if (a->base) {
        uint8_t *out = a->base + at;
        const uint8_t *in = r->p + r->pos;
#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
        memcpy(out, in, bytes);
#else
        for (size_t i = 0; i < (size_t) n; i++) {
            uint64_t v = le(in + i * elem, (int) elem);
            for (size_t k = 0; k < elem; k++) {
                out[i * elem + k] = (uint8_t) (v >> (8 * k));   /* host order written as bytes: only LE hosts tested */
            }
        }
#endif
        if (boolean) {
            for (int32_t i = 0; i < n; i++) {
                out[i] = out[i] != 0;
            }
        }
        *dst = out;
    }
    r->pos += bytes;
    return n;
}

#define ARR(T, field, A) h->field##_n = rd_array(r, (A), sizeof(T), 0, (void **) &h->field)
#define BOOLS(field, A) h->field##_n = rd_array(r, (A), 1, 1, (void **) &h->field)
#define INT(field) h->field = rd_i32(r)

/* The field order of HotelSnapshot.writeTo. c = contract arena, i = inventory arena. */
static void read_fields(reader *r, zc_hotel *h, arena *c, arena *i) {
    INT(hotel_id); INT(destination_id); INT(first_day); INT(days); INT(rooms); INT(boards); INT(plans); INT(words);
    ARR(char, currency, c);
    INT(infant_max_age);
    ARR(int8_t, band_from_age, c);
    ARR(int8_t, band_to_age, c);
    ARR(int32_t, hdr, c);
    ARR(int16_t, cal, c);
    ARR(uint64_t, masks, c);
    INT(plan_base); INT(rs_base); INT(plan_order_base); INT(bound_blocks); INT(restriction_sets);
    INT(mask_plan_channels); INT(mask_plan_markets); INT(mask_plan_agent_types); INT(mask_plan_sale_scopes);
    INT(mask_closed_channels);
    ARR(int16_t, markup_bp, c);
    ARR(int32_t, markup_fixed, c);
    ARR(int16_t, allotment, i);
    ARR(uint64_t, bits, i);
    INT(bits_room_stop); INT(bits_free_sale); INT(bits_on_request);
    ARR(uint64_t, pkg_plans, c);
    ARR(uint64_t, pkg_rooms, c);
    ARR(int8_t, pkg_boards, c);
    ARR(int32_t, pkg_from, c);
    ARR(int32_t, pkg_to, c);
    ARR(int8_t, pkg_rhythm, c);
    ARR(int8_t, pkg_weekdays, c);
    ARR(int32_t, pkg_per_room, c);
    ARR(int32_t, pkg_per_adult, c);
    ARR(int32_t, pkg_per_child, c);
    ARR(int32_t, pkg_flat, c);
    ARR(int8_t, off_type, c);
    ARR(int8_t, off_effect, c);
    BOOLS(off_combinable, c);
    ARR(uint64_t, off_plans, c);
    ARR(uint64_t, off_rooms, c);
    ARR(int8_t, off_boards, c);
    ARR(uint64_t, off_channels, c);
    ARR(int32_t, off_book_from, c);
    ARR(int32_t, off_book_to, c);
    ARR(int32_t, off_travel_from, c);
    ARR(int32_t, off_travel_to, c);
    ARR(int8_t, off_min_nights, c);
    ARR(int8_t, off_max_nights, c);
    ARR(int16_t, off_min_advance, c);
    ARR(int16_t, off_max_advance, c);
    ARR(int32_t, off_value, c);
    ARR(int8_t, off_stay, c);
    ARR(int8_t, off_pay, c);
    ARR(int32_t, cx_plan_start, c);
    ARR(int8_t, cx_from, c);
    ARR(int16_t, cx_days, c);
    ARR(int32_t, cx_date, c);
    ARR(int8_t, cx_basis, c);
    ARR(int32_t, cx_value, c);
    INT(tax_cents); INT(tax_min_age); INT(tax_max_nights);
    INT(lines); INT(pools);
    ARR(int16_t, line_room, c);
    ARR(int16_t, line_use, c);
    ARR(int16_t, line_fallback, c);
    ARR(int32_t, pool_room_start, c);
    ARR(int16_t, line_order, c);
    ARR(uint64_t, use_masks, c);
    ARR(int8_t, pool_flags, c);
    ARR(int16_t, off_group, c);
    ARR(int8_t, off_weekdays, c);
    ARR(int32_t, off_client, c);
    ARR(int32_t, off_client_group, c);
    ARR(uint64_t, off_agent_types, c);
    ARR(uint64_t, off_sale_scopes, c);
    ARR(uint64_t, off_markets, c);
    ARR(int32_t, off_promo, c);
    ARR(uint64_t, off_loyalty, c);
    ARR(int8_t, off_min_rooms, c);
    ARR(int8_t, off_max_rooms, c);
    ARR(int8_t, off_min_guests, c);
    ARR(int8_t, off_max_guests, c);
    ARR(int8_t, off_guest_type, c);
    ARR(uint64_t, off_occupancy, c);
    ARR(int8_t, off_target, c);
    ARR(int32_t, pkg_per_band, c);
    ARR(int32_t, pkg_per_infant, c);
    ARR(int32_t, pkg_flat_per_guest, c);
    ARR(uint64_t, pkg_occupancy, c);
    ARR(int32_t, pkg_extra, c);
    ARR(int8_t, cx_type, c);
    ARR(uint64_t, cx_payment, c);
}

/* ------------------------------------------------------------------ validation */

#define REQUIRE(cond, status) do { if (!(cond)) return (status); } while (0)

static int in_range(int64_t v, int64_t lo, int64_t hi) {
    return v >= lo && v <= hi;
}

/* [start, start + count) inside an array of n elements (64-bit arithmetic: no wrap). */
static int region(int64_t n, int64_t start, int64_t count) {
    return start >= 0 && count >= 0 && start + count <= n;
}

static int values_in(const int32_t *a, int64_t start, int64_t count, int64_t lo, int64_t hi) {
    for (int64_t k = 0; k < count; k++) {
        if (!in_range(a[start + k], lo, hi)) {
            return 0;
        }
    }
    return 1;
}

static int slots_of(int mode) {
    return mode == 0 ? 2 : mode == 1 ? 1 : mode == 3 ? ZC_MAX_SLOTS : 6 + ZC_MAX_BANDS;
}

/*
 * Every check the search needs to stay in bounds, plus the value ranges of HotelSnapshotBuilder.
 *
 * Overflow argument (int64, |max| 9.22e18), with request limits adults <= 20 (+8 children counted
 * as adults = 28), 8 children, 60 nights, 9 rooms:
 *   slot weight  <= 92 * BP (per person: 28 adults x 3 BP + 8 children x BP)   = 9.2e5
 *   slot price   |.| <= MAX_PRICE_CENTS                                       = 1e7
 *   night        <= 10 slots x 3.5e5 x 1e7 (per room) or 9.2e5 x 1e7          < 3.6e13
 *   stay         <= 60 nights                                                 < 2.2e15
 *   bound x wMain x keepBp <= (1e7 x 60) x 9.2e5 x 1e4                         = 5.5e18  (tightest)
 *   packages     <= 32 x (1e7 x 37 x 60 + 1e7) x BP                           < 7.2e15
 *   x 9 rooms, x markup bp (<= BP), percent offer x bp (<= BP): all < 1e18.
 * Model v3: packages (per band, infant, per guest and stay, x 99 extras) stay < 7.2e17 per room, so
 * (accommodation + packages) x 9 rooms < 6.5e18. The exchange rate (up to 1e9 ppm), markup, VAT and
 * the sums of a mixed booking are not bounded: search.c computes them with wrapping arithmetic, as
 * Java's long does.
 */
static zc_status validate(const zc_hotel *h) {
    REQUIRE(in_range(h->destination_id, 0, ZC_MAX_DESTINATION_ID - 1), ZC_E_RANGE);
    REQUIRE(in_range(h->first_day, -(1 << 24), 1 << 24), ZC_E_RANGE);
    REQUIRE(in_range(h->days, 1, 1 << 14), ZC_E_SHAPE);
    REQUIRE(in_range(h->rooms, 1, ZC_MAX_ROOM_TYPES), ZC_E_SHAPE);
    REQUIRE(in_range(h->boards, 1, ZC_MAX_BOARDS), ZC_E_SHAPE);
    REQUIRE(in_range(h->plans, 1, ZC_MAX_PLANS), ZC_E_SHAPE);
    REQUIRE(h->words == (h->days + 63) / 64, ZC_E_SHAPE);
    REQUIRE(h->band_from_age_n == h->band_to_age_n && h->band_from_age_n <= ZC_MAX_BANDS, ZC_E_SHAPE);

    const int64_t R = h->rooms, B = h->boards, P = h->plans, D = h->days, W = h->words;
    const int64_t S = h->restriction_sets;
    const int32_t *hdr = h->hdr;
    const int64_t hn = h->hdr_n;

    /* hdr: rooms | plans | restriction sets | tariffs | bounds | orders */
    REQUIRE(h->plan_base == R * ROOM_STRIDE && h->rs_base == h->plan_base + P * PLAN_STRIDE, ZC_E_SHAPE);
    REQUIRE(in_range(S, 1, INT16_MAX) && region(hn, h->rs_base, S * RS_STRIDE), ZC_E_SHAPE);
    for (int64_t r = 0; r < R; r++) {
        const int32_t *o = hdr + r * ROOM_STRIDE;
        REQUIRE(in_range(o[RM_MAX_ADULTS], 1, ZC_MAX_ADULTS), ZC_E_RANGE);
        REQUIRE(in_range(o[RM_MIN_ADULTS], 1, o[RM_MAX_ADULTS]), ZC_E_RANGE);
        REQUIRE(in_range(o[RM_MAX_CHILDREN], 0, ZC_MAX_CHILDREN) && in_range(o[RM_MAX_INFANTS], 0, ZC_MAX_CHILDREN), ZC_E_RANGE);
        REQUIRE(in_range(o[RM_MAX_OCC], o[RM_MIN_ADULTS], (int64_t) o[RM_MAX_ADULTS] + o[RM_MAX_CHILDREN]), ZC_E_RANGE);
        REQUIRE(in_range(o[RM_MIN_OCC], 1, o[RM_MAX_OCC]), ZC_E_RANGE);
        REQUIRE(in_range(o[RM_INCLUDED], 1, o[RM_MAX_ADULTS]), ZC_E_RANGE);
    }
    REQUIRE(h->bound_blocks == (D + ZC_BOUND_BLOCK - 1) / ZC_BOUND_BLOCK, ZC_E_SHAPE);
    REQUIRE(region(hn, h->plan_order_base, P) && values_in(hdr, h->plan_order_base, P, 0, P - 1), ZC_E_INDEX);
    for (int64_t p = 0; p < P; p++) {
        const int32_t *o = hdr + h->plan_base + p * PLAN_STRIDE;
        REQUIRE(in_range(o[PL_MODE], 0, 3) && o[PL_SLOTS] == slots_of(o[PL_MODE]), ZC_E_RANGE);
        REQUIRE(in_range(o[PL_INFANT_PCT], 0, ZC_BP) && in_range(o[PL_INFANT_FACTOR], 0, ZC_BP), ZC_E_RANGE);
        REQUIRE(o[PL_CLIENT] >= 0 && o[PL_CLIENT_GROUP] >= 0, ZC_E_RANGE);
        REQUIRE(in_range(o[PL_POS_FLAGS], 0, 3) && in_range(o[PL_OWN_BANDS], 0, ZC_MAX_BANDS)
                && in_range(o[PL_INFANT_MAX], -1, 5), ZC_E_RANGE);
        for (int64_t band = 0, from = (int64_t) o[PL_INFANT_MAX] + 1; band < o[PL_OWN_BANDS]; band++) {
            REQUIRE(in_range(o[PL_BAND_TO + band], from, 17), ZC_E_RANGE);
            from = (int64_t) o[PL_BAND_TO + band] + 1;
        }
        REQUIRE(o[PL_SELL_FROM] < o[PL_SELL_TO], ZC_E_RANGE);
        REQUIRE(o[PL_MARKUP_MIN] >= 0 && o[PL_MARKUP_MAX] >= 0
                && (o[PL_MARKUP_MAX] == 0 || o[PL_MARKUP_MAX] >= o[PL_MARKUP_MIN])
                && in_range(o[PL_FX_PPM], 1, 1000000000) && in_range(o[PL_VAT_BP], 0, ZC_BP), ZC_E_RANGE);
        REQUIRE(values_in(o, PL_CHILD_PCT, ZC_MAX_BANDS, 0, ZC_BP), ZC_E_RANGE);
        REQUIRE(values_in(o, PL_ADULT_FACTOR, 5, 0, 3 * ZC_BP), ZC_E_RANGE);
        REQUIRE(values_in(o, PL_CHILD_FACTOR, 2 * ZC_MAX_BANDS, 0, ZC_BP), ZC_E_RANGE);
        int64_t width = B * o[PL_SLOTS];
        REQUIRE(in_range(o[PL_TARIFF_COUNT], 1, INT16_MAX), ZC_E_RANGE);
        REQUIRE(region(hn, o[PL_TARIFFS], o[PL_TARIFF_COUNT] * width), ZC_E_INDEX);
        REQUIRE(values_in(hdr, o[PL_TARIFFS], o[PL_TARIFF_COUNT] * width, -ZC_MAX_PRICE_CENTS, ZC_MAX_PRICE_CENTS), ZC_E_RANGE);
        int64_t bounds = R * B * h->bound_blocks;
        REQUIRE(region(hn, o[PL_BLOCK_MIN], bounds), ZC_E_INDEX);
        for (int64_t k = 0; k < bounds; k++) {
            int32_t v = hdr[o[PL_BLOCK_MIN] + k];
            REQUIRE(v == ZC_NOT_SELLABLE || in_range(v, 1, ZC_MAX_PRICE_CENTS), ZC_E_RANGE);
        }
        REQUIRE(region(hn, o[PL_ROOM_ORDER], R) && values_in(hdr, o[PL_ROOM_ORDER], R, 0, R - 1), ZC_E_INDEX);
        REQUIRE(region(hn, o[PL_BOARD_ORDER], B) && values_in(hdr, o[PL_BOARD_ORDER], B, 0, B - 1), ZC_E_INDEX);
    }

    /* cal: tariff and restriction set of every plan, room, day */
    REQUIRE(h->cal_n == P * R * D * 2, ZC_E_SHAPE);
    for (int64_t p = 0; p < P; p++) {
        int32_t tariffs = hdr[h->plan_base + p * PLAN_STRIDE + PL_TARIFF_COUNT];
        for (int64_t i = p * R * D; i < (p + 1) * R * D; i++) {
            REQUIRE(in_range(h->cal[2 * i], 0, tariffs - 1) && in_range(h->cal[2 * i + 1], 0, S - 1), ZC_E_INDEX);
        }
    }

    const int64_t plan_mask_words = P * (3 + ZC_MARKET_WORDS);
    REQUIRE(h->mask_plan_channels == R && h->mask_plan_markets == R + P
            && h->mask_plan_agent_types == R + P + P * ZC_MARKET_WORDS
            && h->mask_plan_sale_scopes == h->mask_plan_agent_types + P && h->mask_closed_channels == R + plan_mask_words
            && h->masks_n == R + plan_mask_words + S, ZC_E_SHAPE);
    REQUIRE(h->markup_bp_n == P * ZC_MAX_CHANNELS && h->markup_fixed_n == P * ZC_MAX_CHANNELS, ZC_E_SHAPE);
    for (int64_t k = 0; k < P * ZC_MAX_CHANNELS; k++) {
        REQUIRE(in_range(h->markup_bp[k], 0, ZC_BP) && in_range(h->markup_fixed[k], 0, ZC_MAX_PRICE_CENTS), ZC_E_RANGE);
    }

    /* inventory lines and pools */
    const int64_t L = h->lines, N = h->pools;
    REQUIRE(L >= R && L <= ZC_MAX_LINES && N >= 1 && N <= ZC_MAX_POOLS, ZC_E_SHAPE);
    REQUIRE(h->allotment_n == L * D && h->bits_n == W + R * W + 2 * L * W, ZC_E_SHAPE);
    REQUIRE(h->bits_room_stop == W && h->bits_free_sale == W + R * W && h->bits_on_request == W + R * W + L * W, ZC_E_SHAPE);
    REQUIRE(h->line_room_n == L && h->line_use_n == L && h->line_fallback_n == L && h->pool_flags_n == N
            && h->use_masks_n >= 1 && h->use_masks_n <= ZC_MAX_USES && h->use_masks[0] == 0
            && h->pool_room_start_n == N * R + 1 && h->line_order_n == L, ZC_E_SHAPE);
    for (int64_t k = 0; k < L; k++) {
        REQUIRE(in_range(h->line_room[k], 0, R - 1) && in_range(h->line_use[k], 0, h->use_masks_n - 1)
                && (h->line_fallback[k] == -1 || (in_range(h->line_fallback[k], 0, L - 1) && h->line_fallback[k] != k)),
                ZC_E_INDEX);
        REQUIRE(k >= R || (h->line_room[k] == k && h->line_use[k] == 0), ZC_E_INDEX);
    }
    REQUIRE(h->pool_room_start[0] == 0 && h->pool_room_start[N * R] == L, ZC_E_INDEX);
    for (int64_t k = 0; k < N * R; k++) {
        REQUIRE(h->pool_room_start[k] <= h->pool_room_start[k + 1] && h->pool_room_start[k + 1] <= L, ZC_E_INDEX);
        for (int64_t j = h->pool_room_start[k]; j < h->pool_room_start[k + 1]; j++) {
            REQUIRE(in_range(h->line_order[j], 0, L - 1) && h->line_room[h->line_order[j]] == k % R, ZC_E_INDEX);
        }
    }
    for (int64_t p = 0; p < P; p++) {
        const int32_t *o = hdr + h->plan_base + p * PLAN_STRIDE;
        REQUIRE(in_range(o[PL_POOL], 0, N - 1) && in_range(o[PL_SHARE], 1, ZC_BP), ZC_E_INDEX);
    }

    int32_t np = h->pkg_plans_n;
    REQUIRE(np <= ZC_MAX_PACKAGES && h->pkg_rooms_n == np && h->pkg_boards_n == np && h->pkg_from_n == np
            && h->pkg_to_n == np && h->pkg_rhythm_n == np && h->pkg_weekdays_n == np && h->pkg_per_room_n == np
            && h->pkg_per_adult_n == np && h->pkg_per_child_n == np && h->pkg_flat_n == np, ZC_E_SHAPE);
    REQUIRE(h->pkg_per_band_n == np * ZC_MAX_BANDS && h->pkg_per_infant_n == np && h->pkg_flat_per_guest_n == np
            && h->pkg_occupancy_n == np && h->pkg_extra_n == np, ZC_E_SHAPE);
    for (int32_t k = 0; k < np; k++) {
        REQUIRE(in_range(h->pkg_rhythm[k], 0, 3) && in_range(h->pkg_per_infant[k], 0, ZC_MAX_PRICE_CENTS)
                && in_range(h->pkg_flat_per_guest[k], 0, ZC_MAX_PRICE_CENTS) && h->pkg_extra[k] >= 0, ZC_E_RANGE);
        for (int32_t band = 0; band < ZC_MAX_BANDS; band++) {
            REQUIRE(in_range(h->pkg_per_band[k * ZC_MAX_BANDS + band], 0, ZC_MAX_PRICE_CENTS), ZC_E_RANGE);
        }
        REQUIRE(in_range(h->pkg_per_room[k], 0, ZC_MAX_PRICE_CENTS) && in_range(h->pkg_per_adult[k], 0, ZC_MAX_PRICE_CENTS)
                && in_range(h->pkg_per_child[k], 0, ZC_MAX_PRICE_CENTS) && in_range(h->pkg_flat[k], 0, ZC_MAX_PRICE_CENTS),
                ZC_E_RANGE);
    }

    int32_t no = h->off_type_n;
    REQUIRE(no <= ZC_MAX_OFFERS && h->off_effect_n == no && h->off_combinable_n == no && h->off_plans_n == no
            && h->off_rooms_n == no && h->off_boards_n == no && h->off_channels_n == no && h->off_book_from_n == no
            && h->off_book_to_n == no && h->off_travel_from_n == no && h->off_travel_to_n == no
            && h->off_min_nights_n == no && h->off_max_nights_n == no && h->off_min_advance_n == no
            && h->off_max_advance_n == no && h->off_value_n == no && h->off_stay_n == no && h->off_pay_n == no,
            ZC_E_SHAPE);
    REQUIRE(h->off_group_n == no && h->off_weekdays_n == no && h->off_client_n == no && h->off_client_group_n == no
            && h->off_agent_types_n == no && h->off_sale_scopes_n == no && h->off_markets_n == (int64_t) no * ZC_MARKET_WORDS
            && h->off_promo_n == no && h->off_loyalty_n == no && h->off_min_rooms_n == no && h->off_max_rooms_n == no
            && h->off_min_guests_n == no && h->off_max_guests_n == no && h->off_guest_type_n == no
            && h->off_occupancy_n == no && h->off_target_n == no, ZC_E_SHAPE);
    for (int32_t o = 0; o < no; o++) {
        REQUIRE(in_range(h->off_type[o], 0, 4) && in_range(h->off_effect[o], 0, 6), ZC_E_RANGE);
        REQUIRE(in_range(h->off_group[o], 0, no - 1) && in_range(h->off_weekdays[o], 0, 127) && h->off_client[o] >= 0
                && h->off_client_group[o] >= 0 && h->off_promo[o] >= 0 && in_range(h->off_min_rooms[o], 0, ZC_MAX_ROOMS)
                && in_range(h->off_max_rooms[o], 0, ZC_MAX_ROOMS) && in_range(h->off_min_guests[o], 0, 127)
                && in_range(h->off_max_guests[o], 0, 127) && in_range(h->off_guest_type[o], 0, 2), ZC_E_RANGE);
        if (h->off_effect[o] == 4) {            /* ROOM_UPGRADE */
            REQUIRE(in_range(h->off_target[o], 0, R - 1), ZC_E_INDEX);
        } else if (h->off_effect[o] == 5) {     /* BOARD_UPGRADE */
            REQUIRE(in_range(h->off_target[o], 0, B - 1), ZC_E_INDEX);
        }
        switch (h->off_effect[o]) {
            case 0:
                REQUIRE(in_range(h->off_value[o], 0, ZC_BP), ZC_E_RANGE);
                break;
            case 1:     /* Java divides by offStay: zero would throw there, and is UB here */
                REQUIRE(in_range(h->off_stay[o], 1, ZC_MAX_NIGHTS) && in_range(h->off_pay[o], 0, h->off_stay[o]), ZC_E_RANGE);
                break;
            default:
                REQUIRE(in_range(h->off_value[o], 0, ZC_MAX_PRICE_CENTS), ZC_E_RANGE);
        }
    }

    int32_t nc = h->cx_from_n;
    REQUIRE(h->cx_plan_start_n == P + 1 && h->cx_days_n == nc && h->cx_date_n == nc && h->cx_basis_n == nc
            && h->cx_value_n == nc && h->cx_type_n == nc && h->cx_payment_n == nc, ZC_E_SHAPE);
    for (int32_t k = 0; k < nc; k++) {
        REQUIRE(in_range(h->cx_type[k], 0, 2), ZC_E_RANGE);
    }
    for (int64_t p = 0; p <= P; p++) {
        REQUIRE(in_range(h->cx_plan_start[p], p == 0 ? 0 : h->cx_plan_start[p - 1], nc), ZC_E_INDEX);
    }
    REQUIRE(in_range(h->tax_cents, 0, 100000) && in_range(h->tax_min_age, 0, 18) && in_range(h->tax_max_nights, 0, 127),
            ZC_E_RANGE);
    return ZC_OK;
}

/* ------------------------------------------------------------------ public API */

const char *zc_status_text(zc_status s) {
    static const char *text[] = {"ok", "truncated", "bad magic", "unsupported version", "corrupt array length",
                                 "inconsistent shape", "index out of range", "value out of range",
                                 "trailing bytes", "out of memory", "inventory does not match the hotel"};
    return (unsigned) s < sizeof text / sizeof text[0] ? text[s] : "?";
}

static zc_status header(reader *r, int32_t magic) {
    if (rd_i32(r) != magic) {
        return r->err ? r->err : ZC_E_MAGIC;
    }
    if (rd_i32(r) != FORMAT_VERSION) {           /* written as a 4-byte int (the javadoc says u16) */
        return r->err ? r->err : ZC_E_VERSION;
    }
    return ZC_OK;
}

zc_status zc_decode_snapshot(const uint8_t *bytes, size_t len, zc_hotel **out, int64_t *hotel_version) {
    *out = NULL;
    reader r = {bytes, len, 0, ZC_OK};
    zc_status s = header(&r, SNAPSHOT_MAGIC);
    if (s) {
        return s;
    }
    int64_t version = rd_i64(&r);
    size_t fields = r.pos;

    zc_hotel *h = calloc(1, sizeof *h);
    if (!h) {
        return ZC_E_NOMEM;
    }
    arena c = {NULL, 0}, i = {NULL, 0};
    read_fields(&r, h, &c, &i);                  /* pass 1: lengths only */
    if (r.err || r.pos != len) {
        s = r.err ? r.err : ZC_E_TRAILING;
        free(h);
        return s;
    }
    zc_block *cb = block_new(c.used), *ib = block_new(i.used);
    if (!cb || !ib) {
        free(cb);
        free(ib);
        free(h);
        return ZC_E_NOMEM;
    }
    memset(h, 0, sizeof *h);
    r.pos = fields;
    c = (arena) {block_data(cb), 0};
    i = (arena) {block_data(ib), 0};
    read_fields(&r, h, &c, &i);                  /* pass 2: copy */
    h->contract = cb;
    h->inventory = ib;
    h->refs = 1;
    s = validate(h);
    if (s) {
        zc_hotel_release(h);
        return s;
    }
    *out = h;
    if (hotel_version) {
        *hotel_version = version;
    }
    return ZC_OK;
}

static void read_inventory(reader *r, zc_inventory *v, arena *a) {
    v->allotment_n = rd_array(r, a, 2, 0, (void **) &v->allotment);
    v->bits_n = rd_array(r, a, 8, 0, (void **) &v->bits);
}

zc_status zc_decode_inventory(const uint8_t *bytes, size_t len, zc_inventory *out) {
    memset(out, 0, sizeof *out);
    reader r = {bytes, len, 0, ZC_OK};
    zc_status s = header(&r, INVENTORY_MAGIC);
    if (s) {
        return s;
    }
    out->hotel_id = rd_i32(&r);
    out->hotel_version = rd_i64(&r);
    size_t arrays = r.pos;
    arena a = {NULL, 0};
    read_inventory(&r, out, &a);
    if (r.err || r.pos != len) {
        return r.err ? r.err : ZC_E_TRAILING;
    }
    zc_block *b = block_new(a.used);
    if (!b) {
        return ZC_E_NOMEM;
    }
    r.pos = arrays;
    a = (arena) {block_data(b), 0};
    read_inventory(&r, out, &a);
    out->block = b;
    return ZC_OK;
}

void zc_inventory_free(zc_inventory *inv) {
    block_release(inv->block);
    memset(inv, 0, sizeof *inv);
}

static void put(uint8_t **p, uint64_t v, int n) {
    for (int k = 0; k < n; k++) {
        *(*p)++ = (uint8_t) (v >> (8 * k));
    }
}

uint8_t *zc_encode_inventory(const zc_hotel *h, int64_t hotel_version, size_t *len) {
    size_t n = 4 + 4 + 4 + 8 + 4 + 2 * (size_t) h->allotment_n + 4 + 8 * (size_t) h->bits_n;
    uint8_t *buf = malloc(n), *p = buf;
    if (!buf) {
        return NULL;
    }
    put(&p, INVENTORY_MAGIC, 4);
    put(&p, FORMAT_VERSION, 4);
    put(&p, (uint32_t) h->hotel_id, 4);
    put(&p, (uint64_t) hotel_version, 8);
    put(&p, (uint32_t) h->allotment_n, 4);
    for (int32_t k = 0; k < h->allotment_n; k++) {
        put(&p, (uint16_t) h->allotment[k], 2);
    }
    put(&p, (uint32_t) h->bits_n, 4);
    for (int32_t k = 0; k < h->bits_n; k++) {
        put(&p, h->bits[k], 8);
    }
    *len = n;
    return buf;
}

static zc_hotel *share_contract(const zc_hotel *h, zc_block *inventory) {
    zc_hotel *n = malloc(sizeof *n);
    if (!n) {
        return NULL;
    }
    *n = *h;
    n->refs = 1;
    n->contract->refs++;                         /* writer thread only */
    n->inventory = inventory;
    return n;
}

zc_status zc_with_inventory(const zc_hotel *h, zc_inventory *inv, zc_hotel **out) {
    *out = NULL;
    if (inv->hotel_id != h->hotel_id || inv->allotment_n != h->allotment_n || inv->bits_n != h->bits_n) {
        return ZC_E_MISMATCH;
    }
    zc_hotel *n = share_contract(h, inv->block);
    if (!n) {
        return ZC_E_NOMEM;
    }
    n->allotment = inv->allotment;
    n->bits = inv->bits;
    memset(inv, 0, sizeof *inv);                 /* ownership moved */
    *out = n;
    return ZC_OK;
}

zc_hotel *zc_with_allotment(const zc_hotel *h, int room, int from, int to, int units) {
    if (room < 0 || room >= h->rooms) {
        return NULL;
    }
    size_t abytes = ((2 * (size_t) h->allotment_n + 63) & ~(size_t) 63);
    zc_block *b = block_new(abytes + 8 * (size_t) h->bits_n);
    if (!b) {
        return NULL;
    }
    int16_t *a = (int16_t *) block_data(b);
    uint64_t *bits = (uint64_t *) (block_data(b) + abytes);
    memcpy(a, h->allotment, 2 * (size_t) h->allotment_n);
    memcpy(bits, h->bits, 8 * (size_t) h->bits_n);
    int64_t f = (int64_t) from - h->first_day, t = (int64_t) to - h->first_day;
    f = f < 0 ? 0 : f;
    t = t > h->days ? h->days : t;
    int16_t v = (int16_t) (units < 0 ? 0 : units > INT16_MAX ? INT16_MAX : units);
    for (int64_t d = f; d < t; d++) {
        a[room * h->days + d] = v;
    }
    zc_hotel *n = share_contract(h, b);
    if (!n) {
        block_release(b);
        return NULL;
    }
    n->allotment = a;
    n->bits = bits;
    return n;
}

void zc_hotel_release(zc_hotel *h) {
    if (h && --h->refs == 0) {
        block_release(h->contract);
        block_release(h->inventory);
        free(h);
    }
}

uint8_t *zc_read_file(const char *path, size_t *len) {
    FILE *f = fopen(path, "rb");
    if (!f) {
        return NULL;
    }
    uint8_t *buf = NULL;
    if (fseek(f, 0, SEEK_END) == 0) {
        long n = ftell(f);
        if (n >= 0 && fseek(f, 0, SEEK_SET) == 0 && (buf = malloc((size_t) n + 1)) != NULL) {
            if (fread(buf, 1, (size_t) n, f) != (size_t) n) {
                free(buf);
                buf = NULL;
            } else {
                *len = (size_t) n;
            }
        }
    }
    fclose(f);
    return buf;
}
