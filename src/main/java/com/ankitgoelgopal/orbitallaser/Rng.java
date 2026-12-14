package com.ankitgoelgopal.orbitallaser;

/** xorshift64*, ported from strike.rs so a given spot gives the same crater as the original. */
public final class Rng {
	private long s;

	public Rng(long seed) {
		s = (seed * 0x9E3779B97F4A7C15L) | 1L;
	}

	public double next() {
		long x = s;
		x ^= x >>> 12;
		x ^= x << 25;
		x ^= x >>> 27;
		s = x;
		return ((x * 0x2545F4914F6CDD1DL) >>> 11) / (double) (1L << 53);
	}

	public double uniform(double a, double b) {
		return a + (b - a) * next();
	}

	/** An integer from a to b, both included. */
	public int integer(int a, int b) {
		return a + (int) Math.floor(next() * (b - a + 1));
	}

	@SafeVarargs
	public final <T> T pick(T... items) {
		return items[Math.min((int) (next() * items.length), items.length - 1)];
	}
}
