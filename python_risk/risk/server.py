"""FastAPI routes and WebSocket notifications for multiplayer games."""

from __future__ import annotations

import asyncio
import webbrowser
from typing import Any

import uvicorn
from fastapi import FastAPI, HTTPException, Query, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from .actions import apply_action
from .bot import choose_action
from .constants import (
    DEFAULT_PLAYERS,
    MAX_NAME_LENGTH,
    MAX_PLAYERS,
    MIN_PLAYERS,
    SERVER_PORT,
    STATIC_DIR,
)
from .dice import BlitzRule
from .odds import blitz_probability, recommended_mode
from .session import manager
from .spectra import check_install
from .spectra_trace import write

app = FastAPI(title="Risk World Domination", version="1.0.0")


class CreateRoomBody(BaseModel):
    blitz_rule: BlitzRule = "true_random"
    name: str = Field(min_length=1, max_length=MAX_NAME_LENGTH)
    max_players: int = Field(default=DEFAULT_PLAYERS, ge=MIN_PLAYERS, le=MAX_PLAYERS)


class JoinRoomBody(BaseModel):
    code: str = Field(min_length=4, max_length=12)
    name: str = Field(min_length=1, max_length=MAX_NAME_LENGTH)


class StartBody(BaseModel):
    spectra: bool = False
    code: str
    token: str


class ActionBody(BaseModel):
    code: str
    token: str
    action: dict[str, Any]


class ConnectionHub:
    """Group active WebSockets by room for lobby and turn updates."""

    def __init__(self) -> None:
        self.rooms: dict[str, set[WebSocket]] = {}

    async def connect(self, code: str, websocket: WebSocket) -> None:
        await websocket.accept()
        self.rooms.setdefault(code.upper(), set()).add(websocket)

    def disconnect(self, code: str, websocket: WebSocket) -> None:
        sockets = self.rooms.get(code.upper())
        if not sockets:
            return
        sockets.discard(websocket)
        if not sockets:
            self.rooms.pop(code.upper(), None)

    async def broadcast(self, code: str, message: dict[str, Any]) -> None:
        """Publish a room update and discard unreachable connections."""
        sockets = list(self.rooms.get(code.upper(), set()))
        dead: list[WebSocket] = []
        for ws in sockets:
            try:
                await ws.send_json(message)
            except (WebSocketDisconnect, OSError, RuntimeError):
                dead.append(ws)
        for ws in dead:
            self.disconnect(code, ws)


hub = ConnectionHub()


@app.get("/")
async def index() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


@app.post("/api/rooms")
async def create_room(body: CreateRoomBody) -> dict[str, Any]:
    try:
        return manager.create_room(body.name, body.max_players, body.blitz_rule)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/rooms/join")
async def join_room(body: JoinRoomBody) -> dict[str, Any]:
    try:
        result = manager.join_room(body.code, body.name)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    await hub.broadcast(result["code"], {"type": "lobby", "lobby": result["lobby"]})
    return result


@app.get("/api/blitz-odds")
def blitz_odds(
    commit: int = Query(ge=1), defenders: int = Query(ge=1), rule: BlitzRule = "true_random"
):
    """Return the conquest probability and suggested rolling mode."""
    return {
        "chance": blitz_probability(commit, defenders, rule),
        "mode": recommended_mode(commit, defenders, rule),
    }


@app.post("/api/rooms/start")
async def start_room(body: StartBody) -> dict[str, Any]:
    """Test the optional planner before creating the match."""
    try:
        if body.spectra:
            room = manager._room(body.code)
            if room.host_token != body.token or room.started:
                raise ValueError("Only a waiting room host can add Spectra")
            await asyncio.to_thread(check_install)
        result = manager.start_game(body.code, body.token, body.spectra)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    await hub.broadcast(
        body.code,
        {"type": "started", "lobby": result["lobby"]},
    )
    return result


@app.get("/api/rooms/{code}")
async def get_lobby(code: str, token: str) -> dict[str, Any]:
    try:
        return manager.get_state(code, token)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/api/action")
async def perform_action(body: ActionBody) -> dict[str, Any]:
    """Run the human command and any resulting bot turn before notifying clients."""
    try:
        result = manager.perform(body.code, body.token, body.action)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    room = manager._room(body.code)
    state = room.state
    if room.bot_id == state.current_player_id:
        pending = []
        while room.bot_id == state.current_player_id and (
            state.winner_id is None or state.attack_capture_needed
        ):
            action = await asyncio.to_thread(choose_action, state, pending)
            outcome = apply_action(state, room.bot_id, action)
            if action["action"] != "setup":
                summary = {
                    k: outcome[k]
                    for k in ("attacker_lost", "defender_lost", "conquered")
                    if k in outcome
                }
                write(state.spectra_log, f"PLAYED {action} {summary or ''}")
        result["state"] = state.to_dict(viewer_id=room.seats[body.token].player_id)
    await hub.broadcast(
        body.code,
        {
            "type": "state",
            "result": result.get("result"),
            "lobby": result["lobby"],
        },
    )
    return result


@app.websocket("/ws/{code}")
async def room_socket(websocket: WebSocket, code: str, token: str = "") -> None:
    """Track connections and notify the lobby when seats connect or leave."""
    await hub.connect(code, websocket)
    if token:
        manager.mark_connection(code, token, True)
        try:
            snapshot = manager.get_state(code, token)
            await websocket.send_json({"type": "snapshot", **snapshot})
        except ValueError:
            await websocket.send_json({"type": "error", "detail": "Invalid room or token"})
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        hub.disconnect(code, websocket)
        if token:
            manager.mark_connection(code, token, False)
            room = manager.rooms.get(code.upper())
            if room:
                await hub.broadcast(code, {"type": "lobby", "lobby": room.public_lobby()})


app.mount("/static", StaticFiles(directory=STATIC_DIR), name="static")


def main() -> None:
    """Run the local game server and open the browser after startup."""
    host = "0.0.0.0"
    port = SERVER_PORT

    async def _open_browser() -> None:
        await asyncio.sleep(0.8)
        webbrowser.open(f"http://127.0.0.1:{port}/")

    config = uvicorn.Config(app, host=host, port=port, log_level="info")
    server = uvicorn.Server(config)

    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    loop.create_task(_open_browser())
    print(f"Risk server running at http://127.0.0.1:{port}/")
    print("Other players on your network can join via your LAN IP and this port.")
    loop.run_until_complete(server.serve())


if __name__ == "__main__":
    main()
