package com.ankitgoelgopal.orbitallaser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** Server side of the Plasma strike: a port of strike.rs's plan() and plasma_aftermath(). */
public final class PlasmaStrike {
	public static final float FIRE = 4.0f;
	public static final float LENGTH = 26.0f;
	public static final double RANGE = 200.0;
	private static final int KILL_RADIUS = 40;
	/** lib.rs BLOCK_BUDGET: blocks changed per tick. */
	private static final int CHANGE_BUDGET = 20_000;
	private static final int VISIT_BUDGET = 250_000;
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

	private static final int BOWL_R = 32, BOWL_D = 16, SHAFT_R = 9, SHAFT_MIN = 3;
	private static final String[] LINING = {"obsidian", "black_stained_glass", "tinted_glass", "magma_block", "smooth_basalt"};
	private static final float[] LINING_SHARE = {0.35f, 0.25f, 0.15f, 0.15f, 0.10f};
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
	private long order;
	private int ticks;

	public PlasmaStrike(ServerLevel level, Vec3 point, BlockPos hit) {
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
				fill(t - 0.05f, q[0] - grow, yLo - 1, q[1] - grow, q[2] + grow, yHi, q[3] + grow, LINING[0], tag);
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
			for (int k = 1; k < LINING.length; k++) {
				total += LINING_SHARE[k];
			}
			float left = (float) rng.next() * total;
			String blk = LINING[LINING.length - 1];
			for (int k = 1; k < LINING.length; k++) {
				if (left < LINING_SHARE[k]) {
					blk = LINING[k];
					break;
				}
				left -= LINING_SHARE[k];
			}
			fill(t + 0.05f, x - s, yLo - 1, z - s, x + s, yHi, z + s, blk, LINING[0]);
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
		Rng blast = stage(main), scorch = stage(main), bowl = stage(main), shaft = stage(main), after = stage(main);

		int sky = level.dimension() == Level.OVERWORLD ? 319 : level.dimension() == Level.NETHER ? 122 : 255;
		int floor = level.dimension() == Level.OVERWORLD ? -59 : level.dimension() == Level.NETHER ? 5 : 1;

		// 1. everything standing above the ground is vaporised
		disc(blast, t + 0.15f, 44, by + 1, Math.min(by + 60, sky), "air", 0.12, null);
		for (int y = by + 61; y <= sky; y += 20) {
			int lo = y, top = Math.min(y + 19, sky);
			List<int[]> rs = rects(blast, 44, 0.12);
			at(t + 0.15f, () -> rs.forEach(q -> spare.add(new Fill(q[0], lo, q[1], q[2], top, q[3], block("air"), null, false))));
		}

		// 2. scorched earth
		int[] radius = {46, 42, 39};
		String[] to = {"blackstone", "smooth_basalt", "coarse_dirt"};
		String[] from = {"grass_block", "sand", "dirt"};
		for (int i = 0; i < radius.length; i++) {
			for (int[] q : rects(scorch, radius[i], 0.15)) {
				float dt = (float) scorch.next() * 2.2f;
				fill(t + 0.4f + dt, q[0], by - 3, q[1], q[2], by + 1, q[3], to[i], from[i]);
			}
		}

		// 3. the bowl: a rough paraboloid
		for (int d = 0; d < BOWL_D; d += 2) {
			int r = Math.max((int) (BOWL_R * Math.sqrt(1.0 - d / (BOWL_D + 0.5))), 3);
			float tl = t + 0.5f + d * 0.28f;
			dig(bowl, r, by - d - 1, by - d, tl, 0.14, 2);
			mottle(bowl, r, by - d - 1, by - d, tl, 16);
			for (int k = 0; k < 3; k++) {
				float dt = (float) bowl.uniform(0.0, 0.25);
				String name = bowl.pick("block.stone.break", "block.gravel.break", "block.grass.break");
				float pitch = (float) bowl.uniform(0.55, 0.9);
				groundSound(tl + dt, name, 9, pitch);
			}
		}
		disc(bowl, t + 4.2f, BOWL_R - 4, by - BOWL_D, by - BOWL_D + 1, "magma_block", 0.2, "obsidian");

		// 4. the shaft, down to bedrock
		int steps = Math.max((by - BOWL_D - floor) / 4 + 1, 1);
		for (int i = 0; i < steps; i++) {
			int yHi = by - BOWL_D - 4 * i;
			if (yHi < floor) {
				break;
			}
			int r = Math.max(round(SHAFT_R - i * (double) (SHAFT_R - SHAFT_MIN) / 14.0), SHAFT_MIN);
			float ts = t + 1.2f + i * (8.2f / steps);
			dig(shaft, r, Math.max(yHi - 3, floor), yHi, ts, 0.06, 1);
			mottle(shaft, r, Math.max(yHi - 3, floor), yHi, ts, 3);
			groundSound(ts, yHi < 0 ? "block.deepslate.break" : "block.stone.break", 8, (float) shaft.uniform(0.5, 0.8));
			if (i % 2 == 0) {
				groundSound(ts + 0.1f, "block.gravel.break", 6, (float) shaft.uniform(0.6, 0.9));
			}
			double x = bx + 0.5, z = bz + 0.5;
			particles(ts, ParticleTypes.FLAME, x, by + 1, z, 60, r * 0.6, 3, r * 0.6, 0.25);
			particles(ts, ParticleTypes.LAVA, x, yHi, z, 25, r * 0.4, 1, r * 0.4, 0);
		}
		// 5. the bottom of the shaft
		float tb = t + 9.6f;
		disc(shaft, tb, 3, floor, floor, "magma_block", 0.0, null);
		disc(shaft, tb + 0.1f, 2, floor + 1, floor + 3, "lava", 0.0, null);

		aftermath(after, bx, by, bz);
		impactParticles();

		for (float tk : new float[] {0.15f, 0.9f, 2.5f, 5.0f, 8.0f}) {
			at(t + tk, this::killNearby);
		}
	}

	private void aftermath(Rng rng, int bx, int by, int bz) {
		float t = FIRE;
		surfaceSound(t + 5.0f, bx, bz, "block.lava.ambient", 3, 0.6f);
		surfaceSound(t + 19.0f, bx, bz, "block.fire.extinguish", 3, 0.7f);
		for (int k = 0; k < 8; k++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = rng.uniform(SHAFT_R + 3, BOWL_R - 6);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			for (String blk : new String[] {"obsidian", "magma_block", "black_stained_glass"}) {
				surfaceFill(t + 4.6f + k * 0.2f, x, z, 1, -1, "lava", blk);
			}
		}
		int span = BOWL_R + 3;
		for (int y0 = by - BOWL_D - 2; y0 < by + 2; y0 += 5) {
			fill(t + 19.0f, bx - span, y0, bz - span, bx + span, Math.min(y0 + 4, by + 1), bz + span, "obsidian", "lava");
		}
		for (int i = 0; i < 36; i++) {
			double a = rng.uniform(0.0, 2.0 * Math.PI);
			double rr = rng.uniform(BOWL_R + 1, 39.0);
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
		particles(t + 0.05f, shards("blackstone"), x, y + 1, z, 700, 3, 1, 3, 2.2);
		particles(t + 0.1f, shards("stone"), x, y + 1, z, 500, 5, 1, 5, 1.6);
		for (int i = 0; i < 18; i++) {
			particles(t + 0.3f + i * 0.5f, ParticleTypes.ELECTRIC_SPARK, x, y + 3, z, 70, 5, 6, 5, 0.8);
		}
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

	/** Everything but players within 40 blocks of the impact dies. */
	private void killNearby() {
		for (Entity e : level.getEntities(EntityTypeTest.forClass(Entity.class),
				e -> !(e instanceof Player) && e.position().distanceToSqr(point) <= KILL_RADIUS * KILL_RADIUS)) {
			e.kill(level);
		}
	}
}
