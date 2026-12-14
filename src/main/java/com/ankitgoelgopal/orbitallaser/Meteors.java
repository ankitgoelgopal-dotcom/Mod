package com.ankitgoelgopal.orbitallaser;

/** Where, when and how big each of the storm's 72 meteors is: strike.rs's met_*, which strike.wgsl mirrors. */
public final class Meteors {
	public static final int COUNT = 72;
	public static final double SPAN = 120.0;
	/** The big one lands this long after FIRE. */
	public static final float BIG_T = 13.5f;

	private Meteors() { }

	/** The integer hash strike.wgsl uses (PCG). */
	private static int pcg(int x) {
		int s = x * 747_796_405 + (int) 2_891_336_453L;
		int w = ((s >>> ((s >>> 28) + 4)) ^ s) * 277_803_737;
		return (w >>> 22) ^ w;
	}

	private static double mh(int i, int seed, int k) {
		return Integer.toUnsignedLong(pcg(i ^ pcg(seed ^ pcg(k)))) / 4_294_967_296.0;
	}

	/** {x, z offset from the target, seconds after FIRE}: a third come down together, the fragments of one that broke up. */
	public static double[] where(int i, float shaderSeed) {
		int s = (int) shaderSeed;
		if (mh(i, s, 5) < 0.33) {
			int c = 100 + Math.min((int) (mh(i, s, 6) * 6.0), 5);
			double ca = mh(c, s, 1) * 2.0 * Math.PI;
			double cr = 24.0 + (SPAN - 30.0) * Math.sqrt(mh(c, s, 2));
			double oa = mh(i, s, 7) * 2.0 * Math.PI;
			double or = 3.0 + 11.0 * mh(i, s, 8);
			double t = 3.0 + 8.5 * mh(c, s, 3) + 1.4 * mh(i, s, 9);
			return new double[] {Math.cos(ca) * cr + Math.cos(oa) * or, Math.sin(ca) * cr + Math.sin(oa) * or, (float) t};
		}
		double a = mh(i, s, 1) * 2.0 * Math.PI;
		double r = 14.0 + (SPAN - 14.0) * Math.sqrt(mh(i, s, 2));
		return new double[] {Math.cos(a) * r, Math.sin(a) * r, (float) (2.5 + 9.5 * mh(i, s, 3))};
	}

	/** The horizontal direction the meteors come in from. */
	public static double from(float seed) {
		double v = seed * 0.0911;
		return (v - Math.floor(v)) * 2.0 * Math.PI;
	}

	/** 0 tiny, 1 medium, 2 big. */
	public static int size(int i, float seed) {
		double h = mh(i, (int) seed, 4);
		return h < 0.6 ? 0 : h < 0.87 ? 1 : 2;
	}
}
