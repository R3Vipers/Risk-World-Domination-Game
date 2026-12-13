from __future__ import annotations

import secrets
import uuid
from dataclasses import dataclass, field
from typing import Any

from .actions import ActionError, apply_action
from .model import Player, RiskMap, default_map_path
from .state import GameState
from .spectra_trace import start_trace


@dataclass
class Seat:
    player_id: int
    name: str
    token: str
    connected: bool = True


@dataclass
class Room:
    code: str
    host_token: str
    max_players: int
    seats: dict[str, Seat] = field(default_factory=dict)  # token -> seat
    state: GameState | None = None
    started: bool = False
    blitz_rule: str = "true_random"
    bot_id: int | None = None
    next_player_id: int = 0

    def public_lobby(self) -> dict[str, Any]:
        return {
            "code": self.code,
            "max_players": self.max_players,
            "started": self.started,
            "blitz_rule": self.blitz_rule,
            "players": [
                {"id": s.player_id, "name": s.name, "connected": s.connected}
                for s in sorted(self.seats.values(), key=lambda x: x.player_id)
            ],
        }


class GameManager:
    def __init__(self) -> None:
        self.rooms: dict[str, Room] = {}

    def create_room(self, host_name: str, max_players: int = 4, blitz_rule: str = "true_random") -> dict[str, Any]:
        if max_players < 2 or max_players > 6:
            raise ValueError("Player count must be between 2 and 6")
        code = secrets.token_hex(3).upper()
        while code in self.rooms:
            code = secrets.token_hex(3).upper()
        host_token = str(uuid.uuid4())
        room = Room(
            code=code,
            host_token=host_token,
            max_players=max_players,
            blitz_rule=blitz_rule,
        )
        seat = Seat(player_id=0, name=host_name.strip() or "Host", token=host_token)
        room.seats[host_token] = seat
        room.next_player_id = 1
        self.rooms[code] = room
        return {
            "code": code,
            "token": host_token,
            "player_id": 0,
            "is_host": True,
            "lobby": room.public_lobby(),
        }

    def join_room(self, code: str, name: str) -> dict[str, Any]:
        room = self.rooms.get(code.upper())
        if room is None:
            raise ValueError("Room not found")
        if room.started:
            raise ValueError("Game already started")
        if len(room.seats) >= room.max_players:
            raise ValueError("Room is full")
        token = str(uuid.uuid4())
        seat = Seat(
            player_id=room.next_player_id,
            name=name.strip() or f"Player {room.next_player_id + 1}",
            token=token,
        )
        room.next_player_id += 1
        room.seats[token] = seat
        return {
            "code": room.code,
            "token": token,
            "player_id": seat.player_id,
            "is_host": False,
            "lobby": room.public_lobby(),
        }

    def start_game(self, code: str, token: str, spectra: bool = False) -> dict[str, Any]:
        room = self._room(code)
        if token != room.host_token:
            raise ValueError("Only the host can start the game")
        if room.started:
            raise ValueError("Game already started")
        if spectra:
            bot = self.join_room(code, "Spectra")
            room.bot_id = bot["player_id"]
        if len(room.seats) < 2:
            raise ValueError("Need at least 2 players")

        seats = sorted(room.seats.values(), key=lambda s: s.player_id)
        players = [Player(player_id=s.player_id, name=s.name) for s in seats]
        risk_map = RiskMap(default_map_path())
        room.state = GameState(risk_map, players)
        room.state.blitz_rule = room.blitz_rule
        if spectra:
            start_trace(room.state, room.code)
        room.started = True
        return {"lobby": room.public_lobby(), "state": room.state.to_dict()}

    def get_state(self, code: str, token: str) -> dict[str, Any]:
        room = self._room(code)
        seat = self._seat(room, token)
        if room.state is None:
            return {"lobby": room.public_lobby(), "started": False}
        return {
            "lobby": room.public_lobby(),
            "started": True,
            "player_id": seat.player_id,
            "state": room.state.to_dict(viewer_id=seat.player_id),
        }

    def perform(self, code: str, token: str, payload: dict[str, Any]) -> dict[str, Any]:
        room = self._room(code)
        seat = self._seat(room, token)
        if room.state is None or not room.started:
            raise ValueError("Game has not started")
        try:
            result = apply_action(room.state, seat.player_id, payload)
        except ActionError as exc:
            raise ValueError(str(exc)) from exc
        return {
            "result": result,
            "state": room.state.to_dict(viewer_id=seat.player_id),
            "lobby": room.public_lobby(),
        }

    def mark_connection(self, code: str, token: str, connected: bool) -> None:
        room = self.rooms.get(code.upper())
        if not room:
            return
        seat = room.seats.get(token)
        if seat:
            seat.connected = connected

    def _room(self, code: str) -> Room:
        room = self.rooms.get(code.upper())
        if room is None:
            raise ValueError("Room not found")
        return room

    def _seat(self, room: Room, token: str) -> Seat:
        seat = room.seats.get(token)
        if seat is None:
            raise ValueError("Invalid player token")
        return seat


manager = GameManager()
