"""Risk Global Domination–style combat helpers.

Classic (manual): one true-random dice round.
Balanced Blitz samples a complete battle outcome.
True Random Blitz: consecutive true-random rounds at max legal dice until conquest
or committed attacking troops are exhausted.
"""

from __future__ import annotations

import random
from typing import Any

from .constants import DIE_SIDES, MAX_ATTACK_DICE, MAX_DEFENSE_DICE

# Keep existing imports working for callers of the original combat module.
from .dice import BlitzRule, DiceMode, compare_dice, max_attack_dice
from .odds import (
    balanced_distribution,
    blitz_probability,
    recommended_mode,
    round_distribution,
)

__all__ = [
    "BlitzRule",
    "DiceMode",
    "balanced_distribution",
    "blitz_probability",
    "compare_dice",
    "max_attack_dice",
    "recommended_mode",
    "resolve_balanced",
    "resolve_blitz",
    "resolve_round",
    "roll_dice",
    "round_distribution",
]


def roll_dice(count: int) -> list[int]:
    """Sort highest first so corresponding dice can be compared directly."""
    return sorted((random.randint(1, DIE_SIDES) for _ in range(count)), reverse=True)


def resolve_round(
    attacker_troops: int, defender_troops: int, attack_dice_count: int
) -> dict[str, Any]:
    """Validate the attacking dice and resolve one manual round."""
    if attack_dice_count < 1 or attack_dice_count > MAX_ATTACK_DICE:
        raise ValueError("Attack with 1–3 dice")
    if attacker_troops <= attack_dice_count:
        raise ValueError("Not enough armies to attack")
    if defender_troops < 1:
        raise ValueError("Nothing to defend")

    defend_dice_count = min(MAX_DEFENSE_DICE, defender_troops)
    attacker_dice = roll_dice(attack_dice_count)
    defender_dice = roll_dice(defend_dice_count)
    attacker_lost, defender_lost = compare_dice(attacker_dice, defender_dice)
    return {
        "attacker_dice": attacker_dice,
        "defender_dice": defender_dice,
        "attacker_lost": attacker_lost,
        "defender_lost": defender_lost,
        "dice": attack_dice_count,
    }


def resolve_blitz(
    attacker_troops: int,
    defender_troops: int,
    commit: int,
) -> dict[str, Any]:
    """True-random blitz: keep rolling max dice until win or commit spent.

    ``commit`` is how many troops may participate/be lost (must leave >=1 behind).
    """
    if commit < 1:
        raise ValueError("Must commit at least 1 troop")
    if commit >= attacker_troops:
        raise ValueError("Must leave at least one troop behind")

    leave_behind = attacker_troops - commit
    rounds: list[dict[str, Any]] = []
    total_att_lost = 0
    total_def_lost = 0
    last_dice = 1

    while attacker_troops > leave_behind and defender_troops > 0:
        # Only committed survivors can roll, even when the origin has reserves.
        dice = min(max_attack_dice(attacker_troops), attacker_troops - leave_behind)
        round_result = resolve_round(attacker_troops, defender_troops, dice)
        last_dice = dice
        att_lost = round_result["attacker_lost"]
        def_lost = round_result["defender_lost"]
        attacker_troops -= att_lost
        defender_troops -= def_lost
        total_att_lost += att_lost
        total_def_lost += def_lost
        rounds.append(round_result)

    conquered = defender_troops <= 0
    return {
        "mode": "blitz",
        "rounds": rounds,
        "attacker_lost": total_att_lost,
        "defender_lost": total_def_lost,
        "attacker_troops": attacker_troops,
        "defender_troops": max(0, defender_troops),
        "conquered": conquered,
        "last_dice": last_dice,
        "attacker_dice": rounds[-1]["attacker_dice"] if rounds else [],
        "defender_dice": rounds[-1]["defender_dice"] if rounds else [],
    }


def resolve_balanced(commit: int, defenders: int):
    """Sample signed survivors once and convert them into casualties."""
    survivors, weights = zip(*balanced_distribution(commit, defenders))
    left = random.choices(survivors, weights=weights)[0]
    return {
        "conquered": left > 0,
        "attacker_lost": commit - max(left, 0),
        "defender_lost": defenders - max(-left, 0),
        "rounds": [],
        "attacker_dice": [],
        "defender_dice": [],
    }
