/*
 * Immutable catalog (Catalog.java) and its publication (CatalogRef.java) with safe reclamation.
 *
 * Java gets reclamation for free: the GC frees an old catalog once no search references it. In C
 * the writer must know when every reader that could have loaded the old pointer is done. Scheme
 * (epoch based, a simplified QSBR / EBR):
 *
 *   reader:  slot = global_epoch;  c = load(current);  ...search c...;  slot = 0
 *   writer:  old = exchange(current, next);  e = global_epoch++;  retire(old, e)
 *            free old once every slot is 0 or > e
 *
 * All the accesses that matter are seq_cst, so they sit in one total order. A reader whose slot is
 * > e read the epoch after the increment, hence after the exchange: it can only have loaded `next`
 * or something newer. A reader seen at 0 has either finished or will publish its slot after the
 * writer's scan, and therefore load `current` after the exchange too. Only slots in [1, e] can hold
 * `old`, and the writer waits for them. Readers pay one store + one load per search (no CAS, no
 * lock, no shared counter: each slot is on its own cache line); a stalled reader delays freeing,
 * never other readers.
 *
 * Catalogs share hotel snapshots, and snapshots share contract blocks: both are reference counted,
 * but only the single writer touches the counts (after the grace period), so they are plain ints.
 */
#include "zcbe.h"

#include <stdlib.h>
#include <string.h>


typedef struct {
    int32_t id, index;
} id_index;

static int cmp_id_index(const void *a, const void *b) {
    const id_index *x = a, *y = b;
    return x->id < y->id ? -1 : x->id > y->id ? 1 : (x->index < y->index ? -1 : x->index > y->index);
}

zc_catalog *zc_catalog_new(zc_hotel *const *hotels, const int64_t *versions, int32_t n) {
    zc_catalog *c = calloc(1, sizeof *c);
    if (!c) {
        return NULL;
    }
    int32_t max_dest = -1;
    for (int32_t i = 0; i < n; i++) {
        if (hotels[i]->destination_id < 0 || hotels[i]->destination_id >= ZC_MAX_DESTINATION_ID) {
            free(c);
            return NULL;
        }
        max_dest = hotels[i]->destination_id > max_dest ? hotels[i]->destination_id : max_dest;
    }
    c->size = n;
    c->destinations = max_dest + 1;
    size_t un = n ? (size_t) n : 1;
    c->hotels = malloc(un * sizeof *c->hotels);
    c->versions = malloc(un * sizeof *c->versions);
    c->dest_start = calloc((size_t) c->destinations + 1, sizeof *c->dest_start);
    c->dest_hotels = malloc(un * sizeof *c->dest_hotels);
    c->sorted_ids = malloc(un * sizeof *c->sorted_ids);
    c->sorted_index = malloc(un * sizeof *c->sorted_index);
    id_index *order = malloc(un * sizeof *order);
    if (!c->hotels || !c->versions || !c->dest_start || !c->dest_hotels || !c->sorted_ids || !c->sorted_index || !order) {
        free(order);
        c->size = 0;
        zc_catalog_free(c);
        return NULL;
    }
    for (int32_t i = 0; i < n; i++) {
        c->hotels[i] = hotels[i];
        hotels[i]->refs++;
        c->versions[i] = versions ? versions[i] : 0;
        c->dest_start[hotels[i]->destination_id + 1]++;
        order[i] = (id_index) {hotels[i]->hotel_id, i};
    }
    for (int32_t d = 0; d < c->destinations; d++) {
        int32_t count = c->dest_start[d + 1];
        c->max_per_destination = count > c->max_per_destination ? count : c->max_per_destination;
        c->dest_start[d + 1] += c->dest_start[d];
    }
    int32_t *fill = calloc((size_t) c->destinations + 1, sizeof *fill);
    if (!fill) {
        free(order);
        zc_catalog_free(c);
        return NULL;
    }
    for (int32_t i = 0; i < n; i++) {       /* catalog order inside each destination */
        int32_t d = hotels[i]->destination_id;
        c->dest_hotels[c->dest_start[d] + fill[d]++] = i;
    }
    free(fill);
    qsort(order, (size_t) n, sizeof *order, cmp_id_index);
    for (int32_t i = 0; i < n; i++) {
        c->sorted_ids[i] = order[i].id;
        c->sorted_index[i] = order[i].index;
    }
    free(order);
    return c;
}

int32_t zc_catalog_index_of(const zc_catalog *cat, int32_t hotel_id) {
    int32_t lo = 0, hi = cat->size - 1;
    while (lo <= hi) {
        int32_t mid = lo + (hi - lo) / 2;
        if (cat->sorted_ids[mid] < hotel_id) {
            lo = mid + 1;
        } else if (cat->sorted_ids[mid] > hotel_id) {
            hi = mid - 1;
        } else {
            return cat->sorted_index[mid];
        }
    }
    return -1;
}

zc_catalog *zc_catalog_with_hotel(const zc_catalog *cat, zc_hotel *snapshot, int64_t version) {
    int32_t i = zc_catalog_index_of(cat, snapshot->hotel_id);
    if (i >= 0 && cat->versions[i] >= version) {
        return (zc_catalog *) cat;               /* late or duplicated event */
    }
    int32_t n = cat->size + (i < 0 ? 1 : 0);
    zc_hotel **hs = malloc((size_t) n * sizeof *hs);
    int64_t *vs = malloc((size_t) n * sizeof *vs);
    if (!hs || !vs) {
        free(hs);
        free(vs);
        return NULL;
    }
    memcpy(hs, cat->hotels, (size_t) cat->size * sizeof *hs);
    memcpy(vs, cat->versions, (size_t) cat->size * sizeof *vs);
    int32_t at = i < 0 ? cat->size : i;
    hs[at] = snapshot;
    vs[at] = version;
    /* Java shares the destination index when the destination does not change; rebuilding it here
     * keeps ownership trivial (one catalog owns all its arrays) at O(n) per swap, like the copy. */
    zc_catalog *next = zc_catalog_new(hs, vs, n);
    free(hs);
    free(vs);
    return next;
}

void zc_catalog_free(zc_catalog *cat) {
    if (!cat) {
        return;
    }
    for (int32_t i = 0; i < cat->size; i++) {
        zc_hotel_release(cat->hotels[i]);
    }
    free(cat->hotels);
    free(cat->versions);
    free(cat->dest_start);
    free(cat->dest_hotels);
    free(cat->sorted_ids);
    free(cat->sorted_index);
    free(cat);
}

/* ------------------------------------------------------------------ publication */

void zc_ref_init(zc_ref *ref, zc_catalog *initial) {
    memset(ref, 0, sizeof *ref);
    atomic_init(&ref->current, initial);
    atomic_init(&ref->epoch, 1);                 /* 0 marks a quiescent reader */
    atomic_init(&ref->reader_count, 0);
    for (int i = 0; i < ZC_MAX_READERS; i++) {
        atomic_init(&ref->readers[i].epoch, 0);
    }
}

zc_reader *zc_ref_register(zc_ref *ref) {
    int32_t i = atomic_fetch_add(&ref->reader_count, 1);
    if (i >= ZC_MAX_READERS) {
        atomic_fetch_sub(&ref->reader_count, 1);
        return NULL;
    }
    return &ref->readers[i];
}

int zc_ref_reclaim(zc_ref *ref) {
    uint64_t oldest = UINT64_MAX;                /* smallest epoch a reader is still inside */
    int32_t n = atomic_load(&ref->reader_count);
    for (int32_t i = 0; i < n && i < ZC_MAX_READERS; i++) {
        uint64_t e = atomic_load(&ref->readers[i].epoch);
        if (e != 0 && e < oldest) {
            oldest = e;
        }
    }
    int pending = 0;
    zc_retired **link = &ref->retired;
    while (*link) {
        zc_retired *r = *link;
        if (r->epoch < oldest) {                 /* every active reader entered after it was retired */
            *link = r->next;
            zc_catalog_free(r->catalog);
            free(r);
        } else {
            link = &r->next;
            pending++;
        }
    }
    return pending;
}

void zc_ref_swap(zc_ref *ref, zc_catalog *next) {
    zc_catalog *old = atomic_exchange(&ref->current, next);
    uint64_t e = atomic_fetch_add(&ref->epoch, 1);
    if (old && old != next) {
        zc_retired *r = malloc(sizeof *r);
        if (r) {
            *r = (zc_retired) {old, e, ref->retired};
            ref->retired = r;
        }
        /* out of memory: the old catalog leaks rather than being freed under a reader */
    }
    zc_ref_reclaim(ref);
}

void zc_ref_destroy(zc_ref *ref) {
    zc_catalog *c = atomic_exchange(&ref->current, NULL);
    atomic_fetch_add(&ref->epoch, 1);
    while (zc_ref_reclaim(ref) > 0) {
        /* readers must have stopped; spin until their last section ends */
    }
    zc_catalog_free(c);
}
