package sonnet56;

/** The tunable numbers, in one place. Not final so the local test harness can sweep them. */
final class Doctrine {

	// Weapons release
	static double FIRE_MIN_RANGE = 2_200;
	static double FIRE_MAX_RANGE = 3_600;
	static int LAUNCH_SPACING_TICKS = 25 * 50;
	static int RUN_TICKS = 150 * 50;
	static int MAX_IN_WATER = 2;
	static double FIX_FRESH_SECONDS = 1.0;

	// Positioning
	/** Angle off the enemy bearing while lining up a shot: less to turn if we must run. */
	static double LINE_UP_OFFSET_DEGREES = 0;
	static double STATION_RANGE = 2_900;

	// Speeds, m/s
	static double SEARCH_SPEED = 4.0;
	static double APPROACH_SPEED = 5.5;
	static double STATION_SPEED = 3.5;

	// Active sonar
	static double PING_WHEN_RANGE_BELOW = 3_800;
	static double FIRE_CONE_DEGREES = 30;
	static double FIRE_CLEAR_AHEAD = 700;
	static int TURN_AWAY_TICKS = 30 * 50;
	static double EVADE_SPEED = 15;
	static double PING_INTERVAL_SECONDS = 10;
	static double SEARCH_PING_SECONDS = 45;
	/** Ping for a better picture when the track is vaguer than this, at this interval. */
	static double VAGUE_SPREAD = 400;
	static double VAGUE_PING_SECONDS = 30;

	// Evasion: preferred angle between our course and the bearing to an incoming torpedo
	static double ESCAPE_ANGLE_DEGREES = 170;

	static double TURN_COST = 60;

	/** Depth given to a launch as its aim point; zero means the depth of the last echo. */
	static double AIM_DEPTH = 0;
	/** Do not release from deeper than this. */
	static double DEEPEST_RELEASE = -400;
	static double RELEASE_KEEL_ROOM = 35;

	// Sprint and drift (1 = on)
	static double DRIFT = 1;
	static double DRIFT_HIGH = 4.5;
	static double DRIFT_LOW = 2.0;
	static double QUIET_CLOSING_RANGE = 4_500;

	/** Value of each metre of open deep water along an escape course. */
	static double RUNWAY_WEIGHT = 0.12;

	/** While fleeing, back the engine only when a collision is predicted this soon (seconds). */
	static double FLEE_ASTERN_SECONDS = 0;
	/** While fleeing, the speed we ease down to when rough ground is predicted. */
	static double FLEE_CAUTION_SPEED = 7;
	/** Penalty per second that the turn onto an escape course fails to stay clear. */
	static double ESCAPE_PATH_WEIGHT = 0;

	/**
	 * How long we keep running after the last time a hostile torpedo was heard. A weapon that has
	 * gone quiet on our hydrophones may well still be on its way.
	 */
	static double EVADE_HOLD_SECONDS = 90;

	private Doctrine() {
	}
}
