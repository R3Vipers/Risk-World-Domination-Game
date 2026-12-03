package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Continent;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Translates a Risk {@link State} into a Spectra problem that asks for <b>one</b> decision:
 * <ul>
 *   <li>{@link #buildAttack}: which attack to make next (attacker territory and target) - or none, which ends the
 *       attack phase;</li>
 *   <li>{@link #buildReinforce}: which territory receives the reinforcements.</li>
 * </ul>
 * The caller executes the decision, looks at the new board and asks again.
 *
 * <p>The problem only contains legal, favorable options, so "nothing to do" is decided without even calling Spectra.
 * What makes an option <i>worth</i> choosing is given to Spectra as facts plus a goal. The goal is the best non-empty
 * <b>tier</b>, e.g. <code>(exists [?a ?b] (and (attacked ?a ?b) (decisive ?b)))</code>; Spectra then picks the attacker
 * and target that satisfy it. If it answers <code>FAILED</code> there is nothing worthwhile and the phase ends.</p>
 *
 * <p>Attack tiers, best first:</p>
 * <ol>
 *   <li><b>decisive</b> - conquering the target completes a continent for us, or eliminates its owner;</li>
 *   <li><b>denies</b> - the target lies in a continent held entirely by one opponent (conquering it removes their bonus);</li>
 *   <li><b>strong</b> - overwhelming odds: attacker armies at least twice the defenders plus one;</li>
 *   <li><b>favorable</b> - any attack that beats the defenders: <code>armies(a) - 1 &gt; armies(b)</code>.</li>
 * </ol>
 * Reinforcement tiers: <b>spearhead</b> (with the reinforcements it can take a decisive target), <b>breakthrough</b>
 * (with them it can take a neighbour it could not before), <b>front</b> (borders an enemy).
 */
public final class SpectraStepTranslator {

    /** One decision problem. */
    public static final class Decision {
        /** <code>attack</code> or <code>reinforce</code> */
        public final String kind;
        /** the tier the goal asks for */
        public final String tier;
        /** the full <code>.clj</code> problem */
        public final String text;
        /** human readable list of the options in the problem (for logs) */
        public final String options;
        /** number of options (edges for attack, territories for reinforce) */
        public final int optionCount;

        Decision(String kind, String tier, String text, String options, int optionCount) {
            this.kind = kind;
            this.tier = tier;
            this.text = text;
            this.options = options;
            this.optionCount = optionCount;
        }
    }

    static final int MAX_TARGETS = 5;
    static final int MAX_ATTACKERS_PER_TARGET = 2;
    static final int MAX_REINFORCE_CANDIDATES = 8;

    private static final String ATTACK_ACTION =
            "        (define-action attack [?from ?to] {\n"
          + "            :preconditions [ (mine ?from) (enemy ?to) (adjacent ?from ?to) (beats ?from ?to) ]\n"
          + "            :additions     [ (attacked ?from ?to) ]\n"
          + "            :deletions     [ ]\n"
          + "        })\n";

    private static final String REINFORCE_ACTION =
            "        (define-action reinforce [?t] {\n"
          + "            :preconditions [ (mine ?t) ]\n"
          + "            :additions     [ (reinforced ?t) ]\n"
          + "            :deletions     [ ]\n"
          + "        })\n";

    private SpectraStepTranslator() {
    }

    /** Does an attacker with this many armies normally conquer a defender with that many? */
    public static boolean beats(int attackerArmies, int defenderArmies) {
        return attackerArmies - 1 > defenderArmies;
    }

    private static boolean strong(int attackerArmies, int defenderArmies) {
        return attackerArmies >= 2 * defenderArmies + 1;
    }

    // ------------------------------------------------------------------ attack

    private static final class Edge {
        final Country from;
        final Country to;

        Edge(Country from, Country to) {
            this.from = from;
            this.to = to;
        }
    }

    /**
     * @return the attack decision problem, or <code>null</code> when there is no favorable attack (end the phase)
     */
    public static Decision buildAttack(State state, int playerId) {
        Player me = state.getPlayer(playerId);
        Set<Integer> decisive = decisiveTargets(state, me);
        Set<Integer> denies = denyingTargets(state, me);

        List<Edge> edges = new ArrayList<Edge>();
        for (Country from : sorted(me.getOccupiedCountries())) {
            if (from.getTroops() < 2) {
                continue;
            }
            for (Country to : sorted(from.getEnemyNeighbours())) {
                if (beats(from.getTroops(), to.getTroops())) {
                    edges.add(new Edge(from, to));
                }
            }
        }
        if (edges.isEmpty()) {
            return null;
        }

        // pick the best non-empty tier
        String tier;
        boolean targetLevel;
        List<Edge> inTier = new ArrayList<Edge>();
        for (Edge e : edges) {
            if (decisive.contains(e.to.getCountryId())) {
                inTier.add(e);
            }
        }
        tier = "decisive";
        targetLevel = true;
        if (inTier.isEmpty()) {
            for (Edge e : edges) {
                if (denies.contains(e.to.getCountryId())) {
                    inTier.add(e);
                }
            }
            tier = "denies";
        }
        if (inTier.isEmpty()) {
            for (Edge e : edges) {
                if (strong(e.from.getTroops(), e.to.getTroops())) {
                    inTier.add(e);
                }
            }
            tier = "strong";
            targetLevel = false;
        }
        if (inTier.isEmpty()) {
            inTier = edges;
            tier = "favorable";
            targetLevel = false;
        }

        List<Edge> kept = prune(inTier);

        StringBuilder sb = new StringBuilder();
        StringBuilder options = new StringBuilder();
        sb.append("{:name \"risk attack p").append(playerId).append("\"\n    :background [\n");
        for (Edge e : kept) {
            sb.append("        (adjacent ").append(sym(e.from)).append(' ').append(sym(e.to)).append(")\n");
            sb.append("        (beats ").append(sym(e.from)).append(' ').append(sym(e.to)).append(")\n");
            if (targetLevel) {
                sb.append("        (").append(tier).append(' ').append(sym(e.to)).append(")\n");
            } else {
                sb.append("        (").append(tier).append(' ').append(sym(e.from)).append(' ').append(sym(e.to)).append(")\n");
            }
            options.append(e.from.getCountryName()).append('(').append(e.from.getTroops()).append(") -> ")
                    .append(e.to.getCountryName()).append('(').append(e.to.getTroops()).append(") ")
                    .append(sym(e.from)).append("->").append(sym(e.to)).append("; ");
        }
        sb.append("    ]\n\n    :actions [\n").append(ATTACK_ACTION).append("    ]\n\n    :start [\n");
        Set<Integer> seenFrom = new HashSet<Integer>();
        Set<Integer> seenTo = new HashSet<Integer>();
        for (Edge e : kept) {
            if (seenFrom.add(e.from.getCountryId())) {
                sb.append("        (mine ").append(sym(e.from)).append(") ; ").append(e.from.getCountryName())
                        .append(" (").append(e.from.getTroops()).append(")\n");
            }
            if (seenTo.add(e.to.getCountryId())) {
                sb.append("        (enemy ").append(sym(e.to)).append(") ; ").append(e.to.getCountryName())
                        .append(" (").append(e.to.getTroops()).append(")\n");
            }
        }
        sb.append("    ]\n\n    :goal [ (exists [?a ?b] (and (attacked ?a ?b) (").append(tier);
        sb.append(targetLevel ? " ?b" : " ?a ?b").append("))) ]\n}\n");

        return new Decision("attack", tier, sb.toString(), options.toString().trim(), kept.size());
    }

    /** Keeps the weakest few targets and, for each, its strongest few attackers - the problem stays small. */
    private static List<Edge> prune(List<Edge> edges) {
        Map<Integer, List<Edge>> byTarget = new LinkedHashMap<Integer, List<Edge>>();
        for (Edge e : edges) {
            List<Edge> list = byTarget.get(e.to.getCountryId());
            if (list == null) {
                list = new ArrayList<Edge>();
                byTarget.put(e.to.getCountryId(), list);
            }
            list.add(e);
        }
        List<List<Edge>> groups = new ArrayList<List<Edge>>(byTarget.values());
        Collections.sort(groups, new Comparator<List<Edge>>() {
            public int compare(List<Edge> x, List<Edge> y) {
                int c = Integer.compare(x.get(0).to.getTroops(), y.get(0).to.getTroops());
                return c != 0 ? c : Integer.compare(x.get(0).to.getCountryId(), y.get(0).to.getCountryId());
            }
        });
        List<Edge> kept = new ArrayList<Edge>();
        for (int g = 0; g < groups.size() && g < MAX_TARGETS; g++) {
            List<Edge> group = groups.get(g);
            Collections.sort(group, new Comparator<Edge>() {
                public int compare(Edge x, Edge y) {
                    int c = Integer.compare(y.from.getTroops(), x.from.getTroops());
                    return c != 0 ? c : Integer.compare(x.from.getCountryId(), y.from.getCountryId());
                }
            });
            for (int i = 0; i < group.size() && i < MAX_ATTACKERS_PER_TARGET; i++) {
                kept.add(group.get(i));
            }
        }
        return kept;
    }

    // ------------------------------------------------------------------ reinforce

    /**
     * @return the reinforcement decision problem, or <code>null</code> when there is nothing to place or no
     *         territory borders an enemy
     */
    public static Decision buildReinforce(State state, int playerId) {
        Player me = state.getPlayer(playerId);
        int bonus = me.getUnassignedArmies();
        if (bonus <= 0) {
            return null;
        }
        Set<Integer> decisive = decisiveTargets(state, me);

        List<Country> front = new ArrayList<Country>();
        List<Country> spearhead = new ArrayList<Country>();
        List<Country> breakthrough = new ArrayList<Country>();
        for (Country t : sorted(me.getOccupiedCountries())) {
            boolean borders = false;
            boolean spear = false;
            boolean breakthru = false;
            for (Country e : t.getEnemyNeighbours()) {
                borders = true;
                boolean afterwards = beats(t.getTroops() + bonus, e.getTroops());
                if (afterwards && decisive.contains(e.getCountryId())) {
                    spear = true;
                }
                if (afterwards && !beats(t.getTroops(), e.getTroops())) {
                    breakthru = true;
                }
            }
            if (borders) {
                front.add(t);
            }
            if (spear) {
                spearhead.add(t);
            }
            if (breakthru) {
                breakthrough.add(t);
            }
        }
        if (front.isEmpty()) {
            return null;
        }

        String tier = "spearhead";
        List<Country> members = spearhead;
        if (members.isEmpty()) {
            members = breakthrough;
            tier = "breakthrough";
        }
        if (members.isEmpty()) {
            members = front;
            tier = "front";
        }
        members = limit(members);

        StringBuilder sb = new StringBuilder();
        StringBuilder options = new StringBuilder();
        sb.append("{:name \"risk reinforce p").append(playerId).append("\"\n    :background [\n");
        for (Country t : members) {
            sb.append("        (").append(tier).append(' ').append(sym(t)).append(")\n");
            options.append(t.getCountryName()).append('(').append(t.getTroops()).append(") ").append(sym(t)).append("; ");
        }
        sb.append("    ]\n\n    :actions [\n").append(REINFORCE_ACTION).append("    ]\n\n    :start [\n");
        for (Country t : members) {
            sb.append("        (mine ").append(sym(t)).append(") ; ").append(t.getCountryName())
                    .append(" (").append(t.getTroops()).append(")\n");
        }
        sb.append("    ]\n\n    :goal [ (exists [?t] (and (reinforced ?t) (").append(tier).append(" ?t))) ]\n}\n");
        return new Decision("reinforce", tier, sb.toString(), options.toString().trim(), members.size());
    }

    private static List<Country> limit(List<Country> countries) {
        List<Country> list = new ArrayList<Country>(countries);
        Collections.sort(list, new Comparator<Country>() {
            public int compare(Country x, Country y) {
                int c = Integer.compare(y.getTroops(), x.getTroops());
                return c != 0 ? c : Integer.compare(x.getCountryId(), y.getCountryId());
            }
        });
        if (list.size() > MAX_REINFORCE_CANDIDATES) {
            list = new ArrayList<Country>(list.subList(0, MAX_REINFORCE_CANDIDATES));
        }
        Collections.sort(list, new Comparator<Country>() {
            public int compare(Country x, Country y) {
                return Integer.compare(x.getCountryId(), y.getCountryId());
            }
        });
        return list;
    }

    // ------------------------------------------------------------------ board analysis

    /** Enemy territories whose conquest completes a continent for us or eliminates their owner. */
    static Set<Integer> decisiveTargets(State state, Player me) {
        Set<Integer> result = new HashSet<Integer>();
        for (Continent k : state.getContinents()) {
            Country onlyMissing = null;
            int missing = 0;
            for (Country c : k.getCountries()) {
                if (c.getOwner() == null || c.getOwner().getID() != me.getID()) {
                    missing++;
                    onlyMissing = c;
                }
            }
            if (missing == 1) {
                result.add(onlyMissing.getCountryId());
            }
        }
        for (Country c : state.getAllCountries()) {
            Player owner = c.getOwner();
            if (owner != null && owner.getID() != me.getID() && owner.getOccupiedCountries().size() == 1) {
                result.add(c.getCountryId());
            }
        }
        return result;
    }

    /** Territories in a continent that a single opponent holds completely. */
    static Set<Integer> denyingTargets(State state, Player me) {
        Set<Integer> result = new HashSet<Integer>();
        for (Continent k : state.getContinents()) {
            Player owner = null;
            boolean single = true;
            for (Country c : k.getCountries()) {
                if (c.getOwner() == null) {
                    single = false;
                    break;
                }
                if (owner == null) {
                    owner = c.getOwner();
                } else if (owner.getID() != c.getOwner().getID()) {
                    single = false;
                    break;
                }
            }
            if (single && owner != null && owner.getID() != me.getID()) {
                for (Country c : k.getCountries()) {
                    result.add(c.getCountryId());
                }
            }
        }
        return result;
    }

    private static String sym(Country c) {
        return SpectraTranslator.countrySymbol(c.getCountryId());
    }

    private static List<Country> sorted(Iterable<Country> countries) {
        List<Country> list = new ArrayList<Country>();
        for (Country c : countries) {
            list.add(c);
        }
        Collections.sort(list, new Comparator<Country>() {
            public int compare(Country a, Country b) {
                return Integer.compare(a.getCountryId(), b.getCountryId());
            }
        });
        return list;
    }
}
