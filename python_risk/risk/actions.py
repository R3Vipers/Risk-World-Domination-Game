"""Validate player commands and apply legal changes to the shared game state."""

from __future__ import annotations

from typing import Any

from .cards import bonus_countries, trade_armies, valid_set
from .combat import resolve_balanced, resolve_blitz, resolve_round
from .constants import MAX_ATTACK_DICE, TRADE_SIZE, TRADE_TERRITORY_BONUS
from .dice import DiceMode, max_attack_dice
from .model import TurnStage
from .state import GameState


class ActionError(Exception):
    pass


def _require_current(state: GameState, player_id: int) -> None:
    if state.current_player_id != player_id:
        raise ActionError("Not your turn")


def setup_claim(state: GameState, player_id: int, country_id: int) -> dict[str, Any]:
    """Claim an empty country or reinforce one after the map fills."""
    _require_current(state, player_id)
    if not state.pre_game_play:
        raise ActionError("Setup phase is over")
    player = state.current_player
    country = state.get_country(country_id)

    if state.has_unassigned_countries():
        if country.owner_id is not None:
            raise ActionError("Country already claimed")
        country.owner_id = player_id
        country.troops = 1
        player.occupied.add(country_id)
        player.unassigned_armies -= 1
    else:
        if country.owner_id != player_id:
            raise ActionError("You must reinforce your own countries")
        if player.unassigned_armies < 1:
            raise ActionError("No armies left to place")
        country.troops += 1
        player.unassigned_armies -= 1

    if not state.anyone_has_unassigned_armies():
        state.end_pre_game()
    else:
        while True:
            state.next_player()
            if state.current_player.unassigned_armies > 0:
                break

    return {"ok": True, "type": "setup"}


def trade_in(state: GameState, player_id: int, card_ids: list[int] | None) -> dict[str, Any]:
    """Exchange a valid set or skip trading, then enter deployment."""
    _require_current(state, player_id)
    if state.pre_game_play or state.stage != TurnStage.TRADING:
        raise ActionError("Cannot trade now")
    player = state.current_player

    if card_ids is None:
        state.next_stage()
        return {"ok": True, "type": "trade_skip", "armies": 0}

    if len(card_ids) != TRADE_SIZE:
        raise ActionError("Trade requires exactly 3 cards")
    cards = []
    for cid in card_ids:
        card = player.card_by_id(cid)
        if card is None:
            raise ActionError(f"Missing card {cid}")
        cards.append(card)

    if not valid_set(cards):
        raise ActionError("Invalid card set")

    bonus = bonus_countries(state, player_id, cards)
    armies = trade_armies(state.card_sets_traded_in, bool(bonus))
    player.unassigned_armies += armies
    state.deploy_bonus_countries = bonus
    state.card_sets_traded_in += 1
    player.remove_cards(cards)
    state.next_stage()
    return {"ok": True, "type": "trade", "armies": armies}


def deploy(state: GameState, player_id: int, placements: dict[int, int]) -> dict[str, Any]:
    """Validate the full allocation before spending the reserve."""
    _require_current(state, player_id)
    if state.pre_game_play or state.stage != TurnStage.DEPLOYING:
        raise ActionError("Cannot deploy now")
    player = state.current_player
    total = sum(placements.values())
    if total <= 0:
        raise ActionError("Nothing to deploy")
    if total != player.unassigned_armies:
        raise ActionError(f"Must deploy all {player.unassigned_armies} armies")

    for country_id, armies in placements.items():
        if armies < 1:
            raise ActionError("Invalid army count")
        country = state.get_country(country_id)
        if country.owner_id != player_id:
            raise ActionError("Can only deploy to owned countries")

    if (
        state.deploy_bonus_countries
        and player.unassigned_armies >= TRADE_TERRITORY_BONUS
        and not any(
            placements.get(cid, 0) >= TRADE_TERRITORY_BONUS for cid in state.deploy_bonus_countries
        )
    ):
        raise ActionError(
            f"Must place at least {TRADE_TERRITORY_BONUS} armies on a traded-card territory"
        )

    for country_id, armies in placements.items():
        state.get_country(country_id).troops += armies

    player.unassigned_armies = 0
    state.deploy_bonus_countries = None
    state.next_stage()
    return {"ok": True, "type": "deploy", "placements": placements}


def _resolve_attack(attacker_troops, defender_troops, blitz_rule, mode, attack_dice_count, commit):
    """Resolve dice before mutating ownership or moving armies."""
    # Per-attack choice (RGD): client must send blitz or classic/manual each attack.
    if mode in ("manual", "classic"):
        dice_mode: DiceMode = "classic"
    elif mode == "blitz":
        dice_mode = "blitz"
    else:
        raise ActionError("Each attack needs a dice mode: blitz or manual")

    if dice_mode == "classic":
        dice = (
            attack_dice_count if attack_dice_count is not None else max_attack_dice(attacker_troops)
        )
        try:
            round_result = resolve_round(attacker_troops, defender_troops, dice)
        except ValueError as exc:
            raise ActionError(str(exc)) from exc
        attacker_lost = round_result["attacker_lost"]
        defender_lost = round_result["defender_lost"]
        conquered = defender_lost >= defender_troops
        result: dict[str, Any] = {
            "ok": True,
            "type": "attack",
            "mode": "classic",
            "rounds": [round_result],
            "attacker_dice": round_result["attacker_dice"],
            "defender_dice": round_result["defender_dice"],
            "attacker_lost": attacker_lost,
            "defender_lost": defender_lost,
            "conquered": conquered,
        }
    else:
        committed = commit if commit is not None else attacker_troops - 1
        try:
            if not 1 <= committed < attacker_troops:
                raise ValueError("Commit at least one troop and leave one behind")
            if blitz_rule == "balanced":
                blitz = resolve_balanced(committed, defender_troops)
            else:
                blitz = resolve_blitz(attacker_troops, defender_troops, committed)
        except ValueError as exc:
            raise ActionError(str(exc)) from exc
        if blitz_rule != "balanced" and not blitz["rounds"]:
            raise ActionError("Unable to resolve blitz with those troops")
        attacker_lost = blitz["attacker_lost"]
        defender_lost = blitz["defender_lost"]
        conquered = blitz["conquered"]
        result = {
            "ok": True,
            "type": "attack",
            "mode": "blitz",
            "blitz_rule": blitz_rule,
            "rounds": blitz["rounds"],
            "rounds_fought": len(blitz["rounds"]),
            "attacker_dice": blitz["attacker_dice"],
            "defender_dice": blitz["defender_dice"],
            "attacker_lost": attacker_lost,
            "defender_lost": defender_lost,
            "conquered": conquered,
            "commit": committed,
        }

    return result


def attack(
    state: GameState,
    player_id: int,
    attacker_id: int,
    defender_id: int,
    *,
    mode: DiceMode | None = None,
    attack_dice_count: int | None = None,
    commit: int | None = None,
) -> dict[str, Any]:
    """Resolve an attack using Classic (one round) or Blitz (auto rounds)."""
    _require_current(state, player_id)
    if state.pre_game_play or state.stage != TurnStage.BATTLES:
        raise ActionError("Cannot attack now")
    if state.attack_capture_needed:
        raise ActionError("Must complete attack capture first")

    attacker = state.get_country(attacker_id)
    defender = state.get_country(defender_id)
    if attacker.owner_id != player_id:
        raise ActionError("You do not own the attacking country")
    if defender.owner_id is None or defender.owner_id == player_id:
        raise ActionError("Invalid defending country")
    if defender_id not in attacker.neighbours:
        raise ActionError("Countries are not adjacent")
    if attacker.troops < 2:
        raise ActionError("Need at least 2 troops to attack")

    result = _resolve_attack(
        attacker.troops, defender.troops, state.blitz_rule, mode, attack_dice_count, commit
    )
    attacker_lost = result["attacker_lost"]
    defender_lost = result["defender_lost"]
    if result["conquered"]:
        defender_owner = defender.owner_id
        assert defender_owner is not None
        state.territory_captured()
        state.players[defender_owner].occupied.discard(defender_id)
        defender.owner_id = player_id
        state.players[player_id].occupied.add(defender_id)
        attacker.troops -= attacker_lost
        defender.troops = 0
        # Min move-in uses dice from the conquering round (Risk / RGD rule).
        if result["rounds"]:
            final_round = result["rounds"][-1]
            minimum = max(1, final_round["dice"] - final_round["attacker_lost"])
        else:
            minimum = min(MAX_ATTACK_DICE, result["commit"] - attacker_lost)
        if attacker.troops > 1:
            minimum = min(minimum, attacker.troops - 1)
        else:
            minimum = 1
        state.record_attack_capture(attacker_id, defender_id, minimum)
        result["capture_min"] = minimum

        if not state.players[defender_owner].occupied:
            state.transfer_cards_on_elimination(defender_owner, player_id)
    else:
        defender.troops -= defender_lost
        attacker.troops -= attacker_lost

    state.last_battle = result
    state.remove_eliminated_players()
    state.win_conditions_met()
    return result


def attack_capture(state: GameState, player_id: int, armies: int) -> dict[str, Any]:
    """Move survivors into the captured territory and release the attack lock."""
    _require_current(state, player_id)
    if not state.attack_capture_needed:
        raise ActionError("No capture pending")
    origin_id = state.attack_capture_origin
    dest_id = state.attack_capture_destination
    assert origin_id is not None and dest_id is not None
    origin = state.get_country(origin_id)
    dest = state.get_country(dest_id)
    if origin.owner_id != player_id or dest.owner_id != player_id:
        raise ActionError("Invalid capture countries")
    if armies < state.attack_capture_min_armies:
        raise ActionError(f"Must move at least {state.attack_capture_min_armies} armies")
    if origin.troops <= armies:
        raise ActionError("Must leave at least one army behind")

    origin.troops -= armies
    dest.troops = armies
    state.clear_attack_capture()
    return {"ok": True, "type": "attack_capture", "armies": armies}


def end_attacks(state: GameState, player_id: int) -> dict[str, Any]:
    """Award at most one conquest card before fortification."""
    _require_current(state, player_id)
    if state.pre_game_play or state.stage != TurnStage.BATTLES:
        raise ActionError("Not in battle stage")
    if state.attack_capture_needed:
        raise ActionError("Complete capture first")
    if state.won_battle:
        card = state.draw_card()
        if card:
            state.current_player.cards.append(card)
        state.stage = TurnStage.FORTIFY
        return {"ok": True, "type": "end_attacks", "card": card.to_dict() if card else None}
    state.stage = TurnStage.FORTIFY
    return {"ok": True, "type": "end_attacks", "card": None}


def fortify(
    state: GameState,
    player_id: int,
    from_id: int | None,
    to_id: int | None,
    armies: int | None,
) -> dict[str, Any]:
    """Optionally move armies between friendly neighbours, then pass the turn."""
    _require_current(state, player_id)
    if state.pre_game_play or state.stage != TurnStage.FORTIFY:
        raise ActionError("Cannot fortify now")

    if from_id is not None and to_id is not None and armies is not None:
        origin = state.get_country(from_id)
        dest = state.get_country(to_id)
        if origin.owner_id != player_id or dest.owner_id != player_id:
            raise ActionError("Both countries must be yours")
        if to_id not in origin.neighbours:
            raise ActionError("Countries must be adjacent")
        if armies < 1 or origin.troops <= armies:
            raise ActionError("Invalid army move")
        origin.troops -= armies
        dest.troops += armies
        state.end_turn()
        return {"ok": True, "type": "fortify", "from": from_id, "to": to_id, "armies": armies}

    state.end_turn()
    return {"ok": True, "type": "fortify_skip"}


def apply_action(state: GameState, player_id: int, payload: dict[str, Any]) -> dict[str, Any]:
    """Dispatch human and bot payloads through the same rule checks."""
    action = payload.get("action")
    if action == "setup":
        return setup_claim(state, player_id, int(payload["country_id"]))
    if action == "trade":
        card_ids = payload.get("card_ids")
        return trade_in(state, player_id, None if card_ids is None else [int(c) for c in card_ids])
    if action == "deploy":
        placements = {int(k): int(v) for k, v in payload.get("placements", {}).items()}
        return deploy(state, player_id, placements)
    if action == "attack":
        mode = payload.get("mode")
        dice = payload.get("dice")
        commit = payload.get("commit")
        return attack(
            state,
            player_id,
            int(payload["attacker_id"]),
            int(payload["defender_id"]),
            mode=mode,
            attack_dice_count=None if dice is None else int(dice),
            commit=None if commit is None else int(commit),
        )
    if action == "attack_capture":
        return attack_capture(state, player_id, int(payload["armies"]))
    if action == "end_attacks":
        return end_attacks(state, player_id)
    if action == "fortify":
        from_id = payload.get("from_id")
        to_id = payload.get("to_id")
        armies = payload.get("armies")
        return fortify(
            state,
            player_id,
            None if from_id is None else int(from_id),
            None if to_id is None else int(to_id),
            None if armies is None else int(armies),
        )
    raise ActionError(f"Unknown action: {action}")
