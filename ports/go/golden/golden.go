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

// Request is one line of requests.csv.
type Request struct {
	ID                                               int
	Destination, CheckIn, Nights, BookingDay, Adults int
	ChildAges                                        []int
	Rooms, Channel, Market                           int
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
	if err := q.SetRooms(r.Rooms); err != nil {
		return err
	}
	return q.SetChannel(r.Channel, r.Market)
}

// String formats the request as a requests.csv line.
func (r *Request) String() string {
	ages := make([]string, len(r.ChildAges))
	for i, a := range r.ChildAges {
		ages[i] = strconv.Itoa(a)
	}
	return fmt.Sprintf("%d,%d,%d,%d,%d,%d,%s,%d,%d,%d", r.ID, r.Destination, r.CheckIn, r.Nights, r.BookingDay,
		r.Adults, strings.Join(ages, ";"), r.Rooms, r.Channel, r.Market)
}

func LoadRequests(dir string) ([]Request, error) {
	rows, err := readCSV(filepath.Join(dir, "requests.csv"))
	if err != nil {
		return nil, err
	}
	out := make([]Request, len(rows))
	for i, c := range rows {
		r := Request{ID: atoi(c[0]), Destination: atoi(c[1]), CheckIn: atoi(c[2]), Nights: atoi(c[3]),
			BookingDay: atoi(c[4]), Adults: atoi(c[5]), Rooms: atoi(c[7]), Channel: atoi(c[8]), Market: atoi(c[9])}
		if c[6] != "" {
			for _, a := range strings.Split(c[6], ";") {
				r.ChildAges = append(r.ChildAges, atoi(a))
			}
		}
		out[i] = r
	}
	return out, nil
}

// FormatOption formats one result as an expected.csv line.
func FormatOption(requestID int, o *engine.Option) string {
	b2i := func(b bool) int {
		if b {
			return 1
		}
		return 0
	}
	return fmt.Sprintf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d", requestID, o.HotelID, o.Plan, o.Room, o.Board,
		int64(o.Offers), o.NetCents, o.SellingCents, o.TaxCents, b2i(o.OnRequest()), b2i(o.Refundable()))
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
