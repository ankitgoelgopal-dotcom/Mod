package com.ankitgoelgopal.orbitallaser;

import net.minecraft.world.phys.Vec3;

/** The Downfall's geometry (strike.rs: DfGeo and its constants, kept in step with downfall.wgsl): where the ship is at every moment. */
public final class Downfall {
	private Downfall() { }

	public static final double MS_EM_X = 70.0, DF_XP = -480.0;
	public static final float DF_CUT = 6.8f, DF_TURN0 = 7.2f, DF_TURN1 = 13.2f, DF_FIRE0 = 8.4f, DF_FIRE1 = 10.8f, DF_PERIOD = 0.75f, DF_SPLIT = 11.0f;
	public static final double DF_MV = 260.0, DF_LS = 1150.0, DF_ELEV = 0.3;
	public static final float DF_ROCK = 15.4f, DF_FALL0 = 17.0f, DF_FALL1 = 30.0f, DF_SLIDE = 2.6f, DF_OPEN = 40.0f, DF_LIFE = 15.0f, DF_SETTLE = 5.5f;
	public static final double DF_BOW = 0.65, DF_SINK0 = 28.0, DF_EMBED = 72.0;
	public static final double DF_THC = 0.19, DF_THS = 0.05, DF_THR = 0.03, DF_PHC = 0.12, DF_PHR = 0.035;
	public static final double DF_HOLE_H = 40.0, DF_NEAR = 360.0, DF_MIN = 40.0, DF_BETA = 0.111, DF_G = 16.0;
	public static final int DF_CHUNKS = 10, DF_SHED = 48, DF_SHED_PER = 6;
	public static final float DF_SHED_T0 = 15.9f, DF_SHED_DT = 1.6f;
	public static final float DF_REST = DF_FALL1 + DF_SLIDE + DF_SETTLE;
	public static final double DF_KEEL_W = 70.0, DF_SKID_W = 60.0, DF_REAL_A = 170.0, DF_BERM_STRETCH = 30.0, DF_BERM_END = 990.0, DF_SLOPE = 1.1;
	public static final double DF_CRUSH_STRETCH = 60.0, DF_CRATER_R = 115.0;
	public static final int DFD_N = 96, DF_SLOT = 32, DF_CRATER_D = 56;
	public static final String[] DF_BERM_BODY = {"dirt", "coarse_dirt", "stone", "gravel", "dirt"};
	private static final int SINK_N = 184;

	static double keelHw(double a) {
		return a < 50.0 ? 170.0 : DF_KEEL_W;
	}

	/** The ground heaped up beside the hull, e blocks out from its edge, x along it from its middle. */
	public static double bermH(double x, double e) {
		if (e < 0.0) {
			return 0.0;
		}
		return (14.0 * Math.exp(-Math.pow((e - 14.0) / 13.0, 2)) + 5.0 * Math.exp(-Math.pow((e - 52.0) / 6.0, 2))) * (1.0 - 0.35 * (x + 560.0) / 1120.0);
	}

	public static int skidDepth(double u) {
		return (int) Math.floor(12.5 + 8.0 * u + 2.5 * Math.sin(u * 19.0 + 1.0) + 1.5 * Math.sin(u * 41.0));
	}

	/** The deepest layer a gouge hw wide and depth deep has dug b across from its middle: -1 for none. */
	public static int stepDepth(double hw, int depth, double b) {
		double m = (hw - Math.abs(b)) / DF_SLOPE;
		if ((double) depth <= m) {
			return depth;
		}
		if (m < 2.0) {
			return -1;
		}
		return 3 * (int) Math.floor((m - 2.0) / 3.0) + 2;
	}

	private static double sm(double x) {
		x = Math.min(Math.max(x, 0.0), 1.0);
		return x * x * (3.0 - 2.0 * x);
	}

	/** The slot the buried keel lies in, a along from the stern's pivot: {half-width, depth}. */
	public static double[] slot(double a) {
		double wide = sm((62.0 - a) / 32.0);
		double wander = 0.94 + 0.04 * Math.sin(a * 0.11 + 1.3) + 0.02 * Math.sin(a * 0.29);
		double end = Math.pow(Math.min(Math.max((DF_REAL_A - a) / 55.0, 0.0), 1.0), 0.8) * sm((a + 80.0) / 55.0);
		double hw = Math.min((70.0 + 60.0 * wide) * wander * (0.5 + 0.5 * end), keelHw(a));
		return new double[] {hw, Math.floor(DF_SLOT * end + 0.5)};
	}

	/** When the stern, ploughing along the ground, is u of the way from where it struck to where it rests. */
	public static float skidT(double u) {
		return DF_FALL1 + DF_SLIDE * (float) (1.0 - Math.sqrt(1.0 - Math.min(Math.max(u, 0.0), 1.0)));
	}

	/** A smooth noise over the land (0 to 1), scale blocks across. */
	public static double vnoise(double x, double z, double scale, int seed) {
		double fx = x / scale, fz = z / scale;
		double ix = Math.floor(fx), iz = Math.floor(fz);
		double tx = fx - ix, tz = fz - iz;
		double sx = tx * tx * (3.0 - 2.0 * tx), sz = tz * tz * (3.0 - 2.0 * tz);
		double a = vh(ix, iz, seed), b = vh(ix + 1, iz, seed), c = vh(ix, iz + 1, seed), d = vh(ix + 1, iz + 1, seed);
		return a + (b - a) * sx + (c - a) * sz + (a - b - c + d) * sx * sz;
	}

	private static double vh(double ix, double iz, int seed) {
		return mh(((int) ix) * 73_856_093 ^ ((int) iz) * 19_349_663, seed, 77);
	}

	/** A block the black hole tears up. */
	public record Torn(int x, int z, float t, boolean wreck, boolean big) { }

	/** The rectangles of chunks a downfall changes that may be out past what the game keeps loaded, as forceload areas {x0, z0, x1, z1}. */
	public static java.util.List<int[]> forceload(Geo g, Vec3 me) {
		java.util.TreeSet<long[]> set = new java.util.TreeSet<>((p, q) -> p[0] != q[0] ? Long.compare(p[0], q[0]) : Long.compare(p[1], q[1]));
		double hw = 282.0 + 64.0;
		double ca = (DF_REAL_A - 80.0) / 2.0, cb = (DF_REAL_A + 80.0) / 2.0;
		double midX = g.ps[0] + g.hf[0] * ca, midZ = g.ps[1] + g.hf[1] * ca;
		double reach = Math.hypot(cb, hw);
		for (int cz = (int) Math.floor((midZ - reach) / 16.0); cz <= (int) Math.floor((midZ + reach) / 16.0); cz++) {
			for (int cx = (int) Math.floor((midX - reach) / 16.0); cx <= (int) Math.floor((midX + reach) / 16.0); cx++) {
				double mx = cx * 16.0 + 8.0 - midX, mz = cz * 16.0 + 8.0 - midZ;
				double a = mx * g.hf[0] + mz * g.hf[1], b = mz * g.hf[0] - mx * g.hf[1];
				if (Math.abs(a) <= cb + 12.0 && Math.abs(b) <= hw + 12.0 && Math.hypot(mx + midX - me.x, mz + midZ - me.z) > 150.0) {
					set.add(new long[] {cz, cx});
				}
			}
		}
		java.util.function.Consumer<double[]> add = q -> {
			double x = q[0], z = q[1], r = q[2];
			for (int cz = (int) Math.floor((z - r) / 16.0); cz <= (int) Math.floor((z + r) / 16.0); cz++) {
				for (int cx = (int) Math.floor((x - r) / 16.0); cx <= (int) Math.floor((x + r) / 16.0); cx++) {
					double mx = cx * 16.0 + 8.0, mz = cz * 16.0 + 8.0;
					if (Math.hypot(mx - x, mz - z) <= r + 12.0 && Math.hypot(mx - me.x, mz - me.z) > 150.0) {
						set.add(new long[] {cz, cx});
					}
				}
			}
		};
		add.accept(new double[] {g.ps[0], g.ps[1], 150.0});
		add.accept(new double[] {g.c0[0], g.c0[1], 55.0});
		for (int i = 0; i < DF_SHED; i++) {
			double[] sl = g.shedLand(i);
			if (sl[3] == 1 && Math.hypot(sl[0] - me.x, sl[1] - me.z) > 80.0 && Math.hypot(sl[0] - g.ps[0], sl[1] - g.ps[1]) < 700.0) {
				add.accept(new double[] {sl[0], sl[1], 6.0});
			}
		}
		for (int i = 0; i < DF_CHUNKS; i++) {
			double[] cl = g.chunkLand(i);
			if (cl != null) {
				add.accept(new double[] {cl[0], cl[1], 12.0});
			}
		}
		java.util.List<int[]> out = new java.util.ArrayList<>();
		for (long[] e : set) {
			int cz = (int) e[0], cx = (int) e[1];
			int[] last = out.isEmpty() ? null : out.get(out.size() - 1);
			if (last != null && last[1] == cz * 16 && last[2] == cx * 16 - 1) {
				last[2] = cx * 16 + 15;
			} else {
				out.add(new int[] {cx * 16, cz * 16, cx * 16 + 15, cz * 16 + 15});
			}
		}
		return out;
	}

	public static final double[][] DF_HITS = {{-440, 150, 40}, {-300, 150, -110}, {-520, 150, -150}, {-200, 150, 120}, {-545, 150, 60}, {-360, 150, 190}};

	/** How far downrange of the target the stern comes to rest (frame.mod_params[3].z). */
	public static float reach(Vec3 point, Vec3 me) {
		double d = Math.sqrt((me.x - point.x) * (me.x - point.x) + (me.z - point.z) * (me.z - point.z));
		return (float) Math.max(DF_NEAR - d, DF_MIN);
	}

	private static double mh(int i, int seed, int k) {
		return Meteors.mh(i, seed, k);
	}

	static double[] drop(double r) {
		double[] a = j(r / 0.7), b = j((r - 3.2) / 0.6);
		double c = Math.min(Math.max((r - 0.7) / 2.5, 0.0), 1.0);
		double dc = c > 0.0 && c < 1.0 ? 1.0 : 0.0;
		double f = Math.max(r - 4.0, 0.0) / 9.0;
		return new double[] {
			0.07 * a[0] + 0.05 * b[0] - 0.012 * Math.sin(Math.PI * c) + 0.88 * f * f,
			0.07 * a[1] / 0.7 + 0.05 * b[1] / 0.6 - 0.012 * Math.PI / 2.5 * Math.cos(Math.PI * c) * dc + 0.88 * 2.0 * f / 9.0};
	}

	private static double[] j(double x) {
		x = Math.min(Math.max(x, 0.0), 1.0);
		return new double[] {x * x * (3.0 - 2.0 * x), 6.0 * x * (1.0 - x)};
	}

	private static double js(double x) {
		return j(x)[0];
	}

	static double[] lurch(double r) {
		double free = js((r - 4.0) / 9.0);
		double wal = (1.0 - js((r - 9.0) / 4.0)) * js(r);
		return new double[] {
			0.35 * js(r / 0.8) + 0.25 * js((r - 3.2) / 0.7) + 0.4 * free + 0.16 * Math.sin(r * 1.9) * wal,
			0.3 * js((r - 0.2) / 0.8) + 0.3 * js((r - 3.3) / 0.7) + 0.4 * free + 0.17 * Math.sin(r * 2.3 + 1.0) * wal};
	}

	static double smooth(float a, float b, float t) {
		double s = Math.min(Math.max((double) ((t - a) / (b - a)), 0.0), 1.0);
		return s * s * (3.0 - 2.0 * s);
	}

	/** The hull's half-width at x along it. */
	public static double msHalfW(double x) {
		double sponson = 32.0 * ((Math.abs(x + 150.0) <= 70.0 ? 1 : 0) + (Math.abs(x - 130.0) <= 70.0 ? 1 : 0));
		return Math.min(250.0 + sponson, 250.0 - 180.0 * (x - 340.0) / 220.0);
	}

	/** The ship at a moment: its pivot and its axes in the world (along towards the bow, up out of its roof, across). */
	public record Pose(double[] s, double[] a, double[] u, double[] d) {
		/** A point of the hull (x along from its middle, y up from its belly, z across) in the world. */
		public double[] world(double[] l) {
			double x = l[0] - DF_XP;
			double[] out = new double[3];
			for (int k = 0; k < 3; k++) {
				out[k] = s[k] + a[k] * x + u[k] * l[1] + d[k] * l[2];
			}
			return out;
		}

		public double[] world(double x, double y, double z) {
			return world(new double[] {x, y, z});
		}
	}

	static double[] rot2(double[] v, double a) {
		return new double[] {v[0] * Math.cos(a) - v[1] * Math.sin(a), v[0] * Math.sin(a) + v[1] * Math.cos(a)};
	}

	public record Shed(double[] p, double[] v, float te, int cls, double size) { }

	/** Where everything of a downfall is, worked out from the strike. */
	public static final class Geo {
		public final double[] ax, h0, hf, c, ps, c0, s1, side;
		public final int mode;
		public final double y0, by, roll, mz;
		public final int seed;
		private final double[][] sink = new double[SINK_N][];
		private final double[] rest;

		public Geo(Vec3 point, int by, float wing, int mode, float reach, float seedF) {
			ax = new double[] {-Math.cos((double) wing), -Math.sin((double) wing)};
			double[] right = {-ax[1], ax[0]};
			this.mode = mode;
			h0 = switch (mode) {
				case 1 -> ax;
				case 2 -> right;
				case 3 -> new double[] {-right[0], -right[1]};
				default -> new double[] {-ax[0], -ax[1]};
			};
			hf = mode == 0 || mode >= 4 ? right : h0;
			c = new double[] {point.x - h0[0] * MS_EM_X, point.z - h0[1] * MS_EM_X};
			s1 = new double[] {c[0] + hf[0] * DF_XP, c[1] + hf[1] * DF_XP};
			double r = reach;
			ps = new double[] {point.x + ax[0] * r, point.z + ax[1] * r};
			c0 = new double[] {ps[0] - (ps[0] - s1[0]) * DF_BETA, ps[1] - (ps[1] - s1[1]) * DF_BETA};
			seed = (int) (long) seedF;
			side = mode == 1 ? new double[] {right[0] * sg(1), right[1] * sg(1)} : new double[] {-hf[0], -hf[1]};
			double far = -hf[1] * ax[0] + hf[0] * ax[1];
			roll = Math.abs(far) > 0.3 ? Math.signum(far) : sg(2);
			mz = sg(3);
			y0 = point.y + Strike.MS_H;
			this.by = by;
			Pose rp = pose(DF_REST);
			rest = new double[] {rp.s()[1] - rp.a()[1] * DF_XP, rp.a()[1]};
			float t = DF_FALL1 - 1.0f;
			int k = 0;
			while (t < DF_REST && k < SINK_N) {
				Pose sp = pose(Math.min(t, DF_REST));
				sink[k] = new double[] {sp.s()[1] - sp.a()[1] * DF_XP, sp.a()[1]};
				t += 0.05f;
				k++;
			}
		}

		private double sg(int k) {
			return mh(7, seed, k) < 0.5 ? 1.0 : -1.0;
		}

		double[] heading(float t) {
			return mode == 0 || mode >= 4 ? rot2(h0, -0.5 * Math.PI * smooth(DF_TURN0, DF_TURN1, t)) : h0;
		}

		/** The ship at t (from when it has stopped): hanging there, rocked by the hits, falling stern first and drifting downrange, ploughing on, and at rest. */
		public Pose pose(float t) {
			double[] h = heading(t);
			double sx = c[0] + h[0] * DF_XP, sz = c[1] + h[1] * DF_XP;
			double y = y0, th = 0.0, ph = 0.0;
			if (t > DF_ROCK) {
				double r = t - DF_ROCK;
				ph = 0.07 * Math.exp(-r * 1.1) * Math.sin(r * 4.5);
				th = 0.025 * Math.exp(-r * 1.3) * Math.sin(r * 5.2);
			}
			double yc = by + 6.0, yr = by - DF_EMBED;
			if (t >= DF_FALL0 && t < DF_FALL1) {
				double u = (double) ((t - DF_FALL0) / (DF_FALL1 - DF_FALL0));
				double r = t - DF_FALL0;
				double k = Math.pow(u, 1.25);
				sx = s1[0] + (c0[0] - s1[0]) * k;
				sz = s1[1] + (c0[1] - s1[1]) * k;
				y = y0 - (y0 - yc) * drop(r)[0];
				double[] pr = lurch(r);
				th = DF_THC * pr[0];
				ph += DF_PHC * pr[1] * roll;
			} else if (t >= DF_FALL1) {
				double tau = Math.min((double) ((t - DF_FALL1) / DF_SLIDE), 1.0);
				double e = 1.0 - (1.0 - tau) * (1.0 - tau);
				double sig = Math.min(Math.max((double) ((t - DF_FALL1 - DF_SLIDE) / DF_SETTLE), 0.0), 1.0);
				double f = 1.0 - Math.pow(1.0 - sig, 3);
				double ys = by - DF_SINK0;
				sx = c0[0] + (ps[0] - c0[0]) * e;
				sz = c0[1] + (ps[1] - c0[1]) * e;
				y = yc + (ys - yc) * e + (yr - ys) * f;
				double b0 = t - DF_FALL1;
				double tp = Math.min(b0 / DF_BOW, 1.0);
				th = DF_THS + (DF_THC - DF_THS) * (1.0 - tp * tp) + (DF_THR - DF_THS) * f;
				ph += (DF_PHR + (DF_PHC - DF_PHR) * (1.0 - tp) * (1.0 - tp)) * roll;
				double bs = b0 - DF_BOW;
				if (bs > 0.0) {
					th += 0.03 * Math.exp(-bs * 2.8) * Math.sin(bs * 7.5);
					ph += 0.02 * Math.exp(-bs * 3.0) * Math.sin(bs * 8.0) * roll;
				}
				y += 1.5 * Math.exp(-b0 * 1.8) * Math.sin(b0 * 29.0);
				th += 0.004 * Math.exp(-b0 * 1.8) * Math.sin(b0 * 23.0);
				double b = t - DF_FALL1 - DF_SLIDE;
				if (b > 0.0) {
					th += 0.012 * Math.exp(-b * 2.5) * Math.sin(b * 7.0);
				}
			}
			double[] a3 = {h[0], 0.0, h[1]}, s3 = {-h[1], 0.0, h[0]};
			double ct = Math.cos(th), st = Math.sin(th), cp = Math.cos(ph), sp = Math.sin(ph);
			double[] a = {a3[0] * ct, st, a3[2] * ct};
			double[] u1 = {-a3[0] * st, ct, -a3[2] * st};
			double[] u = new double[3], d = new double[3];
			for (int k = 0; k < 3; k++) {
				u[k] = u1[k] * cp + s3[k] * sp;
				d[k] = s3[k] * cp - u1[k] * sp;
			}
			return new Pose(new double[] {sx, y, sz}, a, u, d);
		}

		/** How fast its pivot is moving at t (falling): its spin left out. */
		public double[] vel(float t) {
			if (!(t >= DF_FALL0 && t < DF_FALL1)) {
				return new double[3];
			}
			double tf = DF_FALL1 - DF_FALL0;
			double u = Math.max((double) ((t - DF_FALL0) / (DF_FALL1 - DF_FALL0)), 1e-6);
			double k = 1.25 * Math.pow(u, 0.25) / tf;
			return new double[] {(c0[0] - s1[0]) * k, -(y0 - by - 6.0) * drop(t - DF_FALL0)[1], (c0[1] - s1[1]) * k};
		}

		/** Piece i it sheds. */
		public Shed shed(int i) {
			int s = seed, k = i;
			float te = DF_SHED_T0 + DF_SHED_DT * (i / DF_SHED_PER);
			double x = -560.0 + 1120.0 * Math.pow(mh(k, s, 41), 1.7);
			double hw = msHalfW(x);
			double sd = mh(k, s, 43) < 0.5 ? -1.0 : 1.0;
			double[] l, n;
			if (mh(k, s, 42) < 0.5) {
				l = new double[] {x, 0.0, (mh(k, s, 43) - 0.5) * 2.0 * (hw - 10.0)};
				n = new double[] {0.0, -1.0, 0.0};
			} else if (mh(k, s, 42) < 0.8) {
				l = new double[] {x, 20.0 + 120.0 * mh(k, s, 44), sd * (hw - 1.0)};
				n = new double[] {0.0, 0.0, sd};
			} else {
				l = new double[] {x, 150.0, sd * (hw - 5.0)};
				n = new double[] {0.0, 0.6, sd * 0.8};
			}
			Pose p = pose(te);
			double[] nw = new double[3];
			for (int c2 = 0; c2 < 3; c2++) {
				nw[c2] = p.a()[c2] * n[0] + p.u()[c2] * n[1] + p.d()[c2] * n[2];
			}
			double[] vh = vel(te);
			double kick = 6.0 + 14.0 * mh(k, s, 45);
			double[] v = {vh[0] + nw[0] * kick, vh[1] + nw[1] * kick + 4.0 * mh(k, s, 44), vh[2] + nw[2] * kick};
			return new Shed(p.world(l), v, te, Math.min((int) (mh(k, s, 46) * 4.0), 3), 0.6 + mh(k, s, 47));
		}

		/** Where a shed piece comes down on the ground, when, and whether it is big enough to leave a crater: {x, z, t, big}. */
		public double[] shedLand(int i) {
			Shed sh = shed(i);
			double tau = (sh.v()[1] + Math.sqrt(sh.v()[1] * sh.v()[1] + 2.0 * DF_G * Math.max(sh.p()[1] - by, 0.0))) / DF_G;
			return new double[] {sh.p()[0] + sh.v()[0] * tau, sh.p()[2] + sh.v()[2] * tau, sh.te() + tau,
				sh.cls() == 2 || (sh.cls() == 0 && sh.size() > 1.1) ? 1 : 0};
		}

		/** The meteor: the point on the roof it comes down on, where it breaks up, and the way it is going. */
		public double[][] meteor() {
			double a = side[0] - ax[0] * 0.2, b = side[1] - ax[1] * 0.2;
			double l = Math.sqrt(a * a + b * b);
			double[] v = {a / l * Math.cos(DF_ELEV), -Math.sin(DF_ELEV), b / l * Math.cos(DF_ELEV)};
			double[] aim = pose(DF_TURN1).world(-380.0, 150.0, 0.0);
			return new double[][] {aim, {aim[0] - v[0] * DF_LS, aim[1] - v[1] * DF_LS, aim[2] - v[2] * DF_LS}, v};
		}

		/** Where piece j of it strikes the hull, and when: {x, y, z, t}. */
		public double[] hit(int j) {
			double[] h = DF_HITS[j];
			double[] pt = pose(DF_TURN1).world(h[0], h[1], h[2] * mz);
			double[] b = meteor()[1];
			double d = Math.sqrt((pt[0] - b[0]) * (pt[0] - b[0]) + (pt[1] - b[1]) * (pt[1] - b[1]) + (pt[2] - b[2]) * (pt[2] - b[2]));
			return new double[] {pt[0], pt[1], pt[2], DF_SPLIT + (float) (d / DF_MV)};
		}

		/** How far the belly at x along the hull has sunk into the ground at t, and how far it will have once it is at rest. */
		double[] sunk(double x, float t) {
			double now = pose(Math.min(t, DF_REST)).world(x, 0.0, 0.0)[1];
			double rst = pose(DF_REST).world(x, 0.0, 0.0)[1];
			return new double[] {by - now, by - rst};
		}

		/** When the belly at x along the hull has gone share of the way down to where it comes to rest. */
		public float sunkBy(double x, double share) {
			double restDepth = by - (rest[0] + rest[1] * x);
			float t = DF_FALL1 - 1.0f;
			int k = 0;
			while (t < DF_REST) {
				double now = k < SINK_N && sink[k] != null ? by - (sink[k][0] + sink[k][1] * x) : sunk(x, t)[0];
				if (now >= 0.0 && now >= share * restDepth) {
					return t;
				}
				t += 0.05f;
				k++;
			}
			return DF_REST;
		}

		/** Block i the black hole tears up. */
		public Torn torn(int i) {
			int s = seed, k = i;
			double a = mh(k, s, 21) * 2.0 * Math.PI;
			double r = 46.0 + 36.0 * mh(k, s, 22);
			float t = 0.5f + 7.0f * i / DFD_N + 0.3f * (float) mh(k, s, 23);
			return new Torn((int) Math.floor(ps[0] + Math.cos(a) * r), (int) Math.floor(ps[1] + Math.sin(a) * r), t, mh(k, s, 24) < 0.4, mh(k, s, 25) > 0.7);
		}

		/** The top block of the ground at column (x, z) near where the stern rests, once it has been levelled and the gouges cut. */
		public int ground(int x, int z) {
			double px = x + 0.5, pz = z + 0.5;
			int by0 = (int) by;
			int top = by0;
			double a = (px - ps[0]) * hf[0] + (pz - ps[1]) * hf[1], b = (pz - ps[1]) * hf[0] - (px - ps[0]) * hf[1];
			if (a >= -80.0 && a < DF_REAL_A) {
				double[] sl = slot(a);
				int j = stepDepth(sl[0], (int) sl[1], b);
				if (j >= 0) {
					top = Math.min(top, by0 - j - 1);
				}
			}
			double skid = Math.hypot(ps[0] - c0[0], ps[1] - c0[1]);
			if (skid > 2.0) {
				double dx = (ps[0] - c0[0]) / skid, dz = (ps[1] - c0[1]) / skid;
				double a2 = (px - c0[0]) * dx + (pz - c0[1]) * dz, b2 = (pz - c0[1]) * dx - (px - c0[0]) * dz;
				if (a2 >= 0.0 && a2 < skid) {
					int j = stepDepth(DF_SKID_W, skidDepth(a2 / skid), b2);
					if (j >= 0) {
						top = Math.min(top, by0 - j - 1);
					}
				}
			}
			return top;
		}

		/** Chunk i blown off the roof's edge: {x, y, z, vx, vy, vz, t}, or null if it would be thrown back at the player. */
		public double[] chunk(int i) {
			double sd = i < DF_CHUNKS / 2 ? 1.0 : -1.0;
			double x = -500.0 + 80.0 * (i % (DF_CHUNKS / 2));
			float tb = DF_ROCK + 0.2f + 1.8f * (float) mh(i, seed, 31);
			Pose p = pose(tb);
			double nx = p.d()[0] * sd, nz = p.d()[2] * sd;
			double nl = Math.max(Math.sqrt(nx * nx + nz * nz), 1e-6);
			nx /= nl;
			nz /= nl;
			if (nx * ax[0] + nz * ax[1] < -0.25) {
				return null;
			}
			double vh = 22.0 + 14.0 * mh(i, seed, 32);
			double vy = 8.0 + 10.0 * mh(i, seed, 33);
			double[] w = p.world(x, 150.0, sd * (msHalfW(x) - 2.0));
			return new double[] {w[0], w[1], w[2], nx * vh, vy, nz * vh, tb};
		}

		/** Where a chunk comes down: {x, z, t}, or null. */
		public double[] chunkLand(int i) {
			double[] c2 = chunk(i);
			if (c2 == null) {
				return null;
			}
			double tau = (c2[4] + Math.sqrt(c2[4] * c2[4] + 2.0 * DF_G * (c2[1] - by))) / DF_G;
			return new double[] {c2[0] + c2[3] * tau, c2[2] + c2[5] * tau, c2[6] + tau};
		}
	}
}
