# Risk — Python port

Self-contained Python 3.12 remake of the Risk World Domination Game: same core rules, host/join multiplayer, and a refreshed web UI. Hosts can optionally add one Spectra opponent.

## Requirements

- Python 3.12+
- Network access only if joining across machines

## Setup

```bash
cd python_risk
python -m venv .venv

# Windows
.venv\Scripts\activate

# macOS / Linux
source .venv/bin/activate

pip install -r requirements.txt
```

## Spectra opponent (Linux or Ubuntu on WSL)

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

## Project layout

```
python_risk/
  risk/           # game engine + FastAPI server
  data/           # classic Risk map JSON
  static/         # modern web client
```

The original Java implementation remains in the repository root unchanged.
