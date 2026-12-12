package com.ankitgoelgopal.orbitallaser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** Server side of a strike: a port of strike.rs's plan() and its per-laser aftermaths. */
public final class Strike {
	public static final float FIRE = 4.0f;
	public static final float LENGTH = 26.0f;
	public static final double RANGE = 200.0;
	private static final int KILL_RADIUS = 40;
	/** lib.rs BLOCK_BUDGET: blocks changed per tick. */
	private static final int CHANGE_BUDGET = 20_000;
	private static final int VISIT_BUDGET = 250_000;
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

	private static final String[] NATURAL = {"#base_stone_overworld", "#dirt", "#sand", "gravel", "clay", "#terracotta",
		"blackstone", "smooth_basalt", "smooth_quartz", "calcite", "#coal_ores", "#iron_ores", "#copper_ores"};

	private record Event(float t, long order, Runnable run) implements Comparable<Event> {
		@Override
		public int compareTo(Event o) {
			int c = Float.compare(t, o.t);
			return c != 0 ? c : Long.compare(order, o.order);
		}
	}

	/** A box of blocks being changed, resumable across ticks. With surface set, y is relative to the ground. */
	private static final class Fill {
		final int x0, y0, z0, x1, y1, z1;
		final BlockState state;
		final Predicate<BlockState> only;
		final boolean surface;
		int x, y, z, base;
		boolean started;

		Fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState state, Predicate<BlockState> only, boolean surface) {
			this.x0 = x0;
			this.y0 = y0;
			this.z0 = z0;
			this.x1 = x1;
			this.y1 = y1;
			this.z1 = z1;
			this.state = state;
			this.only = only;
			this.surface = surface;
		}
	}

	private final ServerLevel level;
	private final Vec3 point;
	private final BlockPos hit;
	private final PriorityQueue<Event> events = new PriorityQueue<>();
	private final ArrayDeque<Fill> fills = new ArrayDeque<>();
	private final ArrayDeque<Fill> spare = new ArrayDeque<>();
	private final Laser laser;
	/** The number the shader draws its random rocks from; the debris it tears up is planned from the same one. */
	private final int seed;
	private long order;
	private int ticks;

	public Strike(ServerLevel level, Vec3 point, BlockPos hit, Laser laser, int seed) {
		this.laser = laser;
		this.seed = seed;
		this.level = level;
		this.point = point;
		this.hit = hit.immutable();
		plan();
	}

	public ServerLevel level() {
		return level;
	}

	public boolean timelineDone() {
		return ticks / 20.0f >= LENGTH;
	}

	public boolean finished() {
		return timelineDone() && events.isEmpty() && fills.isEmpty() && spare.isEmpty();
	}

	public void tick() {
		float clock = ticks++ / 20.0f;
		while (!events.isEmpty() && events.peek().t <= clock + 1.0e-4f) {
			events.poll().run.run();
		}
		drain();
	}

	private void at(float t, Runnable r) {
		events.add(new Event(t, order++, r));
	}

	// ---- world changes ----

	private void drain() {
		int[] budget = {CHANGE_BUDGET, VISIT_BUDGET};
		while (budget[0] > 0 && budget[1] > 0 && !(fills.isEmpty() && spare.isEmpty())) {
			ArrayDeque<Fill> q = fills.isEmpty() ? spare : fills;
			if (step(q.peek(), budget)) {
				q.poll();
			}
		}
	}

	private boolean step(Fill f, int[] budget) {
		if (!f.started) {
			f.started = true;
			f.base = f.surface ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, f.x0 + (f.x1 - f.x0) / 2, f.z0 + (f.z1 - f.z0) / 2) : 0;
			f.x = f.x0;
			f.y = f.y0;
			f.z = f.z0;
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		while (f.y <= f.y1) {
			if (budget[0] <= 0 || budget[1] <= 0) {
				return false;
			}
			budget[1]--;
			pos.set(f.x, f.base + f.y, f.z);
			if (pos.getY() >= level.getMinY() && pos.getY() <= level.getMaxY()) {
				BlockState old = level.getBlockState(pos);
				if (old != f.state && (f.only == null || f.only.test(old))) {
					level.setBlock(pos, f.state, FLAGS);
					budget[0]--;
				}
			}
			if (++f.x > f.x1) {
				f.x = f.x0;
				if (++f.z > f.z1) {
					f.z = f.z0;
					f.y++;
				}
			}
		}
		return true;
	}

	private static BlockState block(String name) {
		return BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace(name)).defaultBlockState();
	}

	private static Predicate<BlockState> matching(String name) {
		if (name == null) {
			return null;
		}
		if (name.equals("keep")) {
			return BlockState::isAir;
		}
		if (name.startsWith("#")) {
			TagKey<Block> tag = TagKey.create(Registries.BLOCK, Identifier.withDefaultNamespace(name.substring(1)));
			return s -> s.is(tag);
		}
		Block b = block(name).getBlock();
		return s -> s.is(b);
	}

	private void fill(float t, int x0, int y0, int z0, int x1, int y1, int z1, String state, String only) {
		at(t, () -> fills.add(new Fill(x0, y0, z0, x1, y1, z1, block(state), matching(only), false)));
	}

	private void surfaceFill(float t, int x, int z, int r, int dy, String state, String only) {
		at(t, () -> fills.add(new Fill(x - r, dy, z - r, x + r, dy, z + r, block(state), matching(only), true)));
	}

	// ---- shapes ----

	private static int round(double v) {
		return (int) (Math.signum(v) * Math.floor(Math.abs(v) + 0.5));
	}

	/** A rough circle as rectangles {x0, z0, x1, z1}. */
	private List<int[]> rects(Rng rng, int r, double rough) {
		int n = 2 * r + 1;
		int groups = Math.min(n, 3 + round(r * 0.6));
		List<int[]> out = new ArrayList<>();
		for (int g = 0; g < groups; g++) {
			int a = g * n / groups, b = (g + 1) * n / groups;
			if (a == b) {
				continue;
			}
			double sum = 0;
			for (int i = a; i < b; i++) {
				int dz = i - r;
				sum += Math.sqrt(Math.max(r * r - dz * dz, 0));
			}
			int hw = (int) (sum / (b - a) * (1.0 + rng.uniform(-rough, rough)) + 0.5);
			out.add(new int[] {hit.getX() - hw, hit.getZ() - r + a, hit.getX() + hw, hit.getZ() - r + b - 1});
		}
		return out;
	}

	private void disc(Rng rng, float t, int r, int yLo, int yHi, String state, double rough, String only) {
		for (int[] q : rects(rng, r, rough)) {
			fill(t, q[0], yLo, q[1], q[2], yHi, q[3], state, only);
		}
	}

	/** Fuse the surrounding ground into the lining, then dig the disc out. */
	private void dig(Rng rng, int r, int yLo, int yHi, float t, double rough, int grow) {
		List<int[]> rs = rects(rng, r, rough);
		for (String tag : NATURAL) {
			for (int[] q : rs) {
				fill(t - 0.05f, q[0] - grow, yLo - 1, q[1] - grow, q[2] + grow, yHi, q[3] + grow, laser.lining[0], tag);
			}
		}
		for (int[] q : rs) {
			fill(t, q[0], yLo, q[1], q[2], yHi, q[3], "air", null);
		}
	}

	private void mottle(Rng rng, int r, int yLo, int yHi, float t, int n) {
		for (int i = 0; i < n; i++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			int x = hit.getX() + round(Math.cos(a) * (r + 1));
			int z = hit.getZ() + round(Math.sin(a) * (r + 1));
			int s = rng.pick(1, 1, 2);
			float total = 0;
			for (int k = 1; k < laser.lining.length; k++) {
				total += laser.share[k];
			}
			float left = (float) rng.next() * total;
			String blk = laser.lining[laser.lining.length - 1];
			for (int k = 1; k < laser.lining.length; k++) {
				if (left < laser.share[k]) {
					blk = laser.lining[k];
					break;
				}
				left -= laser.share[k];
			}
			fill(t + 0.05f, x - s, yLo - 1, z - s, x + s, yHi, z + s, blk, laser.lining[0]);
		}
	}

	// ---- the plan ----

	private static Rng stage(Rng main) {
		return new Rng((long) (main.next() * 9.0e15));
	}

	private void plan() {
		int bx = hit.getX(), by = hit.getY(), bz = hit.getZ();
		float t = FIRE;
		Rng main = new Rng((bx * 73_856_093L) ^ (bz * 19_349_663L) ^ by);
		// Everything round the impact shattering, then debris raining back down.
		for (int k = 0; k < 14; k++) {
			String name = main.pick("block.stone.break", "block.gravel.break", "block.grass.break", "block.wood.break");
			float pitch = (float) main.uniform(0.5, 0.9);
			groundSound(t + 0.05f + k * 0.07f, name, 10, pitch);
		}
		for (int k = 0; k < 10; k++) {
			float dt = (float) main.uniform(0.0, 2.5);
			String name = main.pick("block.stone.break", "block.gravel.break");
			float pitch = (float) main.uniform(0.6, 1.1);
			groundSound(t + 1.0f + dt, name, 6, pitch);
		}
		Rng blastRng = stage(main), scorch = stage(main), bowl = stage(main), shaft = stage(main), after = stage(main);

		int blast = laser == Laser.BLACKHOLE ? 52 : 44;
		int sky = level.dimension() == Level.OVERWORLD ? 319 : level.dimension() == Level.NETHER ? 122 : 255;
		int floor = level.dimension() == Level.OVERWORLD ? -59 : level.dimension() == Level.NETHER ? 5 : 1;

		// 1. everything standing above the ground is vaporised
		disc(blastRng, t + 0.15f, blast, by + 1, Math.min(by + 60, sky), "air", 0.12, null);
		for (int y = by + 61; y <= sky; y += 20) {
			int lo = y, top = Math.min(y + 19, sky);
			List<int[]> rs = rects(blastRng, blast, 0.12);
			at(t + 0.15f, () -> rs.forEach(q -> spare.add(new Fill(q[0], lo, q[1], q[2], top, q[3], block("air"), null, false))));
		}

		// 2. scorched earth
		// (the black hole drains the ground only once it has torn its debris up)
		float scorchAt = laser == Laser.BLACKHOLE ? t + 7.6f : t + 0.4f;
		for (Laser.Row row : laser.scorch) {
			for (int[] q : rects(scorch, row.radius(), row.rough())) {
				float dt = (float) scorch.next() * 2.2f;
				fill(scorchAt + dt, q[0], by - 3, q[1], q[2], by + 1, q[3], row.block(), row.replaces());
			}
		}

		// 3. the bowl: a rough paraboloid
		for (int d = 0; d < laser.bowlD; d += 2) {
			int r = Math.max((int) (laser.bowlR * Math.sqrt(1.0 - d / (laser.bowlD + 0.5))), 3);
			float tl = t + 0.5f + d * 0.28f;
			dig(bowl, r, by - d - 1, by - d, tl, laser.bowlRough, 2);
			mottle(bowl, r, by - d - 1, by - d, tl, 16);
			for (int k = 0; k < 3; k++) {
				float dt = (float) bowl.uniform(0.0, 0.25);
				String name = bowl.pick("block.stone.break", "block.gravel.break", "block.grass.break");
				float pitch = (float) bowl.uniform(0.55, 0.9);
				groundSound(tl + dt, name, 9, pitch);
			}
		}
		disc(bowl, t + 4.2f, laser.bowlR - 4, by - laser.bowlD, by - laser.bowlD + 1, laser.floorBlock, laser.floorRough, laser.floorReplaces);

		// 4. the shaft, down to bedrock
		int steps = Math.max((by - laser.bowlD - floor) / 4 + 1, 1);
		for (int i = 0; i < steps; i++) {
			int yHi = by - laser.bowlD - 4 * i;
			if (yHi < floor) {
				break;
			}
			int r = Math.max(round(laser.shaftR - i * (double) (laser.shaftR - laser.shaftMin) / 14.0), laser.shaftMin);
			float ts = t + 1.2f + i * (8.2f / steps);
			dig(shaft, r, Math.max(yHi - 3, floor), yHi, ts, laser.shaftRough, 1);
			mottle(shaft, r, Math.max(yHi - 3, floor), yHi, ts, 3);
			groundSound(ts, yHi < 0 ? "block.deepslate.break" : "block.stone.break", 8, (float) shaft.uniform(0.5, 0.8));
			if (i % 2 == 0) {
				groundSound(ts + 0.1f, "block.gravel.break", 6, (float) shaft.uniform(0.6, 0.9));
			}
			double x = bx + 0.5, z = bz + 0.5;
			particles(ts, particle(laser.partA), x, by + 1, z, laser.partA.count(), r * 0.6, laser.partA.dy(), r * 0.6, laser.partA.speed());
			particles(ts, particle(laser.partB), x, yHi, z, laser.partB.count(), r * 0.4, laser.partB.dy(), r * 0.4, laser.partB.speed());

		}
		// 5. the bottom of the shaft
		float tb = t + 9.6f;
		for (int k = 0; k < laser.bottom.length; k++) {
			int[] b = laser.bottom[k];
			disc(shaft, tb + 0.1f * k, b[0], floor + b[1], floor + b[2], laser.bottomBlock[k], 0.0, null);
		}
		switch (laser) {
			case PLASMA -> plasmaAftermath(after, bx, by, bz);
			case GODLY -> {
				godlyAftermath(after, bx, by, bz);
				at(t + 1.0f, this::bless);
			}
			case BLACKHOLE -> blackholeAftermath(after, bx, by, bz);
		}
		impactParticles();
		if (laser == Laser.BLACKHOLE) {
			blackholeEffects();
		}

		for (float tk : new float[] {0.15f, 0.9f, 2.5f, 5.0f, 8.0f}) {
			at(t + tk, this::killNearby);
		}
	}

	private void plasmaAftermath(Rng rng, int bx, int by, int bz) {
		float t = FIRE;
		surfaceSound(t + 5.0f, bx, bz, "block.lava.ambient", 3, 0.6f);
		surfaceSound(t + 19.0f, bx, bz, "block.fire.extinguish", 3, 0.7f);
		for (int k = 0; k < 8; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = rng.uniform(laser.shaftR + 3, laser.bowlR - 6);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			for (String blk : new String[] {"obsidian", "magma_block", "black_stained_glass"}) {
				surfaceFill(t + 4.6f + k * 0.2f, x, z, 1, -1, "lava", blk);
			}
		}
		int span = laser.bowlR + 3;
		for (int y0 = by - laser.bowlD - 2; y0 < by + 2; y0 += 5) {
			fill(t + 19.0f, bx - span, y0, bz - span, bx + span, Math.min(y0 + 4, by + 1), bz + span, "obsidian", "lava");
		}
		for (int i = 0; i < 36; i++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = rng.uniform(laser.bowlR + 1, 39.0);
			float dt = (float) rng.uniform(0.0, 3.0);
			surfaceFill(t + 2.0f + dt, bx + round(Math.cos(a) * rr), bz + round(Math.sin(a) * rr), 0, 0, "fire", "keep");
		}
		for (int k = 0; k < 80; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = 38.0 + 60.0 * Math.pow(rng.next(), 1.6);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			float tl = t + 1.0f + (float) (rr / 95.0 * 4.5) + (float) rng.uniform(0.0, 1.0);
			String blk = rubble(rng);
			surfaceFill(tl, x, z, 0, 0, blk, "keep");
			if (rng.next() < 0.45) {
				int dx = rng.pick(-1, 0, 1), dz = rng.pick(-1, 0, 1);
				surfaceFill(tl + 0.05f, x + dx, z + dz, 0, 0, rubble(rng), "keep");
			}
			debris(tl, x, z, blk);
			if (k % 3 == 0) {
				surfaceSound(tl, x, z, "block.basalt.break", 2.5f, (float) rng.uniform(0.5, 0.8));
			}
		}
	}

	private static String rubble(Rng rng) {
		return rng.pick("cobblestone", "cobbled_deepslate", "blackstone", "gravel", "magma_block", "obsidian", "basalt", "cobblestone");
	}

	private void impactParticles() {
		float t = FIRE;
		double x = round(point.x * 100) / 100.0, y = round(point.y * 100) / 100.0, z = round(point.z * 100) / 100.0;
		particles(t, ParticleTypes.EXPLOSION_EMITTER, x, y + 1, z, 1, 0, 0, 0, 0);
		particles(t + 0.05f, shards(laser.shard), x, y + 1, z, 700, 3, 1, 3, 2.2);
		particles(t + 0.1f, shards("stone"), x, y + 1, z, 500, 5, 1, 5, 1.6);
		if (laser == Laser.PLASMA) {
			for (int i = 0; i < 18; i++) {
				particles(t + 0.3f + i * 0.5f, ParticleTypes.ELECTRIC_SPARK, x, y + 3, z, 70, 5, 6, 5, 0.8);
			}
			smokePlume(x, y, z);
		} else {
			for (int i = 0; i < 8; i++) {
				double s = 6.0 - i * 0.6;
				particles(0.3f + i * 0.45f, ParticleTypes.END_ROD, x, y + 0.5, z, 14, s, 0.1, s, 0.01);
			}
			for (int i = 0; i < 22; i++) {
				particles(t + 0.4f + i * 0.6f, ParticleTypes.END_ROD, x, y + 2, z, 45, 9, 2, 9, 0.06);
				if (i % 2 == 0) {
					particles(t + 0.6f + i * 0.6f, ParticleTypes.WHITE_ASH, x, y + 30, z, 260, 24, 18, 24, 0);
				}
			}
		}
	}

	/** Stands in for the shader's smoke column: it rises 11 blocks a second and widens into a crown. */
	private void smokePlume(double x, double y, double z) {
		for (float after = 1.5f; after < 18.0f; after += 0.5f) {
			double top = Math.min((after - 1.0) * 11.0, 90.0);
			for (double h = 2; h < top; h += 8) {
				double spread = (3.5 + 0.2 * h) * 0.5;
				particles(FIRE + after, ParticleTypes.CAMPFIRE_COSY_SMOKE, x, y + h, z, 3, spread, 3, spread, 0.01);
			}
			particles(FIRE + after, ParticleTypes.LARGE_SMOKE, x, y + top, z, 40, 9, 2, 9, 0.02);
		}
	}

	private static ParticleOptions particle(Laser.Part part) {
		return (ParticleOptions) BuiltInRegistries.PARTICLE_TYPE.getValue(Identifier.withDefaultNamespace(part.type()));
	}

	private static ParticleOptions shards(String name) {
		return new BlockParticleOption(ParticleTypes.BLOCK, block(name));
	}

	private void particles(float t, ParticleOptions type, double x, double y, double z, int count, double dx, double dy, double dz, double speed) {
		at(t, () -> level.sendParticles(type, true, true, x, y, z, count, dx, dy, dz, speed));
	}

	private void debris(float t, int x, int z, String blk) {
		at(t, () -> level.sendParticles(shards(blk), true, true, x + 0.5,
			level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) + 0.5, z + 0.5, 18, 0.5, 0.4, 0.5, 0.2));
	}

	private void play(double x, double y, double z, String name, float volume, float pitch) {
		level.playSound(null, x, y, z, SoundEvent.createVariableRangeEvent(Identifier.withDefaultNamespace(name)), SoundSource.BLOCKS, volume, pitch);
	}

	/** A vanilla sound out of the impact, vol out of 10. */
	private void groundSound(float t, String name, float vol, float pitch) {
		at(t, () -> play(hit.getX() + 0.5, hit.getY() + 0.5, hit.getZ() + 0.5, name, Math.min(vol / 10, 1) * 4, pitch));
	}

	private void surfaceSound(float t, int x, int z, String name, float volume, float pitch) {
		at(t, () -> play(x + 0.5, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z + 0.5, name, volume, pitch));
	}

	private void bless() {
		for (ServerPlayer p : level.players()) {
			if (p.position().distanceToSqr(point) <= 60 * 60) {
				p.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 15 * 20, 1));
				p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 30 * 20, 1));
			}
		}
	}

	private void setBlockAt(float t, int x, int y, int z, String state) {
		fill(t, x, y, z, x, y, z, state, null);
	}

	/** A golden sigil, six quartz pillars, a wave of flowers and rock left hanging (strike.rs godly_aftermath). */
	private void godlyAftermath(Rng rng, int bx, int by, int bz) {
		float t = FIRE;
		double r1 = laser.bowlR + 3, r2 = 40.0;
		double[][] verts = new double[6][];
		Set<Long> done = new HashSet<>();
		for (int k = 0; k < 6; k++) {
			double a = Math.PI / 6.0 + k * Math.PI / 3.0;
			verts[k] = new double[] {bx + 0.5 + Math.cos(a) * r2, bz + 0.5 + Math.sin(a) * r2};
			done.add(BlockPos.asLong((int) Math.floor(verts[k][0]), 0, (int) Math.floor(verts[k][1])));
		}
		double[] radii = {r1, r2};
		float[] starts = {1.6f, 2.4f};
		for (int ring = 0; ring < 2; ring++) {
			int n = (int) (2.0 * Math.PI * radii[ring] * 1.3);
			for (int i = 0; i < n; i++) {
				double a = i / (double) n * 2.0 * Math.PI;
				etch(done, bx + round(Math.cos(a) * radii[ring]), bz + round(Math.sin(a) * radii[ring]), t + starts[ring] + 2.4f * i / n);
			}
		}
		for (int k = 0; k < 6; k++) {
			double[] a = verts[k], b = verts[(k + 2) % 6];
			int n = (int) (Math.hypot(b[0] - a[0], b[1] - a[1]) * 1.2);
			for (int i = 0; i <= n; i++) {
				double u = i / (double) n;
				etch(done, (int) Math.floor(a[0] + (b[0] - a[0]) * u), (int) Math.floor(a[1] + (b[1] - a[1]) * u), t + 4.6f + 2.6f * (float) u);
			}
		}
		for (int k = 0; k < 6; k++) {
			int x = (int) Math.floor(verts[k][0]), z = (int) Math.floor(verts[k][1]);
			float tl = t + 0.45f + 0.25f * k;
			at(tl, () -> {
				int base = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				fills.add(new Fill(x, base, z, x, base + 9, z, block("quartz_pillar"), null, false));
			});
			surfaceFill(tl + 0.1f, x, z, 0, 0, "sea_lantern", null);
			surfaceFill(tl + 0.15f, x, z, 0, 0, "end_rod", null);
			surfaceSound(tl, x, z, "block.amethyst_block.resonate", 3, 0.6f);
		}
		for (int k = 0; k < 320; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = 45.0 + 55.0 * Math.sqrt(rng.next());
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			float tl = t + 2.5f + (float) ((rr - 45.0) / 55.0 * 8.0) + (float) rng.uniform(0.0, 0.4);
			String flower = flower(rng);
			at(tl, () -> {
				int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				if (level.getBlockState(new BlockPos(x, y - 1, z)).is(block("grass_block").getBlock())) {
					fills.add(new Fill(x, y, z, x, y, z, block(flower), BlockState::isAir, false));
				}
			});
			if (k % 5 == 0) {
				at(tl, () -> level.sendParticles(ParticleTypes.WAX_ON, true, true, x + 0.5,
					level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) + 0.6, z + 0.5, 4, 0.4, 0.3, 0.4, 0));
			}
		}
		for (int k = 0; k < 6; k++) {
			double a = k * 2.0 * Math.PI / 6.0 + rng.uniform(-0.4, 0.4);
			double rr = rng.uniform(11.0, laser.bowlR - 2);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			int y = by + 15 + (int) Math.floor(rng.next() * 16);
			int s = rng.pick(2, 2, 3);
			float tl = t + 5.5f + k * 0.45f;
			fill(tl, x - s, y, z - s, x + s, y, z + s, "grass_block", null);
			for (int cx : new int[] {x - s, x + s}) {
				for (int cz : new int[] {z - s, z + s}) {
					setBlockAt(tl, cx, y, cz, "air");
				}
			}
			fill(tl, x - s + 1, y - 1, z - s + 1, x + s - 1, y - 1, z + s - 1, "dirt", null);
			int s2 = Math.max(s - 2, 0);
			fill(tl, x - s2, y - 2, z - s2, x + s2, y - 2, z + s2, "calcite", null);
			setBlockAt(tl, x, y - 3, z, "gold_block");
			int fx = x + rng.pick(-1, 1);
			setBlockAt(tl, fx, y + 1, z, flower(rng));
			particles(tl, ParticleTypes.END_ROD, x, y, z, 40, s, 1, s, 0.08);
			at(tl, () -> play(x, y, z, "block.amethyst_block.chime", 3, 0.7f));
		}
	}

	private void etch(Set<Long> done, int x, int z, float t) {
		if (done.add(BlockPos.asLong(x, 0, z))) {
			surfaceFill(t, x, z, 0, -1, "gold_block", null);
		}
	}

	private static String flower(Rng rng) {
		return rng.pick("oxeye_daisy", "lily_of_the_valley", "azure_bluet", "white_tulip", "dandelion", "oxeye_daisy", "short_grass");
	}

	// ---- the black hole (strike.rs: HOLE_H, BH_END, blackhole_aftermath) ----

	private static final double HOLE_H = 28.0;
	private static final float BH_END = 10.0f;
	private static final int DEBRIS = 160;

	private static double fract(double v) {
		return v - Math.floor(v);
	}

	/** Runs a command exactly as the original sends it, with the server's authority. */
	private void command(float t, String text) {
		at(t, () -> {
			CommandSourceStack source = level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput();
			level.getServer().getCommands().performPrefixedCommand(source, text);
		});
	}

	private static String f(String format, Object... args) {
		return String.format(Locale.ROOT, format, args);
	}

	/** The particles round the singularity while it forms, jets and evaporates. */
	private void blackholeEffects() {
		float t = FIRE;
		double x = round(point.x * 100) / 100.0, y = round(point.y * 100) / 100.0, z = round(point.z * 100) / 100.0;
		double hy = y + HOLE_H;
		for (int i = 0; i < 12; i++) {
			double s = 2.0 + i * 0.9;
			particles(0.4f + i * 0.3f, ParticleTypes.PORTAL, x, hy, z, 40 + i * 12, 0, 0, 0, s);
		}
		particles(t, ParticleTypes.SONIC_BOOM, x, hy, z, 1, 0, 0, 0, 0);
		particles(t + 0.05f, ParticleTypes.SONIC_BOOM, x, y + 2, z, 1, 0, 0, 0, 0);
		for (int i = 0; i < 24; i++) {
			float tk = t + 0.3f + i * 0.4f;
			particles(tk, ParticleTypes.PORTAL, x, hy, z, 260, 0, 0, 0, 16);
			particles(tk, ParticleTypes.PORTAL, x, hy - 6, z, 120, 0, 0, 0, 7);
			if (i % 2 == 0) {
				particles(tk, ParticleTypes.REVERSE_PORTAL, x, (y + hy) / 2, z, 140, 0.6, 12, 0.6, 0.04);
				particles(tk, ParticleTypes.SQUID_INK, x, y + 1.5, z, 60, 14, 1, 14, 0.05);
			}
		}
		float te = t + BH_END;
		command(te, f("particle minecraft:flash %s %s %s 0 0 0 0 1 force", x, hy, z));
		particles(te, ParticleTypes.EXPLOSION_EMITTER, x, hy, z, 3, 2, 2, 2, 0);
		particles(te, ParticleTypes.END_ROD, x, hy, z, 500, 0, 0, 0, 1.4);
		particles(te + 0.05f, ParticleTypes.REVERSE_PORTAL, x, hy, z, 700, 1, 1, 1, 2.5);
	}

	/** The land torn up into spiral arms, rock flung from the disk, streams reaching up to it (blackhole_aftermath). */
	private void blackholeAftermath(Rng rng, int bx, int by, int bz) {
		float t = FIRE;
		for (int i = 0; i < DEBRIS; i++) {
			double a = fract(i * 0.381966 + seed * 0.1137) * 2.0 * Math.PI;
			double r0 = 35.0 + 15.0 * fract(i * 0.618034 + seed * 0.1234);
			int x = (int) Math.floor(point.x + Math.cos(a) * r0), z = (int) Math.floor(point.z + Math.sin(a) * r0);
			float tl = t + 0.4f + 6.0f * i / DEBRIS + 0.3f * (float) fract(i * 0.7548777f);
			if (fract(i * 0.2763932 + seed * 0.0517) > 0.78) {
				fill(tl, x - 1, by - 1, z - 1, x, by, z, "air", null);
			} else {
				setBlockAt(tl, x, by, z, "air");
			}
			particles(tl, shards("dirt"), x, by + 1, z, 24, 0.8, 0.3, 0.8, 0.3);
			if (i % 5 == 0) {
				float pitch = (float) rng.uniform(0.5, 0.8);
				at(tl, () -> play(x, by, z, "block.rooted_dirt.break", 3, pitch));
			}
		}
		String[] flung = {"dirt", "cobblestone", "stone", "grass_block", "cobbled_deepslate", "oak_log", "gravel"};
		for (int k = 0; k < 70; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = rng.uniform(10.0, 22.0);
			double x = point.x + Math.cos(a) * rr, z = point.z + Math.sin(a) * rr;
			double y = by + HOLE_H + rng.uniform(-2.0, 2.0);
			double sp = rng.uniform(1.0, 1.9);
			double vx = (Math.sin(a) * 0.9 + Math.cos(a) * 0.45) * sp, vz = (-Math.cos(a) * 0.9 + Math.sin(a) * 0.45) * sp;
			double vy = rng.uniform(0.1, 0.7);
			String blk = rng.pick(flung);
			float tl = t + (float) rng.uniform(1.5, 9.8);
			command(tl, f("summon minecraft:falling_block %.2f %.2f %.2f {BlockState:{Name:\"minecraft:%s\"},Time:1,DropItem:0b,Motion:[%.3fd,%.3fd,%.3fd]}",
				x, y, z, blk, vx, vy, vz));
		}
		double bowlR = laser.bowlR, hy = by + HOLE_H;
		String[] arms = {"sculk", "black_concrete", "sculk", "crying_obsidian"};
		double a0 = rng.uniform(0.0, 2.0 * Math.PI);
		for (int arm = 0; arm < 4; arm++) {
			int lastX = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
			for (int i = 0; i < 150; i++) {
				double u = i / 149.0;
				double rr = 44.0 + 56.0 * u;
				double a = a0 + arm * Math.PI / 2.0 + Math.log(rr / 44.0) * 2.6 + rng.uniform(-0.03, 0.03);
				int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
				if (x == lastX && z == lastZ) {
					continue;
				}
				lastX = x;
				lastZ = z;
				int w = u < 0.5 ? 1 : 0;
				String blk = rng.pick(arms);
				float tl = t + 0.6f + (float) (1.0 - u) * 5.0f;
				for (String tag : new String[] {"#dirt", "#sand", "#base_stone_overworld"}) {
					surfaceFill(tl, x, z, w, -1, blk, tag);
				}
				if (i % 6 == 0) {
					at(tl, () -> level.sendParticles(ParticleTypes.PORTAL, true, true, x + 0.5,
						level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) + 0.5, z + 0.5, 12, 0, 0, 0, 1.5));
				}
			}
		}
		String[] torn = {"obsidian", "crying_obsidian", "cobbled_deepslate", "blackstone", "obsidian", "amethyst_block"};
		for (int k = 0; k < 8; k++) {
			double a = k * Math.PI / 4.0 + rng.uniform(-0.25, 0.25);
			double r0 = bowlR + rng.uniform(2.0, 6.0);
			double x0 = bx + 0.5 + Math.cos(a) * r0, z0 = bz + 0.5 + Math.sin(a) * r0;
			double reach = rng.uniform(0.55, 0.8);
			float tk = t + 1.5f + k * 0.7f;
			for (int i = 0; i < 44; i++) {
				double u = i / 43.0 * reach;
				double rr = r0 + (7.0 - r0) * u;
				double aa = a + 0.9 * u * u;
				double x = bx + 0.5 + Math.cos(aa) * rr, z = bz + 0.5 + Math.sin(aa) * rr;
				double y = by + (hy - 4.0 - by) * Math.pow(u, 1.4);
				String blk = u > reach * 0.85 ? "crying_obsidian" : rng.pick(torn);
				float tl = tk + (float) (u / reach) * 1.6f;
				setBlockAt(tl, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), blk);
				if (i == 0) {
					int gx = (int) Math.floor(x0), gz = (int) Math.floor(z0);
					at(tl, () -> fills.add(new Fill(gx, -1, gz, gx, 0, gz, block(blk), null, true)));
					at(tl, () -> play(x, y, z, "block.sculk_shrieker.shriek", 2, 0.5f));
				}
				if (i % 8 == 0) {
					particles(tl, shards(blk), x, y, z, 10, 0.4, 0.4, 0.4, 0.1);
				}
			}
		}
		float te = t + BH_END;
		for (int k = 0; k < 120; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = 9.0 + 16.0 * Math.sqrt(rng.next());
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			int y = round(hy + rng.uniform(-1.5, 1.5) + Math.sin(a * 2.0) * 2.0);
			String blk = rng.pick(torn);
			float tl = te + (float) rng.uniform(0.0, 0.15);
			setBlockAt(tl, x, y, z, blk);
		}
		at(te + 0.2f, () -> play(bx, (int) hy, bz, "block.amethyst_block.resonate", 4, 0.5f));
	}

	/** Everything but players within 40 blocks of the impact dies. */
	private void killNearby() {
		for (Entity e : level.getEntities(EntityTypeTest.forClass(Entity.class),
				e -> !(e instanceof Player) && e.position().distanceToSqr(point) <= KILL_RADIUS * KILL_RADIUS)) {
			e.kill(level);
		}
	}
}
