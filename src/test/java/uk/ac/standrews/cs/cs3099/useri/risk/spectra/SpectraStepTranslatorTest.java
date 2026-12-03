package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import org.junit.Before;
import org.junit.Test;
import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.testHelper.TestGameStateFactory;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public class SpectraStepTranslatorTest {

    private State state;

    @Before
    public void setUp() {
        state = TestGameStateFactory.getTestGameState();
        state.getPlayer(0).setUnassignedArmies(4);
    }

    private void setTroops(int countryId, int troops) {
        state.getCountryByID(countryId).setTroops(troops);
    }

    @Test
    public void attackDecisionOffersOnlyLegalFavorableEdges() {
        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildAttack(state, 0);
        if (d == null) {
            return; // no favorable edge in the fixture: covered by noFavorableAttackGivesNull
        }
        assertEquals("attack", d.kind);
        assertTrue(d.text.contains("(define-action attack [?from ?to]"));
        assertTrue(d.text.contains("(attacked ?a ?b)"));
        assertTrue(d.optionCount >= 1 && d.optionCount <= SpectraStepTranslator.MAX_TARGETS
                * SpectraStepTranslator.MAX_ATTACKERS_PER_TARGET);

        // every (adjacent a b) fact the problem lists must be a real attack: ours -> enemy neighbour that we beat
        Matcher m = Pattern.compile("\\(adjacent c(\\d+) c(\\d+)\\)").matcher(d.text);
        int seen = 0;
        while (m.find()) {
            Country from = state.getCountryByID(Integer.parseInt(m.group(1)));
            Country to = state.getCountryByID(Integer.parseInt(m.group(2)));
            if (from.getOwner().getID() == 0 && to.getOwner().getID() != 0) {
                seen++;
                assertTrue(SpectraStepTranslator.beats(from.getTroops(), to.getTroops()));
            }
        }
        assertTrue(seen >= 1);
    }

    @Test
    public void noFavorableAttackGivesNull() {
        for (Country c : state.getPlayer(0).getOccupiedCountries()) {
            c.setTroops(1);
        }
        assertNull(SpectraStepTranslator.buildAttack(state, 0));
    }

    @Test
    public void strongArmiesProduceADecisionForTheirTarget() {
        // make one of our countries with an enemy neighbour overwhelmingly strong
        for (Country c : state.getPlayer(0).getOccupiedCountries()) {
            c.setTroops(1);
        }
        Country mine = null;
        Country enemy = null;
        for (Country c : state.getPlayer(0).getOccupiedCountries()) {
            if (!c.getEnemyNeighbours().isEmpty()) {
                mine = c;
                enemy = c.getEnemyNeighbours().iterator().next();
                break;
            }
        }
        assertNotNull(mine);
        enemy.setTroops(1);
        mine.setTroops(30);

        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildAttack(state, 0);
        assertNotNull(d);
        assertTrue(d.text.contains("c" + mine.getCountryId()));
        assertTrue(d.text.contains("c" + enemy.getCountryId()));
        assertTrue(d.options.contains("c" + enemy.getCountryId()));
    }

    @Test
    public void reinforceDecisionOffersOnlyOurFrontierCountries() {
        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildReinforce(state, 0);
        assertNotNull(d);
        assertEquals("reinforce", d.kind);
        assertTrue(d.text.contains("(define-action reinforce [?t]"));
        assertTrue(d.text.contains("(reinforced ?t)"));
        assertTrue(d.optionCount >= 1 && d.optionCount <= SpectraStepTranslator.MAX_REINFORCE_CANDIDATES);

        Matcher m = Pattern.compile("\\(" + d.tier + " c(\\d+)\\)").matcher(d.text);
        int seen = 0;
        while (m.find()) {
            seen++;
            Country c = state.getCountryByID(Integer.parseInt(m.group(1)));
            assertEquals(0, c.getOwner().getID());
            assertFalse("reinforce candidate must border an enemy", c.getEnemyNeighbours().isEmpty());
        }
        assertEquals(d.optionCount, seen);
    }

    @Test
    public void noReinforcementsGivesNullReinforceDecision() {
        state.getPlayer(0).setUnassignedArmies(0);
        assertNull(SpectraStepTranslator.buildReinforce(state, 0));
    }

    @Test
    public void conquestThreshold() {
        assertTrue(SpectraStepTranslator.beats(5, 3));
        assertFalse(SpectraStepTranslator.beats(4, 3));
        assertFalse(SpectraStepTranslator.beats(1, 0));
    }

    @Test
    public void parserReadsSingleAttackStep() {
        List<SpectraPlanner.Step> steps = SpectraPlanner.parsePlan("name\n[(attack  c3 c12)  ]\nTime (ms): 21000\n");
        assertEquals(1, steps.size());
        assertEquals("attack", steps.get(0).action);
        assertEquals(java.util.Arrays.asList(3, 12), steps.get(0).countries);
        assertTrue(SpectraPlanner.parsePlan("name\nFAILED\nTime (ms): 21000\n").isEmpty());
    }

    /** Runs the real planner for one attack decision; only with -Dspectra.live=true (about half a minute). */
    @Test
    public void liveSpectraPicksALegalAttack() {
        if (!Boolean.getBoolean("spectra.live")) {
            return;
        }
        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildAttack(state, 0);
        assertNotNull(d);
        SpectraPlanner planner = new SpectraPlanner();
        assertTrue(planner.isAvailable());
        List<SpectraPlanner.Step> steps = planner.plan(d.text, "unit_step");
        assertNotNull(steps);
        assertEquals(1, steps.size());
        Country from = state.getCountryByID(steps.get(0).countries.get(0));
        Country to = state.getCountryByID(steps.get(0).countries.get(1));
        assertEquals(0, from.getOwner().getID());
        assertNotEquals(0, to.getOwner().getID());
        assertTrue(SpectraStepTranslator.beats(from.getTroops(), to.getTroops()));
    }
}
