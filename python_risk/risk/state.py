"""Mutable board, turn order and capture state for one match."""

from __future__ import annotations

from typing import Any

from .constants import (
    MIN_REINFORCEMENTS,
    PLAYER_COLORS,
    STARTING_ARMIES,
    TERRITORIES_PER_ARMY,
)
from .model import Country, Player, RiskCard, RiskMap, TurnStage


class GameState:
    """Track a single game from initial placement through victory."""

    def __init__(self, risk_map: RiskMap, players: list[Player]) -> None:
        self.spectra_log = None
        self.blitz_rule = "true_random"
        self.map = risk_map
        self.players = {p.player_id: p for p in players}
        self.player_order = [p.player_id for p in players]
        self.deck: list[RiskCard] = risk_map.build_deck()
        self.current_player_id = self.player_order[0]
        self.first_player_id = self.player_order[0]
        self.winner_id: int | None = None
        self.stage = TurnStage.TRADING
        self.won_battle = False
        self.card_sets_traded_in = 0
        self.pre_game_play = True
        self.turns = 0
        self.deploy_bonus_countries: set[int] | None = None
        self.clear_attack_capture()
        self.lost_players: list[int] = []
        self.last_battle: dict[str, Any] | None = None

        armies = STARTING_ARMIES[len(players)]
        for i, player in enumerate(players):
            player.unassigned_armies = armies
            player.color = PLAYER_COLORS[i % len(PLAYER_COLORS)]

    @property
    def current_player(self) -> Player:
        return self.players[self.current_player_id]

    def get_player(self, player_id: int) -> Player | None:
        return self.players.get(player_id)

    def get_country(self, country_id: int) -> Country:
        return self.map.countries[country_id]

    def has_unassigned_countries(self) -> bool:
        return bool(self.map.unassigned_countries())

    def anyone_has_unassigned_armies(self) -> bool:
        return any(p.unassigned_armies > 0 for p in self.players.values())

    def next_stage(self) -> None:
        self.stage = self.stage.next()

    def next_player(self) -> None:
        """Advance past eliminated players and count the turn transition."""
        idx = self.player_order.index(self.current_player_id)
        for offset in range(1, len(self.player_order) + 1):
            candidate = self.player_order[(idx + offset) % len(self.player_order)]
            if candidate in self.players:
                self.current_player_id = candidate
                break
        self.turns += 1

    def end_turn(self) -> None:
        """Pass control and reset rewards and combat history."""
        self.next_player()
        self._begin_turn()

    def end_pre_game(self) -> None:
        """Return control to the first player after initial placement."""
        self.pre_game_play = False
        self.current_player_id = self.first_player_id
        self._begin_turn()

    def _begin_turn(self) -> None:
        """Reset per-turn state before the active player can trade cards."""
        if not self.pre_game_play:
            self.pre_turn_calculate_unassigned_armies(self.current_player)
        self.stage = TurnStage.TRADING
        self.won_battle = False
        self.last_battle = None

    def pre_turn_calculate_unassigned_armies(self, player: Player) -> None:
        """Combine territory income with bonuses for fully controlled continents."""
        amount = max(MIN_REINFORCEMENTS, len(player.occupied) // TERRITORIES_PER_ARMY)
        for continent in self.map.continents.values():
            if continent.country_ids and all(
                self.map.countries[cid].owner_id == player.player_id
                for cid in continent.country_ids
            ):
                amount += continent.reinforcement_value
        player.unassigned_armies = amount

    def territory_captured(self) -> None:
        self.won_battle = True

    def draw_card(self) -> RiskCard | None:
        if not self.deck:
            return None
        return self.deck.pop(0)

    def record_attack_capture(self, origin: int, destination: int, minimum: int) -> None:
        """Pause further attacks until the winner moves troops into the new territory."""
        self.attack_capture_needed = True
        self.attack_capture_origin = origin
        self.attack_capture_destination = destination
        self.attack_capture_min_armies = minimum

    def clear_attack_capture(self) -> None:
        self.attack_capture_needed = False
        self.attack_capture_origin = None
        self.attack_capture_destination = None
        self.attack_capture_min_armies = -1

    def win_conditions_met(self) -> bool:
        """Record the first player controlling the whole map."""
        total = len(self.map.countries)
        for player in self.players.values():
            if len(player.occupied) == total:
                self.winner_id = player.player_id
                return True
        return False

    def remove_eliminated_players(self) -> list[int]:
        """Remove players without countries once setup has finished."""
        removed: list[int] = []
        if self.pre_game_play:
            return removed
        for pid in list(self.players.keys()):
            player = self.players[pid]
            if not player.occupied:
                removed.append(pid)
                self.lost_players.append(pid)
                del self.players[pid]
                if pid in self.player_order:
                    self.player_order.remove(pid)
        return removed

    def transfer_cards_on_elimination(self, eliminated_id: int, conqueror_id: int) -> None:
        eliminated = self.players.get(eliminated_id)
        conqueror = self.players.get(conqueror_id)
        if not eliminated or not conqueror:
            return
        conqueror.cards.extend(eliminated.cards)
        eliminated.cards.clear()

    def to_dict(self, viewer_id: int | None = None) -> dict[str, Any]:
        """Serialize the board and restrict card details to the requested viewer."""
        players_out = []
        for pid in self.player_order:
            player = self.players[pid]
            include_cards = viewer_id is None or viewer_id == pid
            players_out.append(player.to_dict(self.map.countries, include_cards=include_cards))

        return {
            "map": self.map.to_dict(),
            "players": players_out,
            "current_player": self.current_player_id,
            "blitz_rule": self.blitz_rule,
            "winner": self.winner_id,
            "turn_stage": self.stage.value if not self.pre_game_play else "STAGE_SETUP",
            "won_battle": self.won_battle,
            "all_countries_claimed": not self.has_unassigned_countries(),
            "pre_game_play": self.pre_game_play,
            "attack_capture_needed": self.attack_capture_needed,
            "attack_capture_origin": self.attack_capture_origin,
            "attack_capture_destination": self.attack_capture_destination,
            "attack_capture_min_armies_to_move_in": self.attack_capture_min_armies,
            "setOfCountriesWhereAtLeastOneNeedsToBeDeployedTo": sorted(
                self.deploy_bonus_countries or []
            ),
            "card_sets_traded_in": self.card_sets_traded_in,
            "last_battle": self.last_battle,
            "deck_remaining": len(self.deck),
        }
