package uk.ac.standrews.cs.cs3099.useri.risk.clients.AI;

import org.junit.Test;
import uk.ac.standrews.cs.cs3099.useri.risk.clients.Client;
import uk.ac.standrews.cs.cs3099.useri.risk.game.GameEngineLocal;
import uk.ac.standrews.cs.cs3099.useri.risk.main.AIApp;

import java.util.ArrayList;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Plays complete local games with RiskSim against other AIs to make sure the hybrid never wedges the engine.
 */
public class RiskSimAIClientTest {

    @Test
    public void isRegisteredWithTheLobby() {
        assertTrue(AIApp.getListOfAvailableAIs().contains("RiskSim"));
        assertNotNull(AIApp.createAiClient("RiskSim"));
    }

    private void playGames(String opponent, int games) {
        for (int i = 0; i < games; i++) {
            ArrayList<Client> clients = new ArrayList<Client>();
            clients.add(AIApp.createAiClient("RiskSim"));
            clients.add(AIApp.createAiClient(opponent));
            for (int j = 0; j < clients.size(); j++) {
                clients.get(j).setPlayerId(j);
            }
            GameEngineLocal engine = new GameEngineLocal();
            engine.initialise(clients);
            engine.run(3000, 20);
            int rank = engine.getPlayerRank(0);
            assertTrue("rank should be 1 or 2 but was " + rank, rank == 1 || rank == 2);
        }
    }

    @Test(timeout = 180000)
    public void playsFullGamesAgainstGreyhound() {
        playGames("Greyhound", 3);
    }

    @Test(timeout = 180000)
    public void playsFullGamesAgainstChihuahua() {
        playGames("Chihuahua", 3);
    }
}
