/* Golden test: every request of requests.csv must give exactly the lines of expected.csv. */
#include "golden.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : "../golden";
    double decode_ms = 0, t0 = now_ms();
    zc_catalog *cat = golden_load_catalog(dir, &decode_ms);
    if (!cat) {
        return 2;
    }
    printf("catalog: %d hotels, %d destinations, loaded in %.0f ms (decode + validation %.0f ms)\n",
           cat->size, cat->destinations, now_ms() - t0, decode_ms);
    golden_request *reqs;
    int n = golden_load_requests(dir, &reqs);
    if (n < 0) {
        return 2;
    }
    char path[4096];
    snprintf(path, sizeof path, "%s/expected.csv", dir);
    size_t elen;
    char *expected = (char *) zc_read_file(path, &elen);
    if (!expected) {
        fprintf(stderr, "cannot read %s\n", path);
        return 2;
    }
    expected[elen] = 0;
    char *e = strchr(expected, '\n');            /* skip header */
    e = e ? e + 1 : expected + elen;

    zc_result out;
    zc_request req;
    zc_request_init(&req);
    if (zc_result_init(&out, cat->max_per_destination)) {
        return 2;
    }
    int equal = 0, shown = 0;
    long lines = 0;
    char line[512], mixed[256];
    for (int k = 0; k < n; k++) {
        if (golden_to_request(&reqs[k], &req)) {
            fprintf(stderr, "request %d rejected\n", reqs[k].id);
            continue;
        }
        int found = zc_search(cat, &req, &out);
        int ok = 1;
        for (int i = 0; i < found; i++) {
            int m = 0;
            mixed[0] = 0;
            for (int r = 0; r < out.room_count[i]; r++) {   /* room/pricedRoom/board/line per room */
                int at = i * ZC_MAX_ROOMS + r;
                m += snprintf(mixed + m, sizeof mixed - (size_t) m, "%s%d/%d/%d/%d", r == 0 ? "" : ";", out.rooms_sold[at],
                              out.rooms_priced[at], out.rooms_board[at], out.rooms_line[at]);
            }
            /* Java prints offers as a signed long */
            int len = snprintf(line, sizeof line, "%d,%d,%d,%d,%d,%lld,%lld,%lld,%lld,%d,%d,%d,%d,%d,%s\n", reqs[k].id,
                               out.hotel_id[i], out.plan[i], out.room[i], out.board[i],
                               (long long) out.offers[i], (long long) out.net_cents[i],
                               (long long) out.selling_cents[i], (long long) out.tax_cents[i],
                               (out.flags[i] & ZC_ON_REQUEST) ? 1 : 0, (out.flags[i] & ZC_REFUNDABLE) ? 1 : 0,
                               out.line[i], out.priced_room[i], out.priced_board[i], mixed);
            char *eol = strchr(e, '\n');
            size_t elen_line = eol ? (size_t) (eol - e + 1) : strlen(e);
            if (elen_line != (size_t) len || memcmp(e, line, (size_t) len) != 0) {
                if (shown++ < 10) {
                    printf("request %d, result %d\n  expected %.*s  actual   %s", reqs[k].id, i, (int) elen_line, e, line);
                }
                ok = 0;
            }
            if (atoi(e) == reqs[k].id) {
                e += elen_line;                  /* stay in sync with the expected lines of this request */
            }
            lines++;
        }
        while (*e && atoi(e) == reqs[k].id) {    /* expected lines we did not produce */
            if (shown++ < 10) {
                char *eol = strchr(e, '\n');
                printf("request %d: missing %.*s", reqs[k].id, (int) (eol ? eol - e + 1 : (long) strlen(e)), e);
            }
            ok = 0;
            char *eol = strchr(e, '\n');
            e = eol ? eol + 1 : e + strlen(e);
        }
        equal += ok;
    }
    int rest = *e != 0;
    printf("golden: %d/%d requests equal, %ld result lines%s\n", equal, n, lines, rest ? ", extra expected lines" : "");
    zc_result_free(&out);
    zc_request_free(&req);
    zc_catalog_free(cat);
    free(reqs);
    free(expected);
    return equal == n && !rest ? 0 : 1;
}
