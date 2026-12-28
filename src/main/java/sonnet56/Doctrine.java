package sonnet56;

/** The tunable numbers, in one place. Not final so the local test harness can sweep them. */
final class Doctrine {

	// Range keeping: close in beyond the first, back off inside the second
	static double CLOSE_ABOVE = 6_700;
	static double OPEN_BELOW = 3_500;
	/** A vague track is chased (to sharpen it) only when it seems farther than this. */
	static double VAGUE_CLOSE_ABOVE = 0;

	// Weapons release
	static double FIRE_MIN_RANGE = 3_500;
	static double FIRE_MAX_RANGE = 7_000;
	static int LAUNCH_SPACING_TICKS = 25 * 50;
	static int RUN_TICKS = 150 * 50;
	static int MAX_IN_WATER = 2;
	static double FIX_FRESH_SECONDS = 1.0;

	/** Assumed run speed for leading the aim point; zero aims at where they are now. */
	static double LEAD_SPEED = 0;
	static double LEAD_FRACTION = 1;
	static double FUSE_RADIUS = 8;

	// Once they have fired this many heard shots and then stayed quiet this long, close right in.
	static int SPENT_SHOTS = 2;
	static double SPENT_QUIET_SECONDS = 600;
	static double SPENT_MIN_RANGE = 1_200;
	static double SPENT_OPEN_BELOW = 1_000;

	/**
	 * Cruise shallow, up where the others mostly are: below the thermal layer we were harder to hear
	 * but heard them late, got fewer chances to shoot and were hit more often.
	 */
	static double CRUISE_DEPTH = -85;
	/** Search waypoints sit at this fraction of the arena's size from the centre. */
	static double SEARCH_RADIUS = 0.35;

	// One of ours gone astray: 0 = ignore, 1 = run from it, 2 = go quiet and step aside
	static int STRAY_RESPONSE = 0;
	static double STRAY_AGE_SECONDS = 30;
	static double STRAY_ANGLE_DEGREES = 70;
	static double STRAY_RANGE = 1_500;
	static double STRAY_QUIET_SPEED = 3;

	// Positioning
	/** Angle off the enemy bearing while lining up a shot: less to turn if we must run. */
	static double LINE_UP_OFFSET_DEGREES = 0;
	static double STATION_RANGE = 5_000;
	/** Angle off the enemy bearing held on station, inside and outside that range. */
	static double STATION_INNER_DEGREES = 105;
	static double STATION_OUTER_DEGREES = 70;

	// Speeds, m/s
	static double SEARCH_SPEED = 4.0;
	static double APPROACH_SPEED = 7.0;
	static double STATION_SPEED = 5.0;

	// Active sonar
	static double PING_WHEN_RANGE_BELOW = 6_000;
	static double FIRE_CONE_DEGREES = 30;
	static double FIRE_CLEAR_AHEAD = 700;
	static int TURN_AWAY_TICKS = 30 * 50;
	static double EVADE_SPEED = 15;
	static double PING_INTERVAL_SECONDS = 10;
	static double SEARCH_PING_SECONDS = 45;
	/** Ping for a better picture when the track is vaguer than this, at this interval. */
	static double VAGUE_SPREAD = 400;
	static double VAGUE_PING_SECONDS = 30;

	/** Weak noises on the bearing of a known weapon belong to it (1 = on). */
	static double UNKNOWN_IS_TORPEDO = 1;
	/** Run from weapons with the clutch out (1 = on) after sprinting this long. */
	static double EVADE_SILENT = 0;
	static double EVADE_SPRINT_SECONDS = 20;
	/** A weapon heard pinging within this long is one that silence does not fool. */
	static double PINGED_SECONDS = 30;

	/** Inside this range a ping (ours or theirs) sends us away at once (0 = off). */
	static double WARY_RANGE = 0;
	static double WARY_SECONDS = 30;
	static double WARY_SPEED = 12;

	/** Beyond this distance from the middle, manoeuvre on the inward side (0 = off). */
	static double HOME_SIDE_RADIUS = 2_000;
	/** Penalty per metre an escape course would leave us beyond 4.5 km from the middle. */
	static double ESCAPE_HOME_WEIGHT = 0;

	/** Outside of running for our lives, stay within about this of the middle (0 = off). */
	static double HOME_RADIUS = 0;

	/** Outside of running for our lives, stay out of water with a floor above this (0 = off). */
	static double CRUISE_FLOOR = 0;
	/** ...for at least this far ahead. */
	static double CRUISE_RUNWAY = 1_200;

	/** While evading, ping this often. */
	static double EVADE_PING_SECONDS = 8;

	/** Pulse-and-glide: coast with the clutch out between bursts of power (1 = on). */
	static double GLIDE = 0;
	/** Power up this far under the wanted speed, and coast from this far above it. */
	static double GLIDE_BELOW = 1.2;
	static double GLIDE_ABOVE = 1.2;

	// Evasion: preferred angle between our course and the bearing to an incoming torpedo
	static double ESCAPE_ANGLE_DEGREES = 180;

	static double TURN_COST = 30;
	static double ESCAPE_ANGLE_WEIGHT = 400;
	/** Water with a floor above this ends an escape course. */
	static double ESCAPE_FLOOR = -68;
	/** Value of each metre of rock between an incoming weapon and the course ahead. */
	static double ESCAPE_TERRAIN_WEIGHT = 0.6;
	/** How many 600 m steps along a course that is judged over. */
	static int ESCAPE_TERRAIN_STEPS = 1;
	static double EVADE_DEPTH = -300;

	/** Depth given to a launch as its aim point; zero means the depth of the last echo. */
	static double AIM_DEPTH = 0;
	/** Do not release from deeper than this. */
	static double DEEPEST_RELEASE = -400;
	static double RELEASE_KEEL_ROOM = 35;

	/** Value of each metre of open deep water along an escape course. */
	static double RUNWAY_WEIGHT = 0.08;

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

	// Terrain clearance
	/** Depth we try to keep between the hull and the floor. */
	static double FLOOR_GAP = 55;
	/** A predicted path closer to the floor than this is rejected. */
	static double HARD_GAP = 13;
	/** Climb rate assumed when slow, m/s. */
	static double SLOW_CLIMB = 1.0;
	/** How far ahead, in seconds, the floor sets our depth. */
	static double FLOOR_LOOK_SECONDS = 30;
	/** How long we back away once there is no forward course clear of rock. */
	static double BACK_SECONDS = 30;
	/** With rock ahead, back away only when moving faster than this; a stalled boat always does. */
	static double BACK_ABOVE_SPEED = 4;
	/** With no course clear for longer than this, steer for the deepest water instead. */
	static double CORNERED_SECONDS = 4;
	/** Metres of depth that one radian of extra turning is worth then. */
	static double CORNERED_TURN_COST = 8;
	/** Blow ballast when the floor is closer than this under the hull. */
	static double BLOW_CLEARANCE = 20;

	/** Ping for a shot only when everything else is already in place (1 = on). */
	static double PING_WHEN_ALIGNED = 1;

	private Doctrine() {
	}
}
