package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import org.junit.Before;
import org.junit.Test;
import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.testHelper.TestGameStateFactory;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;

import static org.junit.Assert.*;

public class SpectraTranslatorTest {

    private State state;

    @Before
    public void setUp() {
        state = TestGameStateFactory.getTestGameState();
    }

    private static int count(List<String> facts, String prefix) {
        int n = 0;
        for (String f : facts) {
            if (f.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }

    @Test
    public void mapFactsDescribeTheWholeBoard() {
        List<String> facts = SpectraTranslator.mapFacts(state);
        assertEquals(42, count(facts, "(country "));
        assertEquals(6, count(facts, "(continent "));
        assertEquals(42, count(facts, "(in_continent "));
        assertEquals(6, count(facts, "(continent_bonus "));
        assertTrue(count(facts, "(adjacent ") > 0);
    }

    @Test
    public void bordersAreSymmetric() {
        List<String> facts = SpectraTranslator.mapFacts(state);
        for (String f : facts) {
            if (f.startsWith("(adjacent ")) {
                String[] parts = f.substring(1, f.indexOf(')')).split(" ");
                String reverse = "(adjacent " + parts[2] + " " + parts[1] + ")";
                assertTrue("missing " + reverse, facts.contains(reverse));
            }
        }
    }

    @Test
    public void everyCountryIsOwnedOnceWithTroops() {
        List<String> facts = SpectraTranslator.stateFacts(state);
        assertEquals(2, count(facts, "(player "));
        assertEquals(42, count(facts, "(owns "));
        assertEquals(42, count(facts, "(troops "));
        assertEquals(0, count(facts, "(unclaimed "));
        // player 0 has five artillery cards in the test state
        assertEquals(5, count(facts, "(has_card p0 "));
        assertEquals(5, count(facts, "(card_type "));
        assertEquals(1, count(facts, "(current_player "));
    }

    @Test
    public void unassignedStateReportsUnclaimedCountries() {
        State empty = TestGameStateFactory.unAssignedState();
        List<String> facts = SpectraTranslator.stateFacts(empty);
        assertEquals(42, count(facts, "(unclaimed "));
        assertEquals(0, count(facts, "(owns "));
    }

    @Test
    public void parenthesesAreBalanced() {
        for (String f : SpectraTranslator.toFacts(state)) {
            if (f.startsWith(";")) {
                continue;
            }
            String code = f.contains(" ;") ? f.substring(0, f.indexOf(" ;")) : f;
            int depth = 0;
            for (char ch : code.toCharArray()) {
                if (ch == '(') depth++;
                if (ch == ')') depth--;
                assertTrue("unbalanced: " + f, depth >= 0);
            }
            assertEquals("unbalanced: " + f, 0, depth);
        }
    }

    @Test
    public void backgroundBlockIsWellFormed() {
        String bg = SpectraTranslator.toBackground(state);
        assertTrue(bg.startsWith(":background ["));
        assertTrue(bg.endsWith("]"));
    }

    /**
     * Writes a runnable Spectra problem (background + a trivial goal) so the output can be validated
     * with the planner. Only runs when -Dspectra.out=path is supplied.
     */
    @Test
    public void writeProblemFileIfRequested() throws IOException {
        String out = System.getProperty("spectra.out");
        if (out == null) {
            return;
        }
        Country any = state.getAllCountries().iterator().next();
        String cs = SpectraTranslator.countrySymbol(any.getCountryId());
        String goal = "        (owns p0 " + cs + ")";
        String problem = SpectraTranslator.toProblem(state, "risk_background_check", "", "", goal);
        PrintWriter w = new PrintWriter(new File(out), "UTF-8");
        try {
            w.print(problem);
        } finally {
            w.close();
        }
    }
}
