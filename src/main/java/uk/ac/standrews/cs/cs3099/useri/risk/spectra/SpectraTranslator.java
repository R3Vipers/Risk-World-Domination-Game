package uk.ac.standrews.cs.cs3099.useri.risk.spectra;

import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Continent;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Player;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.RiskCard;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.RiskCardType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Translates a Risk {@link State} into the <code>:background</code> section of a Spectra planning problem
 * (an EDN vector of first-order formulae).
 *
 * <p>Naming scheme (all lower-case constants, as Spectra expects):</p>
 * <ul>
 *   <li>countries: <code>c&lt;id&gt;</code> (e.g. <code>c0</code>), continents: <code>cont&lt;id&gt;</code>,
 *       players: <code>p&lt;id&gt;</code>, cards: <code>card&lt;id&gt;</code></li>
 * </ul>
 *
 * <p>Facts emitted:</p>
 * <pre>
 * Map topology (static):
 *   (country c0)  (continent cont0)  (adjacent c0 c1)  (in_continent c0 cont0)  (continent_bonus cont0 5)
 * Game state (dynamic):
 *   (player p0)  (owns p0 c0)  (troops c0 3)  (unclaimed c7)  (reserve p0 4)
 *   (has_card p0 card7)  (card_type card7 infantry)
 *   (current_player p0)  (game_phase setup|play)  (turn_stage trading|deploying|battles|get_card|fortify|finish)
 *   (card_sets_traded 2)  (attack_capture_pending c1 c2 3)  (deploy_bonus c4)
 * </pre>
 *
 * <p>The output is deliberately split into a static map section and a dynamic state section
 * so that the dynamic part can later be moved into <code>:start</code> if desired.</p>
 *
 * <p>Note: the translation is all-knowing - it includes every player's cards. Filter by player if
 * hidden information matters for a given planner.</p>
 */
public final class SpectraTranslator {

    private static final String INDENT = "        ";

    private SpectraTranslator() {
    }

    // ---------------------------------------------------------------- symbol helpers

    public static String countrySymbol(int id) {
        return "c" + id;
    }

    public static String continentSymbol(int id) {
        return "cont" + id;
    }

    public static String playerSymbol(int id) {
        return "p" + id;
    }

    public static String cardSymbol(int id) {
        return "card" + id;
    }

    static String cardTypeSymbol(RiskCardType type) {
        // TYPE_INFANTRY -> infantry
        return type.toString().substring("TYPE_".length()).toLowerCase();
    }

    static String stageSymbol(Object stage) {
        // STAGE_GET_CARD -> get_card
        return stage.toString().substring("STAGE_".length()).toLowerCase();
    }

    // ---------------------------------------------------------------- public API

    /**
     * @return the map topology facts only (independent of who owns what).
     */
    public static List<String> mapFacts(State state) {
        List<String> facts = new ArrayList<String>();

        List<Country> countries = sortedCountries(state);
        List<Continent> continents = sortedContinents(state);

        facts.add("; ---- map: countries");
        for (Country c : countries) {
            facts.add("(country " + countrySymbol(c.getCountryId()) + ")" + nameComment(c.getCountryName()));
        }

        facts.add("; ---- map: continents");
        for (Continent k : continents) {
            facts.add("(continent " + continentSymbol(k.getId()) + ")" + nameComment(k.getName()));
        }

        facts.add("; ---- map: continent membership and bonus armies");
        for (Continent k : continents) {
            for (Country c : sortedCountries(k.getCountries())) {
                facts.add("(in_continent " + countrySymbol(c.getCountryId()) + " "
                        + continentSymbol(k.getId()) + ")");
            }
            facts.add("(continent_bonus " + continentSymbol(k.getId()) + " " + k.getReinforcementValue() + ")");
        }

        facts.add("; ---- map: borders (both directions)");
        for (Country c : countries) {
            for (Country n : sortedCountries(c.getNeighbours())) {
                facts.add("(adjacent " + countrySymbol(c.getCountryId()) + " "
                        + countrySymbol(n.getCountryId()) + ")");
            }
        }

        return facts;
    }

    /**
     * @return the game state facts only (players, ownership, troops, cards, turn information).
     */
    public static List<String> stateFacts(State state) {
        List<String> facts = new ArrayList<String>();

        List<Player> players = sortedPlayers(state);

        facts.add("; ---- state: players");
        for (Player p : players) {
            String nameComment = p.getName() == null ? "" : nameComment(p.getName());
            facts.add("(player " + playerSymbol(p.getID()) + ")" + nameComment);
        }

        facts.add("; ---- state: territory ownership and troops");
        for (Country c : sortedCountries(state)) {
            String cs = countrySymbol(c.getCountryId());
            if (c.getOwner() == null) {
                facts.add("(unclaimed " + cs + ")");
            } else {
                facts.add("(owns " + playerSymbol(c.getOwner().getID()) + " " + cs + ")");
                facts.add("(troops " + cs + " " + Math.max(0, c.getTroops()) + ")");
            }
        }

        facts.add("; ---- state: reserve armies waiting to be placed");
        for (Player p : players) {
            facts.add("(reserve " + playerSymbol(p.getID()) + " " + p.getUnassignedArmies() + ")");
        }

        facts.add("; ---- state: cards held");
        for (Player p : players) {
            List<RiskCard> cards = new ArrayList<RiskCard>(p.getCards());
            Collections.sort(cards, new Comparator<RiskCard>() {
                public int compare(RiskCard a, RiskCard b) {
                    return Integer.compare(a.getCardID(), b.getCardID());
                }
            });
            for (RiskCard card : cards) {
                facts.add("(has_card " + playerSymbol(p.getID()) + " " + cardSymbol(card.getCardID()) + ")");
                facts.add("(card_type " + cardSymbol(card.getCardID()) + " " + cardTypeSymbol(card.getType()) + ")");
            }
        }

        facts.add("; ---- state: turn information");
        if (state.getCurrentPlayer() != null) {
            facts.add("(current_player " + playerSymbol(state.getCurrentPlayer().getID()) + ")");
        }
        facts.add("(game_phase " + (state.isPreGamePlay() ? "setup" : "play") + ")");
        if (!state.isPreGamePlay()) {
            facts.add("(turn_stage " + stageSymbol(state.getTurnStage()) + ")");
        }
        facts.add("(card_sets_traded " + state.getCardSetstradedIn() + ")");

        if (state.isAttackCaptureNeeded()) {
            facts.add("(attack_capture_pending "
                    + countrySymbol(state.getAttackCaptureOrigin().getCountryId()) + " "
                    + countrySymbol(state.getAttackCaptureDestination().getCountryId()) + " "
                    + state.getAttackCaptureMinimumArmiesToMove() + ")");
        }

        if (state.getSetOfCountriesWhereAtLeastOneNeedsToBeDeployedTo() != null) {
            for (Country c : sortedCountries(state.getSetOfCountriesWhereAtLeastOneNeedsToBeDeployedTo())) {
                facts.add("(deploy_bonus " + countrySymbol(c.getCountryId()) + ")");
            }
        }

        return facts;
    }

    /**
     * @return every fact (map first, then game state) as separate lines. Comment lines start with ';'.
     */
    public static List<String> toFacts(State state) {
        List<String> facts = new ArrayList<String>();
        facts.addAll(mapFacts(state));
        facts.addAll(stateFacts(state));
        return facts;
    }

    /**
     * @return the whole <code>:background [ ... ]</code> block, ready to paste into a Spectra problem file.
     */
    public static String toBackground(State state) {
        StringBuilder sb = new StringBuilder();
        sb.append(":background [\n");
        for (String fact : toFacts(state)) {
            sb.append(INDENT).append(fact).append('\n');
        }
        sb.append("    ]");
        return sb.toString();
    }

    /**
     * Builds a complete, runnable Spectra problem around the translated background.
     *
     * @param name    problem name
     * @param actions the <code>:actions</code> vector contents (may be empty)
     * @param start   the <code>:start</code> vector contents (may be empty)
     * @param goal    the <code>:goal</code> vector contents
     */
    public static String toProblem(State state, String name, String actions, String start, String goal) {
        StringBuilder sb = new StringBuilder();
        sb.append("{:name \"").append(name).append("\"\n");
        sb.append("    ").append(toBackground(state)).append("\n\n");
        sb.append("    :actions [\n").append(actions).append("\n    ]\n\n");
        sb.append("    :start [\n").append(start).append("\n    ]\n\n");
        sb.append("    :goal [\n").append(goal).append("\n    ]\n}\n");
        return sb.toString();
    }

    // ---------------------------------------------------------------- internals

    private static String nameComment(String name) {
        if (name == null) {
            return "";
        }
        return " ; " + name.replace('\n', ' ').replace('\r', ' ');
    }

    private static List<Country> sortedCountries(State state) {
        return sortedCountries(state.getAllCountries());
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

    private static List<Continent> sortedContinents(State state) {
        List<Continent> list = new ArrayList<Continent>(state.getContinents());
        Collections.sort(list, new Comparator<Continent>() {
            public int compare(Continent a, Continent b) {
                return Integer.compare(a.getId(), b.getId());
            }
        });
        return list;
    }

    private static List<Player> sortedPlayers(State state) {
        List<Player> list = new ArrayList<Player>(state.getPlayers());
        Collections.sort(list, new Comparator<Player>() {
            public int compare(Player a, Player b) {
                return Integer.compare(a.getID(), b.getID());
            }
        });
        return list;
    }
}
