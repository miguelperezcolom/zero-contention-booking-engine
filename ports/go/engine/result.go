package engine

// Result flags.
const (
	OnRequest  = 1
	Refundable = 2
)

// Option is the cheapest option of one hotel.
type Option struct {
	HotelIndex   int32
	HotelID      int32
	Plan         int8
	Room         int8
	Board        int8
	Flags        int8
	Offers       uint64 // bit o = offer index o of the hotel
	NetCents     int64  // accommodation after offers plus packages, all rooms
	SellingCents int64  // price before taxes
	TaxCents     int64  // tourist tax, all rooms
}

func (o *Option) TotalCents() int64 { return o.SellingCents + o.TaxCents }
func (o *Option) OnRequest() bool   { return o.Flags&OnRequest != 0 }
func (o *Option) Refundable() bool  { return o.Flags&Refundable != 0 }

// Result holds the cheapest option per available hotel, in catalog order. Owned by the caller,
// reusable; capacity fixed at creation (Catalog.MaxHotelsPerDestination). An array of small
// structs instead of Java's parallel arrays: Go lays them out flat, no per-element object.
type Result struct {
	Options []Option
	Catalog *Catalog // the catalog the search ran against
	cap     int
}

func NewResult(capacity int) *Result {
	return &Result{Options: make([]Option, 0, capacity), cap: capacity}
}

func (r *Result) Len() int { return len(r.Options) }

func (r *Result) add(o Option) {
	if len(r.Options) == r.cap {
		panic("Result capacity exceeded: size it with Catalog.MaxHotelsPerDestination()")
	}
	r.Options = append(r.Options, o)
}
