#include "golden.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double) t.tv_sec * 1e3 + (double) t.tv_nsec / 1e6;
}

zc_catalog *golden_load_catalog(const char *dir, double *decode_ms) {
    char path[4096];
    snprintf(path, sizeof path, "%s/catalog/index.csv", dir);
    FILE *f = fopen(path, "r");
    if (!f) {
        fprintf(stderr, "cannot open %s (generate the golden data: see ports/README.md)\n", path);
        return NULL;
    }
    char line[1024];
    int cap = 1024, n = 0;
    zc_hotel **hotels = malloc((size_t) cap * sizeof *hotels);
    int64_t *versions = malloc((size_t) cap * sizeof *versions);
    double spent = 0;
    zc_catalog *cat = NULL;
    if (!fgets(line, sizeof line, f)) {      /* header */
        goto done;
    }
    while (fgets(line, sizeof line, f)) {
        int index, id, dest;
        char file[512];
        if (sscanf(line, "%d,%d,%d,%511[^\r\n]", &index, &id, &dest, file) != 4 || index != n) {
            fprintf(stderr, "bad index line: %s", line);
            goto done;
        }
        snprintf(path, sizeof path, "%s/catalog/%s", dir, file);
        size_t len = 0;
        uint8_t *bytes = zc_read_file(path, &len);
        if (!bytes) {
            fprintf(stderr, "cannot read %s\n", path);
            goto done;
        }
        if (n == cap) {
            cap *= 2;
            hotels = realloc(hotels, (size_t) cap * sizeof *hotels);
            versions = realloc(versions, (size_t) cap * sizeof *versions);
        }
        double t0 = now_ms();
        zc_status s = zc_decode_snapshot(bytes, len, &hotels[n], &versions[n]);
        spent += now_ms() - t0;
        free(bytes);
        if (s != ZC_OK) {
            fprintf(stderr, "%s: %s\n", path, zc_status_text(s));
            goto done;
        }
        if (hotels[n]->hotel_id != id || hotels[n]->destination_id != dest) {
            fprintf(stderr, "%s: id/destination differ from index.csv\n", path);
            zc_hotel_release(hotels[n]);
            goto done;
        }
        n++;
    }
    cat = zc_catalog_new(hotels, versions, n);
done:
    fclose(f);
    for (int i = 0; i < n; i++) {
        zc_hotel_release(hotels[i]);           /* the catalog holds its own references */
    }
    free(hotels);
    free(versions);
    if (decode_ms) {
        *decode_ms = spent;
    }
    return cat;
}

/* Splits line at commas (no quoting in these files); returns the number of fields. */
static int split(char *line, char **fields, int max) {
    int n = 0;
    line[strcspn(line, "\r\n")] = 0;
    for (char *p = line; n < max;) {
        fields[n++] = p;
        char *comma = strchr(p, ',');
        if (!comma) {
            break;
        }
        *comma = 0;
        p = comma + 1;
    }
    return n;
}

/* id,destination,checkIn,nights,bookingDay,adults,childAges(;),rooms,channel,market,bookingMinute,client,
 * clientGroup,agentType,saleScope,promo,loyalty,extras(code:qty;),extraRooms(adults/age.age;) */
static int parse_request(char *line, golden_request *g) {
    char *f[19];
    if (split(line, f, 19) != 19) {
        return -1;
    }
    memset(g, 0, sizeof *g);
    int32_t *ints[] = {&g->id, &g->destination, &g->check_in, &g->nights, &g->booking_day, &g->adults};
    for (int k = 0; k < 6; k++) {
        *ints[k] = (int32_t) strtol(f[k], NULL, 10);
    }
    for (char *a = f[6]; *a && g->child_count < ZC_MAX_CHILDREN;) {
        g->child_ages[g->child_count++] = (int32_t) strtol(a, &a, 10);
        if (*a == ';') {
            a++;
        }
    }
    int32_t *more[] = {&g->rooms, &g->channel, &g->market, &g->booking_minute, &g->client, &g->client_group,
                       &g->agent_type, &g->sale_scope, &g->promo, &g->loyalty};
    for (int k = 0; k < 10; k++) {
        *more[k] = (int32_t) strtol(f[7 + k], NULL, 10);
    }
    for (char *a = f[17]; *a && g->extra_count < ZC_MAX_REQUESTED_EXTRAS;) {
        g->extra_codes[g->extra_count] = (int32_t) strtol(a, &a, 10);
        if (*a++ != ':') {
            return -1;
        }
        g->extra_quantities[g->extra_count++] = (int32_t) strtol(a, &a, 10);
        if (*a == ';') {
            a++;
        }
    }
    for (char *a = f[18]; *a && g->extra_rooms < ZC_MAX_ROOMS - 1;) {
        int k = g->extra_rooms++;
        g->room_adults[k] = (int32_t) strtol(a, &a, 10);
        if (*a++ != '/') {
            return -1;
        }
        while (*a && *a != ';' && g->room_children[k] < ZC_MAX_CHILDREN) {
            g->room_ages[k * ZC_MAX_CHILDREN + g->room_children[k]++] = (int32_t) strtol(a, &a, 10);
            if (*a == '.') {
                a++;
            }
        }
        if (*a == ';') {
            a++;
        }
    }
    return 0;
}

int golden_load_requests(const char *dir, golden_request **out) {
    char path[4096];
    snprintf(path, sizeof path, "%s/requests.csv", dir);
    FILE *f = fopen(path, "r");
    if (!f) {
        fprintf(stderr, "cannot open %s\n", path);
        return -1;
    }
    char line[1024];
    int cap = 1024, n = 0;
    golden_request *rs = malloc((size_t) cap * sizeof *rs);
    if (!fgets(line, sizeof line, f)) {
        fclose(f);
        free(rs);
        return -1;
    }
    while (fgets(line, sizeof line, f)) {
        if (n == cap) {
            cap *= 2;
            rs = realloc(rs, (size_t) cap * sizeof *rs);
        }
        if (parse_request(line, &rs[n])) {
            fprintf(stderr, "bad request line: %s\n", line);
            fclose(f);
            free(rs);
            return -1;
        }
        n++;
    }
    fclose(f);
    *out = rs;
    return n;
}

int golden_to_request(const golden_request *g, zc_request *r) {
    if (zc_request_set(r, g->destination, g->check_in, g->nights, g->booking_day, g->adults)) {
        return -1;
    }
    for (int c = 0; c < g->child_count; c++) {
        if (zc_request_add_child(r, g->child_ages[c])) {
            return -1;
        }
    }
    if (g->extra_rooms > 0) {                    /* mixed occupancies: room(...) per room after the first */
        for (int k = 0; k < g->extra_rooms; k++) {
            if (zc_request_room(r, g->room_adults[k], g->room_ages + k * ZC_MAX_CHILDREN, g->room_children[k])) {
                return -1;
            }
        }
    } else if (zc_request_rooms(r, g->rooms)) {
        return -1;
    }
    if (zc_request_channel(r, g->channel, g->market) || zc_request_booking_time(r, g->booking_minute)
            || zc_request_buyer(r, g->client, g->client_group, g->agent_type, g->sale_scope)
            || zc_request_promo(r, g->promo) || zc_request_loyalty(r, g->loyalty)) {
        return -1;
    }
    for (int i = 0; i < g->extra_count; i++) {
        if (zc_request_extra(r, g->extra_codes[i], g->extra_quantities[i])) {
            return -1;
        }
    }
    return 0;
}
