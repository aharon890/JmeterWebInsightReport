package com.jmeterwebinsightreport.core.assertion;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The names of the rules that were written without one: never the same twice in one file (Decision 20).
 *
 * <p>A rule's name stands in the JUnit report, in the CI/CD JSON and in every finding, so two rules of one
 * name cannot be told apart there, and a repeated name is an ERROR. A tester must never get that error for a
 * name nobody wrote: {@code GET /api/v1/orders} and {@code POST /api/v1/orders} both used to become
 * {@code api-v1-orders-p95}.
 *
 * <p>In this order:
 * <ol>
 *   <li>a written name is never given to another rule, wherever in the file it stands;</li>
 *   <li>the first rule that wants a short name gets it, the one it has always had: nothing that is compared
 *       over time changes its name, unless another rule had the same one;</li>
 *   <li>each later one is named after its whole request, {@code post-api-v1-orders-p95};</li>
 *   <li>and where that is taken too, as with two limits on one request, a number follows the short name:
 *       {@code api-v1-orders-p95-2}.</li>
 * </ol>
 *
 * <p>report.js {@code WIR.automaticNames} is this method; {@code automatic-names.json} pins both.
 */
public final class AutomaticNames {

    /** The most characters of a request's or a query's text in a name: names stand in JUnit, where length costs. */
    public static final int WHOLE_LENGTH = 80;

    private AutomaticNames() { }

    /**
     * A rule that can be given another automatic name.
     *
     * @param <T> the rule's own type
     */
    public interface Nameable<T> {

        /** The name it has: the written one, or the short automatic one. */
        String id();

        /** Whether the author wrote that name. */
        boolean idDeclared();

        /** The longer automatic name, made of the whole request or query. */
        String wholeName();

        /** The same rule under another automatic name. */
        T named(String automaticName);
    }

    /** {@code rules}, in their order, with a name of its own for each one that was written without a name. */
    public static <T extends Nameable<T>> List<T> unique(List<T> rules) {
        Set<String> taken = new HashSet<>();
        for (T rule : rules) {
            if (rule.idDeclared()) {
                taken.add(rule.id());
            }
        }
        // First every short name's first rule, over the whole file: a longer or numbered name given on the
        // way could be the very name a rule further down has always had.
        boolean[] named = new boolean[rules.size()];
        for (int i = 0; i < rules.size(); i++) {
            named[i] = rules.get(i).idDeclared() || taken.add(rules.get(i).id());
        }
        List<T> out = new ArrayList<>(rules.size());
        for (int i = 0; i < rules.size(); i++) {
            T rule = rules.get(i);
            if (!named[i]) {
                String name = rule.wholeName();
                for (int n = 2; !taken.add(name); n++) {
                    name = rule.id() + "-" + n;
                }
                rule = rule.named(name);
            }
            out.add(rule);
        }
        return out;
    }
}
