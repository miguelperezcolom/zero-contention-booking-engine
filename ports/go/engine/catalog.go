package engine

import (
	"sort"
	"sync/atomic"
)

// Catalog is an immutable set of hotel snapshots plus the destination index (Catalog.java).
// A search loads one *Catalog from a CatalogRef and then only walks slices: replacing a hotel
// builds a new Catalog (sharing every snapshot and, if the destination does not change, the
// index) and swaps the pointer. That is where the phase 4 event consumer (Kafka) plugs in.
type Catalog struct {
	hotels        []*Snapshot
	versions      []int64
	byDestination [][]int32
	sortedIDs     []int
	sortedIndexes []int
}

// NewCatalog indexes hotels (catalog order = slice order; results follow it).
func NewCatalog(hotels []*Snapshot, versions []int64) *Catalog {
	c := &Catalog{hotels: hotels, versions: versions}
	c.index()
	return c
}

func (c *Catalog) index() {
	maxDest := -1
	for _, h := range c.hotels {
		maxDest = max(maxDest, h.DestinationID)
	}
	c.byDestination = make([][]int32, maxDest+1)
	for i, h := range c.hotels {
		c.byDestination[h.DestinationID] = append(c.byDestination[h.DestinationID], int32(i))
	}
	order := make([]int, len(c.hotels))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(a, b int) bool { return c.hotels[order[a]].HotelID < c.hotels[order[b]].HotelID })
	c.sortedIDs = make([]int, len(order))
	c.sortedIndexes = order
	for i, o := range order {
		c.sortedIDs[i] = c.hotels[o].HotelID
	}
}

// WithHotel returns a catalog with snapshot replacing (or adding) its hotel at version; the same
// catalog if it already holds that version or a newer one (late or duplicated events are harmless).
func (c *Catalog) WithHotel(s *Snapshot, version int64) *Catalog {
	i := c.IndexOf(s.HotelID)
	if i < 0 {
		return NewCatalog(append(append([]*Snapshot(nil), c.hotels...), s), append(append([]int64(nil), c.versions...), version))
	}
	if c.versions[i] >= version {
		return c
	}
	hs := append([]*Snapshot(nil), c.hotels...)
	vs := append([]int64(nil), c.versions...)
	hs[i], vs[i] = s, version
	if c.hotels[i].DestinationID != s.DestinationID {
		return NewCatalog(hs, vs)
	}
	return &Catalog{hotels: hs, versions: vs, byDestination: c.byDestination, sortedIDs: c.sortedIDs, sortedIndexes: c.sortedIndexes}
}

// IndexOf is the catalog index of a hotel id, or -1.
func (c *Catalog) IndexOf(hotelID int) int {
	i := sort.SearchInts(c.sortedIDs, hotelID)
	if i < len(c.sortedIDs) && c.sortedIDs[i] == hotelID {
		return c.sortedIndexes[i]
	}
	return -1
}

func (c *Catalog) Size() int             { return len(c.hotels) }
func (c *Catalog) Hotel(i int) *Snapshot { return c.hotels[i] }
func (c *Catalog) Version(i int) int64   { return c.versions[i] }
func (c *Catalog) Destinations() int     { return len(c.byDestination) }
func (c *Catalog) HotelsIn(dest int) int { return len(c.hotelsOf(dest)) }

// MaxHotelsPerDestination is the Result capacity that fits any search.
func (c *Catalog) MaxHotelsPerDestination() int {
	m := 0
	for _, d := range c.byDestination {
		m = max(m, len(d))
	}
	return m
}

func (c *Catalog) hotelsOf(dest int) []int32 {
	if dest >= 0 && dest < len(c.byDestination) {
		return c.byDestination[dest]
	}
	return nil
}

// CatalogRef is the one mutable cell: an atomic pointer to the current immutable Catalog.
// Searches Load it once; a single writer (the event consumer) Stores a new one. No locks.
type CatalogRef struct {
	p atomic.Pointer[Catalog]
}

func NewCatalogRef(c *Catalog) *CatalogRef {
	r := &CatalogRef{}
	r.p.Store(c)
	return r
}

func (r *CatalogRef) Load() *Catalog   { return r.p.Load() }
func (r *CatalogRef) Store(c *Catalog) { r.p.Store(c) }
