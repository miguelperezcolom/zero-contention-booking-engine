/*
 * C11 port of the availability search engine (engine-core, model v3).
 *
 * Read model: an immutable catalog of immutable hotel snapshots, published through one atomic
 * pointer (zc_ref). Searches never lock and never allocate; writers build a new catalog and swap
 * it; old catalogs are reclaimed with an epoch scheme once no reader can still hold them.
 *
 * Integer money exactly as the Java reference: amounts in units of 10^-4 cent in int64_t, rounded
 * half up once. The decoder validates every index and every value range the search relies on, so
 * a snapshot that decodes can be searched without bounds checks and without signed overflow.
 */
#ifndef ZCBE_H
#define ZCBE_H

#include <stdatomic.h>
#include <stddef.h>
#include <stdint.h>

/* ------------------------------------------------------------------ limits (Limits.java) */
#define ZC_MAX_NIGHTS 60
#define ZC_MAX_PRICE_CENTS 10000000
#define ZC_MAX_ADULTS 20
#define ZC_MAX_CHILDREN 8
#define ZC_MAX_ROOMS 9
#define ZC_MAX_ROOM_TYPES 64
#define ZC_MAX_PLANS 64
#define ZC_MAX_BOARDS 8
#define ZC_MAX_CHANNELS 16
#define ZC_MAX_MARKETS 256
#define ZC_MARKET_WORDS (ZC_MAX_MARKETS / 64)
#define ZC_MINUTES_PER_DAY 1440
#define ZC_MAX_POOLS 64
#define ZC_MAX_USES 64
#define ZC_MAX_LINES 4096
#define ZC_MAX_FALLBACK_HOPS 4
#define ZC_MAX_BANDS 4
#define ZC_POS_ADULTS 4
#define ZC_POS_CHILDREN 3
#define ZC_MAX_SLOTS (2 + ZC_POS_ADULTS + ZC_MAX_BANDS * ZC_POS_CHILDREN + 1)
#define ZC_MAX_OFFERS 64
#define ZC_MAX_PACKAGES 32
#define ZC_MAX_REQUESTED_EXTRAS 4
#define ZC_MAX_DESTINATION_ID (1 << 20)
#define ZC_BP 10000LL
#define ZC_BOUND_BLOCK 28
#define ZC_NOT_SELLABLE INT32_MAX

/* ------------------------------------------------------------------ packed layout (HotelSnapshot.java) */
enum {
    ROOM_STRIDE = 7,
    RM_MIN_ADULTS = 0, RM_MAX_ADULTS, RM_MAX_CHILDREN, RM_MAX_INFANTS, RM_MIN_OCC, RM_MAX_OCC, RM_INCLUDED,

    PLAN_STRIDE = 46,
    PL_MODE = 0, PL_COMMERCIAL = 1, PL_SELL_FROM = 2, PL_SELL_TO = 3, PL_SLOTS = 4, PL_TARIFFS = 5,
    PL_COMMISSION = 6, PL_REFUNDABLE = 7, PL_INFANT_PCT = 8, PL_INFANT_FACTOR = 9, PL_CHILD_PCT = 10,
    PL_ADULT_FACTOR = 14, PL_CHILD_FACTOR = 19, PL_TARIFF_COUNT = 27, PL_BLOCK_MIN = 28,
    PL_ROOM_ORDER = 29, PL_BOARD_ORDER = 30,
    PL_CLIENT = 31, PL_CLIENT_GROUP = 32,     /* 0 = any */
    PL_POOL = 33, PL_SHARE = 34,              /* inventory pool (0 = house), share of its units in bp */
    PL_POS_FLAGS = 35,                        /* positional plans: POS_PER_UNIT | POS_SINGLE_USE */
    PL_OWN_BANDS = 36, PL_INFANT_MAX = 37, PL_BAND_TO = 38,   /* the plan's own child bands (0 = the hotel's) */
    PL_MARKUP_MIN = 42, PL_MARKUP_MAX = 43,   /* markup per stay, cents (0 = none) */
    PL_FX_PPM = 44,                           /* plan currency -> hotel currency, parts per million */
    PL_VAT_BP = 45,                           /* VAT on top of the selling price (0 = taxes included) */

    POS_PER_UNIT = 1, POS_SINGLE_USE = 2,
    POOL_BOUND_TO_HOUSE = 1,

    RS_STRIDE = 8,
    RS_FLAGS = 0, RS_MIN_LOS_ARRIVAL, RS_MAX_LOS_ARRIVAL, RS_LOS_MASK, RS_MIN_THROUGH, RS_MAX_THROUGH,
    RS_MIN_ADVANCE, RS_MAX_ADVANCE,

    RS_CLOSED = 1, RS_CTA = 2, RS_CTD = 4, RS_HAS_CHANNELS = 8
};

/* A typed array view inside a snapshot's memory block. */
#define ZC_ARRAY(T, name) T *name; int32_t name##_n

/* Immutable contract + inventory of one hotel. Field names follow HotelSnapshot.java. */
typedef struct zc_hotel {
    int32_t hotel_id, destination_id, first_day, days, rooms, boards, plans, words;
    ZC_ARRAY(char, currency);
    int32_t infant_max_age;
    ZC_ARRAY(int8_t, band_from_age);
    ZC_ARRAY(int8_t, band_to_age);

    ZC_ARRAY(int32_t, hdr);
    ZC_ARRAY(int16_t, cal);
    ZC_ARRAY(uint64_t, masks);
    int32_t plan_base, rs_base, plan_order_base, bound_blocks, restriction_sets;
    int32_t mask_plan_channels, mask_plan_markets, mask_plan_agent_types, mask_plan_sale_scopes, mask_closed_channels;
    ZC_ARRAY(int16_t, markup_bp);
    ZC_ARRAY(int32_t, markup_fixed);

    ZC_ARRAY(int16_t, allotment);           /* inventory: its own block (copy-on-write) */
    ZC_ARRAY(uint64_t, bits);
    int32_t bits_room_stop, bits_free_sale, bits_on_request;

    ZC_ARRAY(uint64_t, pkg_plans);
    ZC_ARRAY(uint64_t, pkg_rooms);
    ZC_ARRAY(int8_t, pkg_boards);
    ZC_ARRAY(int32_t, pkg_from);
    ZC_ARRAY(int32_t, pkg_to);
    ZC_ARRAY(int8_t, pkg_rhythm);
    ZC_ARRAY(int8_t, pkg_weekdays);
    ZC_ARRAY(int32_t, pkg_per_room);
    ZC_ARRAY(int32_t, pkg_per_adult);
    ZC_ARRAY(int32_t, pkg_per_child);
    ZC_ARRAY(int32_t, pkg_flat);

    ZC_ARRAY(int8_t, off_type);
    ZC_ARRAY(int8_t, off_effect);
    ZC_ARRAY(uint8_t, off_combinable);
    ZC_ARRAY(uint64_t, off_plans);
    ZC_ARRAY(uint64_t, off_rooms);
    ZC_ARRAY(int8_t, off_boards);
    ZC_ARRAY(uint64_t, off_channels);
    ZC_ARRAY(int32_t, off_book_from);
    ZC_ARRAY(int32_t, off_book_to);
    ZC_ARRAY(int32_t, off_travel_from);
    ZC_ARRAY(int32_t, off_travel_to);
    ZC_ARRAY(int8_t, off_min_nights);
    ZC_ARRAY(int8_t, off_max_nights);
    ZC_ARRAY(int16_t, off_min_advance);
    ZC_ARRAY(int16_t, off_max_advance);
    ZC_ARRAY(int32_t, off_value);
    ZC_ARRAY(int8_t, off_stay);
    ZC_ARRAY(int8_t, off_pay);

    ZC_ARRAY(int32_t, cx_plan_start);
    ZC_ARRAY(int8_t, cx_from);
    ZC_ARRAY(int16_t, cx_days);
    ZC_ARRAY(int32_t, cx_date);
    ZC_ARRAY(int8_t, cx_basis);
    ZC_ARRAY(int32_t, cx_value);
    int32_t tax_cents, tax_min_age, tax_max_nights;

    /* pools and uses (model v3): a line is a (pool, room, use); lines [0, rooms) are the house */
    int32_t lines, pools;
    ZC_ARRAY(int16_t, line_room);
    ZC_ARRAY(int16_t, line_use);
    ZC_ARRAY(int16_t, line_fallback);
    ZC_ARRAY(int32_t, pool_room_start);
    ZC_ARRAY(int16_t, line_order);
    ZC_ARRAY(uint64_t, use_masks);
    ZC_ARRAY(int8_t, pool_flags);
    /* offers v3: one entry per benefit */
    ZC_ARRAY(int16_t, off_group);
    ZC_ARRAY(int8_t, off_weekdays);
    ZC_ARRAY(int32_t, off_client);
    ZC_ARRAY(int32_t, off_client_group);
    ZC_ARRAY(uint64_t, off_agent_types);
    ZC_ARRAY(uint64_t, off_sale_scopes);
    ZC_ARRAY(uint64_t, off_markets);
    ZC_ARRAY(int32_t, off_promo);
    ZC_ARRAY(uint64_t, off_loyalty);
    ZC_ARRAY(int8_t, off_min_rooms);
    ZC_ARRAY(int8_t, off_max_rooms);
    ZC_ARRAY(int8_t, off_min_guests);
    ZC_ARRAY(int8_t, off_max_guests);
    ZC_ARRAY(int8_t, off_guest_type);
    ZC_ARRAY(uint64_t, off_occupancy);
    ZC_ARRAY(int8_t, off_target);
    /* packages and penalties v3 */
    ZC_ARRAY(int32_t, pkg_per_band);
    ZC_ARRAY(int32_t, pkg_per_infant);
    ZC_ARRAY(int32_t, pkg_flat_per_guest);
    ZC_ARRAY(uint64_t, pkg_occupancy);
    ZC_ARRAY(int32_t, pkg_extra);
    ZC_ARRAY(int8_t, cx_type);
    ZC_ARRAY(uint64_t, cx_payment);

    /* ownership (writer side only, never touched by searches) */
    int refs;                               /* catalogs referencing this snapshot */
    struct zc_block *contract;              /* shared with inventory-only copies */
    struct zc_block *inventory;
} zc_hotel;

/* ------------------------------------------------------------------ codec (SnapshotCodec.java) */
typedef enum {
    ZC_OK = 0, ZC_E_TRUNCATED, ZC_E_MAGIC, ZC_E_VERSION, ZC_E_LENGTH, ZC_E_SHAPE, ZC_E_INDEX,
    ZC_E_RANGE, ZC_E_TRAILING, ZC_E_NOMEM, ZC_E_MISMATCH
} zc_status;

const char *zc_status_text(zc_status s);

/* Decodes a ZCBS snapshot. On success *out owns a new snapshot (refs = 0). */
zc_status zc_decode_snapshot(const uint8_t *bytes, size_t len, zc_hotel **out, int64_t *hotel_version);

/* A decoded ZCBI inventory event. */
typedef struct zc_inventory {
    int32_t hotel_id;
    int64_t hotel_version;
    struct zc_block *block;
    int16_t *allotment; int32_t allotment_n;
    uint64_t *bits; int32_t bits_n;
} zc_inventory;

zc_status zc_decode_inventory(const uint8_t *bytes, size_t len, zc_inventory *out);
void zc_inventory_free(zc_inventory *inv);
/* Encodes a ZCBI event for a snapshot (malloc'd buffer). */
uint8_t *zc_encode_inventory(const zc_hotel *h, int64_t hotel_version, size_t *len);
/* New snapshot sharing the contract of h, taking ownership of inv's arrays. */
zc_status zc_with_inventory(const zc_hotel *h, zc_inventory *inv, zc_hotel **out);
/* New snapshot with allotment of room set to units for epoch days [from, to). */
zc_hotel *zc_with_allotment(const zc_hotel *h, int room, int from, int to, int units);
void zc_hotel_release(zc_hotel *h);         /* drops one reference; frees at zero */

/* ------------------------------------------------------------------ catalog (Catalog.java) */
typedef struct zc_catalog {
    int32_t size;
    zc_hotel **hotels;
    int64_t *versions;
    int32_t destinations;                   /* destination index, CSR: */
    int32_t *dest_start;                    /*   hotels of d: dest_hotels[dest_start[d] .. dest_start[d+1]) */
    int32_t *dest_hotels;
    int32_t *sorted_ids, *sorted_index;
    int32_t max_per_destination;
} zc_catalog;

/* Takes a reference on every hotel. Returns NULL on bad destination ids or out of memory. */
zc_catalog *zc_catalog_new(zc_hotel *const *hotels, const int64_t *versions, int32_t n);
/* Catalog with snapshot replacing (or adding) its hotel at version; returns cat itself if not newer. */
zc_catalog *zc_catalog_with_hotel(const zc_catalog *cat, zc_hotel *snapshot, int64_t version);
int32_t zc_catalog_index_of(const zc_catalog *cat, int32_t hotel_id);
void zc_catalog_free(zc_catalog *cat);      /* releases its hotel references */

/* ------------------------------------------------------------------ publication + reclamation (epoch) */
#define ZC_MAX_READERS 256

typedef struct zc_reader {                  /* one per searching thread, cache-line aligned */
    _Alignas(64) _Atomic uint64_t epoch;    /* 0 = quiescent */
} zc_reader;

typedef struct zc_retired {
    zc_catalog *catalog;
    uint64_t epoch;
    struct zc_retired *next;
} zc_retired;

typedef struct zc_ref {
    _Atomic(zc_catalog *) current;
    _Atomic uint64_t epoch;
    zc_reader readers[ZC_MAX_READERS];
    _Atomic int32_t reader_count;
    zc_retired *retired;                    /* writer only */
} zc_ref;

void zc_ref_init(zc_ref *ref, zc_catalog *initial);
zc_reader *zc_ref_register(zc_ref *ref);    /* NULL if ZC_MAX_READERS are registered */
/* Reader critical section: the catalog returned stays valid until zc_read_end. */
static inline const zc_catalog *zc_read_begin(zc_ref *ref, zc_reader *r) {
    atomic_store(&r->epoch, atomic_load(&ref->epoch));   /* seq_cst: ordered before the load below */
    return atomic_load(&ref->current);
}
static inline void zc_read_end(zc_reader *r) {
    atomic_store_explicit(&r->epoch, 0, memory_order_release);
}
/* Single writer: publishes next, retires the previous catalog and frees what is safe to free. */
void zc_ref_swap(zc_ref *ref, zc_catalog *next);
/* Frees retired catalogs no reader can hold; returns how many are still pending. */
int zc_ref_reclaim(zc_ref *ref);
void zc_ref_destroy(zc_ref *ref);

/* ------------------------------------------------------------------ search (SearchEngine.java, Rules.java) */
struct zc_mixed;                            /* scratch of mixed-occupancy searches (search.c) */

typedef struct zc_request {
    int32_t destination_id, check_in, nights, booking_day, booking_minute, adults;
    int32_t child_ages[ZC_MAX_CHILDREN];
    int32_t child_count, rooms, rooms_in_request, channel, market;
    int32_t client, client_group, agent_type, sale_scope, promo, loyalty_tier;
    int32_t extra_codes[ZC_MAX_REQUESTED_EXTRAS], extra_quantities[ZC_MAX_REQUESTED_EXTRAS], extra_count;
    /* mixed occupancies: the rooms after the first (zc_request_room) */
    int32_t extra_room_count;
    int32_t extra_room_adults[ZC_MAX_ROOMS - 1], extra_room_children[ZC_MAX_ROOMS - 1];
    int32_t extra_room_ages[(ZC_MAX_ROOMS - 1) * ZC_MAX_CHILDREN];
    struct zc_mixed *mixed;                 /* allocated by zc_request_room, freed by zc_request_free */

    /* working state, per hotel (the engine itself is stateless) */
    int32_t eff_adults, eff_children, eff_infants, tax_payers;
    int32_t child_bands[ZC_MAX_CHILDREN];
    int32_t price_adults, price_children, price_infants, price_class_of;
    int32_t price_bands[ZC_MAX_CHILDREN];
    int64_t weights[ZC_MAX_SLOTS];
    int32_t non_zero_slots[ZC_MAX_SLOTS];
    int32_t non_zero_count;
    int32_t line_status;
    uint32_t hotel_stamp;
    uint32_t pool_stamp[ZC_MAX_POOLS];
    uint64_t pool_ok[ZC_MAX_POOLS], pool_on_request[ZC_MAX_POOLS];
    int16_t pool_line[ZC_MAX_POOLS * ZC_MAX_ROOM_TYPES];
    int16_t share_line[ZC_MAX_ROOM_TYPES];
    int32_t eligible_offers[ZC_MAX_OFFERS];
    uint64_t offer_nights[ZC_MAX_OFFERS];
    int32_t eligible_count;
    uint64_t offer_rooms_ok;
    int32_t upgrade_room, upgrade_board;
    int64_t bound_bp, bound_fixed;
    int32_t package_nights[ZC_MAX_PACKAGES], package_qty[ZC_MAX_PACKAGES];
    int64_t package_per_night[ZC_MAX_PACKAGES], package_per_stay[ZC_MAX_PACKAGES];
    int32_t night_offsets[ZC_MAX_NIGHTS];
    int32_t block_nights[ZC_MAX_NIGHTS / ZC_BOUND_BLOCK + 2];
    int64_t night_units[ZC_MAX_NIGHTS];
    int64_t work[ZC_MAX_NIGHTS];
    uint64_t offer_mask;
    int64_t stay_discount;
} zc_request;

/* zc_request_init once before use (zeroes it), zc_request_free when done (mixed-occupancy scratch). */
void zc_request_init(zc_request *r);
void zc_request_free(zc_request *r);
/* Same validation as SearchRequest: returns 0, or -1 if a value is out of range. */
int zc_request_set(zc_request *r, int32_t destination, int32_t check_in, int32_t nights, int32_t booking_day,
                   int32_t adults);
int zc_request_add_child(zc_request *r, int32_t age);
int zc_request_rooms(zc_request *r, int32_t rooms);
int zc_request_channel(zc_request *r, int32_t channel, int32_t market);
int zc_request_booking_time(zc_request *r, int32_t epoch_minute);
int zc_request_buyer(zc_request *r, int32_t client, int32_t client_group, int32_t agent_type, int32_t sale_scope);
int zc_request_promo(zc_request *r, int32_t code);
int zc_request_loyalty(zc_request *r, int32_t tier);
int zc_request_extra(zc_request *r, int32_t code, int32_t quantity);
/* Another room with its own occupancy (mixed occupancies). Allocates the scratch on first use: -1 if out of memory. */
int zc_request_room(zc_request *r, int32_t adults, const int32_t *child_ages, int32_t children);

#define ZC_ON_REQUEST 1
#define ZC_REFUNDABLE 2

typedef struct zc_result {
    int32_t capacity, size;
    int32_t *hotel_index, *hotel_id;
    int8_t *plan, *room, *board, *flags;    /* room, board: sold (after upgrades) */
    int8_t *priced_room, *priced_board;
    int16_t *line;                          /* inventory line sold from */
    uint64_t *offers;
    int64_t *net_cents, *selling_cents, *tax_cents;
    /* mixed occupancies: rooms of the option (0 = identical rooms); per room [i * ZC_MAX_ROOMS + k] */
    int8_t *room_count, *rooms_sold, *rooms_priced, *rooms_board;
    int16_t *rooms_line;
} zc_result;

int zc_result_init(zc_result *r, int32_t capacity);
void zc_result_free(zc_result *r);

/* Cheapest option (selling + VAT) of every available hotel of the destination, in catalog order. Returns the count.
 * out must have capacity >= cat->max_per_destination. No allocation, no locks. */
int32_t zc_search(const zc_catalog *cat, zc_request *req, zc_result *out);

/* ------------------------------------------------------------------ helpers */
int32_t zc_epoch_day(int32_t y, int32_t m, int32_t d);
uint8_t *zc_read_file(const char *path, size_t *len);

#endif
