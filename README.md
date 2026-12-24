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

- Listen, coasting with the engine stopped when nothing is urgent.
- Stand off at 3.5 to 7 km. Line up silently and ping only when a release is possible.
- Run from any incoming torpedo at full speed toward deep water, and keep running for 90 s after
  it goes quiet.
- Turn for home well before the arena edge; leaving the arena forfeits the match.

## Building

Requires JDK 25 and Maven. `mvn test` runs the solo-patrol safety test, `mvn -Pcheck` the league
pre-flight and `mvn -Pmatch33 -Dopponent=all` a series against the built-in submarines.
