"""Risk Global Domination–style combat helpers.

Classic (manual): one true-random dice round.
Balanced Blitz samples a complete battle outcome.
True Random Blitz: consecutive true-random rounds at max legal dice until conquest
or committed attacking troops are exhausted.
"""

from __future__ import annotations

import random
from collections import Counter
from functools import lru_cache
from itertools import product
from typing import Any, Literal

DiceMode = Literal["classic", "blitz"]


def roll_dice(count: int) -> list[int]:
    return sorted((random.randint(1, 6) for _ in range(count)), reverse=True)


def compare_dice(attacker_dice: list[int], defender_dice: list[int]) -> tuple[int, int]:
    """Return (attacker_lost, defender_lost). Ties favor the defender."""
    attacker_lost = 0
    defender_lost = 0
    if len(attacker_dice) == 1:
        if attacker_dice[0] > defender_dice[0]:
            defender_lost += 1
        else:
            attacker_lost += 1
        return attacker_lost, defender_lost

    if len(defender_dice) == 2:
        if attacker_dice[1] > defender_dice[1]:
            defender_lost += 1
        else:
            attacker_lost += 1
    if attacker_dice[0] > defender_dice[0]:
        defender_lost += 1
    else:
        attacker_lost += 1
    return attacker_lost, defender_lost


def max_attack_dice(attacker_troops: int) -> int:
    return max(0, min(3, attacker_troops - 1))


def resolve_round(attacker_troops: int, defender_troops: int, attack_dice_count: int) -> dict[str, Any]:
    if attack_dice_count < 1 or attack_dice_count > 3:
        raise ValueError("Attack with 1–3 dice")
    if attacker_troops <= attack_dice_count:
        raise ValueError("Not enough armies to attack")
    if defender_troops < 1:
        raise ValueError("Nothing to defend")

    defend_dice_count = min(2, defender_troops)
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
        dice = max_attack_dice(attacker_troops)
        if dice < 1:
            break
        # Cap dice so we never risk dropping below leave_behind in one round more than needed
        # Max dice already ensures leave >=1 overall; leave_behind may be higher.
        available = attacker_troops - leave_behind
        dice = min(dice, available)
        if dice < 1:
            break

        round_result = resolve_round(attacker_troops, defender_troops, dice)
        last_dice = dice
        att_lost = round_result["attacker_lost"]
        def_lost = round_result["defender_lost"]
        # Do not lose more than remaining committed troops
        if att_lost > available:
            att_lost = available
            round_result = {**round_result, "attacker_lost": att_lost}

        attacker_troops -= att_lost
        defender_troops -= def_lost
        if defender_troops < 0:
            defender_troops = 0
        total_att_lost += att_lost
        total_def_lost += def_lost
        rounds.append(round_result)

        if defender_troops <= 0:
            break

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


@lru_cache(maxsize=6)
def round_distribution(attack: int, defend: int):
    """Enumerate every equally likely roll for one dice configuration."""
    outcomes = Counter()
    for dice in product(range(1, 7), repeat=attack + defend):
        outcomes[compare_dice(sorted(dice[:attack], reverse=True),
                              sorted(dice[attack:], reverse=True))] += 1
    return [(a, d, count / outcomes.total()) for (a, d), count in outcomes.items()]


@lru_cache(maxsize=512)
def blitz_probability(commit: int, defenders: int, rule: BlitzRule = "true_random") -> float | None:
    """Probability of conquest using only the committed attackers."""
    if min(commit, defenders) < 1:
        raise ValueError("Both sides need troops")
    if rule == "balanced":
        outcomes = balanced_distribution(commit, defenders)
        if all(k > 0 for k, _ in outcomes):
            return 1.0
        return sum(w for k, w in outcomes if k > 0)
    # Bound work for very large stacks and public odds requests.
    if commit * defenders > 100_000:
        return None
    previous = older = [0.0] * (defenders + 1)
    for a in range(1, commit + 1):
        current = [1.0]
        rows = (current, previous, older)
        for d in range(1, defenders + 1):
            outcomes = round_distribution(min(a, 3), min(d, 2))
            current.append(sum(p * rows[da][d - dd] for da, dd, p in outcomes))
        older, previous = previous, current
    return min(1.0, previous[-1])


BlitzRule = Literal["true_random", "balanced"]


def _outcomes(a: int, d: int):
    """Propagate probability to terminal states, keyed by signed survivors."""
    mass = {(a, d): 1.0}
    terminal = Counter()
    while mass:
        following = Counter()
        for (x, y), weight in mass.items():
            for da, dd, p in round_distribution(min(x, 3), min(y, 2)):
                u, v = x - da, y - dd
                if u and v:
                    following[u, v] += p * weight
                else:
                    terminal[u - v] += p * weight
        mass = following
    return terminal


def _normalize(weights, total):
    if total <= 0 or not weights:
        return {}
    scale = total / sum(weights.values())
    return {k: p * scale for k, p in weights.items()}


@lru_cache(maxsize=128)
def balanced_distribution(commit: int, defenders: int):
    """Positive keys count surviving attackers, negative keys surviving defenders."""
    if min(commit, defenders) < 1:
        raise ValueError("Both sides need troops")
    # Keep computation bounded for exceptionally large battles.
    scale = max(1, (commit * defenders / 100_000) ** 0.5, max(commit, defenders) / 1000)
    a, d = max(1, round(commit / scale)), max(1, round(defenders / scale))
    outcomes = _outcomes(a, d)
    wins = {k: p for k, p in outcomes.items() if k > 0}
    losses = {k: p for k, p in outcomes.items() if k < 0}
    p = sum(wins.values())
    # SMG default balance parameters. Work on the ordered survivor distribution.
    chance = 0 if p <= .05 else 1 if p >= .95 else p**1.3 / (p**1.3 + (1-p)**1.3)
    weights = _normalize(wins, chance) | _normalize(losses, 1 - chance)
    cumulative = 0.0
    middle = {}
    for k in sorted(weights):
        end = cumulative + weights[k]
        kept = min(end, .9) - max(cumulative, .1)
        if kept > 0:
            middle[k] = kept / .8
        cumulative = end
    result = {}
    for side in (1, -1):
        group = {k: w for k, w in middle.items() if k * side > 0}
        weighted = _normalize({k: w**1.8 for k, w in group.items()}, sum(group.values()))
        for k, weight in weighted.items():
            ratio = commit / a if k > 0 else defenders / d
            result[round(k * ratio)] = weight
    return tuple(result.items())


def resolve_balanced(commit: int, defenders: int):
    survivors, weights = zip(*balanced_distribution(commit, defenders))
    left = random.choices(survivors, weights=weights)[0]
    return dict(conquered=left > 0, attacker_lost=commit - max(left, 0),
                defender_lost=defenders - max(-left, 0), rounds=[],
                attacker_dice=[], defender_dice=[])


def recommended_mode(commit: int, defenders: int, rule: BlitzRule = "true_random") -> DiceMode:
    chance = blitz_probability(commit, defenders, rule)
    if rule == "balanced":
        # Compare a single true-random round followed by Blitz to immediate Blitz.
        after_manual = 0.0
        for da, dd, p in round_distribution(min(commit, 3), min(defenders, 2)):
            if dd == defenders:
                after_manual += p
            elif da < commit:
                after_manual += p * blitz_probability(commit - da, defenders - dd, rule)
        if chance > after_manual + 1e-10:
            return "blitz"
        if chance < after_manual - 1e-10:
            return "classic"
    return "blitz" if chance is not None and chance >= 0.75 else "classic"
