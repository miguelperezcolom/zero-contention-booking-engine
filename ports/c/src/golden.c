#include "golden.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

double now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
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
        golden_request g = {0};
        char ages[256] = "";
        /* id,destination,checkIn,nights,bookingDay,adults,childAges(;),rooms,channel,market */
        char *p = line;
        int32_t *fields[] = {&g.id, &g.destination, &g.check_in, &g.nights, &g.booking_day, &g.adults};
        for (int k = 0; k < 6; k++) {
            *fields[k] = (int32_t) strtol(p, &p, 10);
            p++;                                 /* comma */
        }
        char *comma = strchr(p, ',');
        if (!comma || comma - p >= (long) sizeof ages) {
            fprintf(stderr, "bad request line: %s", line);
            fclose(f);
            free(rs);
            return -1;
        }
        memcpy(ages, p, (size_t) (comma - p));
        p = comma + 1;
        g.rooms = (int32_t) strtol(p, &p, 10);
        p++;
        g.channel = (int32_t) strtol(p, &p, 10);
        p++;
        g.market = (int32_t) strtol(p, &p, 10);
        for (char *a = ages; *a && g.child_count < ZC_MAX_CHILDREN;) {
            g.child_ages[g.child_count++] = (int32_t) strtol(a, &a, 10);
            if (*a == ';') {
                a++;
            }
        }
        if (n == cap) {
            cap *= 2;
            rs = realloc(rs, (size_t) cap * sizeof *rs);
        }
        rs[n++] = g;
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
    return zc_request_rooms(r, g->rooms) || zc_request_channel(r, g->channel, g->market) ? -1 : 0;
}
