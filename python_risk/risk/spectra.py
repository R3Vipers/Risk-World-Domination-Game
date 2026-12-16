"""Numeric Spectra problems for one deployment and a sequence of conquests."""

import json
import logging
import os
import subprocess
import sys
import time
from pathlib import Path

from .constants import PLANNER_TIMEOUT_SECONDS, PROJECT_ROOT
from .planning import build_actions, build_problem, corridor
from .spectra_trace import write

logger = logging.getLogger(__name__)

__all__ = ["check_install", "corridor", "example", "request_plan", "solve"]


def solve(board, reserve, placements, goals, trace=None):
    """Try each objective with progressively riskier attacks until a plan succeeds."""
    from shadowprover.reasoners.planner import run_spectra

    place, tiers = build_actions(trace)

    board = {int(k): v for k, v in board.items()}
    for objective, targets in goals:
        write(trace, f"OBJECTIVE {objective} {targets}")
        problem = build_problem(board, reserve, placements, targets, trace)
        if problem is None:
            continue
        facts, goal, depth = problem
        actions = [place] if reserve else []
        for tier in tiers:
            actions.append(tier)
            write(
                trace,
                f"QUERY goal={goal} depth={depth} actions={[str(a.predicate) for a in actions]}\n"
                + "  facts "
                + " ".join(sorted(map(str, facts))),
            )
            started = time.monotonic()
            steps, final, explored, _ = run_spectra(
                set(), set(), facts, goal, actions, max_depth=depth
            )
            write(
                trace,
                f"RESULT {steps or 'NO PLAN'} | explored={explored} | "
                f"{time.monotonic() - started:.3f}s",
            )
            if final:
                write(trace, "Projected facts " + " ".join(sorted(map(str, final))))
            if steps:
                return [
                    [str(step.head), *(int(str(a).removeprefix("c")) for a in step.args)]
                    for step in steps
                ]
    return []


def request_plan(board, reserve, placements, goals, *, trace=None):
    """Isolate the planner in a timed subprocess and decode its final JSON line."""
    payload = json.dumps([board, reserve, placements, goals])
    env = os.environ.copy()
    if trace:
        env["RISK_SPECTRA_TRACE"] = str(trace)
        write(
            trace,
            "INPUT [board, reserve, allowed placements, objectives]\n"
            "Board entries: country ID -> [mine, troops, neighbours]\n" + payload,
        )
    try:
        result = subprocess.run(
            [sys.executable, "-m", "risk.spectra"],
            cwd=PROJECT_ROOT,
            input=payload,
            capture_output=True,
            text=True,
            timeout=PLANNER_TIMEOUT_SECONDS,
            check=True,
            env=env,
        )
        if result.stderr:
            write(trace, "Planner stderr: " + result.stderr)
        write(trace, "OUTPUT " + result.stdout.strip())
        return json.loads(result.stdout.strip().splitlines()[-1])
    except (OSError, subprocess.SubprocessError, ValueError, IndexError) as exc:
        write(trace, f"ERROR {exc} | stderr: {getattr(exc, 'stderr', None)}")
        raise


def example():
    """Return a small deployment and conquest problem for startup checks."""
    board = {1: (True, 1, [2]), 2: (False, 1, [1, 3]), 3: (False, 2, [2])}
    return board, 6, [1], [("continent", [1, 2, 3])]


def check_install():
    """Verify the runtime and solve a numeric chain before admitting the bot."""
    home = os.environ.get("EPROVER_HOME")
    if (
        sys.version_info[:2] != (3, 13)
        or not home
        or not os.access(Path(home) / "PROVER" / "eprover-ho", os.X_OK)
    ):
        raise ValueError("Spectra needs Python 3.13 and EPROVER_HOME set to the E source folder.")
    try:
        if [s[0] for s in request_plan(*example())] == ["place", "safe", "safe"]:
            return
    except (OSError, subprocess.SubprocessError, ValueError, IndexError):
        logger.exception("Spectra startup test failed")
    raise ValueError("Spectra could not solve a test problem. Check the Python AI setup.")


if __name__ == "__main__":
    print(json.dumps(solve(*json.load(sys.stdin), trace=os.getenv("RISK_SPECTRA_TRACE"))))
