package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import org.junit.Before;
import org.junit.Test;
import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.testHelper.TestGameStateFactory;

import java.util.List;

import static org.junit.Assert.*;

public class SpectraTurnTranslatorTest {

    private State state;

    @Before
    public void setUp() {
        state = TestGameStateFactory.getTestGameState();
        state.getPlayer(0).setUnassignedArmies(4);
    }

    @Test
    public void parsesSpectraPlanOutput() {
        String output = "--------------- Starting Spectra --------------- \n"
                + "risk turn proto\n"
                + "[(reinforce  c2)  (attack  c1 c4)  (attack_boosted  c2 c3)  ]\n"
                + "Time (ms): 35051\n";
        List<SpectraPlanner.Step> steps = SpectraPlanner.parsePlan(output);
        assertEquals(3, steps.size());
        assertEquals("reinforce", steps.get(0).action);
        assertEquals(java.util.Arrays.asList(2), steps.get(0).countries);
        assertEquals("attack", steps.get(1).action);
        assertEquals(java.util.Arrays.asList(1, 4), steps.get(1).countries);
        assertEquals("attack_boosted", steps.get(2).action);
        assertEquals(java.util.Arrays.asList(2, 3), steps.get(2).countries);
    }

    @Test
    public void emptyPlanParsesToNoSteps() {
        assertTrue(SpectraPlanner.parsePlan("name\n[]\nTime (ms): 5\n").isEmpty());
        assertTrue(SpectraPlanner.parsePlan("garbage only").isEmpty());
    }

    @Test
    public void buildsACompactProblemWithTheSimulationsActions() {
        SpectraTurnTranslator.Problem p = SpectraTurnTranslator.build(state, 0, 2);
        assertNotNull(p);
        assertEquals(4, p.reinforcements);
        assertTrue(p.goalTargets.size() >= 1 && p.goalTargets.size() <= 2);

        assertTrue(p.text.contains("(define-action reinforce [?t]"));
        assertTrue(p.text.contains("(define-action attack [?from ?to]"));
        assertTrue(p.text.contains("(define-action attack_boosted [?from ?to]"));
        assertTrue(p.text.contains("\n        (reinforce_pending)\n"));
        assertTrue(p.text.contains(":goal ["));

        // pruned to the goal: only the goal territories are enemies, and few attackers
        int enemyFacts = p.text.split("\\(enemy c", -1).length - 1;
        assertEquals(p.goalTargets.size(), enemyFacts);
        int attackerFacts = p.text.split("\\(fresh c", -1).length - 1;
        assertTrue("too many attackers: " + attackerFacts, attackerFacts <= 2 * p.goalTargets.size());

        // compact: frontier only, not the whole 42-country map
        assertFalse(p.text.contains("(country "));
        assertFalse(p.text.contains("(in_continent "));

        for (int target : p.goalTargets) {
            assertTrue("goal target must be an enemy", p.text.contains("(enemy c" + target + ")"));
            assertTrue(p.text.contains("(mine c" + target + ")"));
            Country c = state.getCountryByID(target);
            assertNotEquals("goal must not be our own territory", 0, c.getOwner().getID());
        }
    }

    @Test
    public void noReinforcementsMeansNoReinforceFact() {
        state.getPlayer(0).setUnassignedArmies(0);
        SpectraTurnTranslator.Problem p = SpectraTurnTranslator.build(state, 0, 2);
        if (p != null) {
            assertFalse(p.text.contains("\n        (reinforce_pending)\n"));
        }
    }

    @Test
    public void conquestThresholdIsAttackersMinusOneAgainstDefenders() {
        assertTrue(SpectraTurnTranslator.beats(5, 3));
        assertFalse(SpectraTurnTranslator.beats(4, 3));
        assertFalse(SpectraTurnTranslator.beats(1, 0));
    }

    /**
     * Runs the real planner on the translated state and checks the plan is legal in the game state.
     * Slow (about a minute), so only runs with -Dspectra.live=true.
     */
    @Test
    public void liveSpectraPlanIsLegal() {
        if (!Boolean.getBoolean("spectra.live")) {
            return;
        }
        SpectraTurnTranslator.Problem p = SpectraTurnTranslator.build(state, 0, 2);
        assertNotNull(p);
        SpectraPlanner planner = new SpectraPlanner();
        assertTrue("spectra runner jar not found", planner.isAvailable());

        List<SpectraPlanner.Step> plan = planner.plan(p.text, "unit_test");
        assertNotNull("spectra timed out or failed", plan);
        assertFalse("spectra returned an empty plan", plan.isEmpty());

        for (SpectraPlanner.Step step : plan) {
            if (step.action.equals("reinforce")) {
                assertEquals(0, state.getCountryByID(step.countries.get(0)).getOwner().getID());
            } else {
                Country from = state.getCountryByID(step.countries.get(0));
                Country to = state.getCountryByID(step.countries.get(1));
                assertEquals(0, from.getOwner().getID());
                assertNotEquals(0, to.getOwner().getID());
            }
        }
        // every goal territory must be the destination of some attack
        for (int target : p.goalTargets) {
            boolean attacked = false;
            for (SpectraPlanner.Step step : plan) {
                if (!step.action.equals("reinforce") && step.countries.get(1) == target) {
                    attacked = true;
                }
            }
            assertTrue("plan never attacks goal territory " + target, attacked);
        }
    }
}
