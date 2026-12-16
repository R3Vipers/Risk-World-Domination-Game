import unittest
from types import SimpleNamespace
from unittest.mock import patch

from .bot import planned_action
from .combat import blitz_probability, compare_dice, resolve_blitz, round_distribution
from .model import TurnStage


class CombatTests(unittest.TestCase):
    def test_odds(self):
        self.assertAlmostEqual(blitz_probability(1, 1), 15 / 36)
        self.assertAlmostEqual(blitz_probability(2, 1), 125 / 216 + 91 / 216 * 15 / 36)
        self.assertAlmostEqual(blitz_probability(3, 2), 0.655954, places=6)
        self.assertIsNone(blitz_probability(500, 500))
        self.assertEqual(compare_dice([5, 4, 1], [5, 4]), (2, 0))
        self.assertEqual(
            {(a, d): round(p * 7776) for a, d, p in round_distribution(3, 2)},
            {(0, 2): 2890, (1, 1): 2611, (2, 0): 2275},
        )

    @patch("risk.combat.roll_dice", side_effect=[[4, 3, 1], [6, 5], [2], [2, 1]])
    def test_partial_commitment(self, roll):
        result = resolve_blitz(10, 2, 3)
        self.assertEqual([r["dice"] for r in result["rounds"]], [3, 1])
        self.assertFalse(result["conquered"])
        self.assertEqual(result["attacker_troops"], 7)
        self.assertEqual(result["defender_troops"], 2)

    @patch("risk.combat.roll_dice", side_effect=[[6, 5, 3], [4, 2]])
    def test_stop_on_win(self, roll):
        result = resolve_blitz(8, 2, 6)
        self.assertTrue(result["conquered"])
        self.assertEqual(len(result["rounds"]), 1)

    def test_bot_reconsiders_after_manual(self):
        countries = {
            1: SimpleNamespace(troops=4, neighbours={2}),
            2: SimpleNamespace(troops=2, neighbours={1}),
        }
        state = SimpleNamespace(
            blitz_rule="true_random",
            current_player=SimpleNamespace(occupied={1}),
            stage=TurnStage.BATTLES,
            deploy_bonus_countries=None,
            map=SimpleNamespace(countries=countries),
        )
        pending = [["balanced", 1, 2, 4, 2], ["safe", 2, 3, 3, 1]]
        self.assertEqual(planned_action(state, pending)["mode"], "classic")
        self.assertFalse(pending)
        countries[2].troops = 1
        self.assertEqual(planned_action(state, [["safe", 1, 2, 4, 1]])["mode"], "blitz")

    def test_balanced(self):
        from .combat import balanced_distribution, recommended_mode, resolve_balanced

        self.assertAlmostEqual(blitz_probability(2, 1, "balanced"), 0.88899276)
        self.assertEqual(blitz_probability(3, 1, "balanced"), 1)
        self.assertEqual(blitz_probability(1, 5, "balanced"), 0)
        self.assertEqual(recommended_mode(3, 2, "balanced"), "blitz")
        self.assertEqual(recommended_mode(3, 2), "classic")
        self.assertEqual(recommended_mode(1, 1, "balanced"), "classic")
        for a, d in [(1, 1), (2, 1), (5, 5), (30, 20), (400, 400)]:
            distribution = balanced_distribution(a, d)
            self.assertAlmostEqual(sum(w for _, w in distribution), 1)
            for k, weight in distribution:
                self.assertTrue(-d <= k <= a and k and weight > 0)
                with patch("risk.combat.random.choices", return_value=[k]):
                    result = resolve_balanced(a, d)
                self.assertEqual(result["attacker_lost"], a - max(k, 0))
                self.assertEqual(result["defender_lost"], d - max(-k, 0))
                self.assertEqual(result["conquered"], k > 0)
