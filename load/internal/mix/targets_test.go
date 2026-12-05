package mix

import (
	"strings"
	"testing"
)

// Reference output of ports/go `go run ./cmd/zcbe-node -targets 1 -n 3 -host http://h` and the
// last two lines of `-targets 2 -n 12`: the request set must stay the one of the journal's HTTP runs.
func TestPathsMatchGoPortTargets(t *testing.T) {
	want := []string{
		"/v2/hotel/available?destination=1&checkin=2027-01-26&checkout=2027-01-27&occupancy=2&rooms=1&channel=0&market=0&bookingDate=2027-01-17",
		"/v2/hotel/available?destination=1&checkin=2027-11-30&checkout=2027-12-01&occupancy=2-10-9&rooms=1&channel=2&market=0&bookingDate=2027-08-09",
		"/v2/hotel/available?destination=1&checkin=2027-02-01&checkout=2027-02-02&occupancy=3&rooms=1&channel=0&market=0&bookingDate=2027-01-28",
	}
	if got := Paths(1, 3); strings.Join(got, "\n") != strings.Join(want, "\n") {
		t.Fatalf("destination 1:\n got %q\nwant %q", got, want)
	}
	got := Paths(2, 12)
	wantTail := []string{
		"/v2/hotel/available?destination=2&checkin=2027-04-27&checkout=2027-05-11&occupancy=2-6-10&rooms=1&channel=0&market=0&bookingDate=2027-04-14",
		"/v2/hotel/available?destination=2&checkin=2027-02-18&checkout=2027-03-04&occupancy=3&rooms=1&channel=2&market=1&bookingDate=2027-02-11",
	}
	if len(got) != 12 || got[10] != wantTail[0] || got[11] != wantTail[1] {
		t.Fatalf("destination 2 tail: got %q", got[10:])
	}
	if n := len(Paths(1, 5000)); n != 5000 {
		t.Fatalf("Paths(1, 5000) has %d paths", n)
	}
}

func TestReadFile(t *testing.T) {
	in := "# comment\nGET http://x/v2/hotel/available?destination=1\n\n/v2/hotel/available?destination=2\n"
	got, err := ReadFile(strings.NewReader(in))
	if err != nil || len(got) != 2 || got[0] != "http://x/v2/hotel/available?destination=1" || got[1] != "/v2/hotel/available?destination=2" {
		t.Fatalf("got %q, %v", got, err)
	}
	if _, err := ReadFile(strings.NewReader("POST http://x/\n")); err == nil {
		t.Fatal("POST accepted")
	}
	if _, err := ReadFile(strings.NewReader("\n# nothing\n")); err == nil {
		t.Fatal("empty file accepted")
	}
}
