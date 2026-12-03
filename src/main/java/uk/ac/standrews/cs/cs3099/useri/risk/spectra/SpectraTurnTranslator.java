package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Continent;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Translates a Risk {@link State} into a complete, <i>compact</i> Spectra problem for ONE turn, using the two
 * actions defined by the friend-supplied simulation (spectra/my_problems/RISKAI.txt):
 * <ul>
 *   <li><code>reinforce [?t]</code> - all reinforcements go to one territory (the simulation's <code>reinforce</code>)</li>
 *   <li><code>attack [?from ?to]</code> / <code>attack_boosted [?from ?to]</code> - attack an adjacent enemy territory
 *       (the simulation's <code>attack-phase</code>). The boosted variant is only available from the territory that
 *       received the reinforcements.</li>
 * </ul>
 *
 * <p>Spectra is a deterministic STRIPS-style planner and slow on large fact sets, so the generated
 * <code>:background</code> is not the whole board (see {@link SpectraTranslator} for that). It only contains the
 * "frontier": the player's territories that border an enemy, and those enemy territories. Dice are abstracted away
 * into two precomputed static relations:</p>
 * <pre>
 *   (beats a b)          armies(a) - 1 &gt; armies(b)                    a normally conquers b
 *   (beats_boosted a b)  armies(a) + reinforcements - 1 &gt; armies(b)   a conquers b if it got the reinforcements
 * </pre>
 *
 * <p>Every attacker may attack once per plan ({@code fresh}); a conquered territory is never a fresh attacker because
 * it only holds the minimum armies after the move-in.</p>
 *
 * <p>The goal is chosen by this class: the highest scoring enemy territories that can all be conquered together
 * (see {@link #build}). That guarantees the goal is solvable, which keeps Spectra from searching an unsolvable space.</p>
 */
public final class SpectraTurnTranslator {

    /** Result of {@link #build}. */
    public static final class Problem {
        /** the full <code>.clj</code> text, ready for Spectra */
        public final String text;
        /** country ids chosen as the goal */
        public final List<Integer> goalTargets;
        /** armies available for the single reinforcement action */
        public final int reinforcements;

        Problem(String text, List<Integer> goalTargets, int reinforcements) {
            this.text = text;
            this.goalTargets = goalTargets;
            this.reinforcements = reinforcements;
        }
    }

    private static final String ACTIONS =
            "        (define-action reinforce [?t] {\n"
          + "            :preconditions [ (mine ?t) (reinforce_pending) ]\n"
          + "            :additions     [ (boosted ?t) ]\n"
          + "            :deletions     [ (reinforce_pending) ]\n"
          + "        })\n"
          + "\n"
          + "        (define-action attack [?from ?to] {\n"
          + "            :preconditions [ (fresh ?from) (enemy ?to) (adjacent ?from ?to) (beats ?from ?to) ]\n"
          + "            :additions     [ (mine ?to) ]\n"
          + "            :deletions     [ (enemy ?to) (fresh ?from) ]\n"
          + "        })\n"
          + "\n"
          + "        (define-action attack_boosted [?from ?to] {\n"
          + "            :preconditions [ (fresh ?from) (boosted ?from) (enemy ?to) (adjacent ?from ?to) (beats_boosted ?from ?to) ]\n"
          + "            :additions     [ (mine ?to) ]\n"
          + "            :deletions     [ (enemy ?to) (fresh ?from) ]\n"
          + "        })\n";

    /** How many candidate attackers per goal territory are given to the planner (keeps the problem small). */
    static final int MAX_ATTACKERS_PER_TARGET = 2;

    private SpectraTurnTranslator() {
    }

    // ------------------------------------------------------------------ model

    /** Does an attacker with this many armies normally conquer a defender with that many? */
    static boolean beats(int attackerArmies, int defenderArmies) {
        return attackerArmies - 1 > defenderArmies;
    }

    /**
     * Builds the planning problem for the player's coming turn.
     *
     * @param state       current game state (should be at the player's deploy stage, so the reinforcement count is known)
     * @param playerId    the player the plan is for
     * @param maxTargets  maximum number of territories in the goal
     * @return the problem, or <code>null</code> when the player has no conquerable enemy territory
     */
    public static Problem build(State state, int playerId, int maxTargets) {
        Player me = state.getPlayer(playerId);
        int bonus = me.getUnassignedArmies();

        // frontier attackers and the enemies they touch
        Map<Integer, Country> attackers = new LinkedHashMap<Integer, Country>();
        Map<Integer, Country> enemies = new LinkedHashMap<Integer, Country>();
        List<int[]> borders = new ArrayList<int[]>();   // {attackerId, enemyId}
        for (Country c : sortedCountries(me.getOccupiedCountries())) {
            for (Country e : sortedCountries(c.getEnemyNeighbours())) {
                attackers.put(c.getCountryId(), c);
                enemies.put(e.getCountryId(), e);
                borders.add(new int[]{c.getCountryId(), e.getCountryId()});
            }
        }

        // static relations
        Map<String, Boolean> beats = new HashMap<String, Boolean>();
        Map<String, Boolean> beatsBoosted = new HashMap<String, Boolean>();
        for (int[] b : borders) {
            int a = attackers.get(b[0]).getTroops();
            int d = enemies.get(b[1]).getTroops();
            beats.put(key(b[0], b[1]), beats(a, d));
            beatsBoosted.put(key(b[0], b[1]), beats(a + bonus, d));
        }

        List<Integer> goal = chooseGoal(state, me, attackers, enemies, borders, beats, beatsBoosted, bonus, maxTargets);
        if (goal.isEmpty()) {
            return null;
        }

        // Spectra's run time explodes with the number of objects, so shrink the problem to what the goal needs:
        // the goal territories and, for each, a few of the strongest attackers that can reach it.
        for (int perTarget : new int[]{MAX_ATTACKERS_PER_TARGET, Integer.MAX_VALUE}) {
            Map<Integer, Country> keepAttackers = new LinkedHashMap<Integer, Country>();
            Map<Integer, Country> keepEnemies = new LinkedHashMap<Integer, Country>();
            List<int[]> keepBorders = new ArrayList<int[]>();
            for (int target : goal) {
                keepEnemies.put(target, enemies.get(target));
                List<int[]> candidates = new ArrayList<int[]>();
                for (int[] b : borders) {
                    if (b[1] == target && beatsBoosted.get(key(b[0], b[1]))) {
                        candidates.add(b);
                    }
                }
                final Map<Integer, Country> all = attackers;
                Collections.sort(candidates, new Comparator<int[]>() {
                    public int compare(int[] x, int[] y) {
                        int c = Integer.compare(all.get(y[0]).getTroops(), all.get(x[0]).getTroops());
                        return c != 0 ? c : Integer.compare(x[0], y[0]);
                    }
                });
                for (int i = 0; i < candidates.size() && i < perTarget; i++) {
                    int[] b = candidates.get(i);
                    keepAttackers.put(b[0], attackers.get(b[0]));
                    keepBorders.add(b);
                }
            }
            if (jointlyConquerable(goal, keepAttackers, keepBorders, beats, beatsBoosted, bonus > 0)) {
                return new Problem(render(state, playerId, keepAttackers, keepEnemies, keepBorders, beats,
                        beatsBoosted, bonus, goal), goal, bonus);
            }
        }

        return new Problem(render(state, playerId, attackers, enemies, borders, beats, beatsBoosted, bonus, goal),
                goal, bonus);
    }

    // ------------------------------------------------------------------ goal selection

    private static List<Integer> chooseGoal(State state, Player me, Map<Integer, Country> attackers,
                                            Map<Integer, Country> enemies, List<int[]> borders,
                                            Map<String, Boolean> beats, Map<String, Boolean> beatsBoosted,
                                            int bonus, int maxTargets) {
        // candidates: enemies that somebody could conquer at least with the reinforcement
        final Map<Integer, Double> score = new HashMap<Integer, Double>();
        for (Country e : enemies.values()) {
            boolean reachable = false;
            for (int[] b : borders) {
                if (b[1] == e.getCountryId() && beatsBoosted.get(key(b[0], b[1]))) {
                    reachable = true;
                    break;
                }
            }
            if (reachable) {
                score.put(e.getCountryId(), score(state, me, e));
            }
        }
        List<Integer> ranked = new ArrayList<Integer>(score.keySet());
        Collections.sort(ranked, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                int c = Double.compare(score.get(b), score.get(a));
                return c != 0 ? c : Integer.compare(a, b);
            }
        });

        List<Integer> goal = new ArrayList<Integer>();
        for (int target : ranked) {
            if (goal.size() >= maxTargets) {
                break;
            }
            List<Integer> trial = new ArrayList<Integer>(goal);
            trial.add(target);
            if (jointlyConquerable(trial, attackers, borders, beats, beatsBoosted, bonus > 0)) {
                goal = trial;
            }
        }
        return goal;
    }

    /**
     * Value of conquering an enemy territory: continent bonus weighted by how close the continent is to being
     * completed, with a small preference for weakly defended territories.
     */
    private static double score(State state, Player me, Country target) {
        double s = 1.0 - Math.min(target.getTroops(), 20) / 40.0;
        for (Continent k : state.getContinents()) {
            boolean inside = false;
            int notMine = 0;
            for (Country c : k.getCountries()) {
                if (c.getCountryId() == target.getCountryId()) {
                    inside = true;
                }
                if (c.getOwner() == null || c.getOwner().getID() != me.getID()) {
                    notMine++;
                }
            }
            if (inside) {
                s += k.getReinforcementValue() / (double) Math.max(1, notMine);
                if (notMine == 1) {
                    s += 5;  // completes the continent
                }
            }
        }
        return s;
    }

    /**
     * Pre-check that each goal territory can be given its own attacker, optionally with one attacker boosted by the
     * single reinforcement. This only validates solvability of the goal; choosing the reinforcement and the attackers is
     * left to the planner.
     */
    private static boolean jointlyConquerable(List<Integer> targets, Map<Integer, Country> attackers,
                                              List<int[]> borders, Map<String, Boolean> beats,
                                              Map<String, Boolean> beatsBoosted, boolean canBoost) {
        List<Integer> boostChoices = new ArrayList<Integer>();
        boostChoices.add(-1);
        if (canBoost) {
            boostChoices.addAll(attackers.keySet());
        }
        for (int boost : boostChoices) {
            if (assign(targets, 0, new ArrayList<Integer>(), boost, borders, beats, beatsBoosted)) {
                return true;
            }
        }
        return false;
    }

    private static boolean assign(List<Integer> targets, int idx, List<Integer> used, int boost, List<int[]> borders,
                                  Map<String, Boolean> beats, Map<String, Boolean> beatsBoosted) {
        if (idx == targets.size()) {
            return true;
        }
        int target = targets.get(idx);
        for (int[] b : borders) {
            if (b[1] != target || used.contains(b[0])) {
                continue;
            }
            Map<String, Boolean> rel = (b[0] == boost) ? beatsBoosted : beats;
            if (rel.get(key(b[0], b[1]))) {
                used.add(b[0]);
                if (assign(targets, idx + 1, used, boost, borders, beats, beatsBoosted)) {
                    return true;
                }
                used.remove(used.size() - 1);
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ rendering

    private static String render(State state, int playerId, Map<Integer, Country> attackers,
                                 Map<Integer, Country> enemies, List<int[]> borders,
                                 Map<String, Boolean> beats, Map<String, Boolean> beatsBoosted,
                                 int bonus, List<Integer> goal) {
        StringBuilder sb = new StringBuilder();
        sb.append("{:name \"risk turn p").append(playerId).append("\"\n");

        sb.append("    :background [\n");
        sb.append("        ; borders between my territories and enemy territories\n");
        for (int[] b : borders) {
            sb.append("        (adjacent ").append(sym(b[0])).append(' ').append(sym(b[1])).append(")\n");
        }
        sb.append("        ; (beats a b): a conquers b with the armies it has now\n");
        for (int[] b : borders) {
            if (beats.get(key(b[0], b[1]))) {
                sb.append("        (beats ").append(sym(b[0])).append(' ').append(sym(b[1])).append(")\n");
            }
        }
        sb.append("        ; (beats_boosted a b): a conquers b if it also receives the ").append(bonus).append(" reinforcements\n");
        for (int[] b : borders) {
            if (beatsBoosted.get(key(b[0], b[1]))) {
                sb.append("        (beats_boosted ").append(sym(b[0])).append(' ').append(sym(b[1])).append(")\n");
            }
        }
        sb.append("    ]\n\n");

        sb.append("    :actions [\n").append(ACTIONS).append("    ]\n\n");

        sb.append("    :start [\n");
        for (Country c : attackers.values()) {
            sb.append("        (mine ").append(sym(c.getCountryId())).append(") (fresh ").append(sym(c.getCountryId()))
                    .append(") ; ").append(c.getCountryName()).append(" (").append(c.getTroops()).append(")\n");
        }
        for (Country c : enemies.values()) {
            sb.append("        (enemy ").append(sym(c.getCountryId())).append(") ; ").append(c.getCountryName())
                    .append(" (").append(c.getTroops()).append(")\n");
        }
        if (bonus > 0) {
            sb.append("        (reinforce_pending)\n");
        }
        sb.append("    ]\n\n");

        sb.append("    :goal [");
        for (int t : goal) {
            sb.append(" (mine ").append(sym(t)).append(")");
        }
        sb.append(" ]\n}\n");
        return sb.toString();
    }

    private static String sym(int countryId) {
        return SpectraTranslator.countrySymbol(countryId);
    }

    private static String key(int a, int b) {
        return a + ">" + b;
    }

    private static List<Country> sortedCountries(Iterable<Country> countries) {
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
