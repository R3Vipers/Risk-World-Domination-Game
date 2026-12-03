package uk.ac.standrews.cs.cs3099.useri.risk.clients.AI;

import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.TurnStage;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Player;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.AttackCommand;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.Command;
import uk.ac.standrews.cs.cs3099.useri.risk.spectra.SpectraPlanner;
import uk.ac.standrews.cs.cs3099.useri.risk.spectra.SpectraStepTranslator;

import java.util.List;

/**
 * AI that lets the Spectra planner make its reinforcement and attack decisions, <b>one decision at a time</b>.
 *
 * <ul>
 *   <li><b>Reinforcing</b>: once per turn Spectra is asked which territory should receive the reinforcements.</li>
 *   <li><b>Attacking</b>: Spectra is asked for the next attack (attacker and target). The attack is repeated while it
 *       still beats the defenders; then the board is re-read and Spectra is asked again. The phase ends when there is
 *       no favorable attack left, or Spectra answers that nothing is worthwhile.</li>
 * </ul>
 * See {@link SpectraStepTranslator} for how the board is described to Spectra.
 *
 * <p>Everything Spectra is not asked about - setup, card trading, drawing, fortifying, moving armies into a conquered
 * territory - comes from {@link RiskSimAIClient} / Greyhound.</p>
 *
 * <p>Everything is logged to <code>spectra_ai.log</code> (console as well): the options given to Spectra, its answer and
 * timing, every command sent, and the result of every attack. The raw problems and answers are kept in
 * <code>spectra_logs/</code>.</p>
 */
public class SpectraAIClient extends RiskSimAIClient {

    /** Safety net against endless attack loops within one turn. */
    static final int MAX_ATTACK_DECISIONS_PER_TURN = 40;

    private final SpectraPlanner planner = new SpectraPlanner();

    private int turnNumber = 0;
    private int attackDecisions = 0;
    private boolean reinforceDecided = false;
    private Integer reinforceTarget = null;

    /** the attack (origin id, target id) currently being pressed */
    private int[] currentAttack = null;

    /** board before the last attack command, to log its result on the next call */
    private int[] lastAttackSnapshot = null;   // {from, to, fromTroops, toTroops, toOwner}

    public SpectraAIClient(State gameState) {
        super(gameState);
    }

    @Override
    public synchronized Command popCommand() {
        logLastAttackResult();
        Command command = decide();
        log("COMMAND " + command.toJSONString());
        return command;
    }

    private Command decide() {
        if (gameState.isAttackCaptureNeeded()) {
            log("conquered a territory; moving armies in (RiskSim rule: minimum)");
            return super.popCommand();
        }
        if (gameState.isPreGamePlay()) {
            return super.popCommand();
        }

        TurnStage stage = gameState.getTurnStage();
        if (stage == TurnStage.STAGE_TRADING) {
            startTurn();
        } else if (stage == TurnStage.STAGE_DEPLOYING) {
            Command deploy = reinforceStep();
            if (deploy != null) {
                return deploy;
            }
        } else if (stage == TurnStage.STAGE_BATTLES) {
            return attackStep();
        }
        return super.popCommand();
    }

    // ------------------------------------------------------------------ turn bookkeeping

    private void startTurn() {
        turnNumber++;
        attackDecisions = 0;
        reinforceDecided = false;
        reinforceTarget = null;
        currentAttack = null;
        log("===== TURN " + turnNumber + " (trading stage) =====  " + boardSummary());
    }

    private String boardSummary() {
        StringBuilder sb = new StringBuilder();
        for (Player p : gameState.getPlayers()) {
            int armies = 0;
            for (Country c : p.getOccupiedCountries()) {
                armies += Math.max(0, c.getTroops());
            }
            sb.append(p.getID() == playerId ? "ME" : "p" + p.getID()).append('=')
                    .append(p.getOccupiedCountries().size()).append(" countries/").append(armies).append(" armies  ");
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ reinforcing

    /** Asks Spectra where to reinforce (once per turn; retries reuse the answer). */
    private Command reinforceStep() {
        if (!reinforceDecided) {
            reinforceDecided = true;
            reinforceTarget = askReinforce();
        }
        if (reinforceTarget != null) {
            Country target = gameState.getCountryByID(reinforceTarget);
            if (target != null && target.getOwner() != null && target.getOwner().getID() == playerId) {
                return reinforce(target);
            }
            log("reinforcement target c" + reinforceTarget + " is not ours any more; using fallback");
        }
        return null;
    }

    private Integer askReinforce() {
        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildReinforce(gameState, playerId);
        if (d == null) {
            log("REINFORCE: nothing to decide (no armies or no frontier); fallback");
            return null;
        }
        log("REINFORCE: asking Spectra, tier '" + d.tier + "', " + d.optionCount + " option(s): " + d.options);
        List<SpectraPlanner.Step> steps = planner.plan(d.text, "p" + playerId + "_reinforce_t" + turnNumber);
        if (steps == null) {
            log("REINFORCE: Spectra timed out / failed; fallback");
            return null;
        }
        for (SpectraPlanner.Step step : steps) {
            if (step.action.equals("reinforce") && step.countries.size() == 1) {
                log("REINFORCE: Spectra chose c" + step.countries.get(0) + " after " + planner.getLastDurationMs() + " ms");
                return step.countries.get(0);
            }
        }
        log("REINFORCE: Spectra found nothing; fallback");
        return null;
    }

    // ------------------------------------------------------------------ attacking

    private Command attackStep() {
        // keep pressing the current attack while it still beats the defenders
        if (currentAttack != null) {
            Country from = gameState.getCountryByID(currentAttack[0]);
            Country to = gameState.getCountryByID(currentAttack[1]);
            if (canPress(from, to)) {
                return attack(from, to);
            }
            log("ATTACK c" + currentAttack[0] + "->c" + currentAttack[1] + " finished: "
                    + describeEnd(from, to));
            currentAttack = null;
        }

        if (attackDecisions >= MAX_ATTACK_DECISIONS_PER_TURN) {
            log("ATTACK: decision limit reached; ending attack phase");
            return endAttackPhase();
        }

        SpectraStepTranslator.Decision d = SpectraStepTranslator.buildAttack(gameState, playerId);
        if (d == null) {
            log("ATTACK: no favorable attack left; ending attack phase");
            return endAttackPhase();
        }
        attackDecisions++;
        log("ATTACK decision #" + attackDecisions + ": asking Spectra, tier '" + d.tier + "', "
                + d.optionCount + " option(s): " + d.options);
        List<SpectraPlanner.Step> steps = planner.plan(d.text, "p" + playerId + "_attack_t" + turnNumber
                + "_" + attackDecisions);
        if (steps == null) {
            log("ATTACK: Spectra timed out / failed; ending attack phase");
            return endAttackPhase();
        }
        for (SpectraPlanner.Step step : steps) {
            if (step.action.equals("attack") && step.countries.size() == 2) {
                Country from = gameState.getCountryByID(step.countries.get(0));
                Country to = gameState.getCountryByID(step.countries.get(1));
                if (canPress(from, to)) {
                    log("ATTACK: Spectra chose " + from.getCountryName() + "(" + from.getTroops() + ") -> "
                            + to.getCountryName() + "(" + to.getTroops() + ") after "
                            + planner.getLastDurationMs() + " ms");
                    currentAttack = new int[]{from.getCountryId(), to.getCountryId()};
                    return attack(from, to);
                }
                log("ATTACK: Spectra's choice c" + step.countries.get(0) + "->c" + step.countries.get(1)
                        + " is not legal on the live board; ending attack phase");
                return endAttackPhase();
            }
        }
        log("ATTACK: Spectra found nothing worthwhile (FAILED); ending attack phase");
        return endAttackPhase();
    }

    private Command attack(Country from, Country to) {
        int dice = Math.min(3, from.getTroops() - 1);
        lastAttackSnapshot = new int[]{from.getCountryId(), to.getCountryId(), from.getTroops(), to.getTroops(),
                to.getOwner().getID()};
        return new AttackCommand(from.getCountryId(), to.getCountryId(), dice, playerId);
    }

    /** True while the origin is ours, the target is still an enemy neighbour and the odds still favor us. */
    private boolean canPress(Country from, Country to) {
        if (from == null || to == null || from.getOwner() == null || to.getOwner() == null) {
            return false;
        }
        if (from.getOwner().getID() != playerId || to.getOwner().getID() == playerId) {
            return false;
        }
        if (from.getTroops() <= 1 || !SpectraStepTranslator.beats(from.getTroops(), to.getTroops())) {
            return false;
        }
        for (Country enemy : from.getEnemyNeighbours()) {
            if (enemy.getCountryId() == to.getCountryId()) {
                return true;
            }
        }
        return false;
    }

    private String describeEnd(Country from, Country to) {
        if (to.getOwner().getID() == playerId) {
            return "conquered " + to.getCountryName();
        }
        if (from.getOwner().getID() != playerId) {
            return "origin lost";
        }
        return "odds no longer favorable (" + from.getCountryName() + " " + from.getTroops() + " vs "
                + to.getCountryName() + " " + to.getTroops() + ")";
    }

    // ------------------------------------------------------------------ logging

    /** Logs what the previous attack command did to the board. */
    private void logLastAttackResult() {
        if (lastAttackSnapshot == null) {
            return;
        }
        int[] s = lastAttackSnapshot;
        lastAttackSnapshot = null;
        Country from = gameState.getCountryByID(s[0]);
        Country to = gameState.getCountryByID(s[1]);
        if (from == null || to == null || from.getOwner() == null || to.getOwner() == null) {
            return;
        }
        boolean conquered = to.getOwner().getID() == playerId && s[4] != playerId;
        log("RESULT attack " + from.getCountryName() + " -> " + to.getCountryName() + ": attacker "
                + s[2] + " -> " + from.getTroops() + ", defender " + s[3] + " -> "
                + (conquered ? "0 (CONQUERED)" : String.valueOf(to.getTroops())));
    }

    private void log(String message) {
        SpectraPlanner.log("[Spectra AI p" + playerId + "] " + message);
    }
}
