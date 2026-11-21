package dev.vexelray.gui.recorder;

import java.util.List;

/**
 * The answer to {@code diagnose}: named rules run over the ring, and what they found (flight-recorder.md §5,
 * *Diagnosis*). It is the one verb that holds opinions, so it keeps them in plain view: every rule is listed with the
 * threshold it applied or why it could not run, and every finding names where it is and the verb that shows the
 * evidence. A finding is a fact, never an {@code err}: whether it fails a run is the caller's decision.
 *
 * @param span     the stretch of the ring read
 * @param since    the mark the rules were limited to after, or {@code null} for the whole ring
 * @param rules    every rule, in order, run or not
 * @param findings what the rules that ran found, in rule order
 */
public record Diagnosis(Span span, String since, List<Rule> rules, List<Finding> findings) {

    public Diagnosis {
        rules = List.copyOf(rules);
        findings = List.copyOf(findings);
    }

    /**
     * One rule.
     *
     * @param name        its name, which is also the key that sets its threshold ({@code frame-over-budget=8ms})
     * @param threshold   the threshold it applied, with its unit, or {@code -} when it has none or did not run
     * @param unavailable why it could not run, or {@code null} when it ran
     */
    public record Rule(String name, String threshold, String unavailable) {
    }

    /**
     * One finding.
     *
     * @param rule  the rule that found it
     * @param where the frames or span or kind it is in
     * @param what  what was found, against the threshold
     * @param see   the verb that shows the evidence
     */
    public record Finding(String rule, String where, String what, String see) {
    }
}
