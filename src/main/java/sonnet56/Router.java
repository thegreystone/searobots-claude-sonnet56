package sonnet56;

import se.hirt.searobots.api.PathPlanner;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.Vec3;

import java.util.List;

/** Picks the heading that leads toward a far goal, going around land when necessary. */
final class Router {

	private final Waters waters;
	private final PathPlanner planner;

	private List<Vec3> route = List.of();
	private int index;
	private double goalX = Double.NaN;
	private double goalY;
	private long plannedAt;

	Router(TerrainMap terrain, Waters waters) {
		this.waters = waters;
		this.planner = new PathPlanner(terrain, Waters.PASSABLE_FLOOR - 5, 200.0, 120.0);
	}

	double headingTo(long tick, double x, double y, double toX, double toY) {
		double direct = Geo.bearing(x, y, toX, toY);
		double distance = Geo.dist(x, y, toX, toY);
		double reach = Math.min(distance, 1_800);
		if (waters.clearLine(x, y, x + Math.sin(direct) * reach, y + Math.cos(direct) * reach,
				Waters.PASSABLE_FLOOR)) {
			route = List.of();
			goalX = Double.NaN;
			return direct;
		}
		if (Double.isNaN(goalX) || Geo.dist(goalX, goalY, toX, toY) > 600 || tick - plannedAt > 60 * 50
				|| index >= route.size()) {
			goalX = toX;
			goalY = toY;
			plannedAt = tick;
			route = planner.findPath(x, y, toX, toY, -150, 0.25, 250);
			index = 0;
		}
		while (index < route.size() - 1 && Geo.dist(x, y, route.get(index).x(), route.get(index).y()) < 300) {
			index++;
		}
		if (index >= route.size()) {
			return direct;
		}
		Vec3 next = route.get(index);
		return Geo.bearing(x, y, next.x(), next.y());
	}

	List<Vec3> remaining() {
		return route.isEmpty() ? route : route.subList(Math.min(index, route.size()), route.size());
	}
}
