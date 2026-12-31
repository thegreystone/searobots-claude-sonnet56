package sonnet56;

import se.hirt.searobots.api.ContactEstimate;
import se.hirt.searobots.api.CurrentField;
import se.hirt.searobots.api.FiringSolution;
import se.hirt.searobots.api.MatchContext;
import se.hirt.searobots.api.Purpose;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;
import se.hirt.searobots.api.TorpedoController;
import se.hirt.searobots.api.TorpedoLaunchCommand;
import se.hirt.searobots.api.Waypoint;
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
import java.net.URL;
import java.net.URLClassLoader;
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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Fast local scoreboard: many games in one JVM, scheduled from a queue. Reports only physical
 * outcomes (who died, what did the damage, how close our launches came). Everything the other
 * controllers print is discarded.
 * <p>
 * Arguments: gamesPerOpponent minutes masterSeed [opponents,comma,separated]
 */
public final class Arena {

	private static final String POOL = System.getProperty("pool",
			"C:/Users/Marcus/git/me/searobots-league-impl/.work/hillclimb/pools/ai-league-2026-12-v0.1.5");

	/** Slug to controller class and jar (null: built into the engine). */
	private static final Map<String, String[]> OPPONENTS = new LinkedHashMap<>();
	static {
		league("astra-6-2-carousel", "searobots.astra.AstraSubmarine");
		league("fable-5-2", "se.hirt.searobots.sub.fable52.Fable52Submarine");
		league("gemini-argon-4", "se.hirt.searobots.sub.geminiargon4.GeminiArgon4Submarine");
		league("gemini-carbon-4", "se.hirt.searobots.sub.geminicarbon.GeminiCarbonSubmarine");
		league("gemini-hydrogen-4", "se.hirt.searobots.sub.hydrogen4.Hydrogen4Submarine");
		league("gemini-neon-4", "se.hirt.searobots.sub.geminineon.GeminiAttackSub");
		league("haiku-5-5", "se.hirt.searobots.sub.haiku55.Haiku55Submarine");
		league("opus-5-5", "se.hirt.searobots.sub.opus55.Opus55Submarine");
		league("sol-6-1", "se.hirt.searobots.sub.sol61.Sol61Submarine");
		league("sonnet-5-5", "se.hirt.searobots.sub.sonnet55.SonnetSubmarine");
		league("starter-sub", "com.example.mysub.StarterSubmarine");
		league("terra-6-1", "se.hirt.searobots.terra61.TerraSubmarine");
		OPPONENTS.put("claude", new String[] {"se.hirt.searobots.engine.ships.claude.ClaudeAttackSub", null});
		OPPONENTS.put("codex", new String[] {"se.hirt.searobots.engine.ships.codex.CodexAttackSub", null});
		OPPONENTS.put("gemini", new String[] {"se.hirt.searobots.engine.ships.gemini.GeminiAttackSub", null});
	}

	private static void league(String slug, String controller) {
		OPPONENTS.put(slug, new String[] {controller, POOL + "/jars/" + slug + ".jar"});
	}

	private static final Map<String, ClassLoader> LOADERS = new HashMap<>();

	private static SubmarineController opponent(String slug) throws Exception {
		String[] spec = OPPONENTS.get(slug);
		ClassLoader loader = Arena.class.getClassLoader();
		if (spec[1] != null) {
			synchronized (LOADERS) {
				loader = LOADERS.computeIfAbsent(slug, k -> {
					try {
						return new URLClassLoader(new URL[] {Path.of(spec[1]).toUri().toURL()},
								Arena.class.getClassLoader());
					} catch (IOException e) {
						throw new IllegalStateException(e);
					}
				});
			}
		}
		return (SubmarineController) Class.forName(spec[0], true, loader).getDeclaredConstructor().newInstance();
	}

	private static PrintStream TRACE;

	/** Stops games that grind on: the engine's terrain contact can take minutes for a stuck hull. */
	private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(task -> {
		var thread = new Thread(task, "watchdog");
		thread.setDaemon(true);
		return thread;
	});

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
		String theirForfeit = "";
		int ourHp;
		int theirHp;
		boolean aliveUs;
		long wallMs;
		/** Position error of our published contact estimate, sampled every two seconds. */
		final ArrayList<Double> trackError = new ArrayList<>();
		/** The same, as the error in range to the other boat (positive: we think it farther). */
		final ArrayList<Double> rangeError = new ArrayList<>();
		int samples;
		/** Seconds spent running with nothing of theirs under way for a while. */
		int falseRun;
		/** Seconds with one of theirs under way within 1.5 km and us not running. */
		int missed;
		long lastHostile = -1_000_000;
	}

	public static void main(String[] args) throws Exception {
		int games = args.length > 0 ? Integer.parseInt(args[0]) : 16;
		int minutes = args.length > 1 ? Integer.parseInt(args[1]) : 40;
		long master = args.length > 2 ? Long.parseLong(args[2], 16) : 0x56a1L;
		String which = args.length > 3 ? args[3] : "all";
		String[] opponents = which.equals("all") ? OPPONENTS.keySet().toArray(String[]::new)
				: which.equals("league") ? OPPONENTS.keySet().stream().limit(12).toArray(String[]::new)
						: which.split(",");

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
		if (!Boolean.getBoolean("err")) {
			System.setErr(new PrintStream(OutputStream.nullOutputStream()));
		}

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
				try {
					results.add(f.get());
				} catch (java.util.concurrent.ExecutionException e) {
					// Both standard streams are muted, so say it here or it is never seen.
					e.getCause().printStackTrace(out);
				}
			}
		}

		out.printf(Locale.ROOT, "%-18s %3s %3s %3s %6s | %5s %5s | %5s %5s %6s | %5s %3s %5s | %6s | %3s %3s%n", "opp", "W",
				"L", "D", "score", "hpUs", "hpTh", "enemy", "self", "ground", "fired", "hit", "early", "their", "ff", "thf");
		double scoreTotal = 0;
		int allGames = 0;
		int sumEnemy = 0, sumSelf = 0, sumGround = 0, sumHits = 0, sumFired = 0, sumTheirFired = 0, sumTheirHits = 0;
		long maxCpu = 0;
		for (String o : opponents) {
			var mine = results.stream().filter(r -> r.opponent.equals(o)).toList();
			int w = 0, l = 0, d = 0, forfeits = 0, theirForfeits = 0, enemy = 0, self = 0, ground = 0, fired = 0, hits = 0,
					early = 0, theirFired = 0, theirHits = 0, ourHp = 0, theirHp = 0;
			for (Result r : mine) {
				if (r.outcome > 0) {
					w++;
				} else if (r.outcome < 0) {
					l++;
				} else {
					d++;
				}
				forfeits += r.forfeit == null || r.forfeit.isEmpty() ? 0 : 1;
				theirForfeits += r.theirForfeit == null || r.theirForfeit.isEmpty() ? 0 : 1;
				enemy += r.enemyHits;
				self += r.selfHits;
				ground += r.ground;
				fired += r.fired;
				hits += r.fishHits;
				early += r.fishDiedEarly;
				theirFired += r.theirFired;
				theirHits += r.theirHits;
				ourHp += r.ourHp;
				theirHp += r.theirHp;
				maxCpu = Math.max(maxCpu, r.cpuMs);
			}
			int n = mine.size();
			if (n == 0) {
				continue;
			}
			double score = (w + 0.5 * d) / n;
			scoreTotal += score;
			allGames += n;
			sumEnemy += enemy;
			sumSelf += self;
			sumGround += ground;
			sumHits += hits;
			sumFired += fired;
			sumTheirFired += theirFired;
			sumTheirHits += theirHits;
			out.printf(Locale.ROOT, "%-18s %3d %3d %3d %5.1f%% | %5d %5d | %5d %5d %6d | %5d %3d %5d | %4d/%-3d | %3d %3d%n",
					o, w, l, d, 100 * score, ourHp / n, theirHp / n, enemy / n, self / n, ground / n, fired, hits, early,
					theirHits, theirFired, forfeits, theirForfeits);
		}
		if (allGames > 0) {
			out.printf(Locale.ROOT,
					"SCORE %.2f%%  dmg/game enemy %d self %d ground %d | our hits %d/%d  their hits %d/%d | maxCpu %d  (%.0fs wall, seed %x, %d games x %d min)%n",
					100 * scoreTotal / opponents.length, sumEnemy / allGames, sumSelf / allGames, sumGround / allGames,
					sumHits, sumFired, sumTheirHits, sumTheirFired, maxCpu, (System.currentTimeMillis() - start) / 1000.0,
					master, games, minutes);
		}
		String csv = System.getProperty("csv");
		if (csv != null) {
			var text = new StringBuilder("opp,game,seed,outcome,ourHp,theirHp,enemy,self,ground,fired,hits,theirFired,theirHits,seconds,wallMs,forfeit,falseRun,missed\n");
			for (Result r : results) {
				text.append(String.format(Locale.ROOT, "%s,%d,%x,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.0f,%d,%s,%d,%d%n", r.opponent, r.game,
						r.seed, r.outcome, r.ourHp, r.theirHp, r.enemyHits, r.selfHits, r.ground, r.fired, r.fishHits,
						r.theirFired, r.theirHits, r.seconds, r.wallMs, r.forfeit == null ? "" : r.forfeit.replace(',', ';'), r.falseRun, r.missed));
			}
			Files.writeString(Path.of(csv), text);
		}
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
			if (r.forfeit != null && !r.forfeit.isEmpty()) {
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

	static GeneratedWorld load(MatchConfig config, Path file) throws IOException {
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

	/** Passes everything through, noting our own pings and what our own sonar heard. */
	private static final class Recorder implements SubmarineController {
		final SubmarineController inner;
		final ArrayList<Long> pings = new ArrayList<>();
		/** tick, bearing, signal excess, 1 if classified as a torpedo */
		final ArrayList<double[]> heard = new ArrayList<>();

		Recorder(SubmarineController inner) {
			this.inner = inner;
		}

		@Override
		public String name() {
			return inner.name();
		}

		@Override
		public String shortName() {
			return inner.shortName();
		}

		@Override
		public TorpedoController createTorpedoController() {
			return inner.createTorpedoController();
		}

		@Override
		public void onMatchStart(MatchContext context) {
			inner.onMatchStart(context);
		}

		/** Sudden loud passive contacts: tick, bearing, signal excess, rise over the last five seconds. */
		final ArrayList<double[]> jumps = new ArrayList<>();
		private final ArrayList<double[]> recent = new ArrayList<>();

		@Override
		public void onTick(SubmarineInput input, SubmarineOutput output) {
			long now = input.tick();
			recent.removeIf(e -> now - e[0] > 250);
			for (var c : input.sonarContacts()) {
				if (c.classification() == SonarContact.Classification.TORPEDO) {
					continue;
				}
				double before = 5;
				for (double[] e : recent) {
					if (Math.abs(Geo.delta(e[1], c.bearing())) < Math.toRadians(12) && now - e[0] > 5) {
						before = Math.max(before, e[2]);
					}
				}
				double rise = c.signalExcess() - before;
				if (rise >= 12 && c.signalExcess() >= 20 && (jumps.isEmpty() || now - jumps.getLast()[0] > 25)) {
					jumps.add(new double[] {now, c.bearing(), c.signalExcess(), rise});
				}
				recent.add(new double[] {now, c.bearing(), c.signalExcess()});
			}
			for (var c : input.sonarContacts()) {
				note(input.tick(), c);
			}
			for (var c : input.activeSonarReturns()) {
				note(input.tick(), c);
			}
			long tick = input.tick();
			inner.onTick(input, new SubmarineOutput() {
				public void setRudder(double v) {
					output.setRudder(v);
				}

				public void setSternPlanes(double v) {
					output.setSternPlanes(v);
				}

				public void setThrottle(double v) {
					output.setThrottle(v);
				}

				public void setBallast(double v) {
					output.setBallast(v);
				}

				public void setStatus(String v) {
					output.setStatus(v);
				}

				public void activeSonarPing() {
					pings.add(tick);
					output.activeSonarPing();
				}

				public void publishContactEstimate(ContactEstimate v) {
					output.publishContactEstimate(v);
				}

				public void publishWaypoint(Waypoint v) {
					output.publishWaypoint(v);
				}

				public void publishFiringSolution(FiringSolution v) {
					output.publishFiringSolution(v);
				}

				public void launchTorpedo(TorpedoLaunchCommand v) {
					output.launchTorpedo(v);
				}

				public void setEngineClutch(boolean v) {
					output.setEngineClutch(v);
				}

				public void publishStrategicWaypoint(Waypoint v, Purpose purpose) {
					output.publishStrategicWaypoint(v, purpose);
				}
			});
		}

		private void note(long tick, SonarContact c) {
			boolean torpedo = c.classification() == SonarContact.Classification.TORPEDO;
			if (torpedo || c.classification() == SonarContact.Classification.UNKNOWN) {
				heard.add(new double[] {tick, c.bearing(), c.signalExcess(), torpedo ? 1 : 0});
			}
		}

		/** Seconds from {@code born} until we first heard anything on the bearing of that weapon. */
		double sincePing(long tick) {
			for (int i = pings.size() - 1; i >= 0; i--) {
				if (pings.get(i) < tick) {
					return (tick - pings.get(i)) / 50.0;
				}
			}
			return -1;
		}
	}

	/** Whether enough rock lies on the straight line between two points to stop even a ping. */
	private static boolean screened(TerrainMap terrain, Vec3 a, Vec3 b) {
		int n = (int) (Geo.dist(a.x(), a.y(), b.x(), b.y()) / 25.0);
		double rock = 0;
		for (int i = 1; i < n; i++) {
			double t = (double) i / n;
			double over = terrain.elevationAt(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t)
					- (a.z() + (b.z() - a.z()) * t);
			if (over > 0) {
				rock += 5 * Math.min(1.0, over / 50.0);
				if (rock > 4) {
					return true;
				}
			}
		}
		return false;
	}

	private static Result play(String opponent, int game, long seed, int minutes) throws Exception {
		var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = world(config);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(ControllerLimits.leagueDefaults());

		var us = new Recorder(new SonnetSubmarine());
		var them = opponent(opponent);
		int ourSlot = game % 2;
		List<SubmarineController> controllers = ourSlot == 0 ? List.of(us, them) : List.of(them, us);

		var r = new Result();
		r.opponent = opponent;
		r.game = game;
		r.seed = seed;

		boolean trace = (opponent + ":" + game).equals(System.getProperty("trace"));
		Recorder ours = us;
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
			final Map<Integer, Long> detected = new HashMap<>();
			final Map<Integer, Double> pinged = new HashMap<>();
			final Map<Integer, Double> fromCentre = new HashMap<>();
			final Map<Integer, String> situation = new HashMap<>();
			/** Physical events of each hostile weapon: pings, seconds under way, summed speed. */
			final Map<Integer, double[]> flight = new HashMap<>();
			/** Our situation at each launch, and how close each of ours later came back to us. */
			final Map<Integer, String> ourLaunch = new HashMap<>();
			final Map<Integer, Double> ourReturn = new HashMap<>();

			private final Map<Integer, double[]> theirBirths = new HashMap<>();
			private boolean wasRunning;

			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
				if (Boolean.getBoolean("jumps")) {
					for (var t : torps) {
						if (t.ownerId() != ourSlot && !theirBirths.containsKey(t.id())) {
							var a = subs.get(ourSlot).pose().position();
							var b = subs.get(1 - ourSlot).pose().position();
							theirBirths.put(t.id(), new double[] {tick, Geo.bearing(a.x(), a.y(), b.x(), b.y()),
									Math.hypot(b.x() - a.x(), b.y() - a.y())});
						}
					}
				}
				r.seconds = tick / 50.0;
				var mine = subs.get(ourSlot);
				var other = subs.get(1 - ourSlot);
				if (trace) {
					print(tick, mine, other, torps);
				}
				if (tick % 50 == 0) {
					var me = mine.pose().position();
					boolean near = false;
					for (var t : torps) {
						if (t.ownerId() != ourSlot && t.alive() && !t.detonated()) {
							r.lastHostile = tick;
							near |= t.pose().position().distanceTo(me) < 1_500;
						}
					}
					boolean running = mine.status().startsWith("EVADE");
					// What set off a run with nothing of theirs about: the bearing next to what is there.
					int at = mine.status().indexOf(" b");
					if (Boolean.getBoolean("alarms") && running && !wasRunning && tick - r.lastHostile > 95 * 50 && at > 0) {
						double b = Math.toRadians(Double.parseDouble(mine.status().substring(at + 2).split(" ")[0]));
						var them = other.pose().position();
						var line = new StringBuilder(String.format(Locale.ROOT, "ALARM %s %d %.0f them %.0f %.0f %.0f ours", r.opponent,
								r.game, tick / 50.0,
								Math.toDegrees(Math.abs(Geo.delta(b, Geo.bearing(me.x(), me.y(), them.x(), them.y())))),
								me.distanceTo(them), other.speed()));
						for (var t : torps) {
							if (t.ownerId() == ourSlot && t.alive() && !t.detonated()) {
								var p = t.pose().position();
								line.append(String.format(Locale.ROOT, " %.0f/%.0f/%.0f",
										Math.toDegrees(Math.abs(Geo.delta(b, Geo.bearing(me.x(), me.y(), p.x(), p.y())))),
										me.distanceTo(p), (tick - born.getOrDefault(t.id(), tick)) / 50.0));
							}
						}
						TRACE.println(line);
					}
					wasRunning = running;
					if (running && tick - r.lastHostile > 95 * 50) {
						r.falseRun++;
					}
					if (near && !running && mine.hp() > 0) {
						r.missed++;
					}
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
						double[] f = flight.computeIfAbsent(t.id(), k -> new double[3]);
						if (t.alive() && !t.detonated()) {
							f[0] += t.pingRequested() ? 1 : 0;
							f[1]++;
							f[2] += t.speed();
						}
						if (!atLaunch.containsKey(t.id())) {
							var b = other.pose().position();
							var a = self.position();
							double off = Math.toDegrees(Math.abs(Geo.delta(self.heading(), Geo.bearing(a.x(), a.y(), b.x(), b.y()))));
							atLaunch.put(t.id(), String.format(Locale.ROOT, "%.0f %.0f %.1f %.0f %.0f %.0f %s", tick / 50.0,
									Math.hypot(b.x() - a.x(), b.y() - a.y()), mine.speed(), off, a.z(), ground.elevationAt(a.x(), a.y()),
									mine.contactEstimates().isEmpty() ? "blind" : "tracking"));
							launched.put(t.id(), tick);
							pinged.put(t.id(), us.sincePing(tick));
							var o = other.pose().position();
							String doing = mine.status().isEmpty() ? "?" : mine.status().split(" ")[0];
							situation.put(t.id(), (screened(ground, a, o)
									? "screened " : "open ") + doing);
							fromCentre.put(t.id(), Math.hypot(a.x(), a.y()));
						}
						if (!detected.containsKey(t.id()) && !us.heard.isEmpty()) {
							var last = us.heard.getLast();
							if (last[0] >= tick - 2 && last[3] > 0 && Math.abs(Geo.delta(last[1],
									Geo.bearing(self.position().x(), self.position().y(), at.x(), at.y()))) < Math.toRadians(6)) {
								detected.put(t.id(), tick - launched.get(t.id()));
							}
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
								TRACE.printf(Locale.ROOT, "SALVO %s %s %d %.0f %.0f %.1f %.1f %.0f %.0f %.1f %.0f %d%n", r.opponent, atLaunch.get(t.id()), hit ? 1 : 0,
										theirClosest.get(t.id()), reacted.containsKey(t.id()) ? reacted.get(t.id()) / 50.0 : -1,
										detected.containsKey(t.id()) ? detected.get(t.id()) / 50.0 : -1, pinged.get(t.id()),
										f[0], f[1] / 50.0, f[2] / Math.max(1, f[1]), fromCentre.get(t.id()), r.game);
									TRACE.printf(Locale.ROOT, "SITU %s %.0f %s %d %.0f%n", r.opponent,
											Math.hypot(other.pose().position().x() - mine.pose().position().x(),
													other.pose().position().y() - mine.pose().position().y()),
											situation.get(t.id()), hit ? 1 : 0, launched.get(t.id()) / 50.0);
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
				if (Boolean.getBoolean("chase") && tick % (50 * 8) == 0) {
					for (var t : torps) {
						if (t.ownerId() != ourSlot && t.alive()) {
							var p = t.pose().position();
							double toFish = Geo.bearing(a.x(), a.y(), p.x(), p.y());
							// What our own sonar made of that bearing in the last two seconds.
							double[] ear = null;
							if (ours != null) {
								for (int i = ours.heard.size() - 1; i >= 0 && ours.heard.get(i)[0] >= tick - 100; i--) {
									var h = ours.heard.get(i);
									if (Math.abs(Geo.delta(h[1], toFish)) < Math.toRadians(6) && (ear == null || h[2] > ear[2])) {
										ear = h;
									}
								}
							}
							TRACE.printf(Locale.ROOT, "%7.1f  #%d heard %s%n", clock, t.id(),
									ear == null ? "-" : String.format(Locale.ROOT, "SE %.0f %s", ear[2], ear[3] > 0 ? "torpedo" : "unknown"));
							TRACE.printf(Locale.ROOT,
									"%7.1f  #%d d %4.0f fishV %4.1f fishZ %4.0f fuel %3.0f ping %b | us v %4.1f z %4.0f floor %4.0f fishAt %4.0f rel | %s%n",
									clock, t.id(), p.distanceTo(a), t.speed(), p.z(), t.fuelRemaining(), t.pingRequested(), me.speed(),
									a.z(), ground.elevationAt(a.x(), a.y()), Math.toDegrees(Geo.delta(me.pose().heading(), toFish)),
									me.status());
						}
					}
				}
				if (tick % (50 * Integer.getInteger("every", 30)) == 0) {
					var line = new StringBuilder(String.format(Locale.ROOT,
							"%7.1f us (%.0f,%.0f,%.0f) v%.1f floor %.0f hdg %.0f [%s] them (%.0f,%.0f,%.0f) v%.1f range %.0f", clock,
							a.x(), a.y(), a.z(), me.speed(), ground.elevationAt(a.x(), a.y()),
								Math.toDegrees(me.pose().heading()), me.status(), b.x(), b.y(), b.z(), them.speed(),
							a.distanceTo(b)));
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
				if (!Boolean.getBoolean("jumps")) {
					return;
				}
				for (var launch : theirBirths.values()) {
					double se = -1;
					double rise = 0;
					for (var j : ours.jumps) {
						if (j[0] >= launch[0] - 25 && j[0] <= launch[0] + 100
								&& Math.abs(Geo.delta(j[1], launch[1])) < Math.toRadians(8)) {
							se = Math.max(se, j[2]);
							rise = Math.max(rise, j[3]);
						}
					}
					TRACE.printf(Locale.ROOT, "LAUNCHJUMP %s %.0f %.0f %.0f%n", r.opponent, launch[2], se, rise);
				}
				for (var j : ours.jumps) {
					boolean near = theirBirths.values().stream().anyMatch(l -> j[0] >= l[0] - 25 && j[0] <= l[0] + 100
							&& Math.abs(Geo.delta(j[1], l[1])) < Math.toRadians(8));
					if (!near) {
						TRACE.printf(Locale.ROOT, "OTHERJUMP %s %.0f %.0f %.0f%n", r.opponent, j[0] / 50.0, j[2], j[3]);
					}
				}
			}
		};

		long began = System.currentTimeMillis();
		var guard = WATCHDOG.schedule(() -> {
			TRACE.printf(Locale.ROOT, "STUCK %s:%d seed %x stopped at %.0fs%n", r.opponent, r.game, r.seed, r.seconds);
			sim.stop();
		}, Integer.getInteger("limit", 900), TimeUnit.SECONDS);
		sim.run(world, controllers, List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), listener);
		guard.cancel(false);
		r.wallMs = System.currentTimeMillis() - began;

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
		r.theirForfeit = sim.forfeitReason(1 - ourSlot);
		r.ourHp = Math.max(0, a.hp());
		r.theirHp = Math.max(0, b.hp());
		r.aliveUs = aliveUs;
		return r;
	}
}
