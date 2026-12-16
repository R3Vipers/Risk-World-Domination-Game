"""Map data, player holdings, cards and turn stages."""

from __future__ import annotations

import json
import random
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Any

from .constants import PLAYER_COLORS, PROJECT_ROOT

__all__ = [
    "PLAYER_COLORS",
    "Continent",
    "Country",
    "Player",
    "RiskCard",
    "RiskCardType",
    "RiskMap",
    "TurnStage",
    "default_map_path",
]


class RiskCardType(str, Enum):
    INFANTRY = "infantry"
    CAVALRY = "cavalry"
    ARTILLERY = "artillery"
    WILDCARD = "wildcard"


class TurnStage(str, Enum):
    TRADING = "STAGE_TRADING"
    DEPLOYING = "STAGE_DEPLOYING"
    BATTLES = "STAGE_BATTLES"
    GET_CARD = "STAGE_GET_CARD"
    FORTIFY = "STAGE_FORTIFY"
    FINISH = "STAGE_FINISH"

    def next(self) -> TurnStage:
        order = list(TurnStage)
        return order[(order.index(self) + 1) % len(order)]


@dataclass
class RiskCard:
    card_id: int
    card_type: RiskCardType

    def to_dict(self) -> dict[str, Any]:
        """Include the hand only when the caller permits card details."""
        return {"id": self.card_id, "type": self.card_type.value}


@dataclass
class Country:
    country_id: int
    name: str
    troops: int = 0
    owner_id: int | None = None
    neighbours: set[int] = field(default_factory=set)

    def to_dict(self) -> dict[str, Any]:
        """Return the public fields needed by the browser."""
        return {
            "id": self.country_id,
            "name": self.name,
            "troops": self.troops,
            "owner": self.owner_id,
            "neighbours": sorted(self.neighbours),
        }


@dataclass
class Continent:
    continent_id: int
    name: str
    country_ids: list[int] = field(default_factory=list)
    reinforcement_value: int = 0

    def to_dict(self) -> dict[str, Any]:
        """Return the public fields needed by the browser."""
        return {
            "id": self.continent_id,
            "name": self.name,
            "countries": self.country_ids,
            "reinforcement_value": self.reinforcement_value,
        }


@dataclass
class Player:
    player_id: int
    name: str
    occupied: set[int] = field(default_factory=set)
    cards: list[RiskCard] = field(default_factory=list)
    unassigned_armies: int = 0
    color: str = "#4a6fa5"

    def sum_troops(self, countries: dict[int, Country]) -> int:
        return sum(countries[cid].troops for cid in self.occupied if cid in countries)

    def card_by_id(self, card_id: int) -> RiskCard | None:
        for card in self.cards:
            if card.card_id == card_id:
                return card
        return None

    def remove_cards(self, cards: list[RiskCard]) -> None:
        remove_ids = {c.card_id for c in cards}
        self.cards = [c for c in self.cards if c.card_id not in remove_ids]

    def to_dict(self, countries: dict[int, Country], include_cards: bool = True) -> dict[str, Any]:
        """Return the public fields needed by the browser."""
        data: dict[str, Any] = {
            "id": self.player_id,
            "name": self.name,
            "color": self.color,
            "occupied_countries": sorted(self.occupied),
            "unassigned_armies": self.unassigned_armies,
            "troop_total": self.sum_troops(countries),
            "card_count": len(self.cards),
        }
        if include_cards:
            data["cards"] = [c.to_dict() for c in self.cards]
        return data


class RiskMap:
    """Build a fresh territory graph and continent bonuses from a map file."""

    def __init__(self, path: Path | str) -> None:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        if str(data.get("data", "")).lower() != "map":
            raise ValueError("Invalid map data")

        self.countries: dict[int, Country] = {}
        for key, name in data["country_names"].items():
            cid = int(key)
            self.countries[cid] = Country(country_id=cid, name=str(name))

        self.continents: dict[int, Continent] = {}
        for key, name in data["continent_names"].items():
            cid = int(key)
            self.continents[cid] = Continent(continent_id=cid, name=str(name))

        for pair in data["connections"]:
            a, b = int(pair[0]), int(pair[1])
            self.countries[a].neighbours.add(b)
            self.countries[b].neighbours.add(a)

        for key, members in data["continents"].items():
            continent = self.continents[int(key)]
            continent.country_ids = [int(m) for m in members]

        for key, value in data["continent_values"].items():
            self.continents[int(key)].reinforcement_value = int(value)

        self._card_data = data["country_card"]
        self._wildcards = int(data["wildcards"])

    def build_deck(self) -> list[RiskCard]:
        """Shuffle territory cards and wildcards for a new game."""
        type_map = {
            0: RiskCardType.INFANTRY,
            1: RiskCardType.CAVALRY,
            2: RiskCardType.ARTILLERY,
        }
        deck: list[RiskCard] = []
        for key, type_id in self._card_data.items():
            deck.append(RiskCard(int(key), type_map[int(type_id)]))
        for i in range(self._wildcards):
            deck.append(RiskCard(len(deck) + i, RiskCardType.WILDCARD))
        random.shuffle(deck)
        return deck

    def unassigned_countries(self) -> list[int]:
        return [c.country_id for c in self.countries.values() if c.owner_id is None]

    def to_dict(self) -> dict[str, Any]:
        """Return the public fields needed by the browser."""
        return {
            "countries": {str(cid): c.to_dict() for cid, c in self.countries.items()},
            "continents": {str(cid): c.to_dict() for cid, c in self.continents.items()},
        }


def default_map_path() -> Path:
    return PROJECT_ROOT / "data" / "defaultMap.json"
