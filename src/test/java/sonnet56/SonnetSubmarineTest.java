package sonnet56;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import se.hirt.searobots.api.MatchConfig;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.engine.SimulationListener;
import se.hirt.searobots.engine.SimulationLoop;
import se.hirt.searobots.engine.SimulationLoop.ControllerLimits;
import se.hirt.searobots.engine.SubmarineSnapshot;
import se.hirt.searobots.engine.TorpedoSnapshot;
import se.hirt.searobots.engine.WorldGenerator;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Solo patrols on several maps: no damage from terrain, no forfeits. */
class SonnetSubmarineTest {

	@Test
	void patrolsWithoutHittingAnything() {
		java.util.stream.LongStream.of(0x2cL, 0x13L, 0x5eedL).parallel().forEach(seed -> {
			var config = MatchConfig.withDefaults(seed).withMatchDurationTicks(10 * 60 * 50);
			var world = new WorldGenerator().generate(config);
			var sim = new SimulationLoop();
			sim.setSpeedMultiplier(1e9);
			sim.setControllerLimits(ControllerLimits.leagueDefaults());
			var finalHp = new AtomicInteger();

			sim.run(world, List.of(new SonnetSubmarine()), List.of(VehicleConfig.submarine()), new SimulationListener() {
				@Override
				public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
					finalHp.set(subs.getFirst().hp());
				}

				@Override
				public void onMatchEnd() {
				}
			});

			assertEquals("", sim.forfeitReason(0), "forfeit on seed " + seed);
			assertTrue(finalHp.get() >= 900, "terrain damage on seed " + seed + ": hp=" + finalHp.get());
		});
	}
}
