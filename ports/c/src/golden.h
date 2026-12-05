/* Loading the golden data of ports/README.md (catalog/index.csv + snapshots, requests.csv). */
#ifndef ZCBE_GOLDEN_H
#define ZCBE_GOLDEN_H

#include "zcbe.h"

typedef struct golden_request {
    int32_t id, destination, check_in, nights, booking_day, adults, rooms, channel, market;
    int32_t child_count, child_ages[ZC_MAX_CHILDREN];
    int32_t booking_minute, client, client_group, agent_type, sale_scope, promo, loyalty;
    int32_t extra_count, extra_codes[ZC_MAX_REQUESTED_EXTRAS], extra_quantities[ZC_MAX_REQUESTED_EXTRAS];
    /* mixed occupancies: the rooms after the first (then rooms is the total) */
    int32_t extra_rooms, room_adults[ZC_MAX_ROOMS - 1], room_children[ZC_MAX_ROOMS - 1];
    int32_t room_ages[(ZC_MAX_ROOMS - 1) * ZC_MAX_CHILDREN];
} golden_request;

/* Loads every snapshot listed in <dir>/catalog/index.csv, in catalog order. NULL on error (printed). */
zc_catalog *golden_load_catalog(const char *dir, double *decode_ms);
/* Loads <dir>/requests.csv. Returns the count, or -1. *out is malloc'd. */
int golden_load_requests(const char *dir, golden_request **out);
/* Fills a zc_request (zc_request_init'ed) from a golden request. 0 or -1. */
int golden_to_request(const golden_request *g, zc_request *r);
double now_ms(void);

#endif
