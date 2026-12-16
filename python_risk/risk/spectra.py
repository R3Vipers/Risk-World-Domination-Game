"""Numeric Spectra problems for one deployment and a sequence of conquests."""
from collections import deque
import json
import logging
import os
from pathlib import Path
import subprocess
import sys
import time

from .spectra_trace import write


def corridor(board, missing):
    """Add a shortest approach from a friendly border for each target group."""
    region = set(missing)
    remaining = set(missing)
    while remaining:
        start = min(remaining)
        group = {start}
        todo = [start]
        while todo:
            for n in board[todo.pop()][2]:
                if n in missing and n not in group:
                    group.add(n)
                    todo.append(n)
        remaining -= group
        queue = deque((x, []) for x in sorted(group))
        seen = set(group)
        while queue:
            x, path = queue.popleft()
            if any(board[n][0] for n in board[x][2]):
                region.update(path)
                break
            for n in board[x][2]:
                if n not in seen:
                    seen.add(n)
                    queue.append((n, path + [n]))
        else:
            return set()
    return region


def solve(board, reserve, placements, goals, trace=None):
    from shadowprover.reasoners.planner import Action, r, run_spectra

    def action(name, pre, add, delete):
        write(trace, f"ACTION {name}\n  requires {pre}\n  add {' '.join(add)}\n  delete {' '.join(delete)}")
        return Action(r(name), r(pre), set(map(r, add)), set(map(r, delete)))

    place = action(
        "(place ?x ?n ?p)",
        "(and (mine ?x) (allowed ?x) (troops ?x ?n) (reserve ?p) (> ?p 0))",
        ["(troops ?x (+ ?n ?p))", "(ready yes)"],
        ["(troops ?x ?n)", "(reserve ?p)"],
    )

    def attack(tier, condition, remaining="(- (- ?n ?d) 1)"):
        return action(
            f"({tier} ?x ?y ?n ?d)",
            "(and (ready yes) (mine ?x) (edge ?x ?y) (enemy ?y) "
            f"(troops ?x ?n) (troops ?y ?d) (> ?n 1) {condition})",
            ["(mine ?y)", "(troops ?x 1)", f"(troops ?y {remaining})"],
            ["(enemy ?y)", "(troops ?x ?n)", "(troops ?y ?d)"],
        )

    # Leave one behind and budget one loss per defender. At the riskiest
    # margin, a successful blitz necessarily loses at least one fewer.
    tiers = [
        attack("safe", "(>= ?n (+ (* 2 ?d) 1))"),
        attack("balanced", "(< ?n (+ (* 2 ?d) 1)) (>= ?n (+ ?d 2))"),
        attack("risky", "(> ?n ?d) (<= ?n (+ ?d 1))", "1"),
    ]
    board = {int(k): v for k, v in board.items()}
    for objective, targets in goals:
        write(trace, f"OBJECTIVE {objective} {targets}")
        # Keep the search local, including transit countries when necessary.
        missing = {x for x in targets if not board[x][0]}
        region = corridor(board, missing)
        edges = [(x, y) for y in sorted(region) for x in board[y][2]
                 if board[x][0] or x in region]
        entries = {x for x, _ in edges if board[x][0]}
        if not entries:
            write(trace, "SKIP no connected friendly entry")
            continue
        allowed = entries.intersection(placements)
        # Each conquest consumes at least D mobile troops. Only the final
        # conquest of each stack can use the risky tier and save one troop.
        mobile = sum(board[x][1] - 1 for x in entries)
        stacks = sum(board[x][1] > 1 for x in entries)
        if reserve and allowed:
            mobile += reserve
            stacks += int(any(board[x][1] == 1 for x in allowed))
        minimum = sum(board[x][1] for x in missing) + max(0, len(missing) - stacks)
        if mobile < minimum:
            write(trace, f"SKIP {mobile} mobile troops available, need at least {minimum}")
            continue
        # Each attack consumes one enemy fact. Allow every target and transit
        # territory, the optional placement, and the planner's initial state.
        depth = len(region) + bool(reserve) + 1
        write(trace, f"BUDGET targets={len(missing)} transit={len(region - missing)} "
                     f"placements={int(bool(reserve))} depth={depth}")
        if reserve and not allowed:
            allowed = placements[:1]  # mandatory traded-card placement elsewhere
        facts = {r(f"(edge c{x} c{y})") for x, y in edges}
        for x in set(targets).union(entries, allowed, region):
            mine, count, _ = board[x]
            facts.add(r(f"({'mine' if mine else 'enemy'} c{x})"))
            facts.add(r(f"(troops c{x} {count})"))
        if reserve:
            facts.add(r(f"(reserve {reserve})"))
            facts.update(r(f"(allowed c{x})") for x in allowed)
        else:
            facts.add(r("(ready yes)"))
        terms = [f"(mine c{x})" for x in targets]
        goal = r(terms[0] if len(terms) == 1 else f"(and {' '.join(terms)})")
        actions = [place] if reserve else []
        for tier in tiers:
            actions.append(tier)
            write(trace, f"QUERY goal={goal} depth={depth} actions={[str(a.predicate) for a in actions]}\n"
                  + "  facts " + " ".join(sorted(map(str, facts))))
            started = time.monotonic()
            steps, final, explored, _ = run_spectra(set(), set(), facts, goal, actions,
                                                    max_depth=depth)
            write(trace, f"RESULT {steps or 'NO PLAN'} | explored={explored} | "
                  f"{time.monotonic() - started:.3f}s")
            if final:
                write(trace, "Projected facts " + " ".join(sorted(map(str, final))))
            if steps:
                return [[str(step.head), *(int(str(a).removeprefix("c")) for a in step.args)]
                        for step in steps]
    return []


def request_plan(board, reserve, placements, goals, *, trace=None):
    payload = json.dumps([board, reserve, placements, goals])
    env = os.environ.copy()
    if trace:
        env["RISK_SPECTRA_TRACE"] = str(trace)
        write(trace, "INPUT [board, reserve, allowed placements, objectives]\n"
              "Board entries: country ID -> [mine, troops, neighbours]\n" + payload)
    try:
        result = subprocess.run(
            [sys.executable, "-m", "risk.spectra"], cwd=Path(__file__).parent.parent,
            input=payload, capture_output=True, text=True, timeout=30, check=True, env=env,
        )
        if result.stderr:
            write(trace, "Planner stderr: " + result.stderr)
        write(trace, "OUTPUT " + result.stdout.strip())
        return json.loads(result.stdout.strip().splitlines()[-1])
    except (OSError, subprocess.SubprocessError, ValueError, IndexError) as exc:
        write(trace, f"ERROR {exc} | stderr: {getattr(exc, 'stderr', None)}")
        raise


def example():
    board = {1: (True, 1, [2]), 2: (False, 1, [1, 3]), 3: (False, 2, [2])}
    return board, 6, [1], [("continent", [1, 2, 3])]


def check_install():
    home = os.environ.get("EPROVER_HOME")
    if sys.version_info[:2] != (3, 13) or not home or not os.access(
        Path(home) / "PROVER" / "eprover-ho", os.X_OK
    ):
        raise ValueError("Spectra needs Python 3.13 and EPROVER_HOME set to the E source folder.")
    try:
        if [s[0] for s in request_plan(*example())] == ["place", "safe", "safe"]:
            return
    except (OSError, subprocess.SubprocessError, ValueError, IndexError):
        logging.exception("Spectra startup test failed")
    raise ValueError("Spectra could not solve a test problem. Check the Python AI setup.")


if __name__ == "__main__":
    print(json.dumps(solve(*json.load(sys.stdin), trace=os.getenv("RISK_SPECTRA_TRACE"))))
