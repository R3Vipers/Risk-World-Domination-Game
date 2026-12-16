import asyncio
from unittest.mock import patch

from risk.actions import apply_action
from risk.engine_smoke import run
from risk.server import ActionBody, StartBody, manager, perform_action, start_room
from risk.spectra import example, solve


async def smoke(rule="true_random"):
    room = manager.create_room("Human", 2, rule)
    assert room["lobby"]["blitz_rule"] == rule
    auth = {"code": room["code"], "token": room["token"]}
    await start_room(StartBody(**auth, spectra=True))
    state = manager.rooms[room["code"]].state

    assert state.to_dict()["blitz_rule"] == rule

    async def play(action, **kwargs):
        await perform_action(ActionBody(**auth, action=dict(action=action, **kwargs)))
        assert state.current_player_id == 0

    while state.pre_game_play:
        choices = state.map.unassigned_countries() or state.current_player.occupied
        await play("setup", country_id=min(choices))
    await play("trade")
    await play(
        "deploy",
        placements={
            str(min(state.current_player.occupied)): state.current_player.unassigned_armies
        },
    )
    await play("end_attacks")
    with patch("risk.server.apply_action", wraps=apply_action) as bot_action:
        await play("fortify")
    actions = [call.args[2]["action"] for call in bot_action.call_args_list]
    assert "deploy" in actions and "attack" in actions, actions
    assert state.stage.value == "STAGE_TRADING"
    trace = state.spectra_log.read_text(encoding="utf-8")
    for marker in ("INPUT", "QUERY goal=", "RESULT [", "OUTPUT [[", "PLAYED", "conquered"):
        assert marker in trace, marker
    assert room["token"] not in trace
    print("Spectra turn ok", state.spectra_log)


def deep_plans():
    # One deployment, one transit conquest and six objective territories.
    board = {x: (x == 0, 1, sorted({x - 1, x + 1} & set(range(8)))) for x in range(8)}
    for objective in ("continent", "eliminate", "break", "card"):
        targets = list(range(2, 8)) if objective in ("continent", "eliminate") else [7]
        steps = solve(board, 16, [0], [(objective, targets)])
        assert steps[0] == ["place", 0, 1, 16]
        assert [step[1:3] for step in steps[1:]] == [[x, x + 1] for x in range(7)]
        print(objective, "seven conquests ok")


if __name__ == "__main__":
    deep_plans()
    run()
    board, reserve, allowed, goals = example()
    assert solve(board, reserve, allowed, goals) == [
        ["place", 1, 1, 6],
        ["safe", 1, 2, 7, 1],
        ["safe", 2, 3, 5, 2],
    ]
    assert not solve(board, 3, allowed, goals)
    assert solve(board, 4, allowed, goals)[-1][0] == "risky"
    assert solve(board, 5, allowed, goals)[-1][0] == "balanced"
    assert len(solve(board, reserve, allowed, [("break", [3])])) == 3
    board[4] = (True, 1, [2])
    board[2][2].append(4)
    board[1] = (True, 4, [2])
    assert solve(board, 3, [4, 1], goals)[0] == ["place", 1, 4, 3]
    assert not solve(board, 3, [4], goals)
    assert solve(board, 3, [4], goals + [("card", [2])])[-1][2] == 2
    asyncio.run(smoke())
    asyncio.run(smoke("balanced"))
