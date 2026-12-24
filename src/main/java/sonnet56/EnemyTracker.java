package sonnet56;

import se.hirt.searobots.api.SonarContact;

import java.util.Random;

/**
 * Particle filter over the other submarine's position and velocity, fed by passive bearings, the
 * engine's passive range estimates and the occasional active echo.
 */
final class EnemyTracker {

	private static final int N = 400;
	private static final double MAX_SPEED = 15.0;

	private final Waters waters;
	private final Random random = new Random(56);

	private double[] px = new double[N];
	private double[] py = new double[N];
	private double[] vx = new double[N];
	private double[] vy = new double[N];
	private final double[] w = new double[N];

	private boolean active;
	private double time;
	private double lastPredict;
	private double lastHeard = -1e9;
	private double lastBearingUpdate = -1e9;
	private double lastRangeUpdate = -1e9;
	private double lastFixTime = -1e9;
	private double fixX;
	private double fixY;
	private double depth = -110;

	private double meanX;
	private double meanY;
	private double meanVx;
	private double meanVy;
	private double spread = 1e9;

	EnemyTracker(Waters waters) {
		this.waters = waters;
	}

	boolean hasContact() {
		return active;
	}

	double x() {
		return meanX;
	}

	double y() {
		return meanY;
	}

	double vx() {
		return meanVx;
	}

	double vy() {
		return meanVy;
	}

	double depth() {
		return depth;
	}

	/** Root mean square distance of the particles from their mean, in metres. */
	double spread() {
		return spread;
	}

	double secondsSinceHeard() {
		return time - lastHeard;
	}

	double secondsSinceFix() {
		return time - lastFixTime;
	}

	void advance(double dt) {
		time += dt;
		if (!active) {
			lastPredict = time;
			return;
		}
		double step = time - lastPredict;
		if (step < 0.5) {
			return;
		}
		lastPredict = time;
		double jitter = 0.1 * Math.sqrt(step);
		for (int i = 0; i < N; i++) {
			vx[i] += random.nextGaussian() * jitter;
			vy[i] += random.nextGaussian() * jitter;
			double speed = Math.hypot(vx[i], vy[i]);
			if (speed > MAX_SPEED) {
				vx[i] *= MAX_SPEED / speed;
				vy[i] *= MAX_SPEED / speed;
			}
			px[i] += vx[i] * step;
			py[i] += vy[i] * step;
		}
		if (time - lastHeard > 240) {
			active = false;
			spread = 1e9;
			return;
		}
		summarize();
	}

	/** A passive report of the other boat, heard from our position. */
	void passive(double ownX, double ownY, SonarContact c) {
		lastHeard = time;
		if (!active) {
			seed(ownX, ownY, c);
		}
		if (time - lastBearingUpdate >= 1.0) {
			lastBearingUpdate = time;
			double sigma = Math.max(Math.toRadians(1.2), c.bearingUncertainty() * 1.3);
			boolean useRange = c.range() > 50 && c.solutionQuality() > 0.45 && time - lastRangeUpdate >= 4.0;
			double rangeSigma = 1;
			if (useRange) {
				lastRangeUpdate = time;
				rangeSigma = Math.max(c.rangeUncertainty(), c.range() * 0.2);
			}
			for (int i = 0; i < N; i++) {
				double dx = px[i] - ownX;
				double dy = py[i] - ownY;
				double err = Geo.delta(c.bearing(), Math.atan2(dx, dy)) / sigma;
				double logW = -0.5 * Math.min(err * err, 30);
				if (useRange) {
					double re = (Math.hypot(dx, dy) - c.range()) / rangeSigma;
					logW -= 0.25 * Math.min(re * re, 16);
				}
				if (waters.floor(px[i], py[i]) > -40 || waters.edgeDistance(px[i], py[i]) < 0) {
					logW -= 3;
				}
				w[i] *= Math.exp(logW);
			}
			reweigh(ownX, ownY, c.bearing(), sigma);
		}
	}

	/** An active echo: position is known well right now. */
	void fix(double ownX, double ownY, SonarContact c) {
		double horizontal = c.range();
		double nx = ownX + Math.sin(c.bearing()) * horizontal;
		double ny = ownY + Math.cos(c.bearing()) * horizontal;
		double gap = time - lastFixTime;
		double sigma = Math.max(15, c.range() * 0.015);
		boolean havePrior = active;
		double obsVx = 0;
		double obsVy = 0;
		boolean haveVelocity = gap > 4 && gap < 45;
		if (haveVelocity) {
			obsVx = (nx - fixX) / gap;
			obsVy = (ny - fixY) / gap;
			double s = Math.hypot(obsVx, obsVy);
			if (s > MAX_SPEED) {
				obsVx *= MAX_SPEED / s;
				obsVy *= MAX_SPEED / s;
			}
		}
		double velocitySigma = haveVelocity ? Math.max(1.0, sigma * 1.4 / gap) : 0;
		double reported = c.estimatedSpeed();
		for (int i = 0; i < N; i++) {
			if (haveVelocity) {
				vx[i] = obsVx + random.nextGaussian() * velocitySigma;
				vy[i] = obsVy + random.nextGaussian() * velocitySigma;
			} else if (!havePrior || random.nextDouble() < 0.3) {
				double heading = random.nextDouble() * Geo.TAU;
				double speed = reported >= 0 ? Math.max(0, reported + random.nextGaussian() * 2)
						: random.nextDouble() * 8;
				vx[i] = Math.sin(heading) * speed;
				vy[i] = Math.cos(heading) * speed;
			}
			px[i] = nx + random.nextGaussian() * sigma;
			py[i] = ny + random.nextGaussian() * sigma;
			w[i] = 1.0 / N;
		}
		fixX = nx;
		fixY = ny;
		lastFixTime = time;
		lastHeard = time;
		lastPredict = time;
		if (Double.isFinite(c.estimatedDepth())) {
			depth = Math.clamp(c.estimatedDepth(), -500, -30);
		}
		active = true;
		summarize();
	}

	private void seed(double ownX, double ownY, SonarContact c) {
		for (int i = 0; i < N; i++) {
			double range = 500 + random.nextDouble() * 8500;
			if (c.range() > 50 && c.solutionQuality() > 0.45 && i % 2 == 0) {
				range = Math.max(200, c.range() * (1 + random.nextGaussian() * 0.3));
			}
			double b = c.bearing() + random.nextGaussian() * Math.max(0.02, c.bearingUncertainty());
			px[i] = ownX + Math.sin(b) * range;
			py[i] = ownY + Math.cos(b) * range;
			double heading = random.nextDouble() * Geo.TAU;
			double speed = random.nextDouble() * 8;
			vx[i] = Math.sin(heading) * speed;
			vy[i] = Math.cos(heading) * speed;
			w[i] = 1.0 / N;
		}
		active = true;
		lastPredict = time;
		summarize();
	}

	private void reweigh(double ownX, double ownY, double bearing, double sigma) {
		double total = 0;
		for (double v : w) {
			total += v;
		}
		if (!(total > 1e-200)) {
			// The cloud no longer explains what we hear: lay it out along the bearing again.
			for (int i = 0; i < N; i++) {
				double range = Math.max(300, Math.hypot(px[i] - ownX, py[i] - ownY));
				double b = bearing + random.nextGaussian() * sigma;
				px[i] = ownX + Math.sin(b) * range;
				py[i] = ownY + Math.cos(b) * range;
				w[i] = 1.0 / N;
			}
			summarize();
			return;
		}
		double sq = 0;
		for (int i = 0; i < N; i++) {
			w[i] /= total;
			sq += w[i] * w[i];
		}
		if (1.0 / sq < N * 0.5) {
			resample();
		}
		summarize();
	}

	private void resample() {
		double[] nx = new double[N];
		double[] ny = new double[N];
		double[] nvx = new double[N];
		double[] nvy = new double[N];
		double u = random.nextDouble() / N;
		double cumulative = w[0];
		int j = 0;
		for (int i = 0; i < N; i++) {
			double target = u + (double) i / N;
			while (target > cumulative && j < N - 1) {
				cumulative += w[++j];
			}
			nx[i] = px[j] + random.nextGaussian() * 15;
			ny[i] = py[j] + random.nextGaussian() * 15;
			nvx[i] = vx[j] + random.nextGaussian() * 0.3;
			nvy[i] = vy[j] + random.nextGaussian() * 0.3;
		}
		px = nx;
		py = ny;
		vx = nvx;
		vy = nvy;
		for (int i = 0; i < N; i++) {
			w[i] = 1.0 / N;
		}
	}

	private void summarize() {
		double total = 0;
		double sx = 0;
		double sy = 0;
		double svx = 0;
		double svy = 0;
		for (int i = 0; i < N; i++) {
			total += w[i];
			sx += w[i] * px[i];
			sy += w[i] * py[i];
			svx += w[i] * vx[i];
			svy += w[i] * vy[i];
		}
		meanX = sx / total;
		meanY = sy / total;
		meanVx = svx / total;
		meanVy = svy / total;
		double var = 0;
		for (int i = 0; i < N; i++) {
			double dx = px[i] - meanX;
			double dy = py[i] - meanY;
			var += w[i] * (dx * dx + dy * dy);
		}
		spread = Math.sqrt(var / total);
	}
}
