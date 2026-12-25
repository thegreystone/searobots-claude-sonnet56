package sonnet56;

import se.hirt.searobots.api.CurrentField;
import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.ThermalLayer;
import se.hirt.searobots.api.Vec2;
import se.hirt.searobots.api.Vec3;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.GeneratedWorld;
import se.hirt.searobots.engine.HullGeometry;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SimulationLoop.ControllerLimits;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Fast local scoreboard: many games in one JVM, scheduled from a queue. Reports only physical
 * outcomes (who died, what did the damage, how close our launches came). Everything the other
 * controllers print is discarded.
 * <p>
 * Arguments: gamesPerOpponent minutes masterSeed [opponents,comma,separated]
 */
public final class Arena {

	private static final Map<String, String> OPPONENTS = Map.of(
			"claude", "se.hirt.searobots.engine.ships.claude.ClaudeAttackSub",
			"codex", "se.hirt.searobots.engine.ships.codex.CodexAttackSub",
			"gemini", "se.hirt.searobots.engine.ships.gemini.GeminiAttackSub");

	private static PrintStream TRACE;

	private static final class Result {
		String opponent;
		int game;
		long seed;
		int outcome; // 1 win, -1 loss, 0 draw
		boolean mutual;
		int enemyHits;
		int selfHits;
		int ground;
		int dealt;
		int dealtSelf;
		int fired;
		int fishHits;
		int fishDiedEarly;
		int theirFired;
		int theirHits;
		int fishGround;
		int groundReports;
		double seconds;
		long cpuMs;
		String forfeit = "";
		/** Position error of our published contact estimate, sampled every two seconds. */
		final ArrayList<Double> trackError = new ArrayList<>();
		/** The same, as the error in range to the other boat (positive: we think it farther). */
		final ArrayList<Double> rangeError = new ArrayList<>();
		int samples;
	}

	public static void main(String[] args) throws Exception {
		int games = args.length > 0 ? Integer.parseInt(args[0]) : 16;
		int minutes = args.length > 1 ? Integer.parseInt(args[1]) : 40;
		long master = args.length > 2 ? Long.parseLong(args[2], 16) : 0x56a1L;
		String[] opponents = (args.length > 3 ? args[3] : "claude,codex,gemini").split(",");

		for (var name : System.getProperties().stringPropertyNames()) {
			if (name.startsWith("d.")) {
				var field = Doctrine.class.getDeclaredField(name.substring(2));
				field.setAccessible(true);
				double value = Double.parseDouble(System.getProperty(name));
				if (field.getType() == int.class) {
					field.setInt(null, (int) value);
				} else {
					field.setDouble(null, value);
				}
			}
		}

		PrintStream out = System.out;
		TRACE = out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		System.setErr(new PrintStream(OutputStream.nullOutputStream()));

		var random = new SplittableRandom(master);
		long[] seeds = new long[games];
		for (int i = 0; i < games; i++) {
			seeds[i] = random.nextLong();
		}

		long start = System.currentTimeMillis();
		var results = new ArrayList<Result>();
		try (var pool = Executors.newFixedThreadPool(Integer.getInteger("threads",
				Math.max(2, Runtime.getRuntime().availableProcessors() - 4)))) {
			var futures = new ArrayList<Future<Result>>();
			String only = System.getProperty("trace");
			for (int i = 0; i < games; i++) {
				for (String o : opponents) {
					if (only != null && !only.equals(o + ":" + i)) {
						continue;
					}
					int game = i;
					futures.add(pool.submit(() -> play(o, game, seeds[game], minutes)));
				}
			}
			for (var f : futures) {
				results.add(f.get());
			}
		}

		out.printf(Locale.ROOT, "%-7s %3s %3s %3s %4s %6s | dmg taken: enemy self ground | %s%n", "opp", "W", "L",
				"D", "mut", "score", "dealt  fired hit early  avgT  maxCpu  forfeits  theirFired/theirHits");
		var total = new Result();
		double scoreTotal = 0;
		for (String o : opponents) {
			var mine = results.stream().filter(r -> r.opponent.equals(o)).toList();
			int w = 0, l = 0, d = 0, mutual = 0, forfeits = 0, enemy = 0, self = 0, ground = 0, dealt = 0, fired = 0,
					hits = 0, early = 0, theirFired = 0, theirHits = 0, onGround = 0;
			double time = 0;
			long cpu = 0;
			for (Result r : mine) {
				if (r.outcome > 0) {
					w++;
				} else if (r.outcome < 0) {
					l++;
				} else {
					d++;
				}
				mutual += r.mutual ? 1 : 0;
				forfeits += r.forfeit.isEmpty() ? 0 : 1;
				enemy += r.enemyHits;
				self += r.selfHits;
				ground += r.ground;
				dealt += r.dealt;
				fired += r.fired;
				hits += r.fishHits;
				early += r.fishDiedEarly;
				theirFired += r.theirFired;
				theirHits += r.theirHits;
				onGround += r.fishGround;
				time += r.seconds;
				cpu = Math.max(cpu, r.cpuMs);
			}
			int n = mine.size();
			if (n == 0) {
				continue;
			}
			scoreTotal += (w + 0.5 * d) / n;
			out.printf(Locale.ROOT, "%-7s %3d %3d %3d %4d %5.1f%% | %16d %4d %6d | %5d %6d %3d %5d %5.0f %7d %3d        %4d/%d  ourGround %d%n", o,
					w, l, d, mutual, 100 * (w + 0.5 * d) / n, enemy / n, self / n, ground / n, dealt / n, fired, hits,
					early, time / n, cpu, forfeits, theirFired, theirHits, onGround);
		}
		out.printf(Locale.ROOT, "SCORE %.1f%%  (%.0fs wall, seed %x, %d games x %d min)%n",
				100 * scoreTotal / opponents.length, (System.currentTimeMillis() - start) / 1000.0, master, games,
				minutes);
		if (Boolean.getBoolean("track")) {
			for (String o : opponents) {
				var errors = results.stream().filter(r -> r.opponent.equals(o)).flatMap(r -> r.trackError.stream())
						.mapToDouble(Double::doubleValue).sorted().toArray();
				var ranges = results.stream().filter(r -> r.opponent.equals(o)).flatMap(r -> r.rangeError.stream())
						.mapToDouble(Double::doubleValue).sorted().toArray();
				int samples = results.stream().filter(r -> r.opponent.equals(o)).mapToInt(r -> r.samples).sum();
				if (errors.length > 0) {
					out.printf(Locale.ROOT, "TRACK %-7s held %3.0f%% | error m: median %5.0f  p75 %5.0f  p90 %5.0f | range error: p25 %5.0f  median %5.0f  p75 %5.0f%n",
							o, 100.0 * errors.length / samples, errors[errors.length / 2], errors[errors.length * 3 / 4],
							errors[errors.length * 9 / 10], ranges[ranges.length / 4], ranges[ranges.length / 2],
							ranges[ranges.length * 3 / 4]);
				}
			}
		}
		if (Boolean.getBoolean("losses")) {
			for (Result r : results) {
				if (r.outcome < 0) {
					out.printf(Locale.ROOT, "LOSS %s:%d at %.0fs (enemy %d, self %d, ground %d)%n", r.opponent, r.game,
							r.seconds, r.enemyHits, r.selfHits, r.ground);
				}
			}
		}
		for (Result r : results) {
			if (!r.forfeit.isEmpty()) {
				out.println("FORFEIT " + r.opponent + " game " + r.game + ": " + r.forfeit);
			}
		}
	}

	/** Recently used maps only: each is tens of megabytes, and games are submitted map by map. */
	private static final Map<Long, CompletableFuture<GeneratedWorld>> WORLDS = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, CompletableFuture<GeneratedWorld>> eldest) {
			return size() > 8;
		}
	};

	/** Generating a map costs far more than loading one, so keep them under target/. */
	private static GeneratedWorld world(MatchConfig config) {
		long seed = config.worldSeed();
		var mine = new CompletableFuture<GeneratedWorld>();
		CompletableFuture<GeneratedWorld> other;
		synchronized (WORLDS) {
			other = WORLDS.putIfAbsent(seed, mine);
		}
		if (other != null) {
			var w = other.join();
			return new GeneratedWorld(config, w.terrain(), w.thermalLayers(), w.currentField(), w.spawnPoints());
		}
		try {
			Path file = Path.of("target", "worlds", Long.toHexString(seed) + ".bin");
			GeneratedWorld w;
			if (Files.exists(file)) {
				w = load(config, file);
			} else {
				w = new WorldGenerator().generate(config);
				save(w, file);
			}
			mine.complete(w);
			return w;
		} catch (IOException e) {
			mine.completeExceptionally(e);
			throw new IllegalStateException(e);
		}
	}

	private static void save(GeneratedWorld w, Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Path temp = Files.createTempFile(file.getParent(), "world", ".tmp");
		try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp), 1 << 16))) {
			var t = w.terrain();
			out.writeInt(t.getCols());
			out.writeInt(t.getRows());
			out.writeDouble(t.getOriginX());
			out.writeDouble(t.getOriginY());
			out.writeDouble(t.getCellSize());
			for (int row = 0; row < t.getRows(); row++) {
				for (int col = 0; col < t.getCols(); col++) {
					out.writeDouble(t.elevationAtGrid(col, row));
				}
			}
			out.writeInt(w.thermalLayers().size());
			for (var l : w.thermalLayers()) {
				out.writeDouble(l.depth());
				out.writeDouble(l.thickness());
				out.writeDouble(l.temperatureAbove());
				out.writeDouble(l.temperatureBelow());
			}
			out.writeInt(w.currentField().bands().size());
			for (var b : w.currentField().bands()) {
				out.writeDouble(b.minZ());
				out.writeDouble(b.maxZ());
				out.writeDouble(b.current().x());
				out.writeDouble(b.current().y());
			}
			out.writeInt(w.spawnPoints().size());
			for (var p : w.spawnPoints()) {
				out.writeDouble(p.x());
				out.writeDouble(p.y());
				out.writeDouble(p.z());
			}
		}
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static GeneratedWorld load(MatchConfig config, Path file) throws IOException {
		try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 1 << 16))) {
			int cols = in.readInt();
			int rows = in.readInt();
			double ox = in.readDouble();
			double oy = in.readDouble();
			double cell = in.readDouble();
			double[] elevations = new double[cols * rows];
			for (int i = 0; i < elevations.length; i++) {
				elevations[i] = in.readDouble();
			}
			var layers = new ArrayList<ThermalLayer>();
			for (int i = in.readInt(); i > 0; i--) {
				layers.add(new ThermalLayer(in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble()));
			}
			var bands = new ArrayList<CurrentField.CurrentBand>();
			for (int i = in.readInt(); i > 0; i--) {
				bands.add(new CurrentField.CurrentBand(in.readDouble(), in.readDouble(),
						new Vec2(in.readDouble(), in.readDouble())));
			}
			var spawns = new ArrayList<Vec3>();
			for (int i = in.readInt(); i > 0; i--) {
				spawns.add(new Vec3(in.readDouble(), in.readDouble(), in.readDouble()));
			}
			return new GeneratedWorld(config, new TerrainMap(elevations, cols, rows, ox, oy, cell), List.copyOf(layers),
					new CurrentField(List.copyOf(bands)), List.copyOf(spawns));
		}
	}

	private static Result play(String opponent, int game, long seed, int minutes) throws Exception {
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = world(config);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(ControllerLimits.leagueDefaults());

		var us = new SonnetSubmarine();
		var them = (SubmarineController) Class.forName(OPPONENTS.get(opponent)).getDeclaredConstructor()
				.newInstance();
		int ourSlot = game % 2;
		List<SubmarineController> controllers = ourSlot == 0 ? List.of(us, them) : List.of(them, us);

		var r = new Result();
		r.opponent = opponent;
		r.game = game;
		r.seed = seed;

		boolean trace = (opponent + ":" + game).equals(System.getProperty("trace"));
		var ground = world.terrain();
		var listener = new SimulationListener() {
			final int[] hp = {1000, 1000};
			final Map<Integer, Double> closest = new HashMap<>();
			final Map<Integer, Long> born = new HashMap<>();
			final Map<Integer, Boolean> counted = new HashMap<>();
			final Map<Integer, Double> theirClosest = new HashMap<>();
			/** Our situation when each hostile weapon appeared. */
			final Map<Integer, String> atLaunch = new HashMap<>();
			final Map<Integer, Long> launched = new HashMap<>();
			final Map<Integer, Long> reacted = new HashMap<>();
			/** Our situation at each launch, and how close each of ours later came back to us. */
			final Map<Integer, String> ourLaunch = new HashMap<>();
			final Map<Integer, Double> ourReturn = new HashMap<>();

			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
				r.seconds = tick / 50.0;
				var mine = subs.get(ourSlot);
				var other = subs.get(1 - ourSlot);
				if (trace) {
					print(tick, mine, other, torps);
				}
				if (tick % 100 == 0) {
					r.samples++;
					var estimates = mine.contactEstimates();
					if (!estimates.isEmpty()) {
						var e = estimates.getFirst();
						var a = mine.pose().position();
						var b = other.pose().position();
						r.trackError.add(Math.hypot(e.x() - b.x(), e.y() - b.y()));
						r.rangeError.add(Math.hypot(e.x() - a.x(), e.y() - a.y()) - Math.hypot(b.x() - a.x(), b.y() - a.y()));
					}
				}
				for (var t : torps) {
					if (t.ownerId() != ourSlot) {
						var at = t.pose().position();
						var self = mine.pose();
						double miss = HullGeometry.distanceToHull(at.x(), at.y(), at.z(), self.position().x(),
								self.position().y(), self.position().z(), self.heading(), self.pitch());
						theirClosest.merge(t.id(), miss, Math::min);
						if (!atLaunch.containsKey(t.id())) {
							var b = other.pose().position();
							var a = self.position();
							double off = Math.toDegrees(Math.abs(Geo.delta(self.heading(), Geo.bearing(a.x(), a.y(), b.x(), b.y()))));
							atLaunch.put(t.id(), String.format(Locale.ROOT, "%.0f %.0f %.1f %.0f %.0f %.0f %s", tick / 50.0,
									Math.hypot(b.x() - a.x(), b.y() - a.y()), mine.speed(), off, a.z(), ground.elevationAt(a.x(), a.y()),
									mine.contactEstimates().isEmpty() ? "blind" : "tracking"));
							launched.put(t.id(), tick);
						}
						if (!reacted.containsKey(t.id()) && mine.status().startsWith("EVADE")) {
							reacted.put(t.id(), tick - launched.get(t.id()));
						}
						if ((t.detonated() || !t.alive()) && counted.putIfAbsent(t.id(), true) == null) {
							boolean hit = theirClosest.get(t.id()) < 35;
							if (hit) {
								r.theirHits++;
							}
							if (Boolean.getBoolean("salvo")) {
								TRACE.printf(Locale.ROOT, "SALVO %s %s %d %.0f %.0f%n", r.opponent, atLaunch.get(t.id()), hit ? 1 : 0,
										theirClosest.get(t.id()), reacted.containsKey(t.id()) ? reacted.get(t.id()) / 50.0 : -1);
							}
						}
						continue;
					}
					born.putIfAbsent(t.id(), tick);
					if (Boolean.getBoolean("ours")) {
						var us = mine.pose().position();
						var them = other.pose().position();
						var w = t.pose().position();
						if (!ourLaunch.containsKey(t.id())) {
							double range = Math.hypot(them.x() - us.x(), them.y() - us.y());
							double shallow = -10_000;
							for (double s = 60; s < range; s += 60) {
								shallow = Math.max(shallow, ground.elevationAt(us.x() + (them.x() - us.x()) * s / range,
										us.y() + (them.y() - us.y()) * s / range));
							}
							double off = Math.toDegrees(Math.abs(Geo.delta(mine.pose().heading(),
									Geo.bearing(us.x(), us.y(), them.x(), them.y()))));
							ourLaunch.put(t.id(), String.format(Locale.ROOT, "%.0f %.1f %.0f %.0f %.0f %.0f %.1f %.0f", range,
									mine.speed(), off, us.z(), ground.elevationAt(us.x(), us.y()), shallow, other.speed(), them.z()));
						}
						double back = HullGeometry.distanceToHull(w.x(), w.y(), w.z(), us.x(), us.y(), us.z(),
								mine.pose().heading(), mine.pose().pitch());
						if (tick - born.get(t.id()) > 20 * 50) {
							ourReturn.merge(t.id(), back, Math::min);
						}
						if ((t.detonated() || !t.alive()) && !counted.containsKey(t.id())) {
							TRACE.printf(Locale.ROOT, "OURS %s %s %d %d %.0f %.0f%n", r.opponent, ourLaunch.get(t.id()),
									Math.min(closest.getOrDefault(t.id(), 1e9), HullGeometry.distanceToHull(w.x(), w.y(), w.z(),
											other.pose().position().x(), other.pose().position().y(),
											other.pose().position().z(), other.pose().heading(), other.pose().pitch())) < 35 ? 1
													: 0,
									back < 35 ? 1 : 0, ourReturn.getOrDefault(t.id(), 1e9), (tick - born.get(t.id())) / 50.0);
						}
					}
					var p = t.pose().position();
					var q = other.pose();
					double d = HullGeometry.distanceToHull(p.x(), p.y(), p.z(), q.position().x(), q.position().y(),
							q.position().z(), q.heading(), q.pitch());
					closest.merge(t.id(), d, Math::min);
					if ((t.detonated() || !t.alive()) && counted.putIfAbsent(t.id(), true) == null) {
						if (t.detonated() && p.z() - world.terrain().elevationAt(p.x(), p.y()) < 12
								&& closest.get(t.id()) >= 35) {
							r.fishGround++;
						}
						if (closest.get(t.id()) < 35) {
							r.fishHits++;
						} else if (tick - born.get(t.id()) < 40 * 50) {
							r.fishDiedEarly++;
						}
					}
				}
				for (int side = 0; side < 2; side++) {
					var s = subs.get(side);
					int lost = hp[side] - s.hp();
					if (lost <= 0) {
						continue;
					}
					hp[side] = s.hp();
					int blast = -1;
					for (var t : torps) {
						if (t.detonated() && t.pose().position().distanceTo(s.pose().position()) < 130) {
							blast = t.ownerId();
						}
					}
					if (side == ourSlot) {
						if (blast == ourSlot) {
							r.selfHits += lost;
							if (Boolean.getBoolean("self")) {
								TRACE.printf(Locale.ROOT, "SELF %s:%d t=%.0f lost %d [%s]%n", r.opponent, r.game,
										tick / 50.0, lost, s.status());
							}
						} else if (blast >= 0) {
							r.enemyHits += lost;
						} else {
							r.ground += lost;
							if (Boolean.getBoolean("ground") && r.groundReports++ < 6) {
								var at = s.pose().position();
								var h = s.pose().heading();
								TRACE.printf(Locale.ROOT,
										"GROUND %s:%d t=%.0f lost %d z=%.0f floor %.0f bow %.0f stern %.0f v=%.1f pitch %.0f hdg %.0f [%s]%n",
										r.opponent, r.game, tick / 50.0, lost, at.z(),
										ground.elevationAt(at.x(), at.y()),
										ground.elevationAt(at.x() + Math.sin(h) * 35, at.y() + Math.cos(h) * 35),
										ground.elevationAt(at.x() - Math.sin(h) * 35, at.y() - Math.cos(h) * 35), s.speed(),
										Math.toDegrees(s.pose().pitch()), Math.toDegrees(h), s.status());
							}
						}
					} else if (blast == ourSlot) {
						r.dealt += lost;
					}
				}
				if (mine.hp() <= 0 && other.hp() <= 0) {
					r.mutual = true;
				}
			}

			private final Map<Integer, Boolean> seen = new HashMap<>();
			private final int[] shown = {1000, 1000};

			private void print(long tick, SubmarineSnapshot me, SubmarineSnapshot them, List<TorpedoSnapshot> torps) {
				double clock = tick / 50.0;
				var a = me.pose().position();
				var b = them.pose().position();
				for (var t : torps) {
					var p = t.pose().position();
					String whose = t.ownerId() == ourSlot ? "OUR" : "THEIR";
					if (seen.putIfAbsent(t.id(), false) == null) {
						TRACE.printf(Locale.ROOT, "%7.1f LAUNCH %s #%d sub-range %.0f%n", clock, whose, t.id(),
								a.distanceTo(b));
					}
					if (t.detonated() && !seen.get(t.id())) {
						seen.put(t.id(), true);
						TRACE.printf(Locale.ROOT, "%7.1f BOOM %s #%d z=%.0f toUs %.0f toThem %.0f%n", clock, whose,
								t.id(), p.z(), p.distanceTo(a), p.distanceTo(b));
					}
				}
				if (me.hp() != shown[0] || them.hp() != shown[1]) {
					TRACE.printf(Locale.ROOT, "%7.1f HP us %d them %d%n", clock, me.hp(), them.hp());
					shown[0] = me.hp();
					shown[1] = them.hp();
				}
				if (Boolean.getBoolean("fish") && tick % (50 * 5) == 0) {
					for (var t : torps) {
						if (t.ownerId() == ourSlot) {
							var p = t.pose().position();
							TRACE.printf(Locale.ROOT, "%7.1f   fish #%d (%.0f,%.0f,%.0f) floor %.0f toThem %.0f%n", clock,
									t.id(), p.x(), p.y(), p.z(), ground.elevationAt(p.x(), p.y()), p.distanceTo(b));
						}
					}
				}
				if (tick % (50 * Integer.getInteger("every", 30)) == 0) {
					var line = new StringBuilder(String.format(Locale.ROOT,
							"%7.1f us (%.0f,%.0f,%.0f) v%.1f floor %.0f hdg %.0f [%s] them (%.0f,%.0f,%.0f) v%.1f [%s] range %.0f", clock,
							a.x(), a.y(), a.z(), me.speed(), ground.elevationAt(a.x(), a.y()),
								Math.toDegrees(me.pose().heading()), me.status(), b.x(), b.y(), b.z(), them.speed(),
							them.status(), a.distanceTo(b)));
					for (var t : torps) {
						var p = t.pose().position();
						line.append(String.format(Locale.ROOT, " |%s#%d %.0f/%.0f", t.ownerId() == ourSlot ? "o" : "t",
								t.id(), p.distanceTo(a), p.distanceTo(b)));
					}
					TRACE.println(line);
				}
			}

			@Override
			public void onMatchEnd() {
			}
		};

		sim.run(world, controllers, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), listener);

		var outcome = sim.matchOutcome();
		var a = outcome.controllers().get(ourSlot);
		var b = outcome.controllers().get(1 - ourSlot);
		boolean aliveUs = a.hp() > 0 && !a.forfeited();
		boolean aliveThem = b.hp() > 0 && !b.forfeited();
		r.outcome = aliveUs == aliveThem ? 0 : aliveUs ? 1 : -1;
		r.fired = a.torpedoesFired();
		r.theirFired = b.torpedoesFired();
		r.cpuMs = a.cpuNanos() / 1_000_000;
		r.forfeit = sim.forfeitReason(ourSlot);
		return r;
	}
}
