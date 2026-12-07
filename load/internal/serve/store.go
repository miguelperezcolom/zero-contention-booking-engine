package serve

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"time"

	"zcbe-load/internal/runner"
)

// Record is a finished test as it is persisted and shared: GET /results/{id}. The id is the test's
// (16 random hex digits), so a result link is stable and cannot be guessed from another.
type Record struct {
	ID       string         `json:"id"`
	Target   string         `json:"target"`
	Origin   string         `json:"origin"`
	Proof    string         `json:"proof"` // how the target was admitted: allow-list, http, dns
	Request  TestRequest    `json:"request"`
	Created  time.Time      `json:"created"`
	Finished time.Time      `json:"finished"`
	Note     string         `json:"note"`
	Error    string         `json:"error,omitempty"`
	Result   *runner.Result `json:"result,omitempty"`
	Ticks    []runner.Tick  `json:"ticks,omitempty"` // one per second, as streamed: the live chart, replayable
}

const recordNote = "zcbe-load result: searches only (GET /v2/hotel/available), synthetic test traffic, no bookings. " +
	"Latency is measured from the intended send time (open model) and includes the network between the " +
	"generator and the target: see rtt and machine.label for where it ran from."

var idPattern = regexp.MustCompile(`^[0-9a-f]{16}$`)

// store keeps finished results as JSON files, one per test, in dir ("" = not persisted).
type store struct{ dir string }

func (s store) path(id string) string { return filepath.Join(s.dir, id+".json") }

func (s store) save(rec *Record) error {
	if s.dir == "" {
		return nil
	}
	if !idPattern.MatchString(rec.ID) {
		return errors.New("bad id")
	}
	b, err := json.MarshalIndent(rec, "", "  ")
	if err != nil {
		return err
	}
	tmp, err := os.CreateTemp(s.dir, "."+rec.ID+"-*.tmp")
	if err != nil {
		return err
	}
	_, werr := tmp.Write(append(b, '\n'))
	cerr := tmp.Close()
	if werr != nil || cerr != nil {
		os.Remove(tmp.Name())
		return errors.Join(werr, cerr)
	}
	if err := os.Chmod(tmp.Name(), 0o644); err != nil {
		os.Remove(tmp.Name())
		return err
	}
	return os.Rename(tmp.Name(), s.path(rec.ID)) // atomic: readers see the whole file or none
}

// load returns the raw JSON of a persisted result; os.ErrNotExist if there is none.
func (s store) load(id string) ([]byte, error) {
	if s.dir == "" || !idPattern.MatchString(id) {
		return nil, os.ErrNotExist
	}
	return os.ReadFile(s.path(id))
}

// Results is the result store for other packages (the gate keeps the results of a machine that is
// switched off when idle).
type Results struct{ s store }

// NewResults stores in dir, which must exist.
func NewResults(dir string) Results { return Results{store{dir}} }

func (r Results) Save(rec *Record) error         { return r.s.save(rec) }
func (r Results) Load(id string) ([]byte, error) { return r.s.load(id) }
