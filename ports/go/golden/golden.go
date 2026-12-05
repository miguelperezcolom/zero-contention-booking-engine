// Package golden loads the golden data exported by the Java GoldenExport (ports/README.md).
package golden

import (
	"bufio"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"zcbe/engine"
)

// DefaultDir is ports/golden relative to ports/go; ZCBE_GOLDEN overrides it.
func DefaultDir() string {
	if d := os.Getenv("ZCBE_GOLDEN"); d != "" {
		return d
	}
	for _, c := range []string{"../golden", "../../golden", "../../../golden"} {
		if _, err := os.Stat(filepath.Join(c, "catalog", "index.csv")); err == nil {
			return c
		}
	}
	return "../golden"
}

func readCSV(path string) ([][]string, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	var rows [][]string
	s := bufio.NewScanner(f)
	s.Buffer(make([]byte, 1<<20), 1<<20)
	first := true
	for s.Scan() {
		if first {
			first = false
			continue
		}
		if line := s.Text(); line != "" {
			rows = append(rows, strings.Split(line, ","))
		}
	}
	return rows, s.Err()
}

func atoi(s string) int {
	v, err := strconv.Atoi(s)
	if err != nil {
		panic(fmt.Sprintf("bad integer %q", s))
	}
	return v
}

// LoadCatalog decodes catalog/index.csv and every hotel-<id>.zcbs, in catalog order.
func LoadCatalog(dir string) (*engine.Catalog, error) {
	rows, err := readCSV(filepath.Join(dir, "catalog", "index.csv"))
	if err != nil {
		return nil, err
	}
	hotels := make([]*engine.Snapshot, len(rows))
	versions := make([]int64, len(rows))
	for i, row := range rows {
		if atoi(row[0]) != i {
			return nil, fmt.Errorf("index.csv out of order at %d", i)
		}
		b, err := os.ReadFile(filepath.Join(dir, "catalog", row[3]))
		if err != nil {
			return nil, err
		}
		h, v, err := engine.DecodeSnapshot(b)
		if err != nil {
			return nil, fmt.Errorf("%s: %w", row[3], err)
		}
		if h.HotelID != atoi(row[1]) || h.DestinationID != atoi(row[2]) {
			return nil, fmt.Errorf("%s: id/destination mismatch with index.csv", row[3])
		}
		hotels[i], versions[i] = h, v
	}
	return engine.NewCatalog(hotels, versions), nil
}

// Extra is an optional extra asked for: code and quantity.
type Extra struct{ Code, Quantity int }

// Room is a room after the first of a mixed-occupancy request.
type Room struct {
	Adults    int
	ChildAges []int
}

// Request is one line of requests.csv.
type Request struct {
	ID                                               int
	Destination, CheckIn, Nights, BookingDay, Adults int
	ChildAges                                        []int
	Rooms, Channel, Market                           int
	BookingMinute                                    int // 0: midnight of BookingDay
	Client, ClientGroup, AgentType, SaleScope        int
	Promo, Loyalty                                   int
	Extras                                           []Extra
	ExtraRooms                                       []Room // when set, Rooms is the total count
}

// Fill sets an engine request from this line.
func (r *Request) Fill(q *engine.Request) error {
	if err := q.Set(r.Destination, r.CheckIn, r.Nights, r.BookingDay, r.Adults); err != nil {
		return err
	}
	for _, a := range r.ChildAges {
		if err := q.AddChild(a); err != nil {
			return err
		}
	}
	if len(r.ExtraRooms) > 0 {
		for _, room := range r.ExtraRooms {
			if err := q.AddRoom(room.Adults, room.ChildAges...); err != nil {
				return err
			}
		}
		if q.Rooms != r.Rooms {
			return fmt.Errorf("rooms %d but %d extra rooms", r.Rooms, len(r.ExtraRooms))
		}
	} else if err := q.SetRooms(r.Rooms); err != nil {
		return err
	}
	if err := q.SetChannel(r.Channel, r.Market); err != nil {
		return err
	}
	if r.BookingMinute > 0 {
		q.SetBookingTime(r.BookingMinute)
	}
	if err := q.SetBuyer(r.Client, r.ClientGroup, r.AgentType, r.SaleScope); err != nil {
		return err
	}
	if err := q.SetPromo(r.Promo, r.Loyalty); err != nil {
		return err
	}
	for _, e := range r.Extras {
		if err := q.AddExtra(e.Code, e.Quantity); err != nil {
			return err
		}
	}
	return nil
}

func joinInts(v []int, sep string) string {
	s := make([]string, len(v))
	for i, a := range v {
		s[i] = strconv.Itoa(a)
	}
	return strings.Join(s, sep)
}

// String formats the request as a requests.csv line.
func (r *Request) String() string {
	minute := r.BookingMinute
	if minute <= 0 {
		minute = r.BookingDay * engine.MinutesPerDay
	}
	extras := make([]string, len(r.Extras))
	for i, e := range r.Extras {
		extras[i] = fmt.Sprintf("%d:%d", e.Code, e.Quantity)
	}
	rooms := make([]string, len(r.ExtraRooms))
	for i, x := range r.ExtraRooms {
		rooms[i] = strconv.Itoa(x.Adults) + "/" + joinInts(x.ChildAges, ".")
	}
	return fmt.Sprintf("%d,%d,%d,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%s", r.ID, r.Destination, r.CheckIn,
		r.Nights, r.BookingDay, r.Adults, joinInts(r.ChildAges, ";"), r.Rooms, r.Channel, r.Market, minute, r.Client,
		r.ClientGroup, r.AgentType, r.SaleScope, r.Promo, r.Loyalty, strings.Join(extras, ";"), strings.Join(rooms, ";"))
}

func ints(s, sep string) []int {
	if s == "" {
		return nil
	}
	var v []int
	for _, a := range strings.Split(s, sep) {
		v = append(v, atoi(a))
	}
	return v
}

func LoadRequests(dir string) ([]Request, error) {
	rows, err := readCSV(filepath.Join(dir, "requests.csv"))
	if err != nil {
		return nil, err
	}
	out := make([]Request, len(rows))
	for i, c := range rows {
		if len(c) != 19 {
			return nil, fmt.Errorf("requests.csv line %d: %d columns, want 19", i+2, len(c))
		}
		r := Request{ID: atoi(c[0]), Destination: atoi(c[1]), CheckIn: atoi(c[2]), Nights: atoi(c[3]),
			BookingDay: atoi(c[4]), Adults: atoi(c[5]), ChildAges: ints(c[6], ";"), Rooms: atoi(c[7]),
			Channel: atoi(c[8]), Market: atoi(c[9]), BookingMinute: atoi(c[10]), Client: atoi(c[11]),
			ClientGroup: atoi(c[12]), AgentType: atoi(c[13]), SaleScope: atoi(c[14]), Promo: atoi(c[15]),
			Loyalty: atoi(c[16])}
		if c[17] != "" {
			for _, e := range strings.Split(c[17], ";") {
				kv := strings.SplitN(e, ":", 2)
				r.Extras = append(r.Extras, Extra{atoi(kv[0]), atoi(kv[1])})
			}
		}
		if c[18] != "" {
			for _, x := range strings.Split(c[18], ";") {
				a, ages, _ := strings.Cut(x, "/")
				r.ExtraRooms = append(r.ExtraRooms, Room{Adults: atoi(a), ChildAges: ints(ages, ".")})
			}
		}
		out[i] = r
	}
	return out, nil
}

// FormatOption formats option i of a result as an expected.csv line.
func FormatOption(requestID int, res *engine.Result, i int) string {
	o := &res.Options[i]
	b2i := func(b bool) int {
		if b {
			return 1
		}
		return 0
	}
	mixed := make([]string, o.MixedRooms)
	for k := range mixed {
		m := res.Mixed(i, k)
		mixed[k] = fmt.Sprintf("%d/%d/%d/%d", m.Room, m.PricedRoom, m.Board, m.Line)
	}
	return fmt.Sprintf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s", requestID, o.HotelID, o.Plan, o.Room, o.Board,
		int64(o.Offers), o.NetCents, o.SellingCents, o.TaxCents, b2i(o.OnRequest()), b2i(o.Refundable()), o.Line,
		o.PricedRoom, o.PricedBoard, strings.Join(mixed, ";"))
}

// LoadExpected returns expected.csv lines grouped by request id.
func LoadExpected(dir string, requests int) ([][]string, error) {
	f, err := os.Open(filepath.Join(dir, "expected.csv"))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	out := make([][]string, requests)
	s := bufio.NewScanner(f)
	first := true
	for s.Scan() {
		if first {
			first = false
			continue
		}
		line := s.Text()
		id := atoi(line[:strings.IndexByte(line, ',')])
		out[id] = append(out[id], line)
	}
	return out, s.Err()
}
