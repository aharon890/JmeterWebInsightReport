package com.jmeterwebinsightreport.core.servermetrics;

import com.jmeterwebinsightreport.core.assertion.AutomaticNames;
import com.jmeterwebinsightreport.core.assertion.Judged;
import com.jmeterwebinsightreport.core.assertion.Predicate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * One declared server-metric check: a query against a source, a reducer that folds the series
 * into one number, and the warn/fail bands that judge it — {@code serverMetrics.asserts[n]}, a
 * "server assert" to every reader (D25). The internal name stays, as {@code badge-pass} does.
 *
 * <p>Its own final type, deliberately not an {@code AssertionRule}. The client rule's subject
 * is a sampler target with a fixed metric vocabulary; this one's is a source and a free-form
 * query with a unit the author names. Forcing one into the other would need an extension
 * point at every {@code switch} that today hides a new kind behind a {@code default} arm. What
 * the two share is the {@link Judged} seam — an id, a description, an enabled flag — which is
 * exactly what a gate's arithmetic needs and nothing more.
 *
 * <p>Reducer × band, not nine assert types: see {@link Reducer}. {@code range} is two KPIs or
 * opposite-direction bands, exactly as the client's corridor migration did it.
 *
 * <p>{@code requiresLoad} states the load the assert needs, in the server file itself (C5): a
 * {@link LoadCondition}, judged by the client judge over the run's samplers. Not met makes the KPI
 * NOT_JUDGED / LOAD_NOT_ACHIEVED. The KPI carries what the file wrote ({@link #requiresLoad()}, for the
 * CI/CD JSON and the page) and the condition it is judged under ({@link #load()}: its own, else the
 * block's). {@code divideBy} is retired: a ratio is divided inside the query.
 */
public final class ServerKpi implements Judged, AutomaticNames.Nameable<ServerKpi> {

    private final String id;
    private final boolean idDeclared;
    private final String description;
    private final boolean enabled;
    private final String source;
    private final String query;
    private final String unit;
    private final Reducer reducer;
    private final Across across;
    private final WhenNoData whenNoData;
    private final Object requiresLoad;
    private final LoadCondition load;
    private final Predicate warn;
    private final Predicate fail;
    private final String gate;
    private final String pack;
    private final String metric;
    private final Double ceiling;
    private final List<KpiUsability> declarationProblems;
    private final String declarationLabel;

    private ServerKpi(Builder b) {
        this.metric = blankToNull(b.metric);
        this.ceiling = b.ceiling != null && Double.isFinite(b.ceiling) ? b.ceiling : null;
        this.source = b.source;
        // Trimmed here, the one place every reader goes through - the mapper, the collector's
        // series key and request, the evaluator's lookup, the payload writer, the CI/CD JSON and
        // JUnit - as every other text field of an assert already was. A query is a series'
        // identity (plan §7a): kept padded, "lag " asked a CSV for rows nobody had written, found
        // none, and the assert became a NO_MATCH that never fails a build (U7). String.trim, so
        // only what is <= U+0020; any other invisible character at an end - a no-break space, a
        // zero-width, bidi or tag character, a C1 control (KpiUsability.isInvisible's table) - is
        // not trimmed and KpiUsability warns about it instead, because the page trims exactly as
        // this does.
        this.query = b.query == null ? null : b.query.trim();
        this.unit = b.unit == null ? "" : b.unit.trim();
        this.reducer = b.reducer;
        this.across = b.across == null ? Across.defaultValue() : b.across;
        this.whenNoData = b.whenNoData == null ? WhenNoData.NOT_JUDGED : b.whenNoData;
        this.requiresLoad = b.requiresLoad;
        this.load = b.load;
        this.warn = b.warn;
        this.fail = b.fail;
        this.gate = b.gate;
        this.pack = blankToNull(b.pack);
        this.enabled = b.enabled;
        this.description = b.description == null ? "" : b.description;
        this.declarationProblems = b.declarationProblems == null
                ? KpiUsability.NONE
                : Collections.unmodifiableList(new ArrayList<>(b.declarationProblems));
        this.idDeclared = b.id != null && !b.id.trim().isEmpty();
        this.id = this.idDeclared ? b.id.trim() : deriveId(40);
        this.declarationLabel = blankToNull(b.declarationLabel) == null ? this.id : b.declarationLabel.trim();
    }

    /** {@code k} under another automatic name; everything the file wrote stays. */
    private ServerKpi(ServerKpi k, String automaticName) {
        this.id = automaticName;
        this.idDeclared = false;
        this.description = k.description;
        this.enabled = k.enabled;
        this.source = k.source;
        this.query = k.query;
        this.unit = k.unit;
        this.reducer = k.reducer;
        this.across = k.across;
        this.whenNoData = k.whenNoData;
        this.requiresLoad = k.requiresLoad;
        this.load = k.load;
        this.warn = k.warn;
        this.fail = k.fail;
        this.gate = k.gate;
        this.pack = k.pack;
        this.metric = k.metric;
        this.ceiling = k.ceiling;
        this.declarationProblems = k.declarationProblems;
        this.declarationLabel = k.declarationLabel.equals(k.id) ? automaticName : k.declarationLabel;
    }

    /**
     * {@code slug(source)-slug(query)}, for a KPI the author did not name.
     *
     * <p>Ids reach the CI/CD JSON, JUnit testcase names and every failure message, so a derived
     * one has to be stable across runs and readable in a CI log. A query is long and full of
     * braces; the slug keeps its first few words. Two asserts of one file can derive the same id:
     * {@link AutomaticNames} then gives the later one another.
     */
    private String deriveId(int queryLength) {
        // A catalogue assert is named after what it judges, which is short and stable:
        // orders-db-connections-used-pct.
        if (metric != null) {
            return (gate == null ? "component" : slug(gate)) + "-" + slug(metric);
        }
        String s = gate != null && !ServerGate.DEFAULT_ID.equals(gate) ? slug(gate)
                : source == null ? "source" : slug(source);
        String q = query == null ? "query" : slug(query);
        if (q.length() > queryLength) {
            q = q.substring(0, queryLength).replaceAll("-+$", "");
        }
        return s + "-" + q;
    }

    /** The derived id with more of the query in it. A catalogue assert has no longer one: its name is whole already. */
    @Override public String wholeName() { return deriveId(AutomaticNames.WHOLE_LENGTH); }

    @Override public ServerKpi named(String automaticName) { return new ServerKpi(this, automaticName); }

    private static String slug(String text) {
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return cleaned.isEmpty() ? "x" : cleaned;
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    @Override public String id() { return id; }
    @Override public String description() { return description; }
    @Override public boolean enabled() { return enabled; }

    /** Whether the AUTHOR named this KPI — a derived id must never be written back. */
    @Override public boolean idDeclared() { return idDeclared; }

    /** The source id as written; resolved against {@code serverMetrics.sources} by the mapper. */
    public String source() { return source; }

    /**
     * The query as written, trimmed of surrounding whitespace ({@link String#trim}), with
     * {@code ${env.*}} and friends unresolved. Never padded, so never a different series than
     * the same text without the spaces.
     */
    public String query() { return query; }

    /**
     * The SERIES' unit: what the collected values are in, as the author (or the catalogue) named
     * it — {@code B} for a database's size, even on a {@code slope} assert about its growth. It is
     * what the CI/CD JSON's {@code unit} carries, a consumed contract, and what a chart of the raw
     * series is labelled in. A verdict's number is not always in it: see {@link #verdictUnit()}.
     * Never null; empty when none.
     */
    public String unit() { return unit; }

    /**
     * The unit a VERDICT number is in — {@code actual}, the bands and the band that breached —
     * wherever one is written for a reader: JUnit's message, {@code criteria:} and {@code actual:},
     * and every {@link KpiUsability} sentence that quotes a band. The page's {@code verdictUnit}
     * mirrors this definition, character for character (SF16).
     *
     * <ul>
     *   <li>The declared {@link #unit()}, for every reducer that keeps the series' level.</li>
     *   <li>{@code /min} appended for a {@code slope}, which the evaluator takes in units per
     *       minute: {@code B} becomes {@code B/min}. With no unit it is {@code /min} alone, the
     *       catalogue's own spelling of a bare count per minute ({@code postgres}
     *       {@code deadlocks}). The suffix is appended whatever the unit says, so an author who
     *       already wrote {@code B/min} on a slope reads {@code B/min/min}: {@code unit} is the
     *       series' unit, and Tutorial 13 says so.</li>
     * </ul>
     *
     * <p>An unreadable reducer ({@code null}) keeps the declared unit: nothing says it is a rate.
     */
    public String verdictUnit() {
        return reducer != null && reducer.kind() == Reducer.Kind.SLOPE ? unit + "/min" : unit;
    }

    /** {@code null} when the file's {@code reduce} could not be read — a declaration problem. */
    public Reducer reducer() { return reducer; }

    public Across across() { return across; }

    /** What a NO DATA result of this assert means (spec 009); {@link WhenNoData#NOT_JUDGED} when the file says nothing. */
    public WhenNoData whenNoData() { return whenNoData; }

    /** The assert's own {@code requiresLoad} as the file wrote it (an object, or the retired string), or {@code null}. */
    public Object requiresLoad() { return requiresLoad; }

    /** The load condition this KPI is judged under — its own, else the block's — or {@code null}: none, or refused. */
    public LoadCondition load() { return load; }

    public Predicate warn() { return warn; }
    public Predicate fail() { return fail; }

    /** True when the KPI declares at least one USABLE band. Without one it can never decide. */
    public boolean hasBands() {
        return warn != null || fail != null;
    }

    /**
     * The gate id as the mapper resolved it: the implicit {@code server} while the file declares
     * no gates, else the name the author wrote (a typo included — the KPI is refused, but it is
     * reported under the name it asked for). {@code null} exactly when the file declared
     * {@code gates} and this KPI named none: an UNDECLARED_GATE declaration problem, so the KPI
     * is NOT_JUDGED / INVALID_RULE and M4 counts it with the block-level config errors rather
     * than under any gate.
     */
    public String gate() { return gate; }

    /** The pack this KPI was materialised from ({@code "kafka@1"}), or {@code null}. */
    public String pack() { return pack; }

    /**
     * The catalogue metric this assert judges ({@code connections.used.pct}), or {@code null}
     * for a custom query (C9). When set, {@link #query()} is the catalogue's query for the
     * collection's backend with the component's match expanded — resolved by the mapper, so
     * everything downstream reads a query either way.
     */
    public String metric() { return metric; }

    /**
     * The declared ceiling of the catalogue {@link #metric()} this assert judges
     * ({@code CatalogueMetric.ceiling()}: 100 on a percentage, 1 on {@code up}), or {@code null}
     * for a custom query or a metric with none. Set by the mapper and read by
     * {@link KpiUsability#check} alone (F2b): nothing judges by it, so a band past it is still
     * judged as written, and only warned about.
     */
    public Double ceiling() { return ceiling; }

    /**
     * What the loader could not make sense of, in the words it used at the time — an unreadable
     * band, a retired key, an unknown source, an undeclared gate, an unreadable reducer. Same
     * reasoning as {@code AssertionRule.declarationProblems()}: by the time a KPI object exists
     * these faults are indistinguishable from absence, so they ride the model.
     *
     * <p>Never null; empty for the overwhelming majority of KPIs.
     */
    public List<KpiUsability> declarationProblems() {
        return declarationProblems;
    }

    /**
     * What the mapper files this assert's {@link #declarationProblems()} under: the id the author
     * wrote, else its position, {@code serverMetrics.asserts[2]} — never the derived {@link #id()},
     * which the page cannot match to a row once the assert is deleted (F15). The same as
     * {@link #id()} for a KPI built without one.
     *
     * <p>So the evaluator's refusal of an id-less assert, filed under the derived id, is the same
     * finding as the mapper's under this label, and is said once (SF21). Two keys for one mistake
     * used to be two findings.
     */
    public String declarationLabel() {
        return declarationLabel;
    }

    /**
     * Human-readable criteria in the {@link #verdictUnit()}, e.g.
     * {@code "warn > 640 msgs · fail > 800 msgs"}, or {@code "fail > 50000000 B/min"} on a slope:
     * {@link Predicate#describeCriteria}, empty when no band is readable.
     */
    public String describeCriteria() {
        return Predicate.describeCriteria(warn, fail, verdictUnit());
    }

    public static Builder builder(String source, String query) {
        return new Builder(source, query);
    }

    public static final class Builder {
        private final String source;
        private final String query;
        private String id;
        private String description;
        private boolean enabled = true;
        private String unit;
        private Reducer reducer;
        private Across across;
        private WhenNoData whenNoData;
        private Object requiresLoad;
        private LoadCondition load;
        private Predicate warn;
        private Predicate fail;
        private String gate;
        private String pack;
        private String metric;
        private Double ceiling;
        private List<KpiUsability> declarationProblems;
        private String declarationLabel;

        private Builder(String source, String query) {
            this.source = source;
            this.query = query;
        }

        public Builder id(String v) { this.id = v; return this; }
        public Builder description(String v) { this.description = v; return this; }
        public Builder enabled(boolean v) { this.enabled = v; return this; }
        public Builder unit(String v) { this.unit = v; return this; }
        public Builder reducer(Reducer v) { this.reducer = v; return this; }
        public Builder across(Across v) { this.across = v; return this; }
        public Builder whenNoData(WhenNoData v) { this.whenNoData = v; return this; }
        public Builder requiresLoad(Object v) { this.requiresLoad = v; return this; }
        public Builder load(LoadCondition v) { this.load = v; return this; }
        public Builder warn(Predicate v) { this.warn = v; return this; }
        public Builder fail(Predicate v) { this.fail = v; return this; }
        public Builder gate(String v) { this.gate = v; return this; }
        public Builder pack(String v) { this.pack = v; return this; }
        public Builder metric(String v) { this.metric = v; return this; }
        public Builder ceiling(Double v) { this.ceiling = v; return this; }

        /** The label the mapper reports this assert's problems under; see {@link ServerKpi#declarationLabel()}. */
        public Builder declarationLabel(String v) { this.declarationLabel = v; return this; }

        /** Record something the loader could not make sense of. */
        public Builder declarationProblem(KpiUsability problem) {
            if (problem != null) {
                if (declarationProblems == null) {
                    declarationProblems = new ArrayList<>(2);
                }
                declarationProblems.add(problem);
            }
            return this;
        }

        public ServerKpi build() {
            return new ServerKpi(this);
        }
    }

    @Override
    public String toString() {
        return id + " [" + source + " " + (reducer == null ? "?" : reducer.describe())
                + " " + describeCriteria() + " → " + gate + "]";
    }
}
