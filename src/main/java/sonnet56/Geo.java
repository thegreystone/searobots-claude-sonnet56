package sonnet56;

/** Small angle and vector helpers. Headings are radians clockwise from north. */
final class Geo {

	static final double TAU = Math.PI * 2;

	private Geo() {
	}

	/** Normalizes to [0, 2pi). */
	static double norm(double a) {
		double r = a % TAU;
		return r < 0 ? r + TAU : r;
	}

	/** Signed shortest turn from {@code from} to {@code to}, in (-pi, pi]. */
	static double delta(double from, double to) {
		double d = norm(to - from);
		return d > Math.PI ? d - TAU : d;
	}

	static double bearing(double fromX, double fromY, double toX, double toY) {
		return norm(Math.atan2(toX - fromX, toY - fromY));
	}

	static double dist(double ax, double ay, double bx, double by) {
		return Math.hypot(bx - ax, by - ay);
	}
}
