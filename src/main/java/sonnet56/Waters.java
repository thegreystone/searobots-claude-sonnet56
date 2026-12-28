package sonnet56;

import se.hirt.searobots.api.BattleArea;
import se.hirt.searobots.api.TerrainMap;

/** Questions about the sea floor and the arena edge. */
final class Waters {

	/** Floor above this is too shallow to take a submarine across. */
	static final double PASSABLE_FLOOR = -68.0;
	static final double EDGE_MARGIN = 600.0;

	private final TerrainMap terrain;
	private final BattleArea area;

	Waters(TerrainMap terrain, BattleArea area) {
		this.terrain = terrain;
		this.area = area;
	}

	double floor(double x, double y) {
		return terrain.elevationAt(x, y);
	}

	double edgeDistance(double x, double y) {
		return area.distanceToBoundary(x, y);
	}

	/**
	 * Shallowest floor in a corridor of the given half width, from {@code from} to {@code to}
	 * metres along a heading. Points near or past the arena edge count as dry land.
	 */
	double shallowest(double x, double y, double heading, double from, double to, double halfWidth) {
		double s = Math.sin(heading);
		double c = Math.cos(heading);
		double worst = -10_000;
		double startEdge = area.distanceToBoundary(x, y);
		for (double d = from; d <= to; d += 35.0) {
			double cx = x + s * d;
			double cy = y + c * d;
			double edge = area.distanceToBoundary(cx, cy);
			// Heading back toward open water from inside the margin is allowed.
			if (edge < EDGE_MARGIN && edge < startEdge + 1) {
				return 0;
			}
			double f = terrain.elevationAt(cx, cy);
			if (halfWidth > 0) {
				double side = Math.min(halfWidth, 25.0 + d * 0.2);
				f = Math.max(f, terrain.elevationAt(cx + c * side, cy - s * side));
				f = Math.max(f, terrain.elevationAt(cx - c * side, cy + s * side));
			}
			if (f > worst) {
				worst = f;
			}
		}
		return worst;
	}

	/** How far we could run along a heading before the water gets too shallow or the arena ends. */
	double runway(double x, double y, double heading, double limit) {
		return runway(x, y, heading, limit, PASSABLE_FLOOR);
	}

	/** The same, counting water shallower than {@code floorLimit} as the end of the run. */
	double runway(double x, double y, double heading, double limit, double floorLimit) {
		for (double d = 0; d < limit; d += 200) {
			if (shallowest(x, y, heading, d + 40, d + 240, 60) >= floorLimit) {
				return d;
			}
		}
		return limit;
	}

	boolean clearLine(double ax, double ay, double bx, double by, double floorLimit) {
		double len = Geo.dist(ax, ay, bx, by);
		int n = Math.max(1, (int) (len / 60.0));
		for (int i = 0; i <= n; i++) {
			double t = (double) i / n;
			if (terrain.elevationAt(ax + (bx - ax) * t, ay + (by - ay) * t) > floorLimit) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Rough count of metres of the straight path between two points that the terrain blocks,
	 * acoustically speaking. Larger means better hidden.
	 */
	double blockedMetres(double ax, double ay, double az, double bx, double by, double bz) {
		double len = Geo.dist(ax, ay, bx, by);
		int n = Math.max(1, (int) (len / 50.0));
		double blocked = 0;
		for (int i = 1; i < n; i++) {
			double t = (double) i / n;
			double f = terrain.elevationAt(ax + (bx - ax) * t, ay + (by - ay) * t);
			double line = az + (bz - az) * t;
			if (f >= 0) {
				blocked += 100;
			} else if (f > line) {
				blocked += 50 * Math.min(1.0, (f - line) / 50.0);
			}
		}
		return blocked;
	}
}
