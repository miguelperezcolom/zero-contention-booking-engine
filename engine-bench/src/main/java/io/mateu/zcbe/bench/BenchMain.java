package io.mateu.zcbe.bench;

import io.mateu.zcbe.datagen.MachineInfo;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;
import org.openjdk.jmh.util.Statistics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs the phase 3 benchmark suite through the JMH API and writes Markdown tables (plus raw JMH
 * JSON) for the README.
 * <pre>
 *   java -jar engine-bench/target/benchmarks.jar [quick|full] [latency] [throughput] [page] [gc] [scaling]
 * </pre>
 * Without section names every section runs. Results go to {@code docs/results/phase3-<profile>.md}
 * ({@code -Dzcbe.out=dir} to change the directory).
 */
public final class BenchMain {

    /** Heap of the forked JVMs: {@code -Dzcbe.heap=1g} on small boxes (the benchmark catalog needs ~180 MB). */
    static final String HEAP = System.getProperty("zcbe.heap", "4g");
    static final String[] JVM_ARGS = {"-Xms" + HEAP, "-Xmx" + HEAP, "-XX:+AlwaysPreTouch"};
    /** Thread counts of the scaling section: {@code -Dzcbe.threads=1,2} on a 2-vCPU server. */
    static final int[] THREADS = java.util.Arrays.stream(System.getProperty("zcbe.threads", "1,2,4,8,10").split(","))
            .mapToInt(s -> Integer.parseInt(s.trim())).toArray();
    /** Machine label in result file names, e.g. {@code -Dzcbe.label=pi5}: phase3-full-pi5.md. */
    static final String LABEL = System.getProperty("zcbe.label", "local");
    /** Parameter overrides for smoke runs, e.g. {@code -Dzcbe.hotels=100}. */
    static final String ONLY_HOTELS = System.getProperty("zcbe.hotels");

    private final boolean full;
    /** Reduced matrix with what the article needs (default profile on remote/small machines). */
    private final boolean article;
    private final Path outDir;
    private final StringBuilder md = new StringBuilder();

    private BenchMain(boolean full, boolean article, Path outDir) {
        this.full = full;
        this.article = article;
        this.outDir = outDir;
    }

    public static void main(String[] args) throws Exception {
        boolean full = false;
        boolean article = false;
        Set<String> sections = new LinkedHashSet<>();
        for (String a : args) {
            if (a.equals("full")) {
                full = true;
            } else if (a.equals("article")) {
                full = true;
                article = true;
            } else if (a.equals("quick")) {
                full = false;
            } else {
                sections.add(a);
            }
        }
        if (sections.isEmpty()) {
            sections.addAll(article ? List.of("latency", "page", "gc", "scaling")
                    : List.of("latency", "throughput", "page", "gc", "scaling"));
        }
        Path out = Path.of(System.getProperty("zcbe.out", "docs/results"));
        Files.createDirectories(out.resolve("phase3"));
        new BenchMain(full, article, out).run(sections);
    }

    private void run(Set<String> sections) throws RunnerException, IOException {
        String profile = (article ? "article" : full ? "full" : "quick") + "-" + LABEL;
        md.append("# Phase 3 benchmarks (").append(profile).append(")\n\n")
                .append("Run at ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("\n\n")
                .append("```\n").append(MachineInfo.describe()).append("\n```\n\n")
                .append("Forked JVM flags: `").append(String.join(" ", JVM_ARGS)).append("` (default GC)  \n")
                .append(full ? "Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.\n\n"
                        : "Profile quick: 1 fork, warm-up 2 x 1 s, measurement 2 x 1 s.\n\n");
        for (String s : sections) {
            if (s.equals("latency")) {
                latency();
            } else if (s.equals("throughput")) {
                throughput();
            } else if (s.equals("page")) {
                page();
            } else if (s.equals("gc")) {
                gc();
            } else if (s.equals("scaling")) {
                scaling();
            } else if (s.equals("updates")) {
                updates();
            } else {
                throw new IllegalArgumentException("unknown section " + s);
            }
            Files.writeString(outDir.resolve("phase3-" + profile + ".md"), md);   // keep partial results
        }
        System.out.println(md);
    }

    // ------------------------------------------------------------------ sections

    private void latency() throws RunnerException {
        Collection<RunResult> results;
        if (article) {
            results = new ArrayList<>(run("latency", restrictHotels(base(), "10", "100", "1000")
                    .include("\\.SearchBenchmark\\.search$").param("occupancy", "A2")
                    .mode(Mode.SampleTime).timeUnit(TimeUnit.MICROSECONDS)));
            if (ONLY_HOTELS == null || List.of(ONLY_HOTELS.split(",")).contains("100")) {
                results.addAll(run("latency-occupancy", base().param("hotels", "100").param("nights", "7")
                        .include("\\.SearchBenchmark\\.search$").param("occupancy", "A2C2", "A3")
                        .mode(Mode.SampleTime).timeUnit(TimeUnit.MICROSECONDS)));
            }
        } else {
            results = run("latency", restrictHotels(base())
                    .include("\\.SearchBenchmark\\.search$")
                    .mode(Mode.SampleTime).timeUnit(TimeUnit.MICROSECONDS));
        }
        md.append("## Latency per search, 1 thread (SampleTime)\n\n")
                .append("One search = every hotel of the destination evaluated; cheapest option per hotel.\n\n")
                .append("| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |\n")
                .append("|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|\n");
        for (RunResult r : results) {
            Statistics st = r.getPrimaryResult().getStatistics();
            int hotels = intParam(r, "hotels");
            double mean = st.getMean();
            md.append(String.format(Locale.ROOT, "| %d | %s | %s | %.2f | %.2f | %.2f | %.2f | %.2f | %.1f | %,.0f |%n",
                    hotels, r.getParams().getParam("nights"), r.getParams().getParam("occupancy"),
                    mean, st.getPercentile(50), st.getPercentile(99), st.getPercentile(99.9), st.getPercentile(99.99),
                    mean * 1000 / hotels, 1_000_000 / mean));
        }
        md.append('\n');
    }

    private void throughput() throws RunnerException {
        Collection<RunResult> results = run("throughput", restrictHotels(base())
                .include("\\.SearchBenchmark\\.search$")
                .mode(Mode.Throughput).timeUnit(TimeUnit.SECONDS));
        md.append("## Throughput, 1 thread = 1 core\n\n")
                .append("| hotels | nights | occupancy | searches/s | ± (99.9 %) | hotels evaluated/s | ns / hotel |\n")
                .append("|---:|---:|:--|---:|---:|---:|---:|\n");
        for (RunResult r : results) {
            Result p = r.getPrimaryResult();
            int hotels = intParam(r, "hotels");
            md.append(String.format(Locale.ROOT, "| %d | %s | %s | %,.0f | %,.0f | %,.0f | %.1f |%n",
                    hotels, r.getParams().getParam("nights"), r.getParams().getParam("occupancy"),
                    p.getScore(), p.getScoreError(), p.getScore() * hotels, 1e9 / (p.getScore() * hotels)));
        }
        md.append('\n');
    }

    private void page() throws RunnerException {
        Collection<RunResult> results = run("page", (article ? restrictHotels(base(), "100", "1000") : restrictHotels(base()))
                .include("\\.SearchBenchmark\\.(search|searchAndShowPage)$")
                .param("nights", "7").param("occupancy", "A2")
                .mode(Mode.SampleTime).timeUnit(TimeUnit.MICROSECONDS));
        md.append("## Search vs search + valuation grid of the first ").append(SearchBenchmark.PAGE)
                .append(" results (7 nights, A2)\n\n")
                .append("| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |\n")
                .append("|---:|---:|---:|---:|---:|\n");
        for (int hotels : new int[]{10, 50, 100, 500, 1000}) {
            RunResult s = find(results, "search", hotels);
            RunResult p = find(results, "searchAndShowPage", hotels);
            if (s == null || p == null) {
                continue;
            }
            double sm = s.getPrimaryResult().getStatistics().getMean();
            Statistics ps = p.getPrimaryResult().getStatistics();
            md.append(String.format(Locale.ROOT, "| %d | %.2f | %.2f | %.2f | %.2f |%n",
                    hotels, sm, ps.getMean(), ps.getMean() - sm, ps.getPercentile(99)));
        }
        md.append('\n');
    }

    private void gc() throws RunnerException {
        ChainedOptionsBuilder gc = restrictHotels(base(), "100", "1000");
        Collection<RunResult> results = run("gc", gc
                .include("\\.SearchBenchmark\\.(search|searchAndShowPage)$")
                .include("\\.HarnessBaseline\\.consumeCpu$")
                .param("nights", article ? new String[]{"7"} : new String[]{"7", "14"})
                .param("occupancy", article ? new String[]{"A2"} : new String[]{"A2", "A2C2"})
                .mode(Mode.AverageTime).timeUnit(TimeUnit.MICROSECONDS)
                .addProfiler(GCProfiler.class));
        md.append("## Allocation (`-prof gc`)\n\n")
                .append("`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own\n")
                .append("per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.\n")
                .append("If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.\n\n")
                .append("| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |\n")
                .append("|:--|---:|---:|:--|---:|---:|---:|---:|\n");
        for (RunResult r : results) {
            Result norm = r.getSecondaryResults().get("gc.alloc.rate.norm");
            Result count = r.getSecondaryResults().get("gc.count");
            double normScore = norm == null ? Double.NaN : norm.getScore();
            md.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | %.1f | %.4f | %.5f | %s |%n",
                    method(r), dash(r.getParams().getParam("hotels")), dash(r.getParams().getParam("nights")),
                    dash(r.getParams().getParam("occupancy")), r.getPrimaryResult().getScore(),
                    normScore, normScore / r.getPrimaryResult().getScore(),
                    count == null ? "0" : String.format(Locale.ROOT, "%.0f", count.getScore())));
        }
        md.append('\n');
    }

    private void scaling() throws RunnerException {
        List<RunResult> all = new ArrayList<>();
        for (int t : THREADS) {
            all.addAll(run("scaling-t" + t, restrictHotels(base(), "10", "1000").include("\\.ScalingBenchmark\\.search$").threads(t)));
        }
        md.append("## Scaling with threads (7 nights, A2), Throughput\n\n")
                .append("Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.\n")
                .append("10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).\n\n")
                .append("| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |\n")
                .append("|:--|---:|---:|---:|---:|---:|\n");
        for (String d : new String[]{"lockFree", "readWriteLock", "synchronized"}) {
            for (int hotels : new int[]{10, 1000}) {
                double single = Double.NaN;
                for (int t : THREADS) {
                    for (RunResult r : all) {
                        if (r.getParams().getThreads() == t && d.equals(r.getParams().getParam("discipline"))
                                && intParam(r, "hotels") == hotels) {
                            double total = r.getPrimaryResult().getScore();
                            if (t == 1) {
                                single = total;
                            }
                            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %,.0f | %,.0f | %.0f %% |%n",
                                    d, hotels, t, total, total / t, 100 * total / t / single));
                        }
                    }
                }
            }
        }
        md.append("\nThreads measured: ").append(java.util.Arrays.toString(THREADS))
                .append(". Keep them within the physical (performance) cores of the machine.\n\n");
    }

    /** GCs compared under updates: G1 (default) and ZGC. */
    static final String[] GCS = {"-XX:+UseG1GC", "-XX:+UseZGC"};

    private void updates() throws RunnerException {
        md.append("## Searches while the model changes (phase 4)\n\n")
                .append("A writer thread applies allotment changes (copy-on-write of a hotel's inventory + catalog swap) at a\n")
                .append("fixed rate to random hotels of the destination; the measured threads only search (7 nights, 2A).\n\n")
                .append("| GC | hotels | updates/s | search threads | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs |\n")
                .append("|:--|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        int[] threads = THREADS.length > 1 ? new int[]{1, THREADS[THREADS.length - 1] > 4 ? 4 : THREADS[THREADS.length - 1]} : new int[]{1};
        for (String gc : GCS) {
            for (int t : threads) {
                Collection<RunResult> results = run("updates-" + gc.replace("-XX:+Use", "").toLowerCase() + "-t" + t,
                        restrictHotels(base(), "100", "1000").jvmArgsAppend(gc).threads(t)
                                .include("\\.UpdatesBenchmark\\.searchWhileUpdating$")
                                .mode(Mode.SampleTime).timeUnit(TimeUnit.MICROSECONDS));
                for (RunResult r : results) {
                    Statistics st = r.getPrimaryResult().getStatistics();
                    md.append(String.format(Locale.ROOT, "| %s | %s | %,d | %d | %.2f | %.2f | %.2f | %.2f | %.2f |%n",
                            gc.replace("-XX:+Use", ""), r.getParams().getParam("hotels"),
                            Integer.parseInt(r.getParams().getParam("updatesPerSecond")), t,
                            st.getMean(), st.getPercentile(50), st.getPercentile(99), st.getPercentile(99.9),
                            st.getPercentile(99.99)));
                }
            }
        }
        md.append('\n');
        Collection<RunResult> cost = run("update-cost", base()
                .include("\\.UpdateCostBenchmark\\.")
                .mode(Mode.AverageTime).timeUnit(TimeUnit.MICROSECONDS).addProfiler(GCProfiler.class));
        md.append("### Cost of one update on the search node (1000-hotel catalog)\n\n")
                .append("| update | µs | bytes allocated |\n|:--|---:|---:|\n");
        for (RunResult r : cost) {
            Result norm = r.getSecondaryResults().get("gc.alloc.rate.norm");
            md.append(String.format(Locale.ROOT, "| %s | %.2f | %,.0f |%n", method(r), r.getPrimaryResult().getScore(),
                    norm == null ? Double.NaN : norm.getScore()));
        }
        md.append('\n');
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The only place the {@code hotels} parameter is set: {@code wanted} (all when empty),
     * intersected with -Dzcbe.hotels when given.
     */
    private static ChainedOptionsBuilder restrictHotels(ChainedOptionsBuilder o, String... wanted) {
        if (ONLY_HOTELS == null) {
            return wanted.length == 0 ? o : o.param("hotels", wanted);
        }
        List<String> allowed = List.of(ONLY_HOTELS.split(","));
        if (wanted.length == 0) {
            return o.param("hotels", allowed.toArray(new String[0]));
        }
        List<String> keep = new ArrayList<>();
        for (String w : wanted) {
            if (allowed.contains(w)) {
                keep.add(w);
            }
        }
        return keep.isEmpty() ? o : o.param("hotels", keep.toArray(new String[0]));
    }

    private ChainedOptionsBuilder base() {
        ChainedOptionsBuilder o = new OptionsBuilder().jvmArgsAppend(JVM_ARGS).shouldFailOnError(true);
        return full
                ? o.forks(2).warmupIterations(5).warmupTime(TimeValue.seconds(1)).measurementIterations(5).measurementTime(TimeValue.seconds(2))
                : o.forks(1).warmupIterations(2).warmupTime(TimeValue.seconds(1)).measurementIterations(2).measurementTime(TimeValue.seconds(1));
    }

    private Collection<RunResult> run(String section, ChainedOptionsBuilder options) throws RunnerException {
        return new Runner(options
                .resultFormat(ResultFormatType.JSON)
                .result(outDir.resolve("phase3").resolve(section + (article ? "-article-" : full ? "-full-" : "-quick-") + LABEL + ".json").toString())
                .build()).run();
    }

    private static RunResult find(Collection<RunResult> results, String method, int hotels) {
        for (RunResult r : results) {
            if (method.equals(method(r)) && intParam(r, "hotels") == hotels) {
                return r;
            }
        }
        return null;
    }

    private static String dash(String value) {
        return value == null ? "-" : value;
    }

    private static String method(RunResult r) {
        String b = r.getParams().getBenchmark();
        return b.substring(b.lastIndexOf('.') + 1);
    }

    private static int intParam(RunResult r, String name) {
        return Integer.parseInt(r.getParams().getParam(name));
    }
}
