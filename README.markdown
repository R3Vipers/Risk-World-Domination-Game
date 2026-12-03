# Risk - World Domination Game

### Fully-featured java server with web-client implementation

- Host a game.
- Connect to a game over a network.
- Play as an A.I.


### Get Started
1. Clone this Repository or Download as a zip.
2. Run release/v1/Risk.jar either by double clicking on file or running java -jar Risk.jar
3. The java game engine will start and automatically open the game join/host screen in your web browser (shown below):
![Image of Join/Host Screen](https://github.com/AlexWilton/Risk-World-Domination-Game/raw/master/images/Host-Join-Screen.jpg)

### Game Play
- After game setup and all players have joined, game play starts according to the standard rules of Risk.
- Players to take it in turns to make their move. Below is a screenshot of a player about to make an attack:
![Image of Game Play Screen](https://github.com/AlexWilton/Risk-World-Domination-Game/raw/master/images/Game-Play.jpg)

- Responsive design and networking enable the game to be access and joinned from any device on the network with a web browser:
![Image of Playing on Tablet](https://github.com/AlexWilton/Risk-World-Domination-Game/raw/master/images/Tablet.jpg)

### Description
Our task was to implement a ”peer-to-peer world domination game”. We has decided very quickly in favour of the famous board game Risk. We have chosen a version of Risk that is focused on World Domination, therefore the objectives were completely removed from the game except for one: the player who manages to beat all other players is going to be the winner. We also decided that the P2P structure will rely on a known, trusted host implementation and that there will be weekly meetings of groups.

Our implementation aims to provide all the functionality specified in the protocol in Java and JavaScript, using an MVC (Model/View/Controller) pattern. The game engine is built in Java, that allowed for easy unit testing and object orientation, The game engine implements and checks the logic of the game while keeping everything in the network communication separate from here.
The back-end of the game relies on Java Sockets for network communication. Both the server and the client are multi-threaded and update the game engine in the background while still keeping a constant flow of network protocol messages. These messages are implemented via separate classes as well to increase decoupling of components in the system.

The front-end appears and runs inside a web browser, in a scalable window, heavily relying on JavaScript and bootstrap. It queries the game state from time to time and sends messages to the game engine. This completes the circle of MVC architecture.

### Team Members
[Alex Wilton](https://github.com/AlexWilton)  
[Bence Szabo](https://github.com/bentlor)  
[Ryo Yanagida](https://github.com/yryo617)  
[Patrick Opgenoorth](https://www.linkedin.com/in/patrickopgenoorth/)

### Supervisor
[Professor Steve Linton](https://www.cs.st-andrews.ac.uk/directory/person?id=sal)

---

## Spectra AI (work in progress)

A Risk AI that uses the [Spectra planner](https://github.com/RAIRLab/Spectra) to make its reinforcement and attack decisions. It shows up in the lobby as **Spectra**. **RiskSim** is the rule-based AI from `my_problems/RISKAI.txt`, and Spectra builds on it.

### How it works
- **Handled by RiskSim/Greyhound (not Spectra):** setup, card trading, drawing cards, fortifying, and moving armies into a conquered territory (minimum armies).
- **Reinforcing:** once per turn, Spectra picks one of our territories to receive the armies.
- **Attacking:** one decision at a time. Spectra picks an attacker and a target from a short list of options. The AI keeps attacking the same target while `beats(a, b) = a - 1 > b` still holds, then asks Spectra again after each conquest or when the odds turn. The attack phase ends when there is no favorable option, Spectra answers `FAILED`, Spectra times out, or 40 attack decisions happen in one turn.
- **Options and tiers:** options are grouped by how good they are. Attacks use `decisive`, `denies`, `strong`, `favorable`. Reinforcements use `spearhead`, `breakthrough`, `front`. Each goal asks for the best tier that has an option, so Spectra chooses among real choices. See `SpectraStepTranslator`.
- **Speed:** each Spectra call takes roughly 15-60 seconds, mostly JVM and reasoner startup. A full turn takes a few minutes.

### Setup
1. Install **JDK 17** and **Maven**. Spectra needs Java 17. The game source is Java 1.7 level, so do not use lambdas in `src/main`.
2. Build ShadowProver (Spectra depends on it):
   ```
   git clone --recursive https://github.com/RAIRLab/ShadowProver.git
   cd ShadowProver
   mvn package
   mvn install
   ```
3. Clone Spectra into a folder named `spectra` at the root of this repo and build it. The game runs `spectra/target/runner-jar-with-dependencies.jar`:
   ```
   git clone --recursive https://github.com/RAIRLab/Spectra.git spectra
   cd spectra
   mvn package
   ```
   `spectra/` is a separate git repo and is not tracked here. The game finds it by walking up from its working directory. To point somewhere else, use `-Dspectra.dir=<path>`.
4. Build the game jar with the Spectra AI. `release/v1/RiskSim.jar` is not committed, so build it:
   ```
   mvn -B -DskipTests compile
   cp release/v1/Risk.jar release/v1/RiskSim.jar
   jar uf release/v1/RiskSim.jar -C target/classes uk
   ```
   Repeat these commands after every code change.

### Running a game
1. `cd release/v1` and run `java -jar RiskSim.jar`. A browser tab opens on the lobby.
2. Host a game and choose **Spectra** (and any other AIs) as players. Human players are not needed. For example, 3 players: Spectra, Greyhound, Chihuahua. The equivalent URL is:
   ```
   http://localhost:<lobby-port>/?operation=host_game&port=5555&number_of_players=3&is_host_playing=false&player_name=host&ai_player=Spectra,S1&ai_player=Greyhound,G1&ai_player=Chihuahua,C1
   ```
   `<lobby-port>` is the local port the lobby is running on. Find it with `netstat -ano` for the `java` process.
3. Watch the console and logs (see below).

### Logs (read these to see what Spectra did)
- **`spectra_ai.log`**, in the folder you launched the jar from (`release/v1` above). This is the main log. It records each turn, each Spectra decision with its options, Spectra's answer and time, every command sent, and each attack result, e.g. `RESULT attack Middle East -> Southern Europe: attacker 6 -> 5, defender 3 -> 2`. Useful filter: `Select-String "RESULT|ATTACK|REINFORCE|TURN" spectra_ai.log`.
- **`spectra_logs/`**, same folder. For every Spectra call it saves the problem (`.clj`) and Spectra's raw output (`.out`), named by time and tag.
- **`log.txt`**, same folder. General server output: the protocol messages, the startup handshake, and errors.

### Important files
| File | What it does |
| --- | --- |
| `src/main/java/.../clients/AI/SpectraAIClient.java` | The Spectra AI. Decides when to ask Spectra and what to do with each answer. Start here. |
| `src/main/java/.../clients/AI/RiskSimAIClient.java` | Base for Spectra. Setup, trading, fortifying, and the reinforce and attack helpers. Extends `GreyhoundAIClient`. |
| `src/main/java/.../spectra/SpectraStepTranslator.java` | Builds each Spectra problem: the options, the tiers, and the goal formulas. |
| `src/main/java/.../spectra/SpectraPlanner.java` | Runs the Spectra jar, parses the plan, enforces the timeout, and writes `spectra_ai.log` and `spectra_logs/`. |
| `src/main/java/.../spectra/SpectraTranslator.java` | Describes the whole map to Spectra (countries, continents, adjacency, owners, troops). Used for the background facts. |
| `src/main/java/.../spectra/SpectraTurnTranslator.java` | Older one-plan-per-turn design. No longer used by the AI, kept for its tests. |
| `src/main/java/.../main/AIApp.java` | Registers the AI names shown in the lobby. |
| `src/main/java/.../protocol/ListenerThread.java`, `HostForwarder.java`, `ServerSocketHandler.java` | Startup handshake (first-player and deck-shuffle dice rolls). Contains the fix for the intermittent startup hang. |
| `spectra/my_problems/risk_*.clj` | Experiments that tested the goal formulas before they went into the code. Useful examples of Spectra syntax. |

### Tests
- Unit tests (fast, no Spectra needed):
  ```
  mvn -B test
  ```
- Live test that runs Spectra on one attack decision (slow, needs `spectra/` built):
  ```
  mvn -B "-Dtest=SpectraStepTranslatorTest" "-DargLine=-Dspectra.live=true" test
  ```

### Configuration (system properties)
- `-Dspectra.dir=<path>`: where the Spectra checkout is.
- `-Dspectra.java=<path>`: the Java 17 executable to run Spectra with.
- `-Dspectra.timeout=<ms>`: how long to wait for one Spectra call. Default is 30 minutes.
- `-Dspectra.keep=true`: keep the temporary problem files in `spectra/my_problems/`.

### Known limitations and next steps
- A full game with Spectra has not been run to the end yet. Setup and two full Spectra turns have been observed working.
- Spectra's play quality has not been measured against the other AIs. Next step: run several full games and compare results.
- Startup hang: the intermittent hang during the first-player and deck-shuffle rolls was caused by a race in the handshake. The fix is a barrier in `ListenerThread`. All-AI startup succeeded in 10 out of 10 tests. Human-player startup has not been retested.
- Each Spectra call is slow. Speed was not a priority for this project; correctness was.

### Grade and Reception
Project received a First-class honours classifcation.

### Related Documents
- [(Comphrensive) Final Report](https://github.com/AlexWilton/Risk-World-Domination-Game/blob/master/documents/Project%20Report.pdf)
- [Initial Design and Requirements Document](https://github.com/AlexWilton/Risk-World-Domination-Game/blob/master/documents/Requirements%20Specification.pdf) 

###
