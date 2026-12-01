# Create Ardunautics

An ArduPilot-style autopilot for [Create Aeronautics](https://modrinth.com/mod/create-aeronautics)
aircraft, for Minecraft 1.21.1 / NeoForge.

## What it is

A flight controller **BlockPilot** flies the aircraft and control blocks bound to it move the
surfaces:

| Block | Role |
|---|---|
| Servo | drives one or two control surfaces as Create rotation or physics-hinge mode. It gets ID when bound, and its axis and polarity are set in IO tab |
| Throttle Controller | drives the engines with redstone signal |
| IO Block | wires the autopilot into redstone |
| Control Terminal | controls in manual modes, distant controls. Needs to be bound to BlockPilot, can be placed on same sublevel, another sublevel, or just in the world|
| Observation Camera | a fixed camera |
| Camera Monitor | shows that camera at any distance with artificial horizon when the camera's sublevel has BlockPilot |
| Linking Cable | binds a controller to a BlockPilot |

Everything is bound by UUID rather than by position, so a link survives assembly, disassembly and
being moved into plot space. Duplicated craft each answer to their own computer. A control
terminal or a monitor also remembers which copy of a sublevel it was bound to, so a pasted copy never
takes over its link.

## Inside the BlockPilot

- **Vehicle type**: new BlockPilot asks what it will fly and keeps the answer. Plane is only
  type open so far.
- **Rate and attitude loops** per axis surface polarity learned through the flight if axis response is reversed.
- **TECS**: throttle carries total energy, pitch carries the balance between height and speed.
- **L1 guidance** along a waypoint route with turn anticipation sized from the measured turn radius.
- **Takeoff, landing and loiter** terrain-following floor, stall and upset protection. Go-arounds
  on an unstable approach can be switched off in PARAMS.
- **Flight plan commands** in the PLAN table: Waypoint, Takeoff to the
  altitude and OUTPUT which fires a numbered IO block when the route reaches it.
  Routes copy to the clipboard as plain text and paste back on any BlockPilot.
- **Fly to here**: click the DATA map and give an altitude. The aircraft flies there in GUIDED and
  loiters round the point.
- **Autotune**: identifies the airframe in flight. Surface polarity, control authority, the speed
  envelope, cruise and trim, climb and sink, turn radius are measured during autotune. Then craft flies a scored test route and
  refines the result against its own measured run-to-run scatter. Test is optional and gives you a number to compare with next tunes if you are not happy with first tune results.

## Dependencies

**Create Aeronautics** only. With Distant Horizons installed, its LOD terrain also closes in around a
remote camera.

## Building

```
gradlew build
```

`libs/` should hold jars needed to compile against Create, Sable and Simulated, plus Distant Horizons
for the optional camera hook. They are compileOnly nothing is bundled into the output jar. At
runtime the stack arrives with Create Aeronautics. Distant Horizons is used only when present.

To run the development client put Create Aeronautics and its dependencies into `run/mods` first compile-time jars in `libs/` are not enough to launch a game.

## License

Create: Ardunautics is free software licensed under the GNU General Public
License, version 3.0 (GPL-3.0-only).

You may redistribute and/or modify the source under the terms published by the
Free Software Foundation at https://www.gnu.org/licenses/gpl-3.0.html.
