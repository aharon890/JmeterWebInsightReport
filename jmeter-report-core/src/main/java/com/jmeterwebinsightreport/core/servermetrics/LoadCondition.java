package com.jmeterwebinsightreport.core.servermetrics;

import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.Predicate;

/**
 * A server assert's {@code requiresLoad}: the load it needs, stated in the server file itself (C5) —
 * {@code {"target": {"sampler": "POST message"}, "metric": "throughput", "gte": 0.8}}, "judge this assert
 * only while POST message ran at 0.8/s or more", as Grafana's traffic guardrail and Prometheus's {@code and}
 * state a load condition inline.
 *
 * <p>It is judged by the client judge and nothing else: {@link #rule()} is the client rule the condition
 * reads as — the same target, throughput, and the condition's band turned into the fail band it must not
 * breach ({@code gte 0.8} fails {@code lt 0.8}) — so a target and a band are read by one grammar on both
 * sides. It used to name a client rule of the annotations file instead, which tied a server file to one
 * client file and refused it read alone.
 *
 * @param field the key it was written under, as a sentence names it: {@code requiresLoad} on an assert,
 *              {@code serverMetrics.requiresLoad} for the block's default
 */
public final class LoadCondition {

    private final String field;
    private final AssertionRule rule;
    private final Predicate band;

    public LoadCondition(String field, AssertionRule rule, Predicate band) {
        this.field = field;
        this.rule = rule;
        this.band = band;
    }

    /** {@code requiresLoad}, or {@code serverMetrics.requiresLoad} when the assert takes the block's. */
    public String field() { return field; }

    /** The client rule the condition is judged as: its target, throughput, and the band it must not fall below. */
    public AssertionRule rule() { return rule; }

    /** The band as written: {@code gte 0.8} or {@code gt 0.8}. */
    public Predicate band() { return band; }
}
