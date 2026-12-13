"""Quick offline smoke test for core rules."""

from .actions import attack, deploy, end_attacks, fortify, setup_claim, trade_in
from .model import Player, RiskMap, default_map_path
from .state import GameState


def run() -> None:
    risk_map = RiskMap(default_map_path())
    players = [Player(0, "A"), Player(1, "B")]
    state = GameState(risk_map, players)
    assert state.pre_game_play
    assert len(state.map.countries) == 42

    # Alternate claiming until map filled, then reinforce remaining armies.
    guard = 0
    while state.pre_game_play and guard < 500:
        guard += 1
        pid = state.current_player_id
        if state.has_unassigned_countries():
            cid = state.map.unassigned_countries()[0]
        else:
            cid = next(iter(state.current_player.occupied))
        setup_claim(state, pid, cid)

    assert not state.pre_game_play
    assert state.stage.value == "STAGE_TRADING"
    trade_in(state, state.current_player_id, None)
    assert state.stage.value == "STAGE_DEPLOYING"

    player = state.current_player
    owned = next(iter(player.occupied))
    deploy(state, player.player_id, {owned: player.unassigned_armies})
    assert state.stage.value == "STAGE_BATTLES"

    # Find an adjacent enemy pair if any after setup, else end attacks.
    attacker = None
    defender = None
    for cid in player.occupied:
        country = state.get_country(cid)
        if country.troops < 2:
            continue
        for nid in country.neighbours:
            if state.get_country(nid).owner_id != player.player_id:
                attacker, defender = cid, nid
                break
        if attacker is not None:
            break

    if attacker is not None:
        attack(state, player.player_id, attacker, defender, mode="classic", attack_dice_count=1)
        if state.attack_capture_needed:
            from .actions import attack_capture

            attack_capture(state, player.player_id, state.attack_capture_min_armies)

    end_attacks(state, player.player_id)
    fortify(state, player.player_id, None, None, None)
    assert state.current_player_id != player.player_id

    # Blitz combat unit check
    from .combat import resolve_blitz

    blitz = resolve_blitz(10, 3, 9)
    assert blitz["rounds"]
    assert blitz["conquered"] or blitz["attacker_troops"] <= 1 or blitz["attacker_lost"] >= 1
    print("smoke ok")


if __name__ == "__main__":
    run()
