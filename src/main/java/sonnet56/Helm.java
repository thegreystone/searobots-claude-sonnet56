package sonnet56;

import se.hirt.searobots.api.Pose;
import se.hirt.searobots.api.SubmarineOutput;

/**
 * Turns "go that way, at that depth and speed" into actuator settings, overriding the request
 * whenever the sea floor or the arena edge says otherwise.
 * <p>
 * The hull takes tens of seconds to build up a turn, so a straight ray says little about where
 * it will actually go. Each candidate heading is therefore flown forward in a small model of the
 * turn (and of how fast we could climb) before it is accepted.
 */
final class Helm {

	/** Rudder and planes produce most lift at about 25 degrees, which is 0.56 of full travel. */
	private static final double BEST_DEFLECTION = 0.56;
	private static final double[] OFFSETS = {0, 15, -15, 30, -30, 50, -50, 75, -75, 105, -105, 140, -140, 180};
	private static final double MIN_DEPTH = -55.0;
	private static final double STEP = 2.0;
	static final double HORIZON = 56.0;
	private static final double EDGE_CAUTION = 1_400.0;
	private static final double EDGE_FORCE = 650.0;
	/** Speed we keep up near the edge: a slow hull cannot turn, and the current carries it out. */
	private static final double EDGE_SPEED = 7.0;
	/** This close to the edge and still headed out, turning is no longer enough. */
	private static final double LAST_DITCH = 300.0;
	/** Radius of the circle the hull turns in at full rudder and that speed. */
	private static final double TURN_RADIUS = 130.0;

	private final Waters waters;
	private final double deepest;

	private double lastHeading = Double.NaN;
	private double yawRate;
	private double lastZ = Double.NaN;
	private double climbRate;

	private double safeHeading;
	private double depthLimit = MIN_DEPTH;
	/** Seconds until the best available course runs into something. */
	private double trouble = HORIZON;
	private long nextCheck;
	private double checkedRequest = Double.NaN;
	private double ballast = 0.5;
	private double turnSense = 1;
	/** Share of the rudder's effect the hull has left: damage costs it dearly. */
	private double agility = 1;

	/** The trouble ahead on the chosen course is the arena edge, not the sea floor. */
	private boolean edgeTrouble;
	/** Backing away from rock is committed to for a while, or it only creeps closer. */
	private long backingUntil = -1;
	/** In the powered part of a pulse-and-glide cycle. */
	private boolean pulsing = true;
	private long nextBacking;
	private long stalledSince = -1;

	// Results of the latest path prediction
	private boolean pathMetEdge;
	private double pathFloor;
	private double lastFloor;

	Helm(Waters waters, double deepest) {
		this.waters = waters;
		this.deepest = deepest;
	}

	/** A damaged hull answers the rudder weakly, so every turn needs more room. */
	void damaged(double hullFraction) {
		agility = 0.4 + 0.6 * hullFraction * hullFraction;
	}

	/** How much farther out than usual a hull in this state must begin to turn from the edge. */
	private double edgeSlack(double metresPerLostTurn) {
		return (1 / agility - 1) * metresPerLostTurn;
	}

	String debug() {
		return String.format(java.util.Locale.ROOT, "tr%.0f dl%.0f f%.0f", trouble, depthLimit, lastFloor);
	}

	/**
	 * Seconds for which a turn from here onto {@code target} stays clear of floor and edge, up to
	 * {@link #HORIZON}.
	 */
	double clearSeconds(Pose pose, double surge, double target) {
		return fly(pose.position().x(), pose.position().y(), pose.position().z(), pose.heading(),
				Math.max(8.0, surge), target);
	}

	/**
	 * @param speed
	 *            requested speed in m/s
	 * @param fleeing
	 *            something is chasing us, so losing way is dangerous too
	 * @param silent
	 *            coast with the clutch out, whatever speed is asked for
	 */
	void drive(long tick, double dt, Pose pose, double surge, double heading, double depth, double speed,
			boolean fleeing, boolean silent, SubmarineOutput out) {
		double x = pose.position().x();
		double y = pose.position().y();
		double z = pose.position().z();

		if (!Double.isNaN(lastHeading)) {
			yawRate += (Geo.delta(lastHeading, pose.heading()) / dt - yawRate) * 0.2;
			climbRate += ((z - lastZ) / dt - climbRate) * 0.2;
		}
		lastHeading = pose.heading();
		lastZ = z;

		if (tick >= nextCheck || Double.isNaN(checkedRequest) || Math.abs(Geo.delta(checkedRequest, heading)) > 0.2) {
			check(x, y, z, pose.heading(), surge, heading, speed);
			checkedRequest = heading;
			nextCheck = tick + 15;
		}

		double wantedSpeed = speed;
		// Aground, or close to it: asked to move and not moving.
		if (speed > 0 && Math.abs(surge) < 0.6) {
			stalledSince = stalledSince < 0 ? tick : stalledSince;
		} else {
			stalledSince = -1;
		}
		boolean stalled = stalledSince >= 0 && tick - stalledSince > 20 * 50;
		// Far-off trouble can wait: the next few checks usually find a way round it. Backing is no
		// answer to the arena edge: only turning is.
		boolean rockAhead = !edgeTrouble && trouble < (fleeing ? Doctrine.FLEE_ASTERN_SECONDS : 9);
		if (tick >= nextBacking && (stalled || rockAhead && surge > Doctrine.BACK_ABOVE_SPEED)) {
			backingUntil = tick + (long) (Doctrine.BACK_SECONDS * 50);
			nextBacking = backingUntil + 45 * 50;
			stalledSince = -1;
		}
		// Pointed out of the arena with no room left to swing round: stop, and go back the way we
		// came. This is what saves a hull that rock will not let turn.
		boolean overboard = waters.edgeDistance(x, y) < LAST_DITCH + edgeSlack(100)
				&& Math.abs(Geo.delta(Geo.bearing(x, y, 0, 0), pose.heading())) > Math.toRadians(100);
		boolean astern = overboard || tick < backingUntil;
		if (!astern && trouble < 30) {
			wantedSpeed = fleeing ? Math.min(speed, Doctrine.FLEE_CAUTION_SPEED) : Math.clamp(speed, 4.0, 7.0);
		}
		if (waters.edgeDistance(x, y) < EDGE_CAUTION / 2 + edgeSlack(300)) {
			wantedSpeed = Math.max(wantedSpeed, EDGE_SPEED);
		}
		double wantedDepth = Math.clamp(Math.max(depth, depthLimit), deepest, MIN_DEPTH);

		// Heading
		double turn = Geo.delta(pose.heading(), safeHeading);
		// Near dead astern either way round will do, so stick with the one already chosen.
		if (Math.abs(turn) > Math.toRadians(150) && turn * turnSense < 0) {
			turn += Math.copySign(Geo.TAU, turnSense);
		}
		turnSense = turn;
		double error = turn - yawRate * 14.0;
		double rudder = Math.clamp(error / Math.toRadians(18), -1.0, 1.0) * BEST_DEFLECTION;
		if (surge < 0) {
			rudder = -rudder;
		}
		out.setRudder(rudder);

		// Depth: planes do the work at speed, ballast when slow.
		double depthError = wantedDepth - z;
		double pitchTarget = Math.clamp((depthError - climbRate * 18.0) / 110.0, -Math.toRadians(18),
				Math.toRadians(18));
		double planes = Math.clamp((pitchTarget - pose.pitch()) / Math.toRadians(9), -1.0, 1.0) * BEST_DEFLECTION;
		out.setSternPlanes(surge < 0 ? -planes : planes);

		double wantedBallast = 0.5 + Math.clamp(depthError * 0.012 - climbRate * 0.7, -0.5, 0.5);
		if (Math.abs(depthError) < 8 && Math.abs(climbRate) < 0.15) {
			wantedBallast = 0.5;
		}
		// Moving the ballast is audible, so only move it for a meaningful change.
		if (Math.abs(wantedBallast - ballast) > 0.08 || wantedBallast == 0.5) {
			ballast = wantedBallast;
		}
		// Floor right under the hull: blow everything, whatever the noise.
		if (z - footprint(x, y, pose.heading()) < Doctrine.BLOW_CLEARANCE) {
			ballast = 1.0;
		}
		out.setBallast(ballast);

		if (astern) {
			out.setEngineClutch(true);
			out.setThrottle(-1.0);
		} else if (wantedSpeed <= 0 || silent || glide(surge, wantedSpeed, fleeing)) {
			out.setEngineClutch(false);
			out.setThrottle(0);
		} else {
			out.setEngineClutch(true);
			double cruise = Math.min(1.0, (wantedSpeed * wantedSpeed) / 225.0);
			// Boost toward the target speed; the hull is slow to accelerate and to stop.
			double throttle = Math.clamp(cruise + (wantedSpeed - surge) * 0.15, 0.0, 1.0);
			out.setThrottle(throttle);
		}
	}

	/** Whether this is the silent part of the cycle: clutch out, way carrying us on. */
	private boolean glide(double surge, double wanted, boolean fleeing) {
		if (Doctrine.GLIDE == 0 || fleeing || trouble < 30) {
			pulsing = true;
			return false;
		}
		if (surge < wanted - Doctrine.GLIDE_BELOW) {
			pulsing = true;
		} else if (surge > wanted + Doctrine.GLIDE_ABOVE) {
			pulsing = false;
		}
		return !pulsing;
	}

	private void check(double x, double y, double z, double actualHeading, double surge, double requested,
			double speed) {
		// Leaving the arena forfeits, and a turn takes several hundred metres: turn inward early.
		double edge = waters.edgeDistance(x, y);
		double caution = EDGE_CAUTION + edgeSlack(500);
		double planSpeed = Math.max(3.0, Math.max(surge, Math.min(speed, surge + 2.5)));
		if (edge < caution) {
			double home = Geo.bearing(x, y, 0, 0);
			// Close in there is no choice left, and one fixed goal keeps the rudder from dithering.
			double limit = edge < caution / 2 ? 0 : Math.toRadians(80);
			if (Math.abs(Geo.delta(home, requested)) > limit) {
				// Clamp toward the side the bow is already on. Taking the side from the request
				// flips when it points straight out, and the rudder then never settles.
				double bowSide = Math.copySign(limit, Geo.delta(home, actualHeading));
				requested = Geo.norm(home + bowSide);
				// Held to that side we may be steered straight up a bank; take the other if it is open.
				double ahead = limit > 0 ? fly(x, y, z, actualHeading, planSpeed, requested) : HORIZON;
				if (ahead < HORIZON && fly(x, y, z, actualHeading, planSpeed, Geo.norm(home - bowSide)) > ahead + 10) {
					requested = Geo.norm(home - bowSide);
				}
			}
		}
		double turning = Geo.delta(actualHeading, requested);
		int sign = turning >= 0 ? 1 : -1;

		// Rock costs hull points, leaving the arena costs the match: this close to the edge the
		// floor no longer gets a say in where we point.
		if (edge < EDGE_FORCE + edgeSlack(300)) {
			trouble = fly(x, y, z, actualHeading, planSpeed, requested);
			safeHeading = roundTheRock(x, y, z, actualHeading, requested);
			edgeTrouble = true;
			lastFloor = waters.floor(x, y);
			depthLimit = pathFloor + Doctrine.FLOOR_GAP;
			return;
		}

		double bestHeading = requested;
		double bestTime = -1;
		double bestFloor = -10_000;
		boolean bestMetEdge = false;
		for (double offset : OFFSETS) {
			double h = Geo.norm(requested + sign * Math.toRadians(offset));
			// An outward course can look clear for the whole horizon and still be a trap.
			if (edge < caution && Math.abs(Geo.delta(Geo.bearing(x, y, 0, 0), h)) > Math.toRadians(100)) {
				continue;
			}
			double time = fly(x, y, z, actualHeading, planSpeed, h);
			if (time > bestTime) {
				bestTime = time;
				bestHeading = h;
				bestFloor = pathFloor;
				bestMetEdge = pathMetEdge;
			}
			if (time >= HORIZON) {
				break;
			}
		}
		if (bestTime <= Doctrine.CORNERED_SECONDS) {
			bestHeading = deepestWay(x, y, actualHeading, edge < caution);
		}
		safeHeading = bestHeading;
		trouble = bestTime;
		edgeTrouble = bestMetEdge;
		lastFloor = waters.floor(x, y);
		depthLimit = bestFloor + Doctrine.FLOOR_GAP;
	}

	/**
	 * The heading to steer for on the way to {@code target}: the shorter way round, unless that
	 * sweeps into rock and the longer way does not. Pressed against a ridge the hull cannot turn,
	 * and slides along it instead.
	 */
	private double roundTheRock(double x, double y, double z, double heading, double target) {
		double turn = Geo.delta(heading, target);
		if (Math.abs(turn) < Math.toRadians(30)) {
			return target;
		}
		double way = Math.signum(turn);
		if (turnClear(x, y, z, heading, way, Math.abs(turn))
				|| !turnClear(x, y, z, heading, -way, Geo.TAU - Math.abs(turn))) {
			return target;
		}
		// Far enough round that way for the rudder to take it, and no further.
		return Geo.norm(heading - way * Math.min(Geo.TAU - Math.abs(turn), Math.toRadians(100)));
	}

	/** Whether a hull at manoeuvring speed can swing this far one way without meeting the floor. */
	private boolean turnClear(double x, double y, double z, double heading, double way, double angle) {
		double step = Math.toRadians(15);
		double h = heading;
		for (double turned = step; turned <= Math.min(angle, Math.PI); turned += step) {
			h += way * step;
			x += Math.sin(h) * TURN_RADIUS / agility * step;
			y += Math.cos(h) * TURN_RADIUS / agility * step;
			// Room to finish the swing counts as much as water: past the edge the match is lost.
			if (footprint(x, y, h) > z - Doctrine.HARD_GAP || waters.edgeDistance(x, y) < 400) {
				return false;
			}
		}
		return true;
	}

	/** Every course is about to fail, so what is asked no longer matters: make for deep water. */
	private double deepestWay(double x, double y, double actualHeading, boolean nearEdge) {
		double best = actualHeading;
		double bestScore = Double.MAX_VALUE;
		for (int i = 0; i < 16; i++) {
			double h = i * Geo.TAU / 16;
			if (nearEdge && Math.abs(Geo.delta(Geo.bearing(x, y, 0, 0), h)) > Math.toRadians(100)) {
				continue;
			}
			double score = waters.shallowest(x, y, h, 40, 260, 30)
					+ Math.abs(Geo.delta(actualHeading, h)) * Doctrine.CORNERED_TURN_COST;
			if (score < bestScore) {
				bestScore = score;
				best = h;
			}
		}
		return best;
	}

	/**
	 * Predicts the path if we steer for {@code target} and returns the seconds until it becomes
	 * unsafe. Leaves the shallowest floor met in the first half minute in {@code pathFloor}.
	 */
	private double fly(double x, double y, double z, double heading, double v, double target) {
		double h = heading;
		double r = yawRate;
		double px = x;
		double py = y;
		double fullRate = agility * 0.004354 * v * v / (1 + 0.05 * v * v);
		double response = 1 - Math.exp(-STEP / 30.0);
		double climb = Math.max(Doctrine.SLOW_CLIMB, 0.15 * v);
		double startEdge = waters.edgeDistance(x, y);
		double startFloor = waters.floor(x, y);
		pathFloor = Math.max(startFloor, footprint(x, y, heading));
		pathMetEdge = false;

		for (double t = STEP; t <= HORIZON; t += STEP) {
			double error = Geo.delta(h, target) - r * 14.0;
			double steady = Math.clamp(error / Math.toRadians(18), -1.0, 1.0) * fullRate;
			r += (steady - r) * response;
			h += r * STEP;
			px += Math.sin(h) * v * STEP;
			py += Math.cos(h) * v * STEP;

			double edge = waters.edgeDistance(px, py);
			if (edge < Waters.EDGE_MARGIN && edge < startEdge - 1) {
				pathMetEdge = true;
				return t;
			}
			double floor = footprint(px, py, h);
			if (t <= Doctrine.FLOOR_LOOK_SECONDS && floor > pathFloor) {
				pathFloor = floor;
			}
			double reachable = Math.max(z, Math.min(MIN_DEPTH, z + Math.max(0, t - 2) * climb));
			if (floor > reachable - Doctrine.HARD_GAP) {
				return t;
			}
			if (t > 12 && floor > Waters.PASSABLE_FLOOR && floor > startFloor - 5) {
				return t;
			}
		}
		return HORIZON;
	}

	/** Shallowest floor under the bow, stern and flanks of a hull at this position. */
	private double footprint(double x, double y, double heading) {
		double s = Math.sin(heading);
		double c = Math.cos(heading);
		double f = waters.floor(x + s * 45, y + c * 45);
		f = Math.max(f, waters.floor(x - s * 40, y - c * 40));
		f = Math.max(f, waters.floor(x + c * 28, y - s * 28));
		f = Math.max(f, waters.floor(x - c * 28, y + s * 28));
		return Math.max(f, waters.floor(x, y));
	}
}
