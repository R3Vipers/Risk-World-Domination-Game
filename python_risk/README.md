# Risk — Python port

Self-contained Python 3.12 remake of the Risk World Domination Game: same core rules, host/join multiplayer, and a refreshed web UI. Hosts can optionally add one Spectra opponent.

## Windows quick start with Spectra

Use a Windows 11 Intel or AMD x64 laptop with internet access and permission
to enable WSL. Python, Git and E are installed inside Ubuntu. No IDE is needed.

1. In **PowerShell as Administrator**, install [Ubuntu on WSL](https://learn.microsoft.com/windows/wsl/install).
   Skip this step if Ubuntu is already set up.

   ```powershell
   wsl --install -d Ubuntu
   ```

2. Restart if prompted. Open **Ubuntu** from Start and create a Linux username
   and password. Remember this password for the installation prompt. Close Ubuntu.
3. Extract the project ZIP. In File Explorer open the folder containing
   `setup-spectra.sh` and `run-spectra.sh`. Type `powershell` in the address bar
   and press Enter. Use this regular PowerShell window for the remaining commands.
4. Run the one-time setup. Enter the Ubuntu password if asked. Password typing
   stays invisible. Allow time for downloads, compilation and test games.

   ```powershell
   wsl -d Ubuntu -e bash setup-spectra.sh
   ```

   The script uses `~/risk-spectra` inside Ubuntu for uv, Python 3.13, the game
   dependencies, ShadowProver 1.2.60 and a higher-order E build. It reuses
   existing installations there. Wait for **Setup passed** before continuing.
5. Start the server and leave the terminal open.

   ```powershell
   wsl -d Ubuntu -e bash run-spectra.sh
   ```

6. In your Windows browser open [the game](http://127.0.0.1:8765/).
   Enter a name, select two players, create a room, check **Add Spectra opponent**
   and click **Start game**. Press Ctrl+C in PowerShell to stop the server.
   On later runs repeat only steps 5 and 6 from the same folder.

If Windows blocks WSL on a managed laptop, contact campus IT. If setup stops,
check the first error and rerun step 4 after correcting it.

## Requirements for manual setup

- Python 3.12+
- Network access only if joining across machines

## Manual setup for human players

```bash
cd python_risk
python -m venv .venv

# Windows
.venv\Scripts\activate

# macOS / Linux
source .venv/bin/activate

pip install -r requirements.txt
```

## Manual Spectra setup for Linux

From the repository root in PowerShell, use the installed WSL environment with
`wsl bash python_risk/run-spectra.sh`. Open http://127.0.0.1:8765/, host a room,
leave one seat free, check **Add Spectra opponent**, and start the game.

To reproduce that environment, start in `python_risk` in Linux with Python 3.13
(including venv), git, make and GCC installed.

```bash
mkdir -p ~/risk-spectra
python3.13 -m venv ~/risk-spectra/.venv
source ~/risk-spectra/.venv/bin/activate
pip install -r requirements-spectra.txt
git clone https://github.com/eprover/eprover ~/risk-spectra/eprover
export EPROVER_HOME="$HOME/risk-spectra/eprover"
(cd "$EPROVER_HOME" && ./configure --enable-ho && make rebuild)
python -m risk.spectra_smoke
bash run-spectra.sh
```

The server checks ShadowProver 1.2.60 with a numeric deployment and two conquests
before seating the bot. Setup, trades, capture movement and fortification use rules.

### How the bot plans

The bot tries to finish a continent, break an opponent's continent bonus,
eliminate a weak opponent, then earn a card if it has yet to conquer a territory.
Within each objective it first tries safe attacks, then adds balanced attacks,
then risky attacks. Each search includes one placement of the whole reserve
when deploying. A traded-card requirement restricts eligible placements.

For an attacking country with N troops and a defender with D, the default
thresholds are N >= 2D + 1 (safe), N >= D + 2 (balanced), and N > D (risky).
These are estimates, not guarantees. Each projected conquest leaves one troop
behind and advances N - D - 1 troops, with a minimum of one on success.
The host selects **True Random** (default) or **Balanced Blitz** in the
Create room form. Everyone uses the same Blitz rule. Manual rolls always use
ordinary dice. The attack panel reports win odds for the selected commitment.

With True Random the bot blitzes at 75% or higher. With Balanced Blitz it
compares immediate conquest odds with the expected chance after one manual
round followed by Blitz. Ties use the 75% threshold. After a manual roll the
bot asks Spectra for a new plan. Before using the next step the bot checks
ownership, adjacency and both troop counts, replanning if they differ.

Spectra is the only AI opponent. Human-only rooms are supported.
For each objective the search includes all missing targets, a shortest approach
to each isolated target group, and one deployment if reserves remain. For
example, six targets and one transit territory allow seven attacks plus
deployment. The BUDGET log includes one additional level for the initial state.
Goals with too few mobile troops even under optimistic losses are skipped.
A 30-second timeout applies per planner
process across its goal attempts. On failure the bot uses a legal deployment
fallback or ends attacks. The browser waits for the bot turn to finish.

### Reading Spectra logs

Each game with a bot writes `spectra_logs/YYYYMMDD-HHMMSS-ROOM.log` in this
directory. Times are UTC. Files stay local until you remove them. Setup and
the startup check do not call the game planner. The first game query follows
the bot's first trade phase.

- `INPUT` contains the board, reserve, allowed deployments and goals in order.
- `ACTION` defines the operators. `QUERY` lists the active operators, facts,
  goal and depth limit for that attempt.
- `RESULT` shows the symbolic plan or NO PLAN. For example, `(place c9 1 7)`
  adds seven troops to the one on c9. `(safe c9 c10 8 1)` attacks c10 from
  c9 with eight troops on the origin and one defending. See the country key
  at the top of the file. Projected facts are predictions.
- `OUTPUT` is the planner process response. `PLAYED` records what the engine
  executed and actual combat losses. The bot chooses dice after planning.

To follow the newest log in PowerShell from the repository root, run

```powershell
$log = Get-ChildItem python_risk/spectra_logs/*.log | Sort-Object LastWriteTime -Descending | Select-Object -First 1
Get-Content -LiteralPath $log.FullName -Tail 30 -Wait
```

## Run

```bash
python -m risk
```

This starts the server at [http://127.0.0.1:8765/](http://127.0.0.1:8765/) and opens your browser.

Players on the same network can open `http://<your-lan-ip>:8765/`, join with the room code, and play in the browser.

## How to play

1. **Host** creates a room and shares the code.
2. Others **join** with that code.
3. Host clicks **Start game** once at least two players are seated.
4. Setup: claim empty territories, then reinforce owned ones.
5. Turns: trade cards → deploy → attack → fortify.

### Attack dice

After you pick attacker and defender, choose dice style **for that attack**:

- **True Random Blitz** (default room setting) uses consecutive true-random rolls at max legal dice (e.g. 3v2) until the territory is taken or your committed troops are spent.
- **Balanced Blitz** samples the surviving stack from a battle distribution
  adjusted using [SMG's published parameters](https://github.com/smgstudio/risk-dice/blob/master/Core/Config/BalanceConfig.cs).
  It does not generate individual rolls. Above 100,000 attacker-defender pairs
  or 1,000 troops on either side, a scaled-down battle estimates the outcome.
  This local approximation can differ from the commercial game. True Random
  odds are omitted above 100,000 pairs and the bot then rolls manually.
- **Manual**: one board-game-style dice round (1–3 attack dice). Ties go to the defender. You can roll again, switch to Blitz, or pick a new border.

Preference resets to **Blitz** at the start of each of your turns.

## Key files

| File | What it does |
| --- | --- |
| [run-spectra.sh](run-spectra.sh) | Starts the game with the Spectra environment in WSL. |
| [risk/server.py](risk/server.py) | Serves the web app, handles requests and sends updates to players. |
| [risk/session.py](risk/session.py) | Manages rooms, player seats and access tokens. |
| [risk/constants.py](risk/constants.py) | Defines shared game settings, file paths and the planner timeout. |
| [risk/model.py](risk/model.py) | Defines players, territories, continents and cards. |
| [risk/state.py](risk/state.py) | Tracks the board, turn order, reinforcements and victory. |
| [risk/actions.py](risk/actions.py) | Validates and applies moves for humans and the AI. |
| [risk/cards.py](risk/cards.py) | Checks card sets and calculates trade rewards. |
| [risk/dice.py](risk/dice.py) | Defines dice limits and compares opposing rolls. |
| [risk/odds.py](risk/odds.py) | Calculates conquest odds and recommends Blitz or Manual. |
| [risk/combat.py](risk/combat.py) | Resolves battles and calculates troop losses. |
| [risk/bot.py](risk/bot.py) | Prioritizes AI goals and turns plan steps into game moves. |
| [risk/planning.py](risk/planning.py) | Converts the board into Spectra facts, actions, goals and search limits. |
| [risk/spectra.py](risk/spectra.py) | Runs Spectra and returns the first successful plan. |
| [risk/spectra_trace.py](risk/spectra_trace.py) | Logs planning requests, results and executed moves for each game. |
| [data/defaultMap.json](data/defaultMap.json) | Lists territories, connections, continents and bonuses. |
| [static/index.html](static/index.html) | Defines the lobby and game screen layout. |
| [static/js/app.js](static/js/app.js) | Handles player input and synchronizes the browser with the server. |
| [static/js/map.js](static/js/map.js) | Displays the game map and handles territory selection. |

## Tests

Run the following checks from `python_risk`. The final command requires the
Spectra environment described above.

```bash
python -m unittest discover -v
python -m risk.engine_smoke
python -m risk.spectra_smoke
```