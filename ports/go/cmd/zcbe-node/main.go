// Command zcbe-node serves GET /v2/hotel/available like search-node (SearchNode.java): same query
// parameters, every hotel evaluated, a page of the cheapest (limit/offset), bounded admission
// queue answering 503 when full. The catalog is loaded from ZCBS snapshots (ports/golden) into an
// atomic.Pointer, so a phase 4 event consumer can swap it without locks on the search path.
//
//	go run ./cmd/zcbe-node [-port 8080] [-procs 1] [-workers 1] [-queue 128]
//	go run ./cmd/zcbe-node -targets 1 -n 5000 > d100.txt   # vegeta targets for destination 1
package main

import (
	"flag"
	"fmt"
	"log"
	"math"
	"net/http"
	"net/url"
	"os"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"time"

	"zcbe/engine"
	"zcbe/golden"
	"zcbe/mix"
)

// worker is the per-request reusable state: request, result, sort buffer, JSON buffer.
type worker struct {
	req   engine.Request
	res   *engine.Result
	order []int64
	json  []byte
}

type node struct {
	catalog   *engine.CatalogRef
	engine    *engine.Engine
	admission chan struct{} // capacity workers + queue: a full channel means overloaded
	workers   chan *worker  // idle workers; waiting on it is the bounded queue
}

func main() {
	dir := flag.String("golden", golden.DefaultDir(), "golden data directory (ZCBS snapshots)")
	port := flag.Int("port", 8080, "port")
	procs := flag.Int("procs", 1, "GOMAXPROCS")
	nworkers := flag.Int("workers", 1, "concurrent searches (Java: worker threads)")
	queue := flag.Int("queue", 128, "requests waiting for a worker before 503")
	targets := flag.Int("targets", -1, "print vegeta targets for this destination and exit")
	n := flag.Int("n", 5000, "number of targets")
	host := flag.String("host", "http://localhost:8080", "base URL of the targets")
	flag.Parse()

	if *targets >= 0 {
		printTargets(*host, *targets, *n)
		return
	}
	runtime.GOMAXPROCS(*procs)
	t0 := time.Now()
	cat, err := golden.LoadCatalog(*dir)
	if err != nil {
		log.Fatal(err)
	}
	nd := &node{
		catalog:   engine.NewCatalogRef(cat),
		admission: make(chan struct{}, *nworkers+*queue),
		workers:   make(chan *worker, *nworkers),
	}
	nd.engine = engine.NewEngine(nd.catalog)
	capacity := cat.MaxHotelsPerDestination()
	for i := 0; i < *nworkers; i++ {
		nd.workers <- &worker{res: engine.NewResult(capacity), order: make([]int64, capacity), json: make([]byte, 0, 64<<10)}
	}
	fmt.Printf("catalog: %d hotels in %d destinations, loaded in %d ms\n", cat.Size(), cat.Destinations(), time.Since(t0).Milliseconds())
	http.HandleFunc("/v2/hotel/available", nd.available)
	fmt.Printf("search node listening on http://localhost:%d (GOMAXPROCS %d, %d workers, queue %d)\n", *port, *procs, *nworkers, *queue)
	log.Fatal(http.ListenAndServe(":"+strconv.Itoa(*port), nil))
}

var overloaded = []byte(`{"error":"overloaded, retry later"}`)

type apiError struct {
	status int
	msg    string
}

func (e *apiError) Error() string { return e.msg }

func bad(msg string) error { return &apiError{400, msg} }

func (nd *node) available(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Access-Control-Allow-Origin", "*")
	h.Set("Access-Control-Allow-Headers", "Authorization, Content-Type")
	h.Set("Content-Type", "application/json; charset=utf-8")
	select {
	case nd.admission <- struct{}{}:
	default: // queue full: shed load at once, without searching
		h.Set("Retry-After", "1")
		w.WriteHeader(http.StatusServiceUnavailable)
		w.Write(overloaded)
		return
	}
	defer func() { <-nd.admission }()
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	wk := <-nd.workers
	defer func() { nd.workers <- wk }()
	status := http.StatusOK
	var err error
	if r.Method != http.MethodGet {
		err = &apiError{405, "only GET"}
	} else {
		err = nd.search(wk, r.URL.RawQuery)
	}
	if err != nil {
		status = http.StatusBadRequest
		if e, ok := err.(*apiError); ok {
			status = e.status
		}
		wk.json = append(append(append(wk.json[:0], `{"error":`...), strconv.Quote(err.Error())...), '}')
	}
	h.Set("Content-Length", strconv.Itoa(len(wk.json)))
	w.WriteHeader(status)
	w.Write(wk.json)
}

func (nd *node) search(wk *worker, raw string) error {
	var q query
	q.parse(raw)
	dest, err := q.int("destination")
	if err != nil {
		return err
	}
	checkIn, err := q.date("checkin")
	if err != nil {
		return err
	}
	checkOut, err := q.date("checkout")
	if err != nil {
		return err
	}
	bookingDay := int(time.Now().Unix() / 86400)
	if q.has("bookingDate") {
		if bookingDay, err = q.date("bookingDate"); err != nil {
			return err
		}
	}
	nights := checkOut - checkIn
	if nights < 1 || nights > engine.MaxNights {
		return bad(fmt.Sprintf("checkout must be 1..%d nights after checkin", engine.MaxNights))
	}
	occ, ok := q.get("occupancy")
	if !ok || occ == "" {
		return bad("occupancy required")
	}
	parts := strings.Split(occ, "-")
	if len(parts) > 1+engine.MaxChildren {
		return bad("occupancy must be adults[-childAge]*")
	}
	ages := make([]int, len(parts))
	for i, p := range parts {
		if ages[i], err = strconv.Atoi(p); err != nil || ages[i] < 0 {
			return bad("occupancy must be adults[-childAge]*")
		}
	}
	req := &wk.req
	if err := req.Set(dest, checkIn, nights, bookingDay, ages[0]); err != nil {
		return bad(err.Error())
	}
	for _, a := range ages[1:] {
		if err := req.AddChild(a); err != nil {
			return bad(err.Error())
		}
	}
	rooms, channel, market := q.intOr("rooms", 1), q.intOr("channel", 0), q.intOr("market", 0)
	if err := req.SetRooms(rooms); err != nil {
		return bad(err.Error())
	}
	if err := req.SetChannel(channel, market); err != nil {
		return bad(err.Error())
	}
	if err := req.SetBuyer(q.intOr("client", 0), q.intOr("clientGroup", 0), q.intOr("agentType", 0),
		q.intOr("saleScope", 0)); err != nil {
		return bad(err.Error())
	}
	if err := req.SetPromo(q.intOr("promo", 0), q.intOr("loyalty", 0)); err != nil {
		return bad(err.Error())
	}
	limit := max(1, min(1000, q.intOr("limit", 50)))
	offset := max(0, q.intOr("offset", 0))

	t0 := time.Now()
	found := nd.engine.Search(req, wk.res)
	computeNanos := time.Since(t0).Nanoseconds()

	res := wk.res
	cat := res.Catalog // the catalog the search ran against
	order := wk.order[:found]
	minP, maxP := int64(math.MaxInt64), int64(math.MinInt64)
	for i := range order {
		total := res.Options[i].TotalCents()
		minP, maxP = min(minP, total), max(maxP, total)
		order[i] = total<<20 | int64(i) // by total, then by position
	}
	slices.Sort(order)
	to := min(found, offset+limit)

	j := append(wk.json[:0], `{"hotels":[`...)
	for k := offset; k < to; k++ {
		if k > offset {
			j = append(j, ',')
		}
		o := &res.Options[order[k]&0xFFFFF]
		h := cat.Hotel(int(o.HotelIndex))
		j = append(j, `{"hotelId":`...)
		j = strconv.AppendInt(j, int64(o.HotelID), 10)
		j = append(j, `,"bestDeal":{"rateId":"h`...)
		j = strconv.AppendInt(j, int64(o.HotelIndex), 10)
		j = appendField(j, ".p", int64(o.Plan))
		j = appendField(j, ".r", int64(o.Room))
		j = appendField(j, ".b", int64(o.Board))
		for _, v := range []int{req.CheckIn, req.Nights, req.BookingDay, req.Rooms, req.Channel, req.Market, req.Adults} {
			j = appendField(j, ".", int64(v))
		}
		for _, a := range req.ChildAges[:req.ChildCount] {
			j = appendField(j, ".", int64(a))
		}
		j = appendField(j, `","planId":`, int64(o.Plan))
		j = appendField(j, `,"roomId":`, int64(o.Room))
		j = appendField(j, `,"boardId":`, int64(o.Board))
		j = money(j, "net", o.NetCents, h.Currency)
		j = money(j, "selling", o.SellingCents, h.Currency)
		j = money(j, "tax", o.TaxCents, h.Currency)
		j = money(j, "total", o.TotalCents(), h.Currency)
		j = strconv.AppendBool(append(j, `,"refundable":`...), o.Refundable())
		j = strconv.AppendBool(append(j, `,"onRequest":`...), o.OnRequest())
		j = append(j, `,"offers":[`...)
		for m, first := o.Offers, true; m != 0; m &= m - 1 {
			if !first {
				j = append(j, ',')
			}
			first = false
			off := 0
			for m>>uint(off)&1 == 0 {
				off++
			}
			j = append(append(append(j, `{"type":"`...), h.OfferType(off)...), `","effect":"`...)
			j = append(append(j, h.OfferEffect(off)...), `","value":`...)
			j = append(strconv.AppendInt(j, int64(h.OfferValue(off)), 10), '}')
		}
		j = append(j, "]}}"...)
	}
	j = append(j, ']')
	if found > 0 {
		cur := cat.Hotel(int(res.Options[0].HotelIndex)).Currency
		j = money(j, "minPrice", minP, cur)
		j = money(j, "maxPrice", maxP, cur)
	}
	j = appendField(j, `,"meta":{"hotelsEvaluated":`, int64(cat.HotelsIn(dest)))
	j = appendField(j, `,"hotelsAvailable":`, int64(found))
	j = appendField(j, `,"offset":`, int64(offset))
	j = appendField(j, `,"returned":`, int64(max(0, to-offset)))
	j = appendField(j, `,"computeNanos":`, computeNanos)
	wk.json = append(j, "}}"...)
	return nil
}

func appendField(j []byte, prefix string, v int64) []byte {
	return strconv.AppendInt(append(j, prefix...), v, 10)
}

// money writes ,"name":{"cents":c,"amount":"12.34"-style decimal,"currency":"EUR"}; never floats.
func money(j []byte, name string, cents int64, currency string) []byte {
	j = append(append(append(j, `,"`...), name...), `":{"cents":`...)
	j = strconv.AppendInt(j, cents, 10)
	j = append(j, `,"amount":`...)
	if cents < 0 {
		j = append(j, '-')
		cents = -cents
	}
	j = strconv.AppendInt(j, cents/100, 10)
	j = append(j, '.', byte('0'+cents%100/10), byte('0'+cents%10))
	return append(append(append(j, `,"currency":"`...), currency...), `"}`...)
}

// query is a tiny query-string parser (no map).
type query struct {
	names, values [16]string
	n             int
}

func (q *query) parse(raw string) {
	for raw != "" && q.n < len(q.names) {
		var kv string
		kv, raw, _ = strings.Cut(raw, "&")
		k, v, ok := strings.Cut(kv, "=")
		if !ok || k == "" {
			continue
		}
		if strings.ContainsAny(v, "%+") {
			if u, err := url.QueryUnescape(v); err == nil {
				v = u
			}
		}
		q.names[q.n], q.values[q.n] = k, v
		q.n++
	}
}

func (q *query) get(name string) (string, bool) {
	for i := 0; i < q.n; i++ {
		if q.names[i] == name {
			return q.values[i], true
		}
	}
	return "", false
}

func (q *query) has(name string) bool { _, ok := q.get(name); return ok }

func (q *query) int(name string) (int, error) {
	v, ok := q.get(name)
	if !ok || v == "" {
		return 0, bad(name + " required")
	}
	i, err := strconv.Atoi(v)
	if err != nil {
		return 0, bad(name + " must be an integer")
	}
	return i, nil
}

func (q *query) intOr(name string, def int) int {
	if v, ok := q.get(name); ok {
		if i, err := strconv.Atoi(v); err == nil {
			return i
		}
		return -1 << 31 // rejected by the request setters
	}
	return def
}

// date parses yyyy-mm-dd as an epoch day.
func (q *query) date(name string) (int, error) {
	v, ok := q.get(name)
	if !ok || v == "" {
		return 0, bad(name + " required")
	}
	t, err := time.Parse("2006-01-02", v)
	if err != nil {
		return 0, bad(name + " must be yyyy-mm-dd")
	}
	return int(t.Unix() / 86400), nil
}

func isoDate(epochDay int) string {
	return time.Unix(int64(epochDay)*86400, 0).UTC().Format("2006-01-02")
}

// printTargets writes vegeta targets: n varied requests (nights 1/3/7/14, occupancies A2/A2C2/A3,
// dates, lead times, channels, markets and rooms from the RequestMix) for one destination.
func printTargets(host string, dest, n int) {
	per := (n + 11) / 12
	count := 0
	for _, nights := range []int{1, 3, 7, 14} {
		for occ := mix.A2; occ <= mix.A3; occ++ {
			for _, g := range mix.Generate(mix.Benchmark, dest, nights, occ, per) {
				if count == n {
					return
				}
				o := strconv.Itoa(g.Adults)
				for _, a := range g.ChildAges {
					o += "-" + strconv.Itoa(a)
				}
				fmt.Fprintf(os.Stdout, "GET %s/v2/hotel/available?destination=%d&checkin=%s&checkout=%s&occupancy=%s&rooms=%d&channel=%d&market=%d&bookingDate=%s\n",
					host, dest, isoDate(g.CheckIn), isoDate(g.CheckIn+g.Nights), o, g.Rooms, g.Channel, g.Market, isoDate(g.BookingDay))
				count++
			}
		}
	}
}
