package mix

import (
	"bufio"
	"fmt"
	"io"
	"strconv"
	"strings"
	"time"
)

// Paths returns n request paths for one destination, exactly the vegeta targets of ports/go
// `zcbe-node -targets <dest> -n <n>` (nights 1/3/7/14 × occupancies A2/A2C2/A3, dates, lead
// times, channels, markets and rooms from the RequestMix), without the host.
func Paths(dest, n int) []string {
	per := (n + 11) / 12
	out := make([]string, 0, n)
	for _, nights := range []int{1, 3, 7, 14} {
		for occ := A2; occ <= A3; occ++ {
			for _, g := range Generate(Benchmark, dest, nights, occ, per) {
				if len(out) == n {
					return out
				}
				o := strconv.Itoa(g.Adults)
				for _, a := range g.ChildAges {
					o += "-" + strconv.Itoa(a)
				}
				out = append(out, fmt.Sprintf("/v2/hotel/available?destination=%d&checkin=%s&checkout=%s&occupancy=%s&rooms=%d&channel=%d&market=%d&bookingDate=%s",
					dest, isoDate(g.CheckIn), isoDate(g.CheckIn+g.Nights), o, g.Rooms, g.Channel, g.Market, isoDate(g.BookingDay)))
			}
		}
	}
	return out
}

func isoDate(epochDay int) string {
	return time.Unix(int64(epochDay)*86400, 0).UTC().Format("2006-01-02")
}

// ReadFile parses a request file: one request per line, either a vegeta target ("GET <url>") or a
// bare URL or path. Blank lines and lines starting with '#' are skipped. Only GET is supported.
// Absolute URLs are kept as they are; paths are joined to --target by the caller.
func ReadFile(r io.Reader) ([]string, error) {
	var out []string
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for line := 1; sc.Scan(); line++ {
		s := strings.TrimSpace(sc.Text())
		if s == "" || strings.HasPrefix(s, "#") {
			continue
		}
		f := strings.Fields(s)
		switch {
		case len(f) == 2 && f[0] == "GET":
			s = f[1]
		case len(f) == 2:
			return nil, fmt.Errorf("line %d: only GET requests are supported, got %q", line, f[0])
		case len(f) != 1:
			return nil, fmt.Errorf("line %d: expected \"GET <url>\" or a URL", line)
		}
		out = append(out, s)
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("no requests in the file")
	}
	return out, nil
}
