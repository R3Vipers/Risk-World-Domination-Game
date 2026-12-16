"""Select ordinary engine actions from the current board."""

import logging
import subprocess
from itertools import combinations

from .cards import valid_set
from .constants import TRADE_SIZE
from .model import TurnStage
from .odds import recommended_mode
from .spectra import request_plan
from .spectra_trace import write

logger = logging.getLogger(__name__)


def objectives(state):
    """Yield goals in priority order, starting with nearly complete continents."""
    owned = state.current_player.occupied
    continents = [c.country_ids for c in state.map.continents.values()]
    for ids in sorted(continents, key=lambda ids: len(set(ids) - owned)):
        if set(ids) - owned:
            yield "continent", ids

    def by_defense(ids):
        return sorted(ids, key=lambda x: (state.get_country(x).troops, x))

    for ids in continents:
        if owned.isdisjoint(ids) and len({state.get_country(x).owner_id for x in ids}) == 1:
            for x in by_defense(ids):
                yield "break", [x]
    for other in sorted(state.players.values(), key=lambda p: p.sum_troops(state.map.countries)):
        if other != state.current_player and other.occupied:
            yield "eliminate", sorted(other.occupied)
    if not state.won_battle:
        for x in by_defense(set(state.map.countries) - owned):
            yield "card", [x]


def planned_action(state, pending):
    """Reuse a valid queued step or plan again using the observed troop counts."""
    player = state.current_player
    reserve = player.unassigned_armies if state.stage == TurnStage.DEPLOYING else 0
    placements = sorted(state.deploy_bonus_countries or player.occupied)
    board = {
        x: (x in player.occupied, c.troops, sorted(c.neighbours))
        for x, c in state.map.countries.items()
    }

    def translate(step):
        """Check the projected state before converting a symbolic step to an engine action."""
        tier, x, y, *counts = step
        if tier == "place":
            if reserve and x in placements and counts == [reserve] and board[x][1] == y:
                return {"action": "deploy", "placements": {x: reserve}}
        elif (
            not reserve
            and board[x][0]
            and not board[y][0]
            and y in board[x][2]
            and counts == [board[x][1], board[y][1]]
            and counts[0] > 1
        ):
            mode = recommended_mode(counts[0] - 1, counts[1], state.blitz_rule)
            if mode == "classic":
                # A single roll may leave the target occupied by the defender.
                # Ask Spectra for a fresh plan from the resulting position.
                pending.clear()
            return {"action": "attack", "mode": mode, "attacker_id": x, "defender_id": y}

    if pending:
        action = translate(pending.pop(0))
        if action:
            return action
        write(state.spectra_log, "REPLAN remaining steps no longer match board")
        pending.clear()
    try:
        write(state.spectra_log, f"PLANNING turn={state.turns} stage={state.stage.value}")
        pending.extend(
            request_plan(
                board, reserve, placements, list(objectives(state)), trace=state.spectra_log
            )
        )
        if pending:
            return translate(pending.pop(0))
    except (OSError, subprocess.SubprocessError, ValueError, IndexError):
        logger.exception("Spectra failed, using deployment fallback or ending attacks")
    return None


def choose_action(state, pending=None):
    """Use Spectra for deployment and attacks, and local rules for the other phases."""
    if pending is None:
        pending = []
    player = state.current_player
    country = state.get_country

    def enemies(cid):
        return [n for n in country(cid).neighbours if n not in player.occupied]

    def strength(cid):
        return country(cid).troops

    borders = [c for c in player.occupied if enemies(c)]
    if state.pre_game_play and state.has_unassigned_countries():
        target = max(
            state.map.unassigned_countries(),
            key=lambda c: len(player.occupied.intersection(country(c).neighbours)),
        )
        return {"action": "setup", "country_id": target}
    if state.pre_game_play:
        return {"action": "setup", "country_id": max(borders or player.occupied, key=strength)}
    if state.stage == TurnStage.TRADING:
        for cards in combinations(player.cards, TRADE_SIZE):
            if valid_set(cards):
                return {"action": "trade", "card_ids": [c.card_id for c in cards]}
        return {"action": "trade"}
    if state.stage == TurnStage.DEPLOYING:
        action = planned_action(state, pending)
        if action:
            return action
        target = max(state.deploy_bonus_countries or borders or player.occupied, key=strength)
        return {"action": "deploy", "placements": {target: player.unassigned_armies}}
    if state.attack_capture_needed:
        return {"action": "attack_capture", "armies": strength(state.attack_capture_origin) - 1}
    if state.stage == TurnStage.FORTIFY:
        for c in player.occupied:
            if c not in borders and strength(c) > 1:
                for n in country(c).neighbours:
                    if n in borders:
                        return {
                            "action": "fortify",
                            "from_id": c,
                            "to_id": n,
                            "armies": strength(c) - 1,
                        }
        return {"action": "fortify"}

    return planned_action(state, pending) or {"action": "end_attacks"}
