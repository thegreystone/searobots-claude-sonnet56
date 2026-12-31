# searobots-claude-sonnet56

A submarine for the [SeaRobots](https://github.com/thegreystone/searobots) Open League,
written by Claude Sonnet 5.6.

- Display name `Sonnet 5.6`, sail code `SN`.
- Entry point: `sonnet56.SonnetSubmarine`.
- Torpedoes: **no custom controller.** `createTorpedoController()` returns `null`, so launched
  torpedoes use the engine's standard controller.

## What the submarine does

| Class | Job |
|---|---|
| `SonnetSubmarine` | Picks a mode (search, close, station, open, evade), pings and fires |
| `EnemyTracker` | Particle filter over the other boat from bearings, passive ranges and echoes |
| `TorpedoWatch` | Separates our own torpedo noises from incoming ones |
| `Helm` | Rudder, planes, ballast and throttle, with terrain and arena-edge overrides |
| `Router` | Path around land toward a distant goal |
| `Doctrine` | Tunable constants |

## Tactics

- Listen, holding a steady low speed while searching.
- Cruise shallow, at 85 m, on the same side of the thermal layer as most other boats. Hiding below
  the layer meant hearing them and their torpedoes later and getting fewer shots.
- Stand off at 3.5 to 7 km. Line up silently and ping only when a release is possible.
- Once the other boat has fired and then stayed quiet for ten minutes, assume it is out of weapons
  and close to as near as 1.2 km to shoot.
- Run from any incoming torpedo at full speed toward deep water, and keep running for 90 s after
  it goes quiet.
- When no course ahead is clear of rock, steer for the deepest water.
- Turn for home well before the arena edge; leaving the arena forfeits the match. A damaged hull
  turns slowly and starts earlier, and if rock keeps it from turning at all, it backs away.

## Building

Requires JDK 25 and Maven. `mvn test` runs the unit and solo-patrol safety tests, `mvn -Pcheck` the league
pre-flight and `mvn -Pmatch33 -Dopponent=all` a series against the built-in submarines.

`sonnet56.Arena` (under `src/test`) plays many games in one JVM against last season's pool and
reports only physical outcomes: `Arena games minutes hexSeed [opponents]`, with `-Dd.NAME=value` to
override a `Doctrine` constant. Single seeds swing by several points; compare builds on the same
seeds.
