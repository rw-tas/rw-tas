"""Example RW-TAS micro/macro script.

Run inside the TAStudio 'Python Scripting' tab while connected to a live match
with an active recording (RECORD or READ_WRITE mode).
"""

import math

state = ctx.live_state()
base_tick = int(state.get("tick", 0)) + 2
player_team = int(state.get("playerTeamId", 0))
units = ctx.live_units(team=player_team)

combat = [u for u in units if not u.get("isBuilding")]
print(f"Found {len(combat)} player mobile unit(s) at tick {state.get('tick', 0)}.")

# Issue simultaneous fan-out move orders on exact tick `base_tick` (Command-Level TAS!)
for idx, unit in enumerate(combat):
    angle = (idx / max(1, len(combat))) * math.tau
    tx = float(unit["x"]) + math.cos(angle) * 120.0
    ty = float(unit["y"]) + math.sin(angle) * 120.0
    ctx.attack_move(base_tick, [unit["id"]], tx, ty)
    print(f"  T{base_tick}: attackMove unit #{unit['id']} ({unit['type']}) -> ({tx:.0f}, {ty:.0f})")
