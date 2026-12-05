package runner

import (
	"fmt"
	"io"
	"strings"
	"time"
)

// Result of a run, written as JSON.
type Result struct {
	Tool               string    `json:"tool"`
	Machine            Machine   `json:"machine"`
	Target             string    `json:"target"`
	RequestSet         string    `json:"request_set"`
	Requests           int       `json:"requests"`
	Start              time.Time `json:"start"`
	DurationS          float64   `json:"duration_s"`
	StepS              float64   `json:"step_s"`
	TimeoutMs          float64   `json:"timeout_ms"`
	Criteria           Criteria  `json:"criteria"`
	RTT                RTT       `json:"rtt"`
	Node               *Node     `json:"node,omitempty"` // from its CPU endpoint, if it has one
	Steps              []Step    `json:"steps"`
	MaxSustainedRate   int       `json:"max_sustained_rate"`   // highest offered rate that did not saturate
	MaxSustainedServed float64   `json:"max_sustained_served"` // its served (2xx) rate
	SaturatedAt        int       `json:"saturated_at,omitempty"`
	StopReason         string    `json:"stop_reason"`
}

// Machine the generator ran on: the result says where the numbers come from.
type Machine struct {
	Hostname string `json:"hostname"`
	OS       string `json:"os"`
	Arch     string `json:"arch"`
	CPUs     int    `json:"cpus"`
	Go       string `json:"go"`
	Label    string `json:"label,omitempty"`
}

// RTT baseline: sequential requests before the ladder, reported apart from it.
type RTT struct {
	URL      string  `json:"url"`
	Fallback bool    `json:"fallback,omitempty"` // the light endpoint failed; a search was used
	Samples  int     `json:"samples"`
	MinMs    float64 `json:"min_ms"`
	MedianMs float64 `json:"median_ms"`
	MaxMs    float64 `json:"max_ms"`
	Error    string  `json:"error,omitempty"`
}

// Latency summary in milliseconds, measured from the intended start of each request.
type Latency struct {
	Count int64   `json:"count"`
	P50   float64 `json:"p50_ms"`
	P90   float64 `json:"p90_ms"`
	P99   float64 `json:"p99_ms"`
	P999  float64 `json:"p999_ms"`
	Max   float64 `json:"max_ms"`
	Mean  float64 `json:"mean_ms"`
}

// Step of the ladder: one offered rate held for the step duration.
type Step struct {
	Index            int              `json:"index"`
	Offered          int              `json:"offered_rate"`
	DurationS        float64          `json:"duration_s"`
	Sent             int64            `json:"sent"`
	SentRate         float64          `json:"sent_rate"`   // generator health: should equal offered
	ServedRate       float64          `json:"served_rate"` // 2xx per second ("achieved")
	OK               int64            `json:"ok_2xx"`
	S503             int64            `json:"status_503"`
	OtherStatus      int64            `json:"status_other"`
	Timeouts         int64            `json:"timeouts"`
	Errors           int64            `json:"errors"` // connection errors and the like
	ErrorSample      string           `json:"error_sample,omitempty"`
	ErrorsPct        float64          `json:"errors_pct"` // everything but 2xx
	Status           map[string]int64 `json:"status"`
	BytesPerResponse int64            `json:"bytes_per_response"`
	Latency          Latency          `json:"latency"`    // all requests (as vegeta)
	OKLatency        Latency          `json:"ok_latency"` // 2xx only
	SendLagP99Ms     float64          `json:"send_lag_p99_ms"`
	SendLagMaxMs     float64          `json:"send_lag_max_ms"`
	// node CPU over the step (its CPU endpoint read at the step's start and end, stragglers included):
	// CPU-seconds used, cores busy on average, and 2xx answers per CPU-second of the node's process
	NodeCPUSeconds  float64 `json:"node_cpu_s,omitempty"`
	NodeCores       float64 `json:"node_cores,omitempty"`
	ReqPerCPUSecond float64 `json:"req_per_cpu_s,omitempty"`
	Saturated       bool    `json:"saturated"`
	Reason          string  `json:"reason,omitempty"`
}

// Tick is the per-second line of --live and of the hosted mode's event stream.
type Tick struct {
	Type      string  `json:"type"`
	T         int     `json:"t"`    // seconds since the ladder started
	Step      int     `json:"step"` // ladder step index
	Offered   int     `json:"offered_rate"`
	Responses int64   `json:"responses"` // completed in this second (any outcome)
	OK        int64   `json:"ok_2xx"`
	S503      int64   `json:"status_503"`
	Other     int64   `json:"other"`
	Timeouts  int64   `json:"timeouts"`
	P50Ms     float64 `json:"p50_ms"`
	P99Ms     float64 `json:"p99_ms"`
	ErrorsPct float64 `json:"errors_pct"`
}

// Criteria decide when a step is saturated (the ladder stops there).
type Criteria struct {
	MinAchieved  float64 `json:"min_achieved"`   // served/offered below this: saturated (0.95)
	MaxErrorsPct float64 `json:"max_errors_pct"` // non-2xx above this %: saturated
	MaxP99Ms     float64 `json:"max_p99_ms,omitempty"`
}

// Saturated applies the criteria to a step and says why.
func (c Criteria) Saturated(s Step) (bool, string) {
	var why []string
	if s.ServedRate < c.MinAchieved*float64(s.Offered) {
		why = append(why, fmt.Sprintf("served %.0f/s < %.0f %% of offered %d/s", s.ServedRate, 100*c.MinAchieved, s.Offered))
	}
	if s.ErrorsPct > c.MaxErrorsPct {
		why = append(why, fmt.Sprintf("errors %.2f %% > %.2f %%", s.ErrorsPct, c.MaxErrorsPct))
	}
	if c.MaxP99Ms > 0 && s.Latency.P99 > c.MaxP99Ms {
		why = append(why, fmt.Sprintf("p99 %.2f ms > %.2f ms", s.Latency.P99, c.MaxP99Ms))
	}
	return len(why) > 0, strings.Join(why, "; ")
}

// Markdown writes the result as a short report with one table row per step.
func (r *Result) Markdown(w io.Writer) {
	fmt.Fprintf(w, "zcbe-load → %s (%s, %d requests)\n", r.Target, r.RequestSet, r.Requests)
	from := fmt.Sprintf("%s %s/%s, %d CPUs", r.Machine.Hostname, r.Machine.OS, r.Machine.Arch, r.Machine.CPUs)
	if r.Machine.Label != "" {
		from = r.Machine.Label + " (" + from + ")"
	}
	fmt.Fprintf(w, "from %s, %s, %g s per step\n", from, r.Start.Format(time.RFC3339), r.StepS)
	if r.RTT.Error != "" {
		fmt.Fprintf(w, "RTT: error %s\n\n", r.RTT.Error)
	} else {
		what := r.RTT.URL
		if r.RTT.Fallback || len(what) > 60 {
			what = "one search, no light endpoint"
		}
		fmt.Fprintf(w, "RTT (%d sequential requests, %s): min %.3f / median %.3f / max %.3f ms\n\n",
			r.RTT.Samples, what, r.RTT.MinMs, r.RTT.MedianMs, r.RTT.MaxMs)
	}
	cpu := r.Node != nil
	if cpu {
		fmt.Fprintf(w, "node: %s, %d CPUs, %s (CPU endpoint %s)\n\n", r.Node.Engine, r.Node.CPUs, r.Node.Model, r.Node.URL)
		fmt.Fprintln(w, "| offered/s | sent/s | served/s | 2xx | 503 | other | timeouts | p50 ms | p90 ms | p99 ms | p99.9 ms | max ms | KB/resp | node cores | req/CPU-s | |")
		fmt.Fprintln(w, "|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
	} else {
		fmt.Fprintln(w, "| offered/s | sent/s | served/s | 2xx | 503 | other | timeouts | p50 ms | p90 ms | p99 ms | p99.9 ms | max ms | KB/resp | |")
		fmt.Fprintln(w, "|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
	}
	for _, s := range r.Steps {
		n := float64(s.OK + s.S503 + s.OtherStatus + s.Timeouts + s.Errors)
		pct := func(v int64) string {
			if n == 0 {
				return "–"
			}
			return fmt.Sprintf("%.1f %%", 100*float64(v)/n)
		}
		mark := ""
		if s.Saturated {
			mark = "saturated"
		}
		cols := ""
		if cpu {
			cols = "– | – | "
			if s.NodeCPUSeconds > 0 {
				cols = fmt.Sprintf("%.2f | %.0f | ", s.NodeCores, s.ReqPerCPUSecond)
			}
		}
		fmt.Fprintf(w, "| %d | %.0f | %.0f | %s | %s | %s | %d | %.2f | %.2f | %.2f | %.2f | %.2f | %.1f | %s%s |\n",
			s.Offered, s.SentRate, s.ServedRate, pct(s.OK), pct(s.S503), pct(s.OtherStatus+s.Errors), s.Timeouts,
			s.Latency.P50, s.Latency.P90, s.Latency.P99, s.Latency.P999, s.Latency.Max, float64(s.BytesPerResponse)/1024, cols, mark)
	}
	fmt.Fprintf(w, "\nmax sustained: %d req/s offered (%.0f served/s); stop: %s\n", r.MaxSustainedRate, r.MaxSustainedServed, r.StopReason)
	for _, s := range r.Steps {
		if s.SentRate < 0.95*float64(s.Offered) || s.SendLagP99Ms > 10 {
			fmt.Fprintf(w, "warning: at %d/s the generator lagged (sent %.0f/s, send lag p99 %.2f ms): the client may be the bottleneck\n",
				s.Offered, s.SentRate, s.SendLagP99Ms)
		}
		if s.ErrorSample != "" {
			fmt.Fprintf(w, "errors at %d/s, e.g.: %s\n", s.Offered, s.ErrorSample)
		}
	}
}
