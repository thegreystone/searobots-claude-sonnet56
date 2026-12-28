package sonnet56;

import se.hirt.searobots.api.ContactEstimate;
import se.hirt.searobots.api.ExplosionEvent;
import se.hirt.searobots.api.FiringSolution;
import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.MatchContext;
import se.hirt.searobots.api.Pose;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.ThermalLayer;
import se.hirt.searobots.api.TorpedoController;
import se.hirt.searobots.api.TorpedoLaunchCommand;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;
import se.hirt.searobots.api.Vec3;
import se.hirt.searobots.api.Waypoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Sonnet 5.6: listen first, keep the noise down, close to a comfortable stand-off range, take an
 * echo, fire, and get out of the way of anything coming back.
 */
public final class SonnetSubmarine implements SubmarineController {

	private enum Mode {
		SEARCH, CLOSE, STATION, OPEN, EVADE, AVOID
	}

	private Waters waters;
	private Helm helm;
	private Router router;
	private EnemyTracker enemy;
	private TorpedoWatch torpedoes;
	private List<ThermalLayer> layers = List.of();
	private MatchConfig config;

	private Mode mode = Mode.SEARCH;
	private final List<Long> inWater = new ArrayList<>();
	private long lastLaunch = -100_000;
	private long lastPing = -100_000;
	private long evadeUntil = -1;
	private double evadeHeading;
	private long nextEvadePlan;
	/** The thing we are running from is one of our own. */
	private boolean ownThreat;
	private double threatBearing;
	private double threatRange = 2_000;
	private long threatPinged = -100_000;
	/** When the other boat was last heard pinging: it knows where we are then. */
	private long pingedByThem = -100_000;
	/** When the present run from a weapon began. */
	private long evadeSince;
	/** They have stopped shooting, so closing in costs us nothing. */
	private boolean spent;
	private int searchLeg;
	private double side = 1;
	private long nextSideSwap;

	@Override
	public String name() {
		return "Sonnet 5.6";
	}

	@Override
	public String shortName() {
		return "SN";
	}

	/** No custom guidance: the engine's standard torpedo flies what we launch. */
	@Override
	public TorpedoController createTorpedoController() {
		return null;
	}

	@Override
	public void onMatchStart(MatchContext context) {
		config = context.config();
		layers = context.thermalLayers();
		waters = new Waters(context.terrain(), config.battleArea());
		helm = new Helm(waters, config.ratedDepth() + 40);
		router = new Router(context.terrain(), waters);
		enemy = new EnemyTracker(waters);
		torpedoes = new TorpedoWatch();
		mode = Mode.SEARCH;
		inWater.clear();
		lastLaunch = -100_000;
		lastPing = -100_000;
		evadeUntil = -1;
		threatPinged = -100_000;
		pingedByThem = -100_000;
		searchLeg = 0;
		side = 1;
		nextSideSwap = 0;
	}

	@Override
	public void onTick(SubmarineInput input, SubmarineOutput output) {
		long tick = input.tick();
		double dt = input.deltaTimeSeconds();
		Pose pose = input.self().pose();
		Vec3 pos = pose.position();

		listen(input, pose);
		inWater.removeIf(t -> tick - t > Doctrine.RUN_TICKS);
		for (ExplosionEvent e : input.explosionEvents()) {
			if (e.ownTorpedo() && !inWater.isEmpty()) {
				inWater.removeFirst();
			}
		}

		spent = torpedoes.spent(tick, Doctrine.SPENT_SHOTS, Doctrine.SPENT_QUIET_SECONDS);
		TorpedoWatch.Heard threat = torpedoes.threat(tick);
		if (threat != null) {
			threatBearing = threat.bearing;
			threatRange = threat.range;
			if (tick >= evadeUntil) {
				nextEvadePlan = tick;
				evadeSince = tick;
			}
			threatPinged = Math.max(threatPinged, threat.lastPinged);
			evadeUntil = tick + (long) (Doctrine.EVADE_HOLD_SECONDS * 50);
			ownThreat = false;
		}
		TorpedoWatch.Heard stray = threat == null && Doctrine.STRAY_RESPONSE != 0 ? torpedoes.straying(tick) : null;
		if (stray != null && Doctrine.STRAY_RESPONSE == 1) {
			threatBearing = stray.bearing;
			threatRange = stray.range;
			if (tick >= evadeUntil) {
				nextEvadePlan = tick;
				ownThreat = true;
			}
			evadeUntil = Math.max(evadeUntil, tick + 30 * 50);
		}

		double range = enemy.hasContact() ? Geo.dist(pos.x(), pos.y(), enemy.x(), enemy.y()) : Double.NaN;
		double heading;
		double speed;
		double depth = hidingDepth();

		if (tick < evadeUntil) {
			boolean already = mode == Mode.EVADE;
			mode = Mode.EVADE;
			if (tick >= nextEvadePlan) {
				evadeHeading = chooseEscape(pose, input.self().surgeSpeed(), already);
				nextEvadePlan = tick + 4 * 50;
			}
			heading = evadeHeading;
			speed = Doctrine.EVADE_SPEED;
			depth = Doctrine.EVADE_DEPTH;
		} else if (stray != null && Doctrine.STRAY_RESPONSE == 2) {
			mode = Mode.AVOID;
			double across = Math.PI / 2;
			heading = Math.abs(Geo.delta(pose.heading(), stray.bearing + across)) < across ? stray.bearing + across
					: stray.bearing - across;
			speed = Doctrine.STRAY_QUIET_SPEED;
		} else if (tick - lastLaunch < Doctrine.TURN_AWAY_TICKS && enemy.hasContact()) {
			// Put distance between us and our own weapon before it starts looking around.
			mode = Mode.OPEN;
			heading = Geo.bearing(pos.x(), pos.y(), enemy.x(), enemy.y()) + side * Math.toRadians(110);
			speed = Doctrine.APPROACH_SPEED;
		} else if (!enemy.hasContact()) {
			mode = Mode.SEARCH;
			double[] goal = searchGoal(pos);
			heading = router.headingTo(tick, pos.x(), pos.y(), goal[0], goal[1]);
			// Weave a little so nothing sits unheard behind us.
			heading += Math.toRadians(35) * Math.sin(tick / (50.0 * 25));
			speed = Doctrine.SEARCH_SPEED;
		} else {
			if (tick >= nextSideSwap) {
				side = -side;
				nextSideSwap = tick + (enemy.spread() > 500 ? 90 : 60) * 50;
			}
			double toEnemy = Geo.bearing(pos.x(), pos.y(), enemy.x(), enemy.y());
			if (Doctrine.HOME_SIDE_RADIUS > 0 && Math.hypot(pos.x(), pos.y()) > Doctrine.HOME_SIDE_RADIUS) {
				// Out near the rim there is nowhere to run to: of the two sides, take the inward one.
				side = Geo.delta(toEnemy, Geo.bearing(pos.x(), pos.y(), 0, 0)) >= 0 ? 1 : -1;
			}
			boolean vague = enemy.spread() > 900;
			// A ping at close quarters, ours or theirs, is usually followed by a launch: be going already.
			boolean wary = range < Doctrine.WARY_RANGE
					&& tick - Math.max(pingedByThem, lastPing) < Doctrine.WARY_SECONDS * 50;
			if (wary) {
				mode = Mode.OPEN;
				heading = toEnemy + Math.PI + side * Math.toRadians(30);
				speed = Doctrine.WARY_SPEED;
			} else if (range > Doctrine.CLOSE_ABOVE || vague && range > Doctrine.VAGUE_CLOSE_ABOVE) {
				mode = Mode.CLOSE;
				heading = router.headingTo(tick, pos.x(), pos.y(), enemy.x(), enemy.y());
				// Legs across the bearing give the passive range solution something to work with.
				heading += side * Math.toRadians(vague ? 50 : 30);
				speed = Doctrine.APPROACH_SPEED;
			} else if (range < (spent ? Doctrine.SPENT_OPEN_BELOW : Doctrine.OPEN_BELOW)) {
				mode = Mode.OPEN;
				heading = toEnemy + Math.PI + side * Math.toRadians(25);
				speed = Doctrine.APPROACH_SPEED;
			} else if (readyToShoot(input) && (Doctrine.PING_WHEN_ALIGNED != 0 || enemy.secondsSinceFix() < 8)) {
				mode = Mode.STATION;
				heading = toEnemy + side * Math.toRadians(Doctrine.LINE_UP_OFFSET_DEGREES);
				speed = Doctrine.STATION_SPEED;
			} else {
				mode = Mode.STATION;
				double offset = range > Doctrine.STATION_RANGE ? Doctrine.STATION_OUTER_DEGREES
						: Doctrine.STATION_INNER_DEGREES;
				heading = toEnemy + side * Math.toRadians(offset);
				speed = Doctrine.STATION_SPEED;
			}
		}

		if (mode != Mode.EVADE && Doctrine.HOME_RADIUS > 0) {
			heading = leanHome(pos, Geo.norm(heading));
		}
		if (mode != Mode.EVADE && Doctrine.CRUISE_FLOOR < 0) {
			heading = clearOfShoals(pose, Geo.norm(heading));
		}

		usePing(input, output, range);
		boolean fired = fire(input, output, pose);

		// Against a weapon that only listens, a boat coasting with its clutch out is hard to find.
		boolean silent = mode == Mode.EVADE && Doctrine.EVADE_SILENT != 0
				&& tick - evadeSince >= Doctrine.EVADE_SPRINT_SECONDS * 50
				&& tick - threatPinged > Doctrine.PINGED_SECONDS * 50;
		helm.damaged(input.self().hp() / 1_000.0);
		helm.drive(tick, dt, pose, input.self().surgeSpeed(), Geo.norm(heading), depth, speed, mode == Mode.EVADE,
				silent, output);
		publish(input, output, pos, range, fired);
	}

	private void listen(SubmarineInput input, Pose pose) {
		long tick = input.tick();
		Vec3 pos = pose.position();
		enemy.advance(input.deltaTimeSeconds());

		double speed = Math.abs(input.self().surgeSpeed());
		double cavitationOnset = 5.0 - pos.z() * 0.02;
		double ownLevel = 90 + 2 * speed + (speed > cavitationOnset ? 15 * Math.min(1, speed / cavitationOnset - 1) : 0);
		double noise = Math.max(55, ownLevel - 35);

		SonarContact echo = null;
		for (SonarContact c : input.activeSonarReturns()) {
			if (c.classification() == SonarContact.Classification.TORPEDO) {
				torpedoes.report(tick, c, noise, pose.heading());
			} else if (echo == null || c.signalExcess() > echo.signalExcess()) {
				echo = c;
			}
		}
		SonarContact other = null;
		for (SonarContact c : input.sonarContacts()) {
			if (c.classification() == SonarContact.Classification.TORPEDO || Doctrine.UNKNOWN_IS_TORPEDO != 0
					&& c.classification() == SonarContact.Classification.UNKNOWN
					&& torpedoes.tracks(tick, c.bearing())) {
				torpedoes.report(tick, c, noise, pose.heading());
			} else {
				if (c.signalExcess() > 80) {
					pingedByThem = tick;
				}
				if (other == null || c.signalExcess() > other.signalExcess()) {
					other = c;
				}
			}
		}
		torpedoes.expire(tick);
		if (echo != null) {
			enemy.fix(pos.x(), pos.y(), echo);
		} else if (other != null) {
			enemy.passive(pos.x(), pos.y(), other);
		}
	}

	/**
	 * Out near the rim there is nowhere to run to, so bend the course back: not at all inside the
	 * home radius, and straight for the middle a kilometre and a half beyond it.
	 */
	private double leanHome(Vec3 pos, double wanted) {
		double out = Math.hypot(pos.x(), pos.y()) - Doctrine.HOME_RADIUS;
		if (out <= 0) {
			return wanted;
		}
		double home = Geo.bearing(pos.x(), pos.y(), 0, 0);
		double limit = Math.PI / 2 * Math.max(0, 1.3 - out / 1_200);
		double off = Geo.delta(home, wanted);
		return Math.abs(off) <= limit ? wanted : Geo.norm(home + Math.copySign(limit, off));
	}

	/**
	 * The wanted course if it has deep water ahead, else the course nearest to it that does. Shallows
	 * are where the hull gets torn up, and a tactical course is never worth that.
	 */
	private double clearOfShoals(Pose pose, double wanted) {
		Vec3 pos = pose.position();
		if (waters.runway(pos.x(), pos.y(), wanted, Doctrine.CRUISE_RUNWAY,
				Doctrine.CRUISE_FLOOR) >= Doctrine.CRUISE_RUNWAY) {
			return wanted;
		}
		double best = wanted;
		double bestScore = -1e18;
		for (int i = 0; i < 24; i++) {
			double h = i * Geo.TAU / 24;
			double score = waters.runway(pos.x(), pos.y(), h, Doctrine.CRUISE_RUNWAY, Doctrine.CRUISE_FLOOR)
					- Math.abs(Geo.delta(wanted, h)) * 200 - Math.abs(Geo.delta(pose.heading(), h)) * 100;
			if (score > bestScore) {
				bestScore = score;
				best = h;
			}
		}
		return best;
	}

	/** Under the main thermal layer when the water allows it; the helm handles the floor. */
	private double hidingDepth() {
		ThermalLayer main = null;
		for (ThermalLayer layer : layers) {
			if (main == null || layer.gradient() > main.gradient()) {
				main = layer;
			}
		}
		if (main == null) {
			return -200;
		}
		return Math.clamp(main.bottom() - Doctrine.CRUISE_BELOW_LAYER, Doctrine.CRUISE_DEEPEST,
				Doctrine.CRUISE_SHALLOWEST);
	}

	private double[] searchGoal(Vec3 pos) {
		double r = config.battleArea().extent() * Doctrine.SEARCH_RADIUS;
		double[][] points = {{0, 0}, {r, r}, {r, -r}, {-r, -r}, {-r, r}};
		double[] p = points[searchLeg % points.length];
		if (Geo.dist(pos.x(), pos.y(), p[0], p[1]) < 700 || waters.floor(p[0], p[1]) > Waters.PASSABLE_FLOOR) {
			searchLeg++;
			p = points[searchLeg % points.length];
		}
		return p;
	}

	/**
	 * Heads away from and across the incoming bearing, preferring deep water and terrain that
	 * comes between us and the noise.
	 */
	private double chooseEscape(Pose pose, double surge, boolean alreadyEvading) {
		Vec3 pos = pose.position();
		double course = pose.heading();
		double fromX = pos.x() + Math.sin(threatBearing) * threatRange;
		double fromY = pos.y() + Math.cos(threatBearing) * threatRange;
		double best = threatBearing + Math.PI;
		double bestScore = -1e18;
		for (int i = 0; i < 24; i++) {
			double h = i * Geo.TAU / 24;
			double runway = waters.runway(pos.x(), pos.y(), h, 2_500, Doctrine.ESCAPE_FLOOR);
			// Angle between our course and the bearing to the torpedo.
			double off = Math.abs(Geo.delta(h, threatBearing));
			double score = -Math.abs(off - Math.toRadians(Doctrine.ESCAPE_ANGLE_DEGREES)) * Doctrine.ESCAPE_ANGLE_WEIGHT;
			// A chase covers kilometres, so a course that soon runs out of water is no escape.
			score += runway * Doctrine.RUNWAY_WEIGHT;
			if (runway < 700) {
				score -= 700 - runway;
			}
			// Rock between the weapon and where this course takes us deafens its sonar.
			double hidden = 0;
			for (int k = 1; k <= Doctrine.ESCAPE_TERRAIN_STEPS; k++) {
				double ex = pos.x() + Math.sin(h) * 600 * k;
				double ey = pos.y() + Math.cos(h) * 600 * k;
				double ez = Math.min(-60, waters.floor(ex, ey) + 40);
				hidden += Math.min(300, waters.blockedMetres(fromX, fromY, -150, ex, ey, ez));
			}
			score += hidden / Math.max(1, Doctrine.ESCAPE_TERRAIN_STEPS) * Doctrine.ESCAPE_TERRAIN_WEIGHT;
			// Getting there matters too: the hull sweeps a wide arc before it is on course.
			score -= (Helm.HORIZON - helm.clearSeconds(pose, surge, h)) * Doctrine.ESCAPE_PATH_WEIGHT;
			// A course that ends out near the rim leaves the next turn nowhere to go.
			double outAt = Math.hypot(pos.x() + Math.sin(h) * 2_500, pos.y() + Math.cos(h) * 2_500);
			score -= Math.max(0, outAt - 4_500) * Doctrine.ESCAPE_HOME_WEIGHT;
			// The hull turns slowly, and changing its mind about which way costs more still.
			score -= Math.abs(Geo.delta(course, h)) * Doctrine.TURN_COST;
			if (alreadyEvading && Math.abs(Geo.delta(evadeHeading, h)) < Math.toRadians(20)) {
				score += 70;
			}
			if (score > bestScore) {
				bestScore = score;
				best = h;
			}
		}
		return best;
	}

	private void usePing(SubmarineInput input, SubmarineOutput output, double range) {
		if (input.activeSonarCooldownTicks() > 0 || mode == Mode.AVOID || (mode == Mode.EVADE && ownThreat)) {
			return;
		}
		double since = (input.tick() - lastPing) / 50.0;
		boolean wanted;
		if (!enemy.hasContact()) {
			wanted = since > Doctrine.SEARCH_PING_SECONDS && input.tick() > 30 * 50;
		} else if (mode == Mode.EVADE) {
			// They know where we are; take what we can get.
			wanted = since > Doctrine.EVADE_PING_SECONDS;
		} else {
			// An echo tells them where we are, so take one only when we could act on it.
			boolean shot = readyToShoot(input) && range < Doctrine.PING_WHEN_RANGE_BELOW
					&& since > Doctrine.PING_INTERVAL_SECONDS
					&& (Doctrine.PING_WHEN_ALIGNED == 0 || couldShoot(input.self().pose()));
			boolean vague = enemy.spread() > Doctrine.VAGUE_SPREAD && since > Doctrine.VAGUE_PING_SECONDS;
			wanted = shot || vague;
		}
		if (wanted) {
			output.activeSonarPing();
			lastPing = input.tick();
		}
	}

	private boolean readyToShoot(SubmarineInput input) {
		return input.self().torpedoesRemaining() > 0 && inWater.size() < Doctrine.MAX_IN_WATER
				&& input.tick() - lastLaunch >= Doctrine.LAUNCH_SPACING_TICKS;
	}

	/** Releases one torpedo at the current echo when the shot is a reasonable one. */
	private boolean fire(SubmarineInput input, SubmarineOutput output, Pose pose) {
		if (!readyToShoot(input) || !enemy.hasContact() || enemy.secondsSinceFix() > Doctrine.FIX_FRESH_SECONDS) {
			return false;
		}
		Vec3 pos = pose.position();
		double range = Geo.dist(pos.x(), pos.y(), enemy.x(), enemy.y());
		double closest = spent ? Doctrine.SPENT_MIN_RANGE : Doctrine.FIRE_MIN_RANGE;
		if (range < closest || range > Doctrine.FIRE_MAX_RANGE || !couldShoot(pose)) {
			return false;
		}
		double bearing = Geo.bearing(pos.x(), pos.y(), enemy.x(), enemy.y());
		double aimX = enemy.x();
		double aimY = enemy.y();
		if (Doctrine.LEAD_SPEED > 0) {
			// Where the other boat will be by the time the run gets there, if it holds its course.
			double run = range / Doctrine.LEAD_SPEED;
			for (int i = 0; i < 3; i++) {
				aimX = enemy.x() + enemy.vx() * run * Doctrine.LEAD_FRACTION;
				aimY = enemy.y() + enemy.vy() * run * Doctrine.LEAD_FRACTION;
				run = Geo.dist(pos.x(), pos.y(), aimX, aimY) / Doctrine.LEAD_SPEED;
			}
		}
		double targetZ = Math.max(enemy.depth(), waters.floor(aimX, aimY) + 25);
		if (Doctrine.AIM_DEPTH < 0) {
			targetZ = Doctrine.AIM_DEPTH;
		}
		String mission = String.format(Locale.ROOT, "%.1f,%.1f,%.1f", aimX, aimY, targetZ);
		double course = Geo.bearing(pos.x(), pos.y(), aimX, aimY);
		output.launchTorpedo(new TorpedoLaunchCommand(course, 0.0, Doctrine.FUSE_RADIUS, mission));
		output.publishFiringSolution(new FiringSolution(enemy.x(), enemy.y(),
				Geo.norm(Math.atan2(enemy.vx(), enemy.vy())), Math.hypot(enemy.vx(), enemy.vy()), 0.9));
		lastLaunch = input.tick();
		inWater.add(input.tick());
		torpedoes.launched(input.tick(), bearing);
		return true;
	}

	/** Bow on the target, safe water ahead and no land in the way: an echo now would be a shot. */
	private boolean couldShoot(Pose pose) {
		Vec3 pos = pose.position();
		double bearing = Geo.bearing(pos.x(), pos.y(), enemy.x(), enemy.y());
		return Math.abs(Geo.delta(pose.heading(), bearing)) <= Math.toRadians(Doctrine.FIRE_CONE_DEGREES)
				&& safeToRelease(pose) && waters.clearLine(pos.x(), pos.y(), enemy.x(), enemy.y(), -55);
	}

	/**
	 * A weapon that strikes the sea floor just ahead takes us with it, so ask for deep, open water
	 * in front of the bow and some room under the keel.
	 */
	private boolean safeToRelease(Pose pose) {
		Vec3 pos = pose.position();
		if (pos.z() > -40 || pos.z() < Doctrine.DEEPEST_RELEASE
				|| pos.z() - waters.floor(pos.x(), pos.y()) < Doctrine.RELEASE_KEEL_ROOM) {
			return false;
		}
		return waters.shallowest(pos.x(), pos.y(), pose.heading(), 30, Doctrine.FIRE_CLEAR_AHEAD,
				30) < Math.min(-60, pos.z() - 25);
	}

	private void publish(SubmarineInput input, SubmarineOutput output, Vec3 pos, double range, boolean fired) {
		if (enemy.hasContact()) {
			double confidence = Math.clamp(1.0 - enemy.spread() / 2_000, 0, 1);
			output.publishContactEstimate(new ContactEstimate(enemy.x(), enemy.y(), confidence, 1.0, enemy.spread(),
					Geo.norm(Math.atan2(enemy.vx(), enemy.vy())), Math.hypot(enemy.vx(), enemy.vy()), "enemy"));
		}
		for (Vec3 w : router.remaining()) {
			output.publishWaypoint(new Waypoint(w.x(), w.y(), w.z(), false));
		}
		if (input.tick() % 25 == 0 || fired) {
			String status = mode.name();
			if (mode == Mode.EVADE) {
				status += " " + helm.debug();
				status += String.format(Locale.ROOT, " b%.0f h%.0f/%.0f", Math.toDegrees(threatBearing),
						Math.toDegrees(Geo.norm(evadeHeading)), Math.toDegrees(input.self().pose().heading()));
			}
			if (enemy.hasContact()) {
				status += String.format(Locale.ROOT, " r%.0f u%.0f", range, enemy.spread());
			}
			int hostile = torpedoes.hostileCount();
			if (hostile > 0) {
				status += " T" + hostile;
			}
			lastStatus = status;
		}
		output.setStatus(lastStatus);
	}

	private String lastStatus = "";
}
