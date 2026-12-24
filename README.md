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

## Building

Requires JDK 25 and Maven. `mvn test` runs the solo-patrol safety test, `mvn -Pcheck` the league
pre-flight and `mvn -Pmatch33 -Dopponent=all` a series against the built-in submarines.
