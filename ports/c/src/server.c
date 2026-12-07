/*
 * Search node over HTTP/1.1 on POSIX sockets, like search-node SearchNode.java:
 *
 *   GET /v2/hotel/available?destination=2&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9
 *       [&rooms=1][&channel=0][&market=0][&bookingDate=..][&limit=50][&offset=0]
 *   GET /v2/destinations
 *
 * Threads: one event loop (kqueue or epoll) accepts connections and reads requests; a fixed pool of
 * workers searches, writes the response and re-arms the connection. Admission control as in Java:
 * a BOUNDED queue between them; when it is full the event loop answers 503 at once, without searching.
 *
 * The catalog is read through the epoch-protected atomic pointer (zc_read_begin / zc_read_end).
 * Names (hotel, plan, stars) are not in the snapshots: responses carry ids and generic codes.
 *
 *   server [golden dir] [--port 8080] [--threads 1] [--queue 128]
 */
#define _DEFAULT_SOURCE
#define _DARWIN_C_SOURCE
#include "golden.h"

#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define REQ_BUF 8192
#define JSON_BUF (4 << 20)

/* ------------------------------------------------------------------ connections */

typedef struct conn {
    int fd;
    size_t len;                 /* bytes in buf */
    size_t req_len;             /* length of the complete request at the start of buf */
    int close_after;
    char buf[REQ_BUF];
} conn;

static zc_ref ref;

/*
 * Readiness: kqueue (macOS, BSD) or epoll (Linux), one-shot. A connection is armed for reading
 * while the event loop owns it; the event disarms it, and whoever owns it next (the event loop, or
 * the worker that answered) re-arms it. O(1) per event, no hand-back queue, no wake-up pipe.
 */
static int evq;

#if defined(__APPLE__) || defined(__FreeBSD__)
#include <sys/event.h>
static void arm(conn *c, int first) {
    struct kevent ev;
    EV_SET(&ev, c->fd, EVFILT_READ, first ? EV_ADD | EV_DISPATCH : EV_ENABLE | EV_DISPATCH, 0, 0, c);
    kevent(evq, &ev, 1, NULL, 0, NULL);
}
static void arm_listener(int fd) {
    struct kevent ev;
    EV_SET(&ev, fd, EVFILT_READ, EV_ADD, 0, 0, NULL);
    kevent(evq, &ev, 1, NULL, 0, NULL);
}
static int wait_events(void **ready, int max) {
    struct kevent evs[256];
    int n = kevent(evq, NULL, 0, evs, max < 256 ? max : 256, NULL);
    for (int i = 0; i < n; i++) {
        ready[i] = evs[i].udata;
    }
    return n;
}
static int new_queue(void) {
    return kqueue();
}
#else
#include <sys/epoll.h>
static void arm(conn *c, int first) {
    struct epoll_event ev = {.events = EPOLLIN | EPOLLONESHOT, .data.ptr = c};
    epoll_ctl(evq, first ? EPOLL_CTL_ADD : EPOLL_CTL_MOD, c->fd, &ev);
}
static void arm_listener(int fd) {
    struct epoll_event ev = {.events = EPOLLIN, .data.ptr = NULL};
    epoll_ctl(evq, EPOLL_CTL_ADD, fd, &ev);
}
static int wait_events(void **ready, int max) {
    struct epoll_event evs[256];
    int n = epoll_wait(evq, evs, max < 256 ? max : 256, -1);
    for (int i = 0; i < n; i++) {
        ready[i] = evs[i].data.ptr;
    }
    return n;
}
static int new_queue(void) {
    return epoll_create1(0);
}
#endif

static void conn_close(conn *c) {
    close(c->fd);                               /* also removes it from the readiness queue */
    free(c);
}

/* bounded job queue: the admission control */
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t nonempty = PTHREAD_COND_INITIALIZER;
static conn **jobs;
static int job_cap, job_head, job_count;

static int write_all(int fd, const char *p, size_t n) {
    while (n > 0) {
        ssize_t w = write(fd, p, n);
        if (w > 0) {
            p += w;
            n -= (size_t) w;
        } else if (w < 0 && (errno == EAGAIN || errno == EINTR)) {
            struct pollfd pf = {fd, POLLOUT, 0};
            if (poll(&pf, 1, 5000) <= 0) {
                return -1;
            }
        } else {
            return -1;
        }
    }
    return 0;
}

/* ------------------------------------------------------------------ JSON writer (bounded, no allocation) */

typedef struct {
    char *buf;
    size_t len, cap;
    int comma, overflow;
} json;

static void put(json *j, const char *s, size_t n) {
    if (j->len + n > j->cap) {
        j->overflow = 1;
        return;
    }
    memcpy(j->buf + j->len, s, n);
    j->len += n;
}

#define PUTS(j, s) put((j), (s), sizeof(s) - 1)

static void sep(json *j) {
    if (j->comma) {
        PUTS(j, ",");
    }
    j->comma = 0;
}

static void name(json *j, const char *n) {
    sep(j);
    PUTS(j, "\"");
    put(j, n, strlen(n));
    PUTS(j, "\":");
}

static void begin(json *j, char c) {
    sep(j);
    put(j, &c, 1);
}

static void end(json *j, char c) {
    put(j, &c, 1);
    j->comma = 1;
}

/* digits of v, right-aligned in t[0..31); returns the first index (no snprintf on the response path) */
static int digits(char t[32], unsigned long long v) {
    int i = 32;
    do {
        t[--i] = (char) ('0' + v % 10);
        v /= 10;
    } while (v);
    return i;
}

static void num(json *j, long long v) {
    char t[32];
    sep(j);
    unsigned long long a = v < 0 ? 0ULL - (unsigned long long) v : (unsigned long long) v;
    int i = digits(t, a);
    if (v < 0) {
        t[--i] = '-';
    }
    put(j, t + i, (size_t) (32 - i));
    j->comma = 1;
}

static void str(json *j, const char *s) {     /* ASCII without quotes or backslashes */
    sep(j);
    PUTS(j, "\"");
    put(j, s, strlen(s));
    PUTS(j, "\"");
    j->comma = 1;
}

static void boolean(json *j, int v) {
    sep(j);
    if (v) {
        PUTS(j, "true");
    } else {
        PUTS(j, "false");
    }
    j->comma = 1;
}

static void money(json *j, const char *field, long long cents) {
    char t[32];
    name(j, field);
    begin(j, '{');
    name(j, "cents");
    num(j, cents);
    name(j, "amount");
    sep(j);
    unsigned long long a = cents < 0 ? 0ULL - (unsigned long long) cents : (unsigned long long) cents;
    int i = digits(t, a / 100);
    if (cents < 0) {
        t[--i] = '-';
    }
    put(j, t + i, (size_t) (32 - i));
    char frac[3] = {'.', (char) ('0' + a % 100 / 10), (char) ('0' + a % 10)};
    put(j, frac, 3);
    j->comma = 1;
    name(j, "currency");
    str(j, "EUR");
    end(j, '}');
}

/* ------------------------------------------------------------------ query (Query.java) */

typedef struct {
    int count;
    char *names[16], *values[16];
    char storage[REQ_BUF];
} query;

static int hex(int c) {
    return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
}

static void url_decode(char *s) {             /* in place, like URLDecoder ('+' is a space) */
    char *o = s;
    for (; *s; s++) {
        if (*s == '+') {
            *o++ = ' ';
        } else if (*s == '%' && hex(s[1]) >= 0 && hex(s[2]) >= 0) {
            *o++ = (char) (hex(s[1]) * 16 + hex(s[2]));
            s += 2;
        } else {
            *o++ = *s;
        }
    }
    *o = 0;
}

static void query_parse(query *q, const char *raw, size_t n) {
    q->count = 0;
    if (n >= sizeof q->storage) {
        n = sizeof q->storage - 1;
    }
    memcpy(q->storage, raw, n);
    q->storage[n] = 0;
    for (char *p = q->storage; p && *p && q->count < 16;) {
        char *amp = strchr(p, '&');
        if (amp) {
            *amp = 0;
        }
        char *eq = strchr(p, '=');
        if (eq && eq > p) {
            *eq = 0;
            url_decode(eq + 1);
            q->names[q->count] = p;
            q->values[q->count++] = eq + 1;
        }
        p = amp ? amp + 1 : NULL;
    }
}

static const char *get(const query *q, const char *n) {
    for (int i = 0; i < q->count; i++) {
        if (strcmp(q->names[i], n) == 0) {
            return q->values[i];
        }
    }
    return NULL;
}

typedef struct {
    int status;
    char message[128];
} api_error;

/* Integer.parseInt: optional sign, decimal digits, int range. */
static int parse_int(const char *s, int *out) {
    long long v = 0;
    int neg = 0, digits = 0;
    if (*s == '-' || *s == '+') {
        neg = *s++ == '-';
    }
    for (; *s; s++, digits++) {
        if (*s < '0' || *s > '9' || digits > 10) {
            return -1;
        }
        v = v * 10 + (*s - '0');
    }
    v = neg ? -v : v;
    if (!digits || v < INT32_MIN || v > INT32_MAX) {
        return -1;
    }
    *out = (int) v;
    return 0;
}

static int fail(api_error *e, int status, const char *msg) {
    e->status = status;
    snprintf(e->message, sizeof e->message, "%s", msg);
    return -1;
}

static int int_param(const query *q, const char *n, int *out, api_error *e) {
    const char *v = get(q, n);
    char m[96];
    if (!v || !*v) {
        snprintf(m, sizeof m, "%s required", n);
        return fail(e, 400, m);
    }
    return parse_int(v, out) ? fail(e, 400, "bad request") : 0;
}

static int date_param(const query *q, const char *n, int *out, api_error *e) {
    const char *v = get(q, n);
    char m[96];
    if (!v || !*v) {
        snprintf(m, sizeof m, "%s required", n);
        return fail(e, 400, m);
    }
    if (strlen(v) != 10 || v[4] != '-' || v[7] != '-') {
        snprintf(m, sizeof m, "%s must be yyyy-mm-dd", n);
        return fail(e, 400, m);
    }
    int f[3] = {0, 0, 0};
    const int at[3] = {0, 5, 8}, len[3] = {4, 2, 2};
    for (int k = 0; k < 3; k++) {
        for (int i = 0; i < len[k]; i++) {
            char c = v[at[k] + i];
            if (c < '0' || c > '9') {
                return fail(e, 400, "bad request");
            }
            f[k] = f[k] * 10 + (c - '0');
        }
    }
    if (f[1] < 1 || f[1] > 12 || f[2] < 1 || f[2] > 31) {
        snprintf(m, sizeof m, "%s is not a valid date", n);
        return fail(e, 400, m);
    }
    *out = zc_epoch_day(f[0], f[1], f[2]);
    return 0;
}

/* occupancy = adults[-childAge]* (one room) */
static int occupancy(const query *q, int *values, int *n, api_error *e) {
    const char *v = get(q, "occupancy");
    if (!v || !*v) {
        return fail(e, 400, "occupancy required");
    }
    int count = 0, acc = -1;
    for (size_t i = 0, len = strlen(v); i <= len; i++) {
        char c = i < len ? v[i] : '-';
        if (c >= '0' && c <= '9') {
            acc = (acc < 0 ? 0 : acc) * 10 + (c - '0');
            if (acc > 1000) {
                return fail(e, 400, "bad request");   /* Java wraps here; any big value is rejected later anyway */
            }
        } else if (c == '-' && acc >= 0 && count < 1 + ZC_MAX_CHILDREN) {
            values[count++] = acc;
            acc = -1;
        } else {
            return fail(e, 400, "occupancy must be adults[-childAge]*");
        }
    }
    *n = count;
    return 0;
}

/* ------------------------------------------------------------------ endpoints */

typedef struct worker {
    zc_reader *reader;
    zc_request req;
    zc_result result;
    int64_t *order;
    query q;
    json j;
    char head[512];
} worker;

static const char *BOARDS[] = {"SA", "AD", "MP", "PC"};
static const char *ROOMS[] = {"SGL", "DBL", "DBS", "TPL", "FAM", "JSU", "SUI", "QUA"};
static const char *OFFER_TYPES[] = {"EARLY_BOOKING", "LONG_STAY", "LAST_MINUTE", "FREE_NIGHTS", "OTHER"};
static const char *OFFER_EFFECTS[] = {"PERCENT", "FREE_NIGHTS", "FIXED_PER_NIGHT", "FIXED_PER_STAY", "ROOM_UPGRADE",
                                      "BOARD_UPGRADE", "POINTS"};

static int cmp_i64(const void *a, const void *b) {
    int64_t x = *(const int64_t *) a, y = *(const int64_t *) b;
    return x < y ? -1 : x > y;
}

static uint64_t mono_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t) t.tv_sec * 1000000000ULL + (uint64_t) t.tv_nsec;
}

static int today(void) {
    time_t now = time(NULL);
    struct tm tm;
    localtime_r(&now, &tm);
    return zc_epoch_day(tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday);
}

static int available(worker *w, const zc_catalog *cat, api_error *e) {
    query *q = &w->q;
    zc_request *req = &w->req;
    int destination, check_in, check_out, booking;
    if (int_param(q, "destination", &destination, e) || date_param(q, "checkin", &check_in, e)
            || date_param(q, "checkout", &check_out, e)) {
        return -1;
    }
    if (get(q, "bookingDate") && *get(q, "bookingDate")) {
        if (date_param(q, "bookingDate", &booking, e)) {
            return -1;
        }
    } else {
        booking = today();
    }
    long long nights = (long long) check_out - check_in;
    if (nights < 1 || nights > ZC_MAX_NIGHTS) {
        return fail(e, 400, "checkout must be 1..60 nights after checkin");
    }
    int occ[1 + ZC_MAX_CHILDREN], nocc;
    if (occupancy(q, occ, &nocc, e)) {
        return -1;
    }
    if (zc_request_set(req, destination, check_in, (int) nights, booking, occ[0])) {
        return fail(e, 400, "bad request");
    }
    for (int c = 1; c < nocc; c++) {
        if (zc_request_add_child(req, occ[c])) {
            return fail(e, 400, "bad request");
        }
    }
    int rooms = 1, channel = 0, market = 0, limit = 50, offset = 0;
    if ((get(q, "rooms") && int_param(q, "rooms", &rooms, e)) || (get(q, "channel") && int_param(q, "channel", &channel, e))
            || (get(q, "market") && int_param(q, "market", &market, e)) || (get(q, "limit") && int_param(q, "limit", &limit, e))
            || (get(q, "offset") && int_param(q, "offset", &offset, e))) {
        return -1;
    }
    if (zc_request_rooms(req, rooms) || zc_request_channel(req, channel, market)) {
        return fail(e, 400, "bad request");
    }
    /* model v3 buyer (optional; 0 = anonymous): client, clientGroup, agentType, saleScope, promo, loyalty */
    int buyer[6] = {0, 0, 0, 0, 0, 0};
    static const char *buyer_params[6] = {"client", "clientGroup", "agentType", "saleScope", "promo", "loyalty"};
    for (int k = 0; k < 6; k++) {
        if (get(q, buyer_params[k]) && int_param(q, buyer_params[k], &buyer[k], e)) {
            return -1;
        }
    }
    if (zc_request_buyer(req, buyer[0], buyer[1], buyer[2], buyer[3]) || zc_request_promo(req, buyer[4])
            || zc_request_loyalty(req, buyer[5])) {
        return fail(e, 400, "bad request");
    }
    limit = limit < 1 ? 1 : limit > 1000 ? 1000 : limit;
    offset = offset < 0 ? 0 : offset;

    uint64_t t0 = mono_ns();
    int32_t found = zc_search(cat, req, &w->result);
    uint64_t compute = mono_ns() - t0;
    if (found < 0) {
        return fail(e, 500, "result capacity");
    }
    zc_result *r = &w->result;
    long long min = INT64_MAX, max = INT64_MIN;
    for (int32_t i = 0; i < found; i++) {
        int64_t total = r->selling_cents[i] + r->tax_cents[i];
        min = total < min ? total : min;
        max = total > max ? total : max;
        w->order[i] = (int64_t) ((uint64_t) total << 20) | i;   /* by total, then by position (as Java) */
    }
    qsort(w->order, (size_t) found, sizeof *w->order, cmp_i64);
    int to = (long long) offset + limit < found ? offset + limit : found;   /* Java wraps here; C must not */
    json *j = &w->j;
    begin(j, '{');
    name(j, "hotels");
    begin(j, '[');
    for (int k = offset; k < to; k++) {
        int i = (int) (w->order[k] & 0xFFFFF);
        const zc_hotel *h = cat->hotels[r->hotel_index[i]];
        /* h<hotel>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<booking>.<rooms>.<channel>.<market>.<adults>[.<age>]* */
        const long long parts[11 + ZC_MAX_CHILDREN] = {r->hotel_index[i], r->plan[i], r->room[i], r->board[i],
                req->check_in, req->nights, req->booking_day, req->rooms, req->channel, req->market, req->adults,
                req->child_ages[0], req->child_ages[1], req->child_ages[2], req->child_ages[3], req->child_ages[4],
                req->child_ages[5], req->child_ages[6], req->child_ages[7]};
        static const char prefix[] = "hprb";
        char rate[256], t[32];
        size_t n = 0;
        for (int k2 = 0; k2 < 11 + req->child_count; k2++) {
            if (k2 > 0) {
                rate[n++] = '.';
            }
            if (k2 < 4) {
                rate[n++] = prefix[k2];
            }
            long long v = parts[k2];
            int d = digits(t, v < 0 ? 0ULL - (unsigned long long) v : (unsigned long long) v);
            if (v < 0) {
                t[--d] = '-';
            }
            memcpy(rate + n, t + d, (size_t) (32 - d));
            n += (size_t) (32 - d);
        }
        rate[n] = 0;
        begin(j, '{');
        name(j, "hotelId");
        num(j, r->hotel_id[i]);
        name(j, "bestDeal");
        begin(j, '{');
        name(j, "rateId");
        str(j, rate);
        name(j, "planId");
        num(j, r->plan[i]);
        name(j, "roomId");
        str(j, ROOMS[r->room[i] % 8]);
        name(j, "boardId");
        str(j, BOARDS[r->board[i] % 4]);
        money(j, "net", r->net_cents[i]);
        money(j, "selling", r->selling_cents[i]);
        money(j, "tax", r->tax_cents[i]);
        money(j, "total", r->selling_cents[i] + r->tax_cents[i]);
        name(j, "refundable");
        boolean(j, r->flags[i] & ZC_REFUNDABLE);
        name(j, "onRequest");
        boolean(j, r->flags[i] & ZC_ON_REQUEST);
        name(j, "offers");
        begin(j, '[');
        for (uint64_t m = r->offers[i]; m; m &= m - 1) {
            int o = __builtin_ctzll(m);
            begin(j, '{');
            name(j, "type");
            str(j, OFFER_TYPES[h->off_type[o]]);
            name(j, "effect");
            str(j, OFFER_EFFECTS[h->off_effect[o]]);
            name(j, "value");
            num(j, h->off_value[o]);
            end(j, '}');
        }
        end(j, ']');
        end(j, '}');
        end(j, '}');
    }
    end(j, ']');
    if (found > 0) {
        money(j, "minPrice", min);
        money(j, "maxPrice", max);
    }
    int evaluated = destination >= 0 && destination < cat->destinations
                    ? cat->dest_start[destination + 1] - cat->dest_start[destination] : 0;
    name(j, "meta");
    begin(j, '{');
    name(j, "hotelsEvaluated");
    num(j, evaluated);
    name(j, "hotelsAvailable");
    num(j, found);
    name(j, "offset");
    num(j, offset);
    name(j, "returned");
    num(j, to - offset > 0 ? to - offset : 0);
    name(j, "computeNanos");
    num(j, (long long) compute);
    end(j, '}');
    end(j, '}');
    return 0;
}

static int destinations(worker *w, const zc_catalog *cat) {
    json *j = &w->j;
    int first = INT32_MAX, last = INT32_MIN;
    for (int32_t i = 0; i < cat->size; i++) {
        first = cat->hotels[i]->first_day < first ? cat->hotels[i]->first_day : first;
        int l = cat->hotels[i]->first_day + cat->hotels[i]->days - 1;
        last = l > last ? l : last;
    }
    begin(j, '{');
    name(j, "destinations");
    begin(j, '[');
    for (int d = 0; d < cat->destinations; d++) {
        begin(j, '{');
        name(j, "id");
        num(j, d);
        name(j, "hotels");
        num(j, cat->dest_start[d + 1] - cat->dest_start[d]);
        end(j, '}');
    }
    end(j, ']');
    name(j, "firstEpochDay");
    num(j, first);
    name(j, "lastEpochDay");
    num(j, last);
    end(j, '}');
    return 0;
}

static const char CORS[] = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Authorization, Content-Type\r\n";

static int respond(int fd, char *head, size_t cap, int status, const char *extra, const char *body, size_t n, int close_after) {
    const char *reason = status == 200 ? "OK" : status == 204 ? "No Content" : status == 400 ? "Bad Request"
                         : status == 404 ? "Not Found" : status == 405 ? "Method Not Allowed"
                         : status == 503 ? "Service Unavailable" : "Internal Server Error";
    int h = snprintf(head, cap, "HTTP/1.1 %d %s\r\n%sContent-Type: application/json; charset=utf-8\r\n%s"
                     "Content-Length: %zu\r\n%s\r\n", status, reason, CORS, extra, n,
                     close_after ? "Connection: close\r\n" : "");
    return write_all(fd, head, (size_t) h) || write_all(fd, body, n);
}

static void handle(worker *w, conn *c) {
    char *p = c->buf, *line_end = memchr(p, '\r', c->req_len);
    char *sp1 = memchr(p, ' ', c->req_len);
    char *sp2 = sp1 && line_end ? memchr(sp1 + 1, ' ', (size_t) (line_end - sp1 - 1)) : NULL;
    json *j = &w->j;
    j->len = 0;
    j->comma = j->overflow = 0;
    int status = 200;
    api_error e = {0, ""};
    if (!sp1 || !sp2) {
        fail(&e, 400, "bad request");
    } else {
        size_t mlen = (size_t) (sp1 - p);
        char *target = sp1 + 1, *qm = memchr(target, '?', (size_t) (sp2 - target));
        size_t plen = (size_t) ((qm ? qm : sp2) - target);
        if (mlen == 7 && memcmp(p, "OPTIONS", 7) == 0) {
            respond(c->fd, w->head, sizeof w->head, 204, "", "", 0, c->close_after);
            return;
        }
        int is_avail = plen == 19 && memcmp(target, "/v2/hotel/available", 19) == 0;
        int is_dest = plen == 16 && memcmp(target, "/v2/destinations", 16) == 0;
        if (!is_avail && !is_dest) {
            fail(&e, 404, "not found");
        } else if (!(mlen == 3 && memcmp(p, "GET", 3) == 0)) {
            fail(&e, 405, "only GET");
        } else {
            query_parse(&w->q, qm ? qm + 1 : "", qm ? (size_t) (sp2 - qm - 1) : 0);
            const zc_catalog *cat = zc_read_begin(&ref, w->reader);
            if (is_avail) {
                available(w, cat, &e);
            } else {
                destinations(w, cat);
            }
            zc_read_end(w->reader);
        }
    }
    if (e.status || j->overflow) {
        status = e.status ? e.status : 500;
        j->len = 0;
        j->comma = j->overflow = 0;
        begin(j, '{');
        name(j, "error");
        str(j, e.status ? e.message : "response too large");
        end(j, '}');
    }
    if (respond(c->fd, w->head, sizeof w->head, status, "", j->buf, j->len, c->close_after)) {
        c->close_after = 1;
    }
}


/* ------------------------------------------------------------------ requests on a connection */

static const char OVERLOADED[] = "{\"error\":\"overloaded, retry later\"}";

/* Complete request at the start of c->buf? Sets req_len and close_after. GET only: no body. */
static int complete(conn *c) {
    char *end = NULL;
    for (size_t i = 3; i < c->len; i++) {
        if (c->buf[i] == '\n' && c->buf[i - 1] == '\r' && c->buf[i - 2] == '\n' && c->buf[i - 3] == '\r') {
            end = c->buf + i + 1;
            break;
        }
    }
    if (!end) {
        return 0;
    }
    c->req_len = (size_t) (end - c->buf);
    c->close_after = 0;
    for (char *l = memchr(c->buf, '\n', c->req_len); l && l + 1 < end; l = memchr(l + 1, '\n', (size_t) (end - l - 1))) {
        if (strncasecmp(l + 1, "connection:", 11) == 0) {
            char *v = l + 12;
            while (*v == ' ') {
                v++;
            }
            c->close_after = strncasecmp(v, "close", 5) == 0;
        }
    }
    return 1;
}

static void consume(conn *c) {                  /* drop the request just answered, keep what follows */
    memmove(c->buf, c->buf + c->req_len, c->len - c->req_len);
    c->len -= c->req_len;
    c->req_len = 0;
    c->buf[c->len] = 0;
}

/* After an answer: close, or keep serving pipelined requests, or wait for the next one. */
static void finish(worker *w, conn *c) {
    for (;;) {
        if (c->close_after) {
            conn_close(c);
            return;
        }
        consume(c);
        if (!w || !complete(c)) {
            break;
        }
        handle(w, c);                            /* pipelined: same worker, already admitted */
    }
    arm(c, 0);
}

static void *worker_main(void *arg) {
    worker *w = arg;
#ifdef __APPLE__
    pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0);   /* prefer performance cores */
#endif
    for (;;) {
        pthread_mutex_lock(&lock);
        while (job_count == 0) {
            pthread_cond_wait(&nonempty, &lock);
        }
        conn *c = jobs[job_head];
        job_head = (job_head + 1) % job_cap;
        job_count--;
        pthread_mutex_unlock(&lock);
        handle(w, c);
        finish(w, c);
    }
    return NULL;
}

/* A complete request: to a worker through the bounded queue, or shed at once with a 503. */
static void dispatch(conn *c) {
    pthread_mutex_lock(&lock);
    if (job_count < job_cap) {
        jobs[(job_head + job_count) % job_cap] = c;
        job_count++;
        pthread_cond_signal(&nonempty);
        pthread_mutex_unlock(&lock);
        return;
    }
    pthread_mutex_unlock(&lock);
    char head[512];
    if (respond(c->fd, head, sizeof head, 503, "Retry-After: 1\r\n", OVERLOADED, sizeof OVERLOADED - 1, c->close_after)) {
        c->close_after = 1;
    }
    c->len = c->req_len;                         /* a shed connection drops anything pipelined */
    finish(NULL, c);
}

/* ------------------------------------------------------------------ event loop */

int main(int argc, char **argv) {
    const char *dir = "../golden";
    int port = 8080, threads = 1, queue = 128;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--port") == 0 && i + 1 < argc) {
            port = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--threads") == 0 && i + 1 < argc) {
            threads = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--queue") == 0 && i + 1 < argc) {
            queue = atoi(argv[++i]);
        } else {
            dir = argv[i];
        }
    }
    signal(SIGPIPE, SIG_IGN);
    double t0 = now_ms();
    zc_catalog *cat = golden_load_catalog(dir, NULL);
    if (!cat || threads < 1 || threads > ZC_MAX_READERS || queue < 1) {
        return 2;
    }
    zc_ref_init(&ref, cat);
    printf("catalog: %d hotels in %d destinations, loaded in %.0f ms\n", cat->size, cat->destinations, now_ms() - t0);

    job_cap = queue;
    jobs = calloc((size_t) queue, sizeof *jobs);
    evq = new_queue();
    if (!jobs || evq < 0) {
        return 2;
    }
    for (int t = 0; t < threads; t++) {
        worker *w = calloc(1, sizeof *w);
        if (!w) {
            return 2;
        }
        w->reader = zc_ref_register(&ref);
        w->j.buf = malloc(JSON_BUF);
        w->j.cap = JSON_BUF;
        w->order = malloc((size_t) cat->max_per_destination * sizeof *w->order + 8);
        if (!w->reader || !w->j.buf || !w->order || zc_result_init(&w->result, cat->max_per_destination)) {
            return 2;
        }
        pthread_t th;
        pthread_create(&th, NULL, worker_main, w);
    }

    int ls = socket(AF_INET, SOCK_STREAM, 0), one = 1;
    setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    struct sockaddr_in addr = {0};
    addr.sin_family = AF_INET;
    addr.sin_port = htons((uint16_t) port);
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(ls, (struct sockaddr *) &addr, sizeof addr) || listen(ls, 1024)) {
        perror("bind/listen");
        return 2;
    }
    fcntl(ls, F_SETFL, O_NONBLOCK);
    arm_listener(ls);
    printf("search node listening on http://localhost:%d (%d worker threads, queue %d)\n", port, threads, queue);
    fflush(stdout);

    void *ready[256];
    for (;;) {
        int n = wait_events(ready, 256);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            perror("wait");
            return 1;
        }
        for (int i = 0; i < n; i++) {
            conn *c = ready[i];
            if (!c) {                            /* the listener */
                int cfd;
                while ((cfd = accept(ls, NULL, NULL)) >= 0) {
                    fcntl(cfd, F_SETFL, O_NONBLOCK);
                    setsockopt(cfd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
                    conn *nc = calloc(1, sizeof *nc);
                    if (!nc) {
                        close(cfd);
                        continue;
                    }
                    nc->fd = cfd;
                    arm(nc, 1);
                }
                continue;
            }
            ssize_t r = read(c->fd, c->buf + c->len, sizeof c->buf - 1 - c->len);
            if (r <= 0) {
                if (r < 0 && (errno == EAGAIN || errno == EINTR)) {
                    arm(c, 0);
                } else {
                    conn_close(c);               /* closed by the client, or an error */
                }
                continue;
            }
            c->len += (size_t) r;
            c->buf[c->len] = 0;
            if (complete(c)) {
                dispatch(c);
            } else if (c->len >= sizeof c->buf - 1) {
                conn_close(c);                   /* request headers too large */
            } else {
                arm(c, 0);
            }
        }
    }
}
