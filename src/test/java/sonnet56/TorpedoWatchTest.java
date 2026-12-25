package sonnet56;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import se.hirt.searobots.api.SonarContact;

/** When the other boat counts as having stopped shooting. */
class TorpedoWatchTest {

	private static void hear(TorpedoWatch watch, long from, double bearing) {
		var contact = new SonarContact(bearing, 20, 0, false, -1, 0.05, Double.MAX_VALUE, Double.NaN, 0, Double.NaN,
				Double.NaN, SonarContact.Classification.TORPEDO);
		for (long tick = from; tick < from + 30; tick++) {
			watch.report(tick, contact, 60, 0);
			watch.expire(tick);
		}
	}

	@Test
	void spentOnlyAfterSeveralShotsAndALongSilence() {
		var watch = new TorpedoWatch();
		assertFalse(watch.spent(100_000, 2, 600), "never shot at");

		hear(watch, 1_000, 1.0);
		assertFalse(watch.spent(100_000, 2, 600), "one torpedo may be all they have tried so far");

		hear(watch, 2_000, 2.5);
		assertFalse(watch.spent(2_000 + 500 * 50, 2, 600), "not quiet for long enough");
		assertTrue(watch.spent(2_100 + 600 * 50, 2, 600));
	}
}
