package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.OrbitalLaser;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** Fires each ported laser in a real client and takes screenshots (run with -Dfabric.client.gametest). */
public class OrbitalLaserGameTest implements FabricClientGameTest {
	private static final float[] STORM_SHOTS = {2.0f, 7.0f, 12.0f, 16.0f, 17.6f, 18.5f, 21.0f, 28.0f, 36.0f};
	private static final float[] SHIP_SHOTS = {2.0f, 3.4f, 6.0f, 8.6f, 9.8f, 12.0f, 15.0f, 19.5f, 24.0f, 32.0f};
	private static final float[] DOWNFALL_SHOTS = {2.0f, 5.0f, 8.0f, 10.5f, 12.0f, 14.0f, 16.5f, 20.0f, 24.0f, 29.0f, 31.0f, 34.0f, 40.5f, 46.0f, 54.0f, 60.0f};
	private static final float[] PK_SHOTS = {1.0f, 3.5f, 5.5f, 7.0f, 8.3f, 9.2f, 10.5f, 14.0f, 17.8f, 19.5f, 24.0f, 30.0f};
	private static final float[] SHOTS = {2.0f, 4.3f, 5.5f, 7.5f, 11.0f, 14.3f, 16.0f};

	@Override
	public void runTest(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			world.getServer().runCommand("gamemode creative @p");
			world.getServer().runCommand("time set 3000");
			context.waitTicks(40);
			for (Laser laser : Laser.values()) {
				run(context, world, laser, 0, 0, 0, laser.key);
			}
			// the ship's choices: it comes in from the left, pulls out of a warp streak and is lit blue
			run(context, world, Laser.MOTHERSHIP, 2, 2, 3, "mothership-left-warp-blue");
			run(context, world, Laser.MOTHERSHIP, 4, 1, 1, "mothership-above-unfold-red");
			for (Laser shown : new Laser[] {Laser.PLASMA, Laser.MOTHERSHIP}) {
				context.runOnClient(client -> {
					WheelScreen.preview(shown);
					client.gui.setScreen(new WheelScreen());
				});
				context.waitTicks(10);
				context.takeScreenshot("wheel-" + shown.key);
			}
			context.runOnClient(client -> client.gui.setScreen(null));
		}
	}
	private static void run(ClientGameTestContext context, TestSingleplayerContext world, Laser laser, int approach, int arrival, int colour, String name) {
		world.getServer().runOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			ServerLevel level = p.level();
			OrbitalLaser.ship(p).approach = approach;
			OrbitalLaser.ship(p).arrival = arrival;
			OrbitalLaser.ship(p).colours[Laser.MOTHERSHIP.ordinal()] = colour;
			int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 70);
			p.teleportTo(0.5, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 0) + 1, 0.5);
			OrbitalLaser.load(p, laser);
			OrbitalLaser.fire(level, p, new Vec3(0.5, y, 70.5), new BlockPos(0, y - 1, 70));
		});
		world.getServer().runCommand("tp @p ~ ~ ~ facing 0 ~ 70");
		float last = 0;
		boolean variant = approach != 0 || arrival != 0 || colour != 0;
		float[] shots = variant ? new float[] {1.0f, 2.2f, 2.8f, 3.4f, 4.5f, 12.0f} : laser == Laser.METEOR ? STORM_SHOTS : laser == Laser.MOTHERSHIP ? SHIP_SHOTS : laser == Laser.DOWNFALL ? DOWNFALL_SHOTS : laser == Laser.PLANETKILLER ? PK_SHOTS : SHOTS;
		for (int i = 0; i < shots.length; i++) {
			context.waitTicks(Math.round((shots[i] - last) * 20));
			last = shots[i];
			context.takeScreenshot(name + "-" + i);
		}
		world.getServer().runCommand("orbital stop");
		context.waitTicks(40);
	}
}
