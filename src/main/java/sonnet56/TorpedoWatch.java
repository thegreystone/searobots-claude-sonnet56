package sonnet56;

import se.hirt.searobots.api.SonarContact;

import java.util.ArrayList;
import java.util.List;

/**
 * Sorts torpedo noises into ours and theirs, and remembers where the hostile ones are coming
 * from.
 */
final class TorpedoWatch {

	/** One torpedo as we hear it. */
	static final class Heard {
		double bearing;
		double range = 2_000;
		long firstTick;
		long lastTick;
		long lastEcho = -100_000;
		int reports;
		boolean ours;
		double launchBearing = Double.NaN;
		long launchTick;
		double closestEcho = 1e9;
		double previousEcho = 1e9;
		/** Last time it was heard pinging: a weapon that pings finds us however quiet we are. */
		long lastPinged = -100_000;
	}

	private static final long FORGET_TICKS = 4 * 50;
	/** No engine or propeller is this loud; only a sonar ping is. */
	private static final double PING_SIGNAL_EXCESS = 80;

	private final List<Heard> heard = new ArrayList<>();
	private long ourLaunchTick = -100_000;
	private double ourLaunchBearing;
	private int ourUnclaimed;
	private int hostileSeen;
	private long lastHostileTick = -100_000;

	void launched(long tick, double bearing) {
		ourLaunchTick = tick;
		ourLaunchBearing = bearing;
		ourUnclaimed++;
	}

	/**
	 * @param noiseLevel
	 *            our estimate of the noise floor at our own hydrophones, dB
	 */
	void report(long tick, SonarContact c, double noiseLevel, double ownHeading) {
		Heard best = null;
		double bestError = Math.toRadians(9);
		for (Heard h : heard) {
			double error = Math.abs(Geo.delta(h.bearing, c.bearing()));
			if (tick - h.lastTick <= FORGET_TICKS && error < bestError) {
				bestError = error;
				best = h;
			}
		}
		if (best == null) {
			best = new Heard();
			best.firstTick = tick;
			// Ours appears ahead of us shortly after we launch it.
			if (ourUnclaimed > 0 && tick - ourLaunchTick < 8 * 50
					&& (Math.abs(Geo.delta(ownHeading, c.bearing())) < Math.toRadians(50)
							|| Math.abs(Geo.delta(ourLaunchBearing, c.bearing())) < Math.toRadians(40))) {
				best.ours = true;
				best.launchBearing = ourLaunchBearing;
				best.launchTick = ourLaunchTick;
				ourUnclaimed--;
			}
			best.bearing = c.bearing();
			heard.add(best);
		}
		best.bearing = c.bearing();
		best.lastTick = tick;
		best.reports++;
		if (!c.isActive() && c.signalExcess() > PING_SIGNAL_EXCESS) {
			best.lastPinged = tick;
		}
		if (!best.ours && best.reports >= 20) {
			if (best.reports == 20) {
				hostileSeen++;
			}
			lastHostileTick = tick;
		}
		if (c.isActive()) {
			best.previousEcho = best.range;
			best.range = c.range();
			best.lastEcho = tick;
			best.closestEcho = Math.min(best.closestEcho, c.range());
		} else if (tick - best.lastEcho > 6 * 50 && c.signalExcess() <= PING_SIGNAL_EXCESS) {
			// Very rough: a running torpedo radiates about 123 dB.
			double estimate = Math.pow(10, (123 - noiseLevel - c.signalExcess()) / 10.0);
			best.range = Math.clamp(estimate, 150, 6_000);
		}
	}

	/** Whether a noise on this bearing belongs to a weapon we are already following. */
	boolean tracks(long tick, double bearing) {
		for (Heard h : heard) {
			if (tick - h.lastTick <= FORGET_TICKS && Math.abs(Geo.delta(h.bearing, bearing)) < Math.toRadians(6)) {
				return true;
			}
		}
		return false;
	}

	void expire(long tick) {
		heard.removeIf(h -> tick - h.lastTick > FORGET_TICKS);
	}

	/** The most pressing hostile torpedo, or null if there is none. */
	Heard threat(long tick) {
		Heard best = null;
		for (Heard h : heard) {
			boolean hostile = !h.ours
					// One of ours that has come back at us is just as dangerous.
					|| (tick - h.lastEcho < 100 && h.range < 500 && h.range < h.previousEcho - 3
							&& tick - ourLaunchTick > 20 * 50);
			if (!hostile || h.reports < 20) {
				continue;
			}
			if (best == null || h.range < best.range) {
				best = h;
			}
		}
		return best;
	}

	/**
	 * True when they have shot at us and then gone silent for a long time: they are out of weapons,
	 * or have given up using them.
	 */
	boolean spent(long tick, int shots, double quietSeconds) {
		return hostileSeen >= shots && tick - lastHostileTick > quietSeconds * 50;
	}

	/**
	 * One of ours that is no longer going where we sent it and is close by, or null. A weapon that
	 * loses its target may well find us instead.
	 */
	Heard straying(long tick) {
		for (Heard h : heard) {
			if (h.ours && h.reports >= 20 && tick - h.launchTick > Doctrine.STRAY_AGE_SECONDS * 50
					&& h.range < Doctrine.STRAY_RANGE && Math.abs(
							Geo.delta(h.bearing, h.launchBearing)) > Math.toRadians(Doctrine.STRAY_ANGLE_DEGREES)) {
				return h;
			}
		}
		return null;
	}

	int hostileCount() {
		int n = 0;
		for (Heard h : heard) {
			if (!h.ours && h.reports >= 20) {
				n++;
			}
		}
		return n;
	}
}
