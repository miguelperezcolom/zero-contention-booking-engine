/*
 * Decoder robustness: mutated snapshots and inventory events (bit flips, overwritten ints with
 * edge values, truncation, extra bytes). Every input must either be rejected or decode into a
 * snapshot the search can run on. Meaningful under -fsanitize=address,undefined (make test).
 */
#include "golden.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint64_t seed = 0x2027112820271128ULL;

static uint64_t next(void) {                     /* splitmix64 */
    uint64_t z = (seed += 0x9E3779B97F4A7C15ULL);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

static size_t below(size_t n) {
    return n ? (size_t) (next() % n) : 0;
}

static const int32_t EDGE[] = {0, 1, -1, 2, 7, 8, 63, 64, 65, 127, 128, 255, 32767, -32768, 65535, 1 << 20,
                               INT32_MAX, INT32_MIN, INT32_MAX - 1, 10000, 10001, 10000000, 10000001};

/* Mutates buf (len bytes, capacity cap) in place; returns the new length. */
static size_t mutate(uint8_t *buf, size_t len, size_t cap) {
    switch (next() % 5) {
        case 0: {                                /* bit flips */
            int flips = 1 + (int) below(8);
            for (int k = 0; k < flips; k++) {
                buf[below(len)] ^= (uint8_t) (1u << below(8));
            }
            return len;
        }
        case 1:                                  /* an aligned int replaced by an edge value */
        case 2: {
            size_t at = below(len / 4) * 4;
            int32_t v = EDGE[below(sizeof EDGE / sizeof EDGE[0])];
            if (at + 4 <= len) {
                memcpy(buf + at, &v, 4);
            }
            return len;
        }
        case 3:                                  /* truncated */
            return below(len);
        default: {                               /* extra bytes */
            if (len >= cap) {                    /* a second mutation may find the buffer full */
                return len;
            }
            size_t extra = 1 + below(cap - len);
            for (size_t k = 0; k < extra; k++) {
                buf[len + k] = (uint8_t) next();
            }
            return len + extra;
        }
    }
}

static int search_some(zc_hotel *h, const golden_request *reqs, int nreqs, zc_result *out) {
    zc_hotel *one[] = {h};
    zc_catalog *cat = zc_catalog_new(one, NULL, 1);
    if (!cat) {
        return 0;
    }
    zc_request req;
    zc_request_init(&req);
    int found = 0;
    for (int k = 0; k < 4; k++) {
        golden_request g = reqs[below((size_t) nreqs)];
        g.destination = h->destination_id;
        if (k == 0) {                            /* also aim at the horizon of the mutated hotel */
            g.check_in = h->first_day + (int32_t) below((size_t) h->days);
            g.booking_day = g.check_in - (int32_t) below(200);
            g.booking_minute = g.booking_day * ZC_MINUTES_PER_DAY + (int32_t) below(ZC_MINUTES_PER_DAY);
        }
        if (golden_to_request(&g, &req) == 0) {
            found += zc_search(cat, &req, out);
        }
    }
    zc_request_free(&req);
    zc_catalog_free(cat);
    return found;
}

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : "../golden";
    int iterations = argc > 2 ? atoi(argv[2]) : 10000;
    zc_catalog *cat = golden_load_catalog(dir, NULL);
    golden_request *reqs;
    int nreqs = golden_load_requests(dir, &reqs);
    if (!cat || nreqs <= 0) {
        return 2;
    }
    enum { FILES = 24 };
    uint8_t *files[FILES];
    size_t lens[FILES];
    char path[4096];
    for (int f = 0; f < FILES; f++) {            /* spread over the catalog */
        int hi = (int) ((int64_t) f * (cat->size - 1) / (FILES - 1));
        snprintf(path, sizeof path, "%s/catalog/hotel-%d.zcbs", dir, cat->hotels[hi]->hotel_id);
        files[f] = zc_read_file(path, &lens[f]);
        if (!files[f]) {
            fprintf(stderr, "cannot read %s\n", path);
            return 2;
        }
    }
    zc_result out;
    zc_result_init(&out, 1);
    long by_status[16] = {0};
    long searched = 0, found = 0, inv_ok = 0, inv_bad = 0;
    for (int it = 0; it < iterations; it++) {
        int f = (int) below(FILES);
        size_t cap = lens[f] + 64;
        uint8_t *buf = malloc(cap);
        memcpy(buf, files[f], lens[f]);
        size_t len = mutate(buf, lens[f], cap);
        if (next() % 4 == 0) {
            len = mutate(buf, len, cap);         /* sometimes twice */
        }
        uint8_t *exact = malloc(len ? len : 1);  /* exact-size copy: ASan sees any over-read */
        memcpy(exact, buf, len);
        free(buf);
        zc_hotel *h = NULL;
        zc_status s = zc_decode_snapshot(exact, len, &h, NULL);
        free(exact);
        by_status[s]++;
        if (s == ZC_OK) {
            found += search_some(h, reqs, nreqs, &out);
            searched++;
            zc_hotel_release(h);
        }

        /* inventory events of a real hotel, mutated */
        const zc_hotel *base = cat->hotels[below((size_t) cat->size)];
        size_t ilen;
        uint8_t *ev = zc_encode_inventory(base, it, &ilen);
        uint8_t *ibuf = malloc(ilen + 64);
        memcpy(ibuf, ev, ilen);
        free(ev);
        ilen = mutate(ibuf, ilen, ilen + 64);
        uint8_t *iexact = malloc(ilen ? ilen : 1);
        memcpy(iexact, ibuf, ilen);
        free(ibuf);
        zc_inventory inv;
        zc_hotel *updated = NULL;
        if (zc_decode_inventory(iexact, ilen, &inv) == ZC_OK && zc_with_inventory(base, &inv, &updated) == ZC_OK) {
            found += search_some(updated, reqs, nreqs, &out);
            zc_hotel_release(updated);
            inv_ok++;
        } else {
            inv_bad++;
        }
        zc_inventory_free(&inv);
        free(iexact);
    }
    printf("fuzz: %d mutated snapshots:", iterations);
    for (int s = 0; s < 16; s++) {
        if (by_status[s]) {
            printf(" %s %ld,", zc_status_text((zc_status) s), by_status[s]);
        }
    }
    printf(" searched %ld (%ld results); inventory events applied %ld, rejected %ld\n", searched, found, inv_ok, inv_bad);
    for (int f = 0; f < FILES; f++) {
        free(files[f]);
    }
    zc_result_free(&out);
    zc_catalog_free(cat);
    free(reqs);
    return 0;
}
