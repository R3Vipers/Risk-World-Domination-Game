package uk.ac.standrews.cs.cs3099.useri.risk.clients.AI;

import uk.ac.standrews.cs.cs3099.useri.risk.game.State;
import uk.ac.standrews.cs.cs3099.useri.risk.game.TurnStage;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.Country;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.CountrySet;
import uk.ac.standrews.cs.cs3099.useri.risk.game.gameModel.RiskCard;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.AttackCaptureCommand;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.AttackCommand;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.Command;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.DeployCommand;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.DeployTuple;
import uk.ac.standrews.cs.cs3099.useri.risk.protocol.commands.DrawCardCommand;

import java.util.ArrayList;
import java.util.Random;

/**
 * "RiskSim" AI: a Java port of the strategy in the friend-supplied Clojure simulation (spectra/my_problems/RISKAI.txt).
 *
 * The Clojure simulation only defines two decisions, and those are reproduced here:
 * <ul>
 *   <li><b>Reinforce</b> - every reinforcement army is placed on a single randomly chosen territory the player owns.</li>
 *   <li><b>Attack</b> - a uniformly random valid attack (own territory with more than one army against an adjacent
 *       enemy territory), repeated at most {@link #MAX_ATTACKS_PER_TURN} times per turn. After a conquest only the
 *       minimum number of armies is moved in (the simulation moves exactly one).</li>
 * </ul>
 *
 * Everything the simulation does not define (initial country claiming/placement, trading in cards, drawing a card,
 * fortifying) is delegated to {@link GreyhoundAIClient}, which this class extends.
 */
public class RiskSimAIClient extends GreyhoundAIClient {

    /** Same cap as the simulation's <code>(attack-phase state 3)</code>. */
    public static final int MAX_ATTACKS_PER_TURN = 3;

    private final Random random = new Random();

    private int attacksThisTurn = 0;

    public RiskSimAIClient(State gameState) {
        super(gameState);
    }

    @Override
    public synchronized Command popCommand() {

        // Conquest: the simulation moves the bare minimum into the captured territory.
        if (gameState.isAttackCaptureNeeded()) {
            Country origin = gameState.getAttackCaptureOrigin();
            Country destination = gameState.getAttackCaptureDestination();
            int armies = Math.min(gameState.getAttackCaptureMinimumArmiesToMove(), origin.getTroops() - 1);
            return new AttackCaptureCommand(origin.getCountryId(), destination.getCountryId(), armies, playerId);
        }

        if (!gameState.isPreGamePlay()) {
            TurnStage stage = gameState.getTurnStage();
            if (stage == TurnStage.STAGE_TRADING) {
                attacksThisTurn = 0;
            } else if (stage == TurnStage.STAGE_DEPLOYING) {
                attacksThisTurn = 0;
                return reinforce();
            } else if (stage == TurnStage.STAGE_BATTLES) {
                return attackOrEndPhase();
            }
        }

        // setup, card trading, card draw and fortify are not part of the simulation
        return super.popCommand();
    }

    /**
     * Simulation's <code>reinforce</code>: all armies to one random owned territory.
     * The game's "must place at least 2 on a traded-in card's country" rule is honoured on top of that.
     */
    private Command reinforce() {
        ArrayList<Country> owned = new ArrayList<Country>();
        for (Country c : getPlayer().getOccupiedCountries()) {
            owned.add(c);
        }
        return reinforce(owned.get(random.nextInt(owned.size())));
    }

    /**
     * Deploys every reinforcement army to the given territory (plus the forced traded-card placement, if any).
     */
    protected Command reinforce(Country target) {
        int armies = getPlayer().getUnassignedArmies();

        ArrayList<DeployTuple> tuples = new ArrayList<DeployTuple>();
        CountrySet mustDeployTo = gameState.getSetOfCountriesWhereAtLeastOneNeedsToBeDeployedTo();
        if (mustDeployTo != null && !mustDeployTo.getIDList().isEmpty()
                && mustDeployTo.getIDList().get(0) != target.getCountryId()) {
            Country forced = mustDeployTo.get(mustDeployTo.getIDList().get(0));
            int forcedArmies = Math.min(2, armies);
            tuples.add(new DeployTuple(forced.getCountryId(), forcedArmies));
            armies -= forcedArmies;
        }
        if (armies > 0) {
            tuples.add(new DeployTuple(target.getCountryId(), armies));
        }

        System.out.println("  [RiskSim] player " + playerId + " reinforces "
                + target.getCountryName() + " with " + getPlayer().getUnassignedArmies() + " armies");
        return new DeployCommand(tuples, playerId);
    }

    /**
     * Simulation's <code>attack-phase</code>: pick a random valid attack until the per-turn cap is reached or none
     * is left, then end the battle stage.
     */
    private Command attackOrEndPhase() {
        if (attacksThisTurn < MAX_ATTACKS_PER_TURN) {
            ArrayList<AttackCommand> options = new ArrayList<AttackCommand>();
            for (Country from : getPlayer().getOccupiedCountries()) {
                if (from.getTroops() <= 1) {
                    continue;
                }
                int dice = Math.min(3, from.getTroops() - 1);
                for (Country to : from.getEnemyNeighbours()) {
                    options.add(new AttackCommand(from.getCountryId(), to.getCountryId(), dice, playerId));
                }
            }
            if (!options.isEmpty()) {
                attacksThisTurn++;
                return options.get(random.nextInt(options.size()));
            }
        }
        return endAttackPhase();
    }

    /**
     * Leaves the battle stage the way the other AIs do: claim a card if one was earned, otherwise fortify
     * (which also ends the turn).
     */
    protected Command endAttackPhase() {
        if (gameState.wonBattle()) {
            RiskCard card = gameState.peekCard();
            if (card != null) {
                return new DrawCardCommand(card.getCardID(), playerId);
            }
        }
        ArrayList<Command> fortify = getAllPossibleFortifyCommands();
        return fortify.get(random.nextInt(fortify.size()));
    }
}
