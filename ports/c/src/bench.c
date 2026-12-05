/*
 * Single-thread search latency, same methodology as engine-bench SearchBenchmark (JMH SampleTime):
 * one operation = one search over a whole destination, cycling over 4096 requests generated with
 * the exact RequestMix of engine-datagen (SplittableRandom ported bit for bit: the first 25 match
 * requests.csv, checked below); warm-up 5 x 1 s, measurement 5 x 2 s; every operation timed.
 *
 *   bench [golden dir] [warmup s] [measure s]
 */
#include "golden.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#ifdef __APPLE__
#include <malloc/malloc.h>
#include <pthread.h>
#endif

/* ------------------------------------------------------------------ java.util.SplittableRandom */

typedef struct {
    uint64_t seed;
} splittable;

#define GOLDEN_GAMMA 0x9E3779B97F4A7C15ULL

static uint64_t mix64(uint64_t z) {
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

static uint32_t mix32(uint64_t z) {
    z = (z ^ (z >> 33)) * 0x62A9D9ED799705F5ULL;
    return (uint32_t) (((z ^ (z >> 28)) * 0xCB24D0A5C88C35B3ULL) >> 32);
}

static uint64_t next_seed(splittable *r) {
    return r->seed += GOLDEN_GAMMA;
}

static int32_t next_int_bound(splittable *r, int32_t bound) {
    uint32_t x = mix32(next_seed(r));
    uint32_t m = (uint32_t) bound - 1;
    if (((uint32_t) bound & m) == 0) {
        return (int32_t) (x & m);
    }
    /* for (u = r >>> 1; u + m - (r = u % bound) < 0; u = nextInt() >>> 1); in Java int arithmetic */
    for (uint32_t u = x >> 1;; u = mix32(next_seed(r)) >> 1) {
        uint32_t rem = u % (uint32_t) bound;
        if ((int32_t) (u + m - rem) >= 0) {
            return (int32_t) rem;
        }
    }
}

static double next_double(splittable *r) {
    return (double) (mix64(next_seed(r)) >> 11) * 0x1.0p-53;
}

/* SyntheticCatalog.mix */
static uint64_t mix(uint64_t seed, uint64_t id) {
    return mix64(seed + id * 0x9E3779B97F4A7C15ULL);
}

/* ------------------------------------------------------------------ RequestMix.generate */

#define SPEC_SEED 20271128ULL
#define SPEC_DAYS 365
#define REQUESTS 4096

static int lead(splittable *r) {
    double p = next_double(r);
    if (p < 0.2) return next_int_bound(r, 8);
    if (p < 0.5) return 8 + next_int_bound(r, 23);
    if (p < 0.8) return 31 + next_int_bound(r, 60);
    return 91 + next_int_bound(r, 90);
}

static void request_mix(int first_day, int destination, int nights, int occupancy, int adults, int children,
                        int count, golden_request *out) {
    splittable r = {mix(SPEC_SEED ^ 0x5EA2C4ULL,
                        ((uint64_t) destination << 40) ^ ((uint64_t) nights << 20) ^ ((uint64_t) occupancy << 8))};
    int span = SPEC_DAYS - nights;
    for (int i = 0; i < count; i++) {
        golden_request *g = &out[i];
        memset(g, 0, sizeof *g);
        g->id = i;
        g->destination = destination;
        g->check_in = first_day + next_int_bound(&r, span + 1);
        g->nights = nights;
        g->booking_day = g->check_in - lead(&r);
        g->booking_minute = g->booking_day * ZC_MINUTES_PER_DAY;
        g->adults = adults;
        for (int c = 0; c < children; c++) {
            g->child_ages[g->child_count++] = 2 + next_int_bound(&r, 10);
        }
        double ch = next_double(&r);
        g->channel = ch < 0.45 ? 0 : ch < 0.60 ? 1 : ch < 0.90 ? 2 : 3;
        g->market = next_double(&r) < 0.3 ? 1 : 0;
        g->rooms = next_double(&r) < 0.1 ? 2 : 1;
    }
}

/* ------------------------------------------------------------------ timing */

static inline uint64_t nanos(void) {
#ifdef __APPLE__
    return clock_gettime_nsec_np(CLOCK_UPTIME_RAW);
#else
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t) t.tv_sec * 1000000000ULL + (uint64_t) t.tv_nsec;
#endif
}

static int cmp_u32(const void *a, const void *b) {
    uint32_t x = *(const uint32_t *) a, y = *(const uint32_t *) b;
    return x < y ? -1 : x > y;
}

static size_t heap_blocks(void) {
#ifdef __APPLE__
    malloc_statistics_t s;
    malloc_zone_statistics(NULL, &s);
    return s.blocks_in_use;
#else
    return 0;
#endif
}

#define MAX_SAMPLES (16u << 20)

static volatile int64_t sink;

/* Runs searches for `seconds`; if samples != NULL records each latency (ns). Returns ops. */
static size_t run(const zc_catalog *cat, zc_request *reqs, zc_result *out, double seconds, uint32_t *samples,
                  size_t *next) {
    uint64_t end = nanos() + (uint64_t) (seconds * 1e9);
    size_t ops = 0;
    int64_t checksum = 0;
    for (;;) {
        zc_request *q = &reqs[(*next)++ & (REQUESTS - 1)];
        uint64_t t0 = nanos();
        int32_t found = zc_search(cat, q, out);
        uint64_t t1 = nanos();
        checksum += found;
        for (int32_t i = 0; i < found; i++) {
            checksum += out->selling_cents[i] + out->tax_cents[i];
        }
        if (samples && ops < MAX_SAMPLES) {
            samples[ops] = (uint32_t) (t1 - t0 < UINT32_MAX ? t1 - t0 : UINT32_MAX);
        }
        ops++;
        if (t1 >= end) {
            break;
        }
    }
    sink += checksum;
    return ops;
}

int main(int argc, char **argv) {
    const char *dir = argc > 1 ? argv[1] : "../golden";
    double warmup = argc > 2 ? atof(argv[2]) : 1, measure = argc > 3 ? atof(argv[3]) : 2;
    int iterations = 5;
#ifdef __APPLE__
    pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0);   /* prefer a performance core */
#endif
    zc_catalog *cat = golden_load_catalog(dir, NULL);
    golden_request *golden;
    int ngolden = golden_load_requests(dir, &golden);
    if (!cat || ngolden < 900) {
        return 2;
    }
    const int first_day = zc_epoch_day(2027, 1, 1);

    /* the generator must reproduce the Java requests: golden ids d*300 + 150 .. +25 are (d, 7 nights, A2) */
    golden_request *mixed = malloc(REQUESTS * sizeof *mixed);
    for (int d = 0; d < 3; d++) {
        request_mix(first_day, d, 7, 0, 2, 0, 25, mixed);
        for (int i = 0; i < 25; i++) {
            golden_request *g = &golden[d * 300 + 150 + i], *m = &mixed[i];
            if (g->check_in != m->check_in || g->booking_day != m->booking_day || g->channel != m->channel
                    || g->market != m->market || g->rooms != m->rooms || g->nights != 7 || g->adults != 2) {
                fprintf(stderr, "request generator differs from RequestMix at destination %d, request %d\n", d, i);
                return 3;
            }
        }
    }

    uint32_t *samples = malloc(MAX_SAMPLES * sizeof *samples);
    zc_request *reqs = malloc(REQUESTS * sizeof *reqs);
    for (int i = 0; reqs && i < REQUESTS; i++) {
        zc_request_init(&reqs[i]);
    }
    zc_result out;
    if (!samples || !reqs || zc_result_init(&out, cat->max_per_destination)) {
        return 2;
    }
    memset(samples, 0, MAX_SAMPLES * sizeof *samples);   /* fault the pages in before measuring */
    printf("C port, 1 thread, nights=7, %d requests per scenario, warm-up %dx%.0f s, measurement %dx%.0f s\n",
           REQUESTS, iterations, warmup, iterations, measure);
    printf("%-12s %-6s %10s %10s %10s %12s %10s\n", "destination", "occ", "mean us", "p50 us", "p99 us",
           "searches/s", "allocs");
    static const struct { int occupancy, adults, children; const char *name; } occs[] = {{0, 2, 0, "A2"}, {1, 2, 2, "A2C2"}};
    for (int o = 0; o < 2; o++) {
        for (int d = 0; d < 3; d++) {
            request_mix(first_day, d, 7, occs[o].occupancy, occs[o].adults, occs[o].children, REQUESTS, mixed);
            for (int i = 0; i < REQUESTS; i++) {
                golden_to_request(&mixed[i], &reqs[i]);
            }
            size_t next = 0;
            for (int it = 0; it < iterations; it++) {
                run(cat, reqs, &out, warmup, NULL, &next);
            }
            size_t blocks = heap_blocks();
            size_t total = 0;
            uint64_t t0 = nanos();
            for (int it = 0; it < iterations; it++) {
                size_t room = MAX_SAMPLES - (total < MAX_SAMPLES ? total : MAX_SAMPLES);
                size_t n = run(cat, reqs, &out, measure, room ? samples + total : NULL, &next);
                total += n < room ? n : room;
            }
            double elapsed = (double) (nanos() - t0) / 1e9;
            long allocs = (long) heap_blocks() - (long) blocks;
            uint64_t sum = 0;
            for (size_t i = 0; i < total; i++) {
                sum += samples[i];
            }
            qsort(samples, total, sizeof *samples, cmp_u32);
            double mean = (double) sum / (double) total / 1e3;
            printf("%-12d %-6s %10.2f %10.2f %10.2f %12.0f %10ld\n", cat->dest_start[d + 1] - cat->dest_start[d],
                   occs[o].name, mean, samples[total / 2] / 1e3, samples[(size_t) ((double) total * 0.99)] / 1e3,
                   (double) total / elapsed, allocs);
            fflush(stdout);
        }
    }
    free(samples);
    free(reqs);
    free(mixed);
    free(golden);
    zc_result_free(&out);
    zc_catalog_free(cat);
    return 0;
}
