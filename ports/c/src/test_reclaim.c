/*
 * Publication and reclamation under load: reader threads search without locks while one writer
 * applies allotment changes (copy-on-write of one hotel's inventory + new catalog + atomic swap)
 * and frees old catalogs after their grace period. Under -fsanitize=address a catalog freed while
 * a reader still holds it is a heap-use-after-free report.
 */
#include "golden.h"

#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>

enum { READERS = 4 };

static zc_ref ref;
static _Atomic int stop;
static golden_request *reqs;
static int nreqs;

typedef struct {
    long searches, results;
    int failed;
} reader_stats;

static void *reader(void *arg) {
    reader_stats *st = arg;
    zc_reader *me = zc_ref_register(&ref);
    zc_result out;
    zc_request req;
    zc_request_init(&req);
    const zc_catalog *c = zc_read_begin(&ref, me);
    zc_result_init(&out, c->max_per_destination);
    zc_read_end(me);
    uint64_t x = (uint64_t) (uintptr_t) arg;
    while (!atomic_load_explicit(&stop, memory_order_relaxed)) {
        x = x * 6364136223846793005ULL + 1442695040888963407ULL;
        if (golden_to_request(&reqs[(x >> 33) % (uint64_t) nreqs], &req)) {
            continue;
        }
        c = zc_read_begin(&ref, me);
        int32_t found = zc_search(c, &req, &out);
        /* touch every result and its hotel: freed memory would be read here */
        for (int32_t i = 0; i < found; i++) {
            if (c->hotels[out.hotel_index[i]]->hotel_id != out.hotel_id[i]) {
                st->failed = 1;
            }
        }
        zc_read_end(me);
        st->searches++;
        st->results += found;
    }
    zc_result_free(&out);
    zc_request_free(&req);
    return NULL;
}

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : "../golden";
    double seconds = argc > 2 ? atof(argv[2]) : 2;
    zc_catalog *cat = golden_load_catalog(dir, NULL);
    nreqs = golden_load_requests(dir, &reqs);
    if (!cat || nreqs <= 0) {
        return 2;
    }
    zc_ref_init(&ref, cat);
    pthread_t t[READERS];
    reader_stats st[READERS] = {{0}};
    for (int i = 0; i < READERS; i++) {
        pthread_create(&t[i], NULL, reader, &st[i]);
    }
    uint64_t x = 42;
    long swaps = 0, max_pending = 0;
    double t0 = now_ms();
    while (now_ms() - t0 < seconds * 1000) {
        const zc_catalog *cur = atomic_load(&ref.current);    /* the writer owns the latest catalog */
        x = x * 6364136223846793005ULL + 1442695040888963407ULL;
        int hi = (int) ((x >> 33) % (uint64_t) cur->size);
        const zc_hotel *h = cur->hotels[hi];
        int from = h->first_day + (int) ((x >> 20) % (uint64_t) h->days);
        zc_hotel *n = zc_with_allotment(h, (int) ((x >> 8) % (uint64_t) h->rooms), from, from + 7, (int) ((x >> 40) % 4));
        zc_catalog *next = zc_catalog_with_hotel(cur, n, cur->versions[hi] + 1);
        zc_hotel_release(n);                     /* the catalog holds it now */
        zc_ref_swap(&ref, next);
        swaps++;
        int pending = zc_ref_reclaim(&ref);
        max_pending = pending > max_pending ? pending : max_pending;
    }
    atomic_store(&stop, 1);
    long searches = 0, results = 0;
    int failed = 0;
    for (int i = 0; i < READERS; i++) {
        pthread_join(t[i], NULL);
        searches += st[i].searches;
        results += st[i].results;
        failed |= st[i].failed;
    }
    zc_ref_destroy(&ref);
    printf("reclaim: %d readers, %ld searches (%ld results) during %ld catalog swaps; max retired catalogs "
           "pending %ld; %s\n", READERS, searches, results, swaps, max_pending, failed ? "MISMATCH" : "ok");
    free(reqs);
    return failed;
}
