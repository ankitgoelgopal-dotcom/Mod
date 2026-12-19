package com.ankitgoelgopal.orbitallaser;

import net.minecraft.world.phys.Vec3;

/** The planet killer's constants and where its towers stand (strike.rs: PK_*, pk_emitter; kept in step with planetkiller.wgsl). */
public final class PlanetKiller {
	private PlanetKiller() { }

	public static final int PK_N = 7;
	public static final double PK_H = 300.0, PK_SRC_R = 1100.0, PK_TOWER_H = 420.0;
	public static final float PK_BULGE = 0.7f, PK_STRUGGLE = 1.1f, PK_THRUST = 0.8f, PK_RAISE = 2.25f;
	public static final float[] PK_CATCH = {0.45f, 0.82f};
	public static final float PK_IGN0 = 3.05f, PK_IGN1 = 5.45f, PK_SHOOT = 1.14f, PK_MERGE = 7.6f, PK_DROP = 8.4f, PK_HIT = 8.5f, PK_BURST = 9.0f, PK_CUT = 17.65f, PK_POP = 18.55f;
	public static final double PK_BLAST = 340.0, PK_BOWL = 240.0, PK_FLOOR = 145.0, PK_WALL_D = 60.0, PK_SAG = 20.0, PK_SHAFT = 40.0, PK_SHAFT_D = 123.0, PK_TERRACE = 10.0;
	public static final double PK_EDGE = PK_BOWL * 1.1, PK_LAND = PK_EDGE + 4.0;
	public static final int PK_ABOVE = 24, PK_SKY = 72;

	/** Tower i: where its foot stands and when it fires: {x, z, t}. The first beyond the target as the player faces it (wing points from the target to them), the rest alternately to its right and left, round towards the player. */
	public static double[] emitter(int i, float seedF, Vec3 point, float wing) {
		int s = (int) (long) seedF;
		double side = i % 2 == 1 ? 1.0 : -1.0;
		double a = (double) wing + Math.PI + side * ((i + 1) / 2) * 2.0 * Math.PI / PK_N + (Meteors.mh(i, s, 31) - 0.5) * 0.5;
		double r = PK_SRC_R * (0.8 + 0.4 * Meteors.mh(i, s, 32));
		float t = PK_IGN0 + (PK_IGN1 - PK_IGN0) * i / (PK_N - 1) + (float) ((Meteors.mh(i, s, 33) - 0.5) * 0.12);
		return new double[] {point.x + Math.cos(a) * r, point.z + Math.sin(a) * r, t};
	}
}
