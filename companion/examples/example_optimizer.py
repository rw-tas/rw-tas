"""Example custom micro/macro optimization script using `companion.optimizer`.

Demonstrates sweeping both attack-move timing (`t_move`) and destination offset
(`dx`, `dy`) from a baseline Greenzone tick to maximize combat advantage or
minimize arrival distance on a live RW-TAS instance.

Usage (while RW is running with `scripts/launch-tas.ps1`):
    python -m companion.examples.example_optimizer --port 43980
"""

from __future__ import annotations

import argparse
from typing import Any

from companion.optimizer import (
    FloatRange,
    IntRange,
    TasOptimizer,
    TrialResult,
    make_script_builder,
    obj_combat_advantage,
)
from companion.rwtas_client import RwTasClient
from companion.scripting import TasScriptContext


def main() -> int:
    parser = argparse.ArgumentParser(description="Example RW-TAS Micro Optimizer")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=43980)
    parser.add_argument("--baseline-tick", type=int, default=0)
    parser.add_argument("--eval-tick", type=int, default=180)
    parser.add_argument("--max-trials", type=int, default=16)
    args = parser.parse_args()

    client = RwTasClient(host=args.host, port=args.port)
    client.connect(timeout=5.0)
    try:
        st = client.get_state()
        p_team = int(st.get("playerTeamId", st.get("playerTeam", 0)))
        units = list(client.get_units(team=p_team).get("units", []))
        combat_units = [u for u in units if not u.get("isBuilding") and not u.get("dead")]
        if not combat_units:
            raise RuntimeError("No live mobile player units found.")
        lead = combat_units[0]
        unit_ids = [int(u["id"]) for u in combat_units[:4]]
        base_x = float(lead["x"]) + 240.0
        base_y = float(lead["y"])

        def _script(params: dict[str, Any], ctx: TasScriptContext) -> None:
            ctx.attack_move(
                tick=int(params["t_move"]),
                unit_ids=unit_ids,
                x=base_x + float(params["dx"]),
                y=base_y + float(params["dy"]),
            )

        space = [
            IntRange("t_move", args.baseline_tick + 1, args.baseline_tick + 25, step=3),
            FloatRange("dx", -100.0, 100.0, step=50.0),
            FloatRange("dy", -100.0, 100.0, step=50.0),
        ]

        mv = client.get_movie()
        base_cmds = list(mv.get("commands", []))
        opt = TasOptimizer(
            client=client,
            base_commands=base_cmds,
            baseline_tick=args.baseline_tick,
            eval_tick=args.eval_tick,
            player_team=p_team,
        )

        def _on_trial(tr: TrialResult, best: TrialResult) -> None:
            mark = "*" if tr.trial_index == best.trial_index else " "
            print(f"{mark} Trial #{tr.trial_index:02d}: score={tr.score:.2f} params={tr.params} ({tr.elapsed_ms:.0f} ms)")

        res = opt.run_search(
            strategy="coordinate_descent",
            param_space=space,
            builder=make_script_builder(_script, default_team=p_team, keep_base_commands=True),
            objective=obj_combat_advantage(),
            max_trials=args.max_trials,
            on_trial=_on_trial,
        )
        if res.best is not None:
            print(f"\nWinner: score={res.best.score:.2f} params={res.best.params}")
            opt.apply_result(res.best, increment_rerecord=True, seek_to_eval=True)
        return 0
    finally:
        client.close()


if __name__ == "__main__":
    raise SystemExit(main())
