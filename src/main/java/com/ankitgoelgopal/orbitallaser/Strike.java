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
import com.mojang.brigadier.exceptions.CommandSyntaxException;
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
		/** The column whose ground height a surface fill measures from. */
		final int colX, colZ;
		int x, y, z, base;
		boolean started;

		Fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState state, Predicate<BlockState> only, boolean surface) {
			this(x0, y0, z0, x1, y1, z1, state, only, surface, x0 + (x1 - x0) / 2, z0 + (z1 - z0) / 2);
		}

		Fill(int x0, int y0, int z0, int x1, int y1, int z1, BlockState state, Predicate<BlockState> only, boolean surface, int colX, int colZ) {
			this.colX = colX;
			this.colZ = colZ;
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
	/** Where the player who fired stood: the storm's sounds are balanced by how far each meteor lands from them. */
	private final Vec3 me;
	/** The way the ship comes in (ShipOptions.APPROACHES). */
	private final int approach;
	/** The column the shape helpers centre on (the original's p.bx, p.bz): the target block, moved by the stages that work somewhere else. */
	private int cx, cz;
	/** Terrain commands, run a tick's worth at a time (CMD_BUDGET), the spare ones only when nothing else is waiting. */
	private final ArrayDeque<String> cmds = new ArrayDeque<>(), spareCmds = new ArrayDeque<>();
	private static final int CMD_BUDGET = 700, SPARE_CMD_BUDGET = 300;
	private long order;
	private int ticks;

	public Strike(ServerLevel level, Vec3 point, BlockPos hit, Laser laser, int seed, Vec3 me, int approach) {
		this.approach = approach;
		this.cx = hit.getX();
		this.cz = hit.getZ();
		this.laser = laser;
		this.me = me;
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
		return ticks / 20.0f >= laser.length;
	}

	public boolean finished() {
		return timelineDone() && events.isEmpty() && fills.isEmpty() && spare.isEmpty() && cmds.isEmpty() && spareCmds.isEmpty();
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
		for (int n = 0; n < CMD_BUDGET && !cmds.isEmpty(); n++) {
			runCommand(cmds.poll());
		}
		for (int n = 0; n < SPARE_CMD_BUDGET && cmds.isEmpty() && !spareCmds.isEmpty(); n++) {
			runCommand(spareCmds.poll());
		}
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
			f.base = f.surface ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, f.colX, f.colZ) : 0;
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
			out.add(new int[] {cx - hw, cz - r + a, cx + hw, cz - r + b - 1});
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
			int x = cx + round(Math.cos(a) * (r + 1));
			int z = cz + round(Math.sin(a) * (r + 1));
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
		if (laser == Laser.METEOR) {
			planMeteor();
			return;
		}
		if (laser == Laser.MOTHERSHIP) {
			planMothership();
			return;
		}
		if (laser == Laser.DOWNFALL) {
			planDownfall();
			return;
		}
		if (laser == Laser.PLANETKILLER) {
			planPlanetKiller();
			return;
		}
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
			case METEOR, MOTHERSHIP, DOWNFALL, PLANETKILLER -> { }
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

	// ---- the meteor storm (strike.rs: meteor_plan, meteor_crater, extinction) ----

	private void surfFill(float t, int x, int z, int dx0, int dy0, int dz0, int dx1, int dy1, int dz1, String state, String only) {
		at(t, () -> fills.add(new Fill(x + dx0, dy0, z + dz0, x + dx1, dy1, z + dz1, block(state), matching(only), true, x, z)));
	}

	/** A round disc of one-row fills at depths relative to the ground at (x, z). */
	private void discRows(float t, int x, int z, int rr, int yLo, int yHi, String state, String only) {
		for (int dz = -rr; dz <= rr; dz++) {
			int hw = (int) (Math.sqrt(Math.max(rr * rr - dz * dz, 0)) + 0.35);
			surfFill(t, x, z, -hw, yLo, dz, hw, yHi, dz, state, only);
		}
	}

	private void clearAbove(Rng rng, float t, int r, int y0, int sky, double rough) {
		for (int y = y0; y <= sky; y += 20) {
			int lo = y, top = Math.min(y + 19, sky);
			List<int[]> rs = rects(rng, r, rough);
			at(t, () -> rs.forEach(q -> spare.add(new Fill(q[0], lo, q[1], q[2], top, q[3], block("air"), null, false))));
		}
	}

	private void planMeteor() {
		int bx = hit.getX(), by = hit.getY(), bz = hit.getZ();
		float t = FIRE, tb = t + Meteors.BIG_T;
		double tx = round(point.x * 100) / 100.0, ty = round(point.y * 100) / 100.0, tz = round(point.z * 100) / 100.0;
		Rng main = new Rng((bx * 73_856_093L) ^ (bz * 19_349_663L) ^ by);
		float seedF = seed;
		for (int i = 0; i < Meteors.COUNT; i++) {
			double[] w = Meteors.where(i, seedF);
			int x = (int) Math.floor(point.x + w[0]), z = (int) Math.floor(point.z + w[1]);
			int cls = Meteors.size(i, seedF);
			float tl = t + (float) w[2];
			double pitch = main.uniform(0.97, 1.03);
			double dist = Math.sqrt((x - me.x) * (x - me.x) + (z - me.z) * (z - me.z));
			double min = Math.max(Math.min(Math.max(1.25 - dist / 320.0, 0.3), 1.0) * new double[] {0.6, 0.8, 1.0}[cls], 0.2);
			String hitName = (dist > 90.0 ? "hit_far" : "hit") + (cls + 1);
			String whoosh = "whoosh" + main.integer(1, 2);
			surfCommand(tl - 1.3f, x, z, f("playsound orbital-laser:meteor.%s block @a ~ ~ ~ 4 %.2f %.2f", whoosh, pitch, min * 0.8));
			double far = Math.sqrt((x - me.x) * (x - me.x) + (ty - me.y) * (ty - me.y) + (z - me.z) * (z - me.z));
			surfCommand(tl + (float) (far / 343.0), x, z, f("playsound orbital-laser:meteor.%s block @a ~ ~ ~ 4 %.2f %.2f", hitName, pitch, min));
			switch (cls) {
				case 0 -> surfCommand(tl, x, z, "particle minecraft:explosion ~ ~1 ~ 1 1 1 0 4 force");
				case 1 -> {
					surfCommand(tl, x, z, "particle minecraft:explosion_emitter ~ ~1 ~ 0 0 0 0 1 force");
					surfCommand(tl, x, z, "particle minecraft:campfire_signal_smoke ~ ~1 ~ 2 1 2 0.02 20 force");
				}
				default -> {
					surfCommand(tl, x, z, "particle minecraft:explosion_emitter ~ ~2 ~ 3 2 3 0 4 force");
					surfCommand(tl, x, z, "particle minecraft:lava ~ ~1 ~ 3 1 3 0 60 force");
					surfCommand(tl, x, z, "particle minecraft:campfire_signal_smoke ~ ~1 ~ 4 1 4 0.03 50 force");
				}
			}
			surfCommand(tl + 0.05f, x, z, "kill @e[type=!minecraft:player,distance=.." + new int[] {4, 8, 14}[cls] + "]");
			meteorCrater(stage(main), x, z, cls, tl);
		}

		// the big one hits
		String at = num(tx) + " %s " + num(tz);
		command(tb, f("particle minecraft:explosion_emitter " + at + " 14 6 14 0 10 force", num(ty + 4.0)));
		command(tb + 0.05f, f("particle minecraft:flash{color:-1} " + at + " 0 0 0 0 1 force", num(ty + 20.0)));
		command(tb + 0.1f, f("particle minecraft:block{block_state:\"minecraft:blackstone\"} " + at + " 20 4 20 3 400 force", num(ty + 2.0)));
		for (int i = 0; i < 10; i++) {
			command(tb + 0.5f + i * 0.6f, f("particle minecraft:lava " + at + " 30 6 30 0 40 force", num(ty + 4.0)));
			command(tb + 0.7f + i * 0.6f, f("particle minecraft:campfire_signal_smoke " + at + " 30 4 30 0.05 40 force", num(ty + 2.0)));
		}
		for (int i = 0; i < 26; i++) {
			float tk = tb + 2.0f + i * 0.6f;
			command(tk, f("particle minecraft:ash " + at + " 70 20 70 0 300 force", num(ty + 25.0)));
			command(tk, f("particle minecraft:white_ash " + at + " 70 20 70 0 150 force", num(ty + 25.0)));
		}
		for (float tk : new float[] {0.1f, 0.8f, 2.0f, 4.0f, 7.0f}) {
			command(tb + tk, "execute positioned " + num(tx) + " " + num(ty) + " " + num(tz) + " run kill @e[type=!minecraft:player,distance=..130]");
		}
		extinction(stage(main), tb, bx, by, bz);
	}

	/** One meteor's crater: a round bowl, fused walls, a meteorite, a lip of rubble, scorch marks, fires and flung rock. */
	private void meteorCrater(Rng rng, int x, int z, int cls, float tl) {
		int r = new int[] {3, 6, 11}[cls], d = new int[] {2, 4, 7}[cls];
		int a = r + 2;
		for (String tag : new String[] {"#logs", "#leaves"}) {
			surfFill(tl - 0.05f, x, z, -a, -14, -a, a, 14, a, "air", tag);
		}
		discRows(tl, x, z, r + 1, 0, 6, "air", null);
		for (String tag : new String[] {"#base_stone_overworld", "#dirt", "#sand"}) {
			discRows(tl, x, z, r + 1, -(d + 2), -1, "blackstone", tag);
		}
		for (int i = 0; i < 1 + 3 * cls; i++) {
			int dx = rng.integer(-r, r), dz = rng.integer(-r, r);
			surfFill(tl, x, z, dx - 1, -(d + 2), dz - 1, dx + 1, -1, dz + 1, "magma_block", "blackstone");
		}
		for (int k = d - 1; k >= 1; k--) {
			int rk = Math.max(round(r * Math.sqrt(1.0 - k / (d + 0.5))), 1);
			discRows(tl, x, z, rk, -(k + 1), -(k + 1), "air", null);
		}
		String core = new String[] {"magma_block", "raw_iron_block", "ancient_debris"}[cls];
		surfFill(tl, x, z, 0, -(d + 1), 0, 0, -(d + 1), 0, core, null);
		if (cls == 2) {
			surfFill(tl, x, z, -1, -(d + 1), -1, 1, -(d + 1), 1, "magma_block", "blackstone");
		}
		discRows(tl, x, z, r, -1, -1, "air", null);
		String[] lip = {"cobblestone", "blackstone", "coarse_dirt", "gravel", "tuff"};
		for (int i = 0; i < new int[] {8, 18, 36}[cls]; i++) {
			double ang = rng.uniform(0.0, 2.0 * Math.PI), rr = r + rng.uniform(0.6, 2.2);
			int lx = x + round(Math.cos(ang) * rr), lz = z + round(Math.sin(ang) * rr);
			String blk = rng.pick(lip);
			surfFill(tl + 0.1f, lx, lz, 0, 0, 0, 0, 0, 0, blk, "keep");
		}
		for (int i = 0; i < new int[] {3, 6, 10}[cls]; i++) {
			double ang = rng.uniform(0.0, 2.0 * Math.PI), rr = r + rng.uniform(1.0, r * 1.4 + 2.0);
			int sx = x + round(Math.cos(ang) * rr), sz = z + round(Math.sin(ang) * rr);
			int s = rng.integer(1, 1 + cls);
			String blk = rng.pick("coarse_dirt", "blackstone", "coarse_dirt");
			surfFill(tl + 0.1f, sx, sz, -s, -1, -s, s, -1, s, blk, "#dirt");
		}
		for (int i = 0; i < 3 + 4 * cls; i++) {
			double ang = rng.uniform(0.0, 2.0 * Math.PI), rr = r + rng.uniform(1.0, 5.0);
			int fx = x + round(Math.cos(ang) * rr), fz = z + round(Math.sin(ang) * rr);
			float dt = (float) rng.uniform(0.1, 0.6);
			surfFill(tl + dt, fx, fz, 0, 0, 0, 0, 0, 0, "fire", "keep");
		}
		for (int i = 0; i < new int[] {1, 4, 10}[cls]; i++) {
			double ang = rng.uniform(0.0, 2.0 * Math.PI), sp = rng.uniform(0.3, 0.9);
			double vx = Math.cos(ang) * sp, vy = rng.uniform(0.4, 1.0), vz = Math.sin(ang) * sp;
			String blk = rng.pick("cobblestone", "blackstone", "dirt", "magma_block");
			surfCommand(tl + 0.05f, x, z, f("summon minecraft:falling_block ~ ~1 ~ {BlockState:{Name:\"minecraft:%s\"},Time:1,DropItem:0b,Motion:[%.3fd,%.3fd,%.3fd]}", blk, vx, vy, vz));
		}
	}

	/** The extinction impact: 100 blocks flattened, 135 charred, a crater 125 across with a rim, a shaft, ejecta and fires. */
	private void extinction(Rng ext, float tb, int bx, int by, int bz) {
		int floor = level.dimension() == Level.OVERWORLD ? -59 : level.dimension() == Level.NETHER ? 5 : 1;
		int sky = level.dimension() == Level.OVERWORLD ? 319 : level.dimension() == Level.NETHER ? 122 : 255;
		Rng s1 = stage(ext), s2 = stage(ext), s3 = stage(ext), s4 = stage(ext), s5 = stage(ext), s6 = stage(ext), s7 = stage(ext);
		// 1. the blast, in bands of height
		for (int band = 0; band < 4; band++) {
			int y0 = by + 1 + band * 20;
			if (y0 > sky) {
				break;
			}
			disc(s1, tb + 0.1f + band * 0.1f, 100, y0, Math.min(y0 + 19, sky), "air", 0.1, null);
		}
		clearAbove(s1, tb + 0.5f, 100, by + 81, sky, 0.1);
		// 2. charred land
		for (Laser.Row row : laser.scorch) {
			for (int[] q : rects(s2, row.radius(), row.rough())) {
				float dt = (float) s2.next() * 1.5f;
				fill(tb + 0.6f + dt, q[0], by - 4, q[1], q[2], by + 1, q[3], row.block(), row.replaces());
			}
		}
		// 3. the crater, blown out in under two seconds, its walls fused as it goes
		String[] natural = {"#base_stone_overworld", "#dirt", "#sand", "gravel", "coarse_dirt"};
		for (int d = 0; d < laser.bowlD; d += 3) {
			int r = Math.max((int) (laser.bowlR * Math.sqrt(1.0 - d / (laser.bowlD + 0.5))), 4);
			float tl = tb + 0.3f + d * 0.045f;
			int yLo = by - d - 2, yHi = by - d;
			List<int[]> rs = rects(s3, r, laser.bowlRough);
			for (String tag : natural) {
				for (int[] q : rs) {
					fill(tl - 0.05f, q[0] - 2, yLo - 1, q[1] - 2, q[2] + 2, yHi, q[3] + 2, laser.lining[0], tag);
				}
			}
			for (int[] q : rs) {
				fill(tl, q[0], yLo, q[1], q[2], yHi, q[3], "air", null);
			}
			mottle(s3, r, yLo, yHi, tl, 24);
		}
		disc(s3, tb + 2.2f, laser.bowlR - 6, by - laser.bowlD - 1, by - laser.bowlD + 2, laser.floorBlock, laser.floorRough, laser.floorReplaces);
		for (int i = 0; i < 14; i++) {
			double a = s3.uniform(0.0, 2.0 * Math.PI), rr = s3.uniform(16.0, laser.bowlR * 0.6);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			int s = s3.integer(1, 3);
			surfFill(tb + 2.6f, x, z, -s, -1, -s, s, -1, s, "lava", null);
		}
		// 4. the shaft to bedrock, and lava at the bottom
		int yHi = by - laser.bowlD;
		for (int i = 0; yHi >= floor; i++, yHi -= 4) {
			int r = Math.max(round(laser.shaftR - i * 0.3), laser.shaftMin);
			float ts = tb + 1.0f + i * 0.12f;
			dig(s4, r, Math.max(yHi - 3, floor), yHi, ts, laser.shaftRough, 1);
			mottle(s4, r, Math.max(yHi - 3, floor), yHi, ts, 4);
		}
		for (int k = 0; k < laser.bottom.length; k++) {
			int[] b = laser.bottom[k];
			disc(s4, tb + 4.0f + 0.1f * k, b[0], floor + b[1], floor + b[2], laser.bottomBlock[k], 0.0, null);
		}
		// 5. the rim, piled highest nearest the crater
		String[] rim = {"cobblestone", "blackstone", "tuff", "cobbled_deepslate", "basalt", "magma_block"};
		for (int i = 0; i < 280; i++) {
			double a = s5.uniform(0.0, 2.0 * Math.PI);
			double rr = laser.bowlR + 1.0 + 14.0 * Math.pow(s5.next(), 1.5);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			int h = Math.max(round(6.0 * (1.0 - (rr - laser.bowlR) / 16.0)), 1) + s5.integer(-1, 1);
			String blk = s5.pick(rim);
			float tl = tb + 0.8f + (float) s5.uniform(0.0, 1.6);
			fill(tl, x - 1, by + 1, z - 1, x + 1, by + Math.max(h, 1), z + 1, blk, "keep");
		}
		// 6. ejecta thrown out over the land, and rubble raining down
		String[] ejecta = {"cobblestone", "blackstone", "magma_block", "cobbled_deepslate", "basalt", "obsidian", "tuff", "dirt"};
		double from = Meteors.from(seed);
		double dx0 = -Math.cos(from), dz0 = -Math.sin(from), ray0 = seed * 0.3;
		for (int i = 0; i < 260; i++) {
			double a = s6.next() < 0.6 ? ray0 + s6.integer(0, 6) * 2.0 * Math.PI / 7.0 + s6.uniform(-0.09, 0.09) : s6.uniform(0.0, 2.0 * Math.PI);
			double bias = 0.35 * s6.next();
			double hx = Math.cos(a) * (1.0 - bias) + dx0 * bias, hz = Math.sin(a) * (1.0 - bias) + dz0 * bias;
			double hl = Math.max(Math.sqrt(hx * hx + hz * hz), 1e-6);
			hx /= hl;
			hz /= hl;
			double rr = s6.uniform(16.0, 40.0);
			double x = point.x + hx * rr, z = point.z + hz * rr;
			double elev = 0.15 + 1.2 * Math.pow(s6.next(), 0.7);
			double speed = (1.6 + 2.8 * Math.pow(s6.next(), 2)) * s6.uniform(0.7, 1.3);
			double vx = hx * Math.cos(elev) * speed, vy = Math.sin(elev) * speed, vz = hz * Math.cos(elev) * speed;
			String blk = s6.pick(ejecta);
			float tl = tb + (float) (0.1 + 1.4 * Math.pow(s6.next(), 2));
			command(tl, f("summon minecraft:falling_block %.1f %d %.1f {BlockState:{Name:\"minecraft:%s\"},Time:1,DropItem:0b,Motion:[%.3fd,%.3fd,%.3fd]}", x, by + 3, z, blk, vx, vy, vz));
		}
		for (int k = 0; k < 320; k++) {
			boolean onRay = s6.next() < 0.5;
			double a = onRay ? ray0 + s6.integer(0, 6) * 2.0 * Math.PI / 7.0 + s6.uniform(-0.06, 0.06) : s6.uniform(0.0, 2.0 * Math.PI);
			double rr = 80.0 + (onRay ? 170.0 : 110.0) * Math.pow(s6.next(), 1.4);
			int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
			float tl = tb + 1.5f + (float) (rr / 210.0 * 6.0) + (float) s6.uniform(0.0, 1.5);
			String blk = s6.pick(ejecta);
			surfFill(tl, x, z, 0, 0, 0, 0, 0, 0, blk, "keep");
			if (k % 4 == 0) {
				surfCommand(tl, x, z, f("particle minecraft:block{block_state:\"minecraft:%s\"} ~ ~0.5 ~ 0.6 0.4 0.6 0.2 16 force", blk));
			}
		}
		// 7. the charred land burning
		for (int i = 0; i < 170; i++) {
			double a = s7.uniform(0.0, 2.0 * Math.PI), rr = s7.uniform(laser.bowlR + 4.0, 130.0);
			float dt = (float) s7.uniform(1.0, 5.0);
			surfFill(tb + dt, bx + round(Math.cos(a) * rr), bz + round(Math.sin(a) * rr), 0, 0, 0, 0, 0, 0, "fire", "keep");
		}
	}

	// ---- the black hole (strike.rs: HOLE_H, BH_END, blackhole_aftermath) ----

	private static final double HOLE_H = 28.0;
	private static final float BH_END = 10.0f;
	private static final int DEBRIS = 160;

	private static double fract(double v) {
		return v - Math.floor(v);
	}


	// ---- the mothership (strike.rs: mothership_plan, mothership_crater, trench) ----

	/** When the ship stops, its beam lands, sweeps, cuts off and the ship leaves (strike clock); how far the trench runs. */
	public static final float MS_ARRIVE = 3.0f, MS_HIT = 8.2f, MS_SWEEP0 = 10.0f, MS_SWEEP1 = 19.0f, MS_CUT = 20.0f, MS_LEAVE = 23.0f, MS_END = 32.0f;
	public static final double MS_H = 420.0, TRENCH_L = 100.0;

	/** How far along the trench the beam is at t, 0 to 1: it eases away from the crater and eases to a stop. */
	public static double msSweep(float t) {
		double s = Math.min(Math.max((double) ((t - MS_SWEEP0) / (MS_SWEEP1 - MS_SWEEP0)), 0.0), 1.0);
		return s * s * (3.0 - 2.0 * s);
	}

	/** When the beam is u of the way along (msSweep turned round). */
	static float msWhen(double u) {
		double s = 0.5 - Math.sin(Math.asin(1.0 - 2.0 * Math.min(Math.max(u, 0.0), 1.0)) / 3.0);
		return MS_SWEEP0 + (MS_SWEEP1 - MS_SWEEP0) * (float) s;
	}

	private double soundDelay(double x, double y, double z) {
		return Math.sqrt((x - me.x) * (x - me.x) + (y - me.y) * (y - me.y) + (z - me.z) * (z - me.z)) / 343.0;
	}

	private void planMothership() {
		int bx = hit.getX(), by = hit.getY(), bz = hit.getZ();
		double tx = round(point.x * 100) / 100.0, ty = round(point.y * 100) / 100.0, tz = round(point.z * 100) / 100.0;
		Rng p = new Rng((bx * 73_856_093L) ^ (bz * 19_349_663L) ^ by);
		float wing = (float) Math.atan2(me.z - point.z, me.x - point.x);
		// the beam sweeps from the target away from the player, whichever way the ship came in
		double ax = -Math.cos((double) wing), az = -Math.sin((double) wing);
		double px = point.x, pz = point.z;
		java.util.function.DoubleUnaryOperator spotX = t -> px + ax * msSweep((float) t) * TRENCH_L;
		java.util.function.DoubleUnaryOperator spotZ = t -> pz + az * msSweep((float) t) * TRENCH_L;
		int sky = level.dimension() == Level.OVERWORLD ? 319 : level.dimension() == Level.NETHER ? 122 : 255;
		int floorY = level.dimension() == Level.OVERWORLD ? -59 : level.dimension() == Level.NETHER ? 5 : 1;

		// the beam searing across the land, heard from where it is
		for (int k = 0; k < 7; k++) {
			float tk = MS_SWEEP0 - 0.6f + k * 1.35f;
			double gx = spotX.applyAsDouble(tk), gz = spotZ.applyAsDouble(tk);
			double dist = Math.sqrt((gx - me.x) * (gx - me.x) + (gz - me.z) * (gz - me.z));
			double min = Math.min(Math.max(1.2 - dist / 350.0, 0.5), 0.95);
			int take = 1 + k % 2;
			surfCommand(tk + (float) soundDelay(gx, ty, gz), (int) Math.floor(gx), (int) Math.floor(gz),
				f("playsound orbital-laser:mothership.sweep%d block @a ~ ~ ~ 6 1 %.2f", take, min));
		}

		// particles in the world
		String at = num(tx) + " %s " + num(tz);
		for (int i = 0; i < 8; i++) {
			float tk = FIRE + 0.3f + i * 0.45f;
			double s = 10.0 - i;
			command(tk, f("particle minecraft:white_ash " + at + " %.1f 1 %.1f 0 90 force", num(ty + 1.0), s, s));
			command(tk, f("particle minecraft:poof " + at + " %.1f 0.3 %.1f 0.04 30 force", num(ty + 0.5), s, s));
			command(tk, f("particle minecraft:end_rod " + at + " 2 0.5 2 0.08 %d force", num(ty + 1.0), 6 + i * 3));
		}
		command(MS_HIT, f("particle minecraft:explosion_emitter " + at + " 2 1 2 0 4 force", num(ty + 1.0)));
		command(MS_HIT + 0.05f, f("particle minecraft:block{block_state:\"minecraft:obsidian\"} " + at + " 3 1 3 2.0 500 force", num(ty + 1.0)));
		command(MS_HIT + 0.1f, f("particle minecraft:block{block_state:\"minecraft:stone\"} " + at + " 5 1 5 1.6 400 force", num(ty + 1.0)));
		float tk = MS_HIT + 0.2f;
		int k = 0;
		while (tk < MS_CUT) {
			// where the beam is cutting: molten rock thrown up, fire, smoke boiling off; anything there dies
			double gx = spotX.applyAsDouble(tk), gz = spotZ.applyAsDouble(tk);
			int x = (int) Math.floor(gx), z = (int) Math.floor(gz);
			surfCommand(tk, x, z, "particle minecraft:lava ~ ~1 ~ 2 1 2 0 14 force");
			surfCommand(tk, x, z, "particle minecraft:flame ~ ~0.5 ~ 2.5 0.6 2.5 0.12 30 force");
			if (k % 2 == 0) {
				surfCommand(tk, x, z, "particle minecraft:explosion ~ ~1 ~ 2 1 2 0 3 force");
				surfCommand(tk, x, z, "particle minecraft:large_smoke ~ ~2 ~ 2.5 2 2.5 0.06 24 force");
				command(tk, f("execute positioned %.1f %s %.1f run kill @e[type=!minecraft:player,distance=..16]", gx, num(ty), gz));
			}
			tk += 0.25f;
			k++;
		}
		tk = MS_SWEEP0 + 1.0f;
		while (tk < MS_END) {
			// steam and smoke off the trench as it cools
			tk += 0.7f;
			double u = p.next() * msSweep(tk - 0.8f) * TRENCH_L;
			int x = (int) Math.floor(px + ax * u), z = (int) Math.floor(pz + az * u);
			surfCommand(tk, x, z, "particle minecraft:campfire_cosy_smoke ~ ~0.5 ~ 3 0.5 3 0.03 14 force");
			surfCommand(tk, x, z, "particle minecraft:cloud ~ ~1 ~ 3 1 3 0.04 18 force");
		}
		for (float d : new float[] {0.1f, 0.8f, 1.6f, 3.0f}) {
			command(MS_HIT + d, "execute positioned " + num(tx) + " " + num(ty) + " " + num(tz) + " run kill @e[type=!minecraft:player,distance=.." + KILL_RADIUS + "]");
		}

		// a far target's trench runs out past what the game keeps loaded round the player: keep it loaded until it is cut
		double ex = px + ax * TRENCH_L, ez = pz + az * TRENCH_L;
		int x0 = (int) Math.floor(Math.min(px, ex) - 48.0), x1 = (int) Math.floor(Math.max(px, ex) + 48.0);
		int z0 = (int) Math.floor(Math.min(pz, ez) - 48.0), z1 = (int) Math.floor(Math.max(pz, ez) + 48.0);
		command(0.0f, "forceload add " + x0 + " " + z0 + " " + x1 + " " + z1);
		command(MS_END + 1.0f, "forceload remove " + x0 + " " + z0 + " " + x1 + " " + z1);
		mothershipCrater(p, by, floorY, sky);
		// the trench, a stretch at a time, each worked out just before the beam gets there
		for (double d0 = 0.0; d0 < TRENCH_L; ) {
			double d1 = Math.min(d0 + 8.0, TRENCH_L), a = d0;
			Rng stage = stage(p);
			at(msWhen(a / TRENCH_L) - 0.3f, () -> trench(stage, a, d1, ax, az, sky));
			d0 = d1;
		}
	}

	// ---- the planet killer (strike.rs: planetkiller_plan) ----

	private void planPlanetKiller() {
		int bx = hit.getX(), by = hit.getY(), bz = hit.getZ();
		double tx = round(point.x * 100) / 100.0, ty = round(point.y * 100) / 100.0, tz = round(point.z * 100) / 100.0;
		Rng p = new Rng((bx * 73_856_093L) ^ (bz * 19_349_663L) ^ by);
		float wing = (float) Math.atan2(me.z - point.z, me.x - point.x);
		String at = num(tx) + " %s " + num(tz);
		// each tower heard from where it stands, from its direction at the volume floor: its rise, and its bolt
		int[] takes = {1, 2, 3};
		for (int i = 0; i < PlanetKiller.PK_N; i++) {
			double[] e = PlanetKiller.emitter(i, seed, point, wing);
			double x = e[0], z = e[1];
			float t = (float) e[2];
			float lag = (float) Math.min(soundDelay(x, ty, z), 0.35);
			float r0 = t - PlanetKiller.PK_RAISE;
			if (i % 3 == 0) {
				int k = p.integer(0, 2);
				int tmp = takes[0];
				takes[0] = takes[k];
				takes[k] = tmp;
			}
			int take = takes[i % 3];
			double pitch = p.uniform(0.92, 1.07);
			command(r0 - PlanetKiller.PK_BULGE + lag, f("playsound orbital-laser:planetkiller.rise%d block @a %.1f %s %.1f 4 %.2f 0.95", take, x, num(ty), z, pitch));
			double bxx = tx + (x - tx) * 0.3, byy = ty + PlanetKiller.PK_H + (PlanetKiller.PK_TOWER_H - PlanetKiller.PK_H) * 0.3, bzz = tz + (z - tz) * 0.3;
			float blag = (float) Math.min(soundDelay(bxx, byy, bzz), 0.3);
			int btake = 1 + i % 3;
			double pitch2 = p.uniform(0.9, 1.1);
			command(t + blag, f("playsound orbital-laser:planetkiller.bolt%d block @a %.1f %.1f %.1f 4 %.2f 1", btake, bxx, byy, bzz, pitch2));
		}
		// particles in the world: the ground stirring as the nexus charges, the burst, the foot of the beam, the nexus bursting in the crater
		for (int i = 0; i < 10; i++) {
			float tk = PlanetKiller.PK_MERGE - 2.6f + i * 0.3f;
			double s = 24.0 - 1.5 * i;
			command(tk, f("particle minecraft:white_ash " + at + " %.1f 1 %.1f 0 160 force", num(ty + 1.0), s, s));
			command(tk, f("particle minecraft:soul_fire_flame " + at + " %.1f 0.3 %.1f 0.02 40 force", num(ty + 0.5), s, s));
		}
		float burst = PlanetKiller.PK_BURST;
		command(burst, f("particle minecraft:explosion_emitter " + at + " 30 6 30 0 30 force", num(ty + 2.0)));
		command(burst + 0.05f, f("particle minecraft:flash{color:-1} " + at + " 0 0 0 0 1 force", num(ty + 6.0)));
		command(burst + 0.05f, f("particle minecraft:block{block_state:\"minecraft:obsidian\"} " + at + " 30 4 30 3.0 300 force", num(ty + 1.0)));
		command(burst + 0.1f, f("particle minecraft:block{block_state:\"minecraft:stone\"} " + at + " 60 4 60 2.4 300 force", num(ty + 1.0)));
		float tk = burst + 0.2f;
		int k = 0;
		while (tk < PlanetKiller.PK_CUT) {
			command(tk, f("particle minecraft:soul_fire_flame " + at + " 10 3 10 0.25 80 force", num(ty + 1.0)));
			command(tk, f("particle minecraft:lava " + at + " 20 3 20 0 30 force", num(ty - 10.0)));
			if (k % 2 == 0) {
				command(tk, f("particle minecraft:explosion " + at + " 20 4 20 0 6 force", num(ty - 5.0)));
				command(tk, f("particle minecraft:large_smoke " + at + " 30 6 30 0.1 60 force", num(ty + 4.0)));
			}
			tk += 0.35f;
			k++;
		}
		command(PlanetKiller.PK_POP, f("particle minecraft:explosion_emitter " + at + " 20 10 20 0 20 force", num(ty - 20.0)));
		command(PlanetKiller.PK_POP + 0.05f, f("particle minecraft:flash{color:-1} " + at + " 0 0 0 0 1 force", num(ty)));
		for (int i = 0; i < 24; i++) {
			float tj = PlanetKiller.PK_POP + i * 0.45f;
			command(tj, f("particle minecraft:ash " + at + " 220 30 220 0 180 force", num(ty + 40.0)));
			command(tj, f("particle minecraft:campfire_signal_smoke " + at + " 30 4 30 0.05 14 force", num(ty - 60.0)));
		}
		for (float d : new float[] {0.1f, 0.8f, 2.0f, 4.0f, 7.0f, PlanetKiller.PK_POP - burst + 0.2f}) {
			command(burst + d, "execute positioned " + num(tx) + " " + num(ty) + " " + num(tz) + " run kill @e[type=!minecraft:player,type=!minecraft:falling_block,distance=..280]");
		}
	}

	// ---- the downfall (strike.rs: downfall_plan) ----

	private void here(float t, String name, double[] q, int vol, double min) {
		command(t, f("playsound orbital-laser:downfall.%s block @a %.1f %.1f %.1f %d 1 %.2f", name, q[0], q[1], q[2], vol, min));
	}

	private void planDownfall() {
		int by = hit.getY();
		int mode = Math.min(approach, 4);
		float wing = (float) Math.atan2(me.z - point.z, me.x - point.x);
		Downfall.Geo g = new Downfall.Geo(point, by, wing, mode, Downfall.reach(point, me), seed);
		double fby = by;
		double tx = point.x, ty = point.y, tz = point.z;
		// the ship's pieces of the plan that the server plays: the battery fire and the hits heard from where they are, the world's particles, and what dies
		float tf = Downfall.DF_FIRE0;
		int n = 0;
		while (tf < Downfall.DF_FIRE1) {
			for (double side : new double[] {-1.0, 1.0}) {
				double[] q = g.pose(tf).world(-75.0 + 60.0 * side, 160.0, side * (Downfall.msHalfW(-75.0) - 3.0));
				here(tf + (float) soundDelay(q[0], q[1], q[2]), "battery" + (1 + (n + (side > 0.0 ? 1 : 0)) % 2), q, 8, 0.55);
			}
			tf += Downfall.DF_PERIOD;
			n++;
		}
		for (int j = 0; j < Downfall.DF_HITS.length; j++) {
			double[] h = g.hit(j);
			here((float) h[3] + (float) soundDelay(h[0], h[1], h[2]), "hit" + (1 + j % 3), new double[] {h[0], h[1], h[2]}, 10, 0.75);
		}
		double[] c0 = {g.c0[0], fby, g.c0[1]};
		double[] hole = {g.ps[0], fby + Downfall.DF_HOLE_H, g.ps[1]};
		double lh = soundDelay(hole[0], hole[1], hole[2]);
		here(34.2f + (float) lh, "groan1", hole, 8, 0.8);
		here(37.3f + (float) lh, "groan2", hole, 8, 0.85);
		for (int i = 0; i < 6; i++) {
			command(FIRE + 0.3f + i * 0.45f, f("particle minecraft:white_ash %.1f %.1f %.1f 9 1 9 0 70 force", tx, ty + 1.0, tz));
		}
		for (int j = 0; j < Downfall.DF_HITS.length; j++) {
			double[] h = g.hit(j);
			command((float) h[3], f("particle minecraft:explosion_emitter %.1f %.1f %.1f 6 4 6 0 3 force", h[0], h[1] + 4.0, h[2]));
		}
		for (int i = 0; i < Downfall.DF_CHUNKS; i++) {
			double[] land = g.chunkLand(i);
			if (land != null) {
				int x = (int) Math.floor(land[0]), z = (int) Math.floor(land[1]);
				float tl = (float) land[2];
				surfCommand(tl, x, z, "particle minecraft:explosion_emitter ~ ~1 ~ 0 0 0 0 1 force");
				surfCommand(tl, x, z, "particle minecraft:campfire_signal_smoke ~ ~1 ~ 3 1 3 0.03 30 force");
				surfCommand(tl + 0.05f, x, z, "kill @e[type=!minecraft:player,distance=..12]");
				double d = Math.sqrt((x - me.x) * (x - me.x) + (z - me.z) * (z - me.z));
				double min = Math.max(Math.min(Math.max(1.25 - d / 320.0, 0.3), 1.0) * 0.8, 0.2);
				surfCommand(tl + (float) (d / 343.0), x, z, f("playsound orbital-laser:meteor.%s block @a ~ ~ ~ 4 1 %.2f", d > 90.0 ? "hit_far2" : "hit2", min));
			}
		}
		Downfall.Pose rest = g.pose(Downfall.DF_FALL1 + Downfall.DF_SLIDE);
		for (int k = 0; k < 8; k++) {
			double[] q = rest.world(-480.0 + 140.0 * k, 60.0, 0.0);
			float tk = Downfall.DF_FALL1 + Downfall.DF_SLIDE * 0.3f * (float) (1.0 + k / 7.0);
			command(tk, f("particle minecraft:explosion_emitter %.1f %.1f %.1f 30 6 30 0 6 force", q[0], fby + 4.0, q[2]));
			for (int i = 0; i < 6; i++) {
				command(tk + 1.0f + i * 1.2f, f("particle minecraft:campfire_signal_smoke %.1f %.1f %.1f 40 4 40 0.04 40 force", q[0], fby + 6.0, q[2]));
			}
		}
		for (int i = 0; i < 20; i++) {
			float tk = Downfall.DF_OPEN + 0.3f + i * 0.5f;
			command(tk, f("particle minecraft:portal %.1f %.1f %.1f 0 0 0 18 220 force", hole[0], hole[1], hole[2]));
			command(tk, f("particle minecraft:squid_ink %.1f %.1f %.1f 30 1 30 0.06 60 force", hole[0], fby + 1.5, hole[2]));
		}
		float tc = Downfall.DF_OPEN + Downfall.DF_LIFE;
		command(tc, f("particle minecraft:flash{color:-1} %.1f %.1f %.1f 0 0 0 0 1 force", hole[0], hole[1], hole[2]));
		command(tc, f("particle minecraft:explosion_emitter %.1f %.1f %.1f 4 4 4 0 4 force", hole[0], hole[1], hole[2]));
		command(tc + 0.05f, f("particle minecraft:reverse_portal %.1f %.1f %.1f 2 2 2 3 800 force", hole[0], hole[1], hole[2]));
		// what dies: everything under it, and round where it comes down
		command(Downfall.DF_FALL1 + 0.1f, f("execute positioned %.1f %d %.1f run kill @e[type=!minecraft:player,distance=..130]", c0[0], by, c0[2]));
		for (int k = 0; k < 8; k++) {
			double[] q = rest.world(-480.0 + 140.0 * k, 0.0, 0.0);
			float tk = Downfall.DF_FALL1 + Downfall.DF_SLIDE * (0.5f + 0.07f * k);
			command(tk, f("execute positioned %.1f %d %.1f run kill @e[type=!minecraft:player,distance=..270]", q[0], by, q[2]));
		}
		for (float tk : new float[] {0.2f, 2.0f, 5.0f, 8.0f, 11.2f}) {
			command(Downfall.DF_OPEN + tk, f("execute positioned %.1f %d %.1f run kill @e[type=!minecraft:player,distance=..140]", hole[0], by, hole[2]));
		}
		int floorY = level.dimension() == Level.OVERWORLD ? -59 : level.dimension() == Level.NETHER ? 5 : 1;
		int sky = level.dimension() == Level.OVERWORLD ? 319 : level.dimension() == Level.NETHER ? 122 : 255;
		dfTerrain(new Rng((hit.getX() * 73_856_093L) ^ (hit.getZ() * 19_349_663L) ^ by), g, floorY, sky);
	}

	// ---- the downfall's land (strike.rs: df_*) ----

	private static String mc(String name) {
		return name.startsWith("minecraft:") || name.startsWith("#") ? name : "minecraft:" + name;
	}

	private static List<String> fillCmds(List<int[]> rs, int yLo, int yHi, String block, String replace, int grow) {
		String suffix = replace == null ? "" : " replace " + replace;
		List<String> out = new ArrayList<>();
		for (int[] q : rs) {
			out.add("fill " + (q[0] - grow) + " " + yLo + " " + (q[1] - grow) + " " + (q[2] + grow) + " " + yHi + " " + (q[3] + grow) + " " + mc(block) + suffix);
		}
		return out;
	}

	/** Only the ends of each row (and the first and last rows whole): the wall of a dug disc. */
	private static List<String> edgeFills(List<int[]> rs, int yLo, int yHi, String block, String replace, int grow) {
		List<String> out = new ArrayList<>();
		for (int i = 0; i < rs.size(); i++) {
			int[] q = rs.get(i);
			int za = q[1] - (i == 0 ? grow : 0), zb = q[3] + (i + 1 == rs.size() ? grow : 0);
			String tail = " " + yLo + " " + za;
			if (i == 0 || i + 1 == rs.size() || q[2] - q[0] <= 4 * grow + 2) {
				out.add("fill " + (q[0] - grow) + tail + " " + (q[2] + grow) + " " + yHi + " " + zb + " " + mc(block) + " replace " + replace);
			} else {
				out.add("fill " + (q[0] - grow) + tail + " " + (q[0] + grow) + " " + yHi + " " + zb + " " + mc(block) + " replace " + replace);
				out.add("fill " + (q[2] - grow) + tail + " " + (q[2] + grow) + " " + yHi + " " + zb + " " + mc(block) + " replace " + replace);
			}
		}
		return out;
	}

	private List<String> discCmds(Rng r, int rad, int yLo, int yHi, String block, double rough, String replace) {
		return fillCmds(rects(r, rad, rough), yLo, yHi, block, replace, 0);
	}

	private static String pickOf(Rng r, String... items) {
		return items[Math.min((int) (r.next() * items.length), items.length - 1)];
	}

	/** Like dig, but lining only the disc's wall, in the commonest ground: for big craters. */
	private void digRim(Rng r, int rad, int yLo, int yHi, float t, double rough) {
		String prim = laser.lining[0];
		List<int[]> rs = rects(r, rad, rough);
		for (String tag : new String[] {"#minecraft:base_stone_overworld", "#minecraft:dirt", "#minecraft:sand"}) {
			for (String c : edgeFills(rs, yLo - 1, yHi, prim, tag, 2)) {
				terrain(t - 0.05f, c);
			}
		}
		for (String c : fillCmds(rs, yLo, yHi, "air", null, 0)) {
			terrain(t, c);
		}
	}

	/** A heap of the wreck lying on the ground at column (x, z): dark metal, a few of its green lights still glowing in it. */
	private void dfPile(Rng r, int x, int z, float t, int s) {
		String a = pickOf(r, "polished_blackstone", "blackstone", "polished_deepslate", "deepslate_tiles", "obsidian");
		String b = pickOf(r, "polished_blackstone", "blackstone", "polished_deepslate", "deepslate_tiles", "obsidian");
		terrain(t, surf(x, z, f("fill ~-%d ~ ~-%d ~%d ~%d ~%d minecraft:%s keep", s, s, s, Math.max(s, 1), s, a)));
		terrain(t, surf(x, z, f("fill ~-%d ~ ~ ~%d ~ ~ minecraft:%s", s, s, b)));
		if (r.next() < 0.6) {
			String lit = pickOf(r, "verdant_froglight", "green_stained_glass", "tinted_glass");
			terrain(t + 0.05f, surf(x, z, "setblock ~ ~ ~ minecraft:" + lit));
		}
		if (r.next() < 0.5) {
			terrain(t + 0.4f, surf(x + s + 1, z, "setblock ~ ~ ~ minecraft:fire keep"));
		}
	}

	/** Where the stern strikes: everything over the ground round it blasted away, a crater, its walls fused. */
	private void dfImpact(Rng r, Downfall.Geo g, int sky) {
		float t = Downfall.DF_FALL1;
		cx = (int) Math.floor(g.c0[0]);
		cz = (int) Math.floor(g.c0[1]);
		int by = hit.getY();
		for (String c : discCmds(r, 48, by + 1, by + 20, "air", 0.12, null)) {
			terrain(t + 0.1f, c);
		}
		clearAbove(r, t + 0.2f, 48, by + 21, sky, 0.12);
		for (int d = 0; d < 12; d += 2) {
			int rr = Math.max((int) (36.0 * Math.sqrt(1.0 - d / 12.5)), 4);
			float tl = t + 0.15f + d * 0.05f;
			digRim(r, rr, by - d - 1, by - d, tl, 0.1);
			mottle(r, rr, by - d - 1, by - d, tl, 10);
		}
		for (int i = 0; i < 30; i++) {
			double a = r.uniform(0.0, 2.0 * Math.PI);
			double rr = r.uniform(38.0, 70.0);
			float dt = (float) r.uniform(0.5, 3.0);
			terrain(t + dt, surf(cx + (int) (Math.cos(a) * rr), cz + (int) (Math.sin(a) * rr), "setblock ~ ~ ~ minecraft:fire keep"));
		}
	}

	/** Round where the stern comes to rest the land is flattened to the target's level and charred. */
	private void dfLevel(Rng r, Downfall.Geo g, int sky) {
		float t = Downfall.DF_FALL1 + Downfall.DF_SLIDE * 0.6f;
		cx = (int) Math.floor(g.ps[0]);
		cz = (int) Math.floor(g.ps[1]);
		int by = hit.getY();
		for (String c : discCmds(r, 88, by + 1, by + 15, "air", 0.1, null)) {
			terrain(t, c);
		}
		clearAbove(r, t + 0.5f, 88, by + 16, sky, 0.1);
		String[][] rows = {{"96", "coarse_dirt", "grass_block"}, {"92", "blackstone", "dirt"}, {"90", "smooth_basalt", "sand"}};
		for (String[] row : rows) {
			for (String c : discCmds(r, Integer.parseInt(row[0]), by - 2, by, row[1], 0.12, "minecraft:" + row[2])) {
				float dt = (float) r.next() * 1.5f;
				terrain(t + 0.6f + dt, c);
			}
		}
	}

	private interface Profile {
		/** {half-width, depth, time} of the gouge d along, or null for none. */
		double[] at(double d);
	}

	private static String alongFill(boolean alongX, int c, int n0, int n1, int y0, int y1, String what) {
		return alongX ? "fill " + c + " " + y0 + " " + n0 + " " + c + " " + y1 + " " + n1 + " " + what
			: "fill " + n0 + " " + y0 + " " + c + " " + n1 + " " + y1 + " " + c + " " + what;
	}

	/** The stretch d0..d1 blocks of a gouge from (fx, fz) along dir: each column cut when prof says, its walls and floor fused into the lining, fires and molten rock. */
	private void dfCut(Rng r, double fx, double fz, double dx, double dz, double d0, double d1, Float spare, Profile prof) {
		int by = hit.getY();
		boolean alongX = Math.abs(dx) >= Math.abs(dz);
		double m = alongX ? dx : dz, n = alongX ? dz : dx;
		double pm = alongX ? fx : fz, pn = alongX ? fz : fx;
		double ma = pm + m * d0, mb = pm + m * d1;
		int cLo = (int) Math.floor(Math.min(ma, mb) - 0.5) - 1, cHi = (int) Math.ceil(Math.max(ma, mb) - 0.5) + 1;
		for (int c = cLo; c <= cHi; c++) {
			double d = (c + 0.5 - pm) / m;
			if (d < d0 || d >= d1) {
				continue;
			}
			double[] pf = prof.at(d);
			if (pf == null) {
				continue;
			}
			double hw = pf[0];
			int depth = (int) pf[1];
			float t = (float) pf[2];
			double nc = pn + n * d;
			for (int k0 = 0; k0 <= depth; k0 += 3) {
				int j1 = Math.min(k0 + 2, depth);
				double w = hw - j1 * Downfall.DF_SLOPE;
				if (w < 0.5) {
					break;
				}
				double e = w / Math.abs(m);
				int n0 = (int) Math.ceil(nc - e - 0.5), n1 = (int) Math.floor(nc + e - 0.5);
				String cmd = alongFill(alongX, c, n0, n1, by - j1, by - k0, "minecraft:air");
				if (spare != null) {
					spareTerrain(spare, cmd);
				} else {
					terrain(t, cmd);
				}
			}
			double e = hw / Math.abs(m);
			int n0 = (int) Math.ceil(nc - e - 0.5), n1 = (int) Math.floor(nc + e - 0.5);
			int y0 = by - depth;
			if (spare != null) {
				continue;
			}
			// whatever stands over it, down from its own top, in pieces (a fill's cap), on the spare budget
			for (int a = n0; a <= n1; ) {
				int b = Math.min(a + 31, n1);
				int mid = (a + b) / 2;
				int x = alongX ? c : mid, z = alongX ? mid : c;
				String rel = alongX ? "fill ~ ~30 ~" + (a - mid) + " ~ " + (by + 1) + " ~" + (b - mid) + " minecraft:air"
					: "fill ~" + (a - mid) + " ~30 ~ ~" + (b - mid) + " " + (by + 1) + " ~ minecraft:air";
				spareTerrain(t + 0.1f, surf(x, z, rel));
				a = b + 1;
			}
			// its lips charred, molten rock left along its floor, fires catching
			String[][] lips = {{"coarse_dirt", "grass_block"}, {"blackstone", "dirt"}};
			for (String[] lip : lips) {
				String what = "minecraft:" + lip[0] + " replace minecraft:" + lip[1];
				terrain(t + 0.4f, alongFill(alongX, c, n0 - 10, n0 - 3, by - 3, by + 1, what));
				terrain(t + 0.4f, alongFill(alongX, c, n1 + 3, n1 + 10, by - 3, by + 1, what));
			}
			int mid = (int) Math.floor(nc);
			if (Math.floorMod(c, 7) == 0) {
				int w = r.integer(-(int) (hw * 0.6), (int) (hw * 0.6));
				terrain(t + 0.5f, alongFill(alongX, c, mid + w - 1, mid + w + 1, y0, y0, "minecraft:magma_block"));
			}
			if (Math.floorMod(c, 11) == 0) {
				terrain(t + 0.6f, alongFill(alongX, c, mid, mid, y0, y0, "minecraft:lava"));
			}
			if (Math.floorMod(c, 4) == 0) {
				int lip = r.next() < 0.5 ? n0 - r.integer(2, 8) : n1 + r.integer(2, 8);
				int x = alongX ? c : lip, z = alongX ? lip : c;
				float dt = (float) r.uniform(0.3, 2.0);
				terrain(t + dt, surf(x, z, "setblock ~ ~ ~ minecraft:fire keep"));
			}
			if (Math.floorMod(c, 9) == 0) {
				int x = alongX ? c : mid, z = alongX ? mid : c;
				double pitch = r.uniform(0.5, 0.75);
				terrain(t, f("playsound minecraft:block.stone.break block @a %d %d %d 4 %.2f", x, by, z, pitch));
			}
		}
	}

	/** The earth the hull shoves aside, heaped along both its sides for the stretch a0..a1 along it. */
	private void dfBerms(Rng r, Downfall.Geo g, double a0, double a1) {
		Downfall.Pose rest = g.pose(Downfall.DF_REST);
		for (double a = a0; a < a1; a += 6.0) {
			for (double side : new double[] {-1.0, 1.0}) {
				for (double e = 4.0; e < 64.0; e += 6.0) {
					double ja = a + r.uniform(-2.5, 2.5), je = e + r.uniform(-2.5, 2.5);
					double x = ja + Downfall.DF_XP;
					double hw = Math.max(Math.max(Downfall.msHalfW(x - 7.0), Downfall.msHalfW(x)), Downfall.msHalfW(x + 7.0));
					double[] q = rest.world(x, 0.0, side * (hw + je));
					int bx = (int) Math.floor(q[0]), bz = (int) Math.floor(q[2]);
					double lump = 0.75 + 0.5 * Downfall.vnoise(q[0], q[2], 18.0, g.seed ^ 0x77);
					double ends = Math.min(Math.min(Math.max((ja + 80.0) / 40.0, 0.0), 1.0), Math.min(Math.max((Downfall.DF_BERM_END - ja) / 40.0, 0.0), 1.0));
					boolean reach = je < 40.0 + 24.0 * Downfall.vnoise(q[0], q[2], 30.0, g.seed ^ 0x99);
					int h = round(Downfall.bermH(x, je) * lump * ends * (reach ? 1.0 : 0.0));
					float ts = g.sunkBy(x, 0.6);
					if (h >= 1) {
						String blk = pickOf(r, Downfall.DF_BERM_BODY);
						int rr = r.integer(3, 5);
						terrain(ts, surf(bx, bz, f("fill ~-%d ~-4 ~-%d ~%d ~%d ~%d minecraft:%s replace minecraft:water", rr, rr, rr - 1, h - 1, rr - 1, blk)));
						terrain(ts, surf(bx, bz, f("fill ~-%d ~ ~-%d ~%d ~%d ~%d minecraft:%s keep", rr, rr, rr - 1, h - 1, rr - 1, blk)));
						if (h >= 3 && r.next() < 0.45) {
							String cap = pickOf(r, "gravel", "cobblestone", "coarse_dirt");
							int c = r.integer(1, 2);
							terrain(ts, surf(bx, bz, f("fill ~-%d ~ ~-%d ~%d ~%d ~%d minecraft:%s keep", c, c, c, r.integer(0, 1), c, cap)));
						}
					}
				}
			}
		}
	}

	/** Earth spilling back off the heaps against the hull as it settles: n falling blocks. */
	private void dfSpills(Rng r, Downfall.Geo g, int n) {
		Downfall.Pose rest = g.pose(Downfall.DF_REST);
		float t0 = Downfall.DF_FALL1 + Downfall.DF_SLIDE;
		for (int i = 0; i < n; i++) {
			double x = r.uniform(-80.0, Downfall.DF_BERM_END) + Downfall.DF_XP;
			double side = r.next() < 0.5 ? -1.0 : 1.0;
			double e = 14.0 + r.uniform(-4.0, 6.0);
			double[] q = rest.world(x, 0.0, side * (Downfall.msHalfW(x) + e));
			double ix = -rest.d()[0] * side, iz = -rest.d()[2] * side;
			double sp = r.uniform(0.15, 0.45);
			String blk = pickOf(r, Downfall.DF_BERM_BODY);
			float tl = Math.max(t0 + (float) r.uniform(0.6, Downfall.DF_SETTLE + 1.5), g.sunkBy(x, 0.6) + 0.3f);
			double y = g.by + Downfall.bermH(x, e) + 1.0;
			terrain(tl, f("summon minecraft:falling_block %.1f %.1f %.1f {BlockState:{Name:\"minecraft:%s\"},Time:1,DropItem:0b,Motion:[%.3fd,0.15d,%.3fd]}", q[0], y, q[2], blk, ix * sp, iz * sp));
		}
	}

	/** Whatever stood on the land under the hull, from a0 to a1 along from the stern's pivot, crushed by it as it came down there. */
	private void dfSwallowed(Rng r, Downfall.Geo g, double a0, double a1) {
		Downfall.Pose rest = g.pose(Downfall.DF_REST);
		int by = hit.getY();
		String[] ground = {"coarse_dirt", "gravel", "coarse_dirt", "rooted_dirt", "cobblestone", "tuff"};
		String[] rubble = {"cobblestone", "blackstone", "basalt", "cobbled_deepslate", "gravel"};
		for (double a = a0; a < Math.min(a1, 1040.0); a += 8.0) {
			double x = a + Downfall.DF_XP;
			double hw = Downfall.msHalfW(x) - 4.0;
			float ts = Math.max(g.sunkBy(x - 4.0, 0.0), g.sunkBy(x + 4.0, 0.0)) + 0.1f;
			double inner = Downfall.slot(a)[0] + 16.0;
			for (double z = -hw; z <= hw; z += 8.0) {
				double[] q = rest.world(x, 0.0, z);
				int bx = (int) Math.floor(q[0] + r.uniform(-2.0, 2.0)), bz = (int) Math.floor(q[2] + r.uniform(-2.0, 2.0));
				int rr = r.integer(4, 5);
				if (Math.abs(z) > hw - 14.0 * Downfall.vnoise(q[0], q[2], 20.0, g.seed ^ 0x5d)) {
					continue;
				}
				int s1 = rr - 1;
				spareTerrain(ts, surf(bx, bz, f("fill ~-%d ~16 ~-%d ~%d ~1 ~%d minecraft:air", rr, rr, s1, s1)));
				int k;
				if (a < Downfall.DF_REAL_A) {
					int lv = by + 1 + (int) Math.min(Math.max(Math.abs(z) - inner, 0.0) * 0.28 + Math.max(a - 110.0, 0.0) * 0.3 + 3.0 * Downfall.vnoise(q[0], q[2], 24.0, g.seed ^ 0x31), 24.0);
					spareTerrain(ts, surf(bx, bz, f("fill ~-%d ~ ~-%d ~%d %d ~%d minecraft:air", rr, rr, s1, lv, s1)));
					k = 0;
				} else {
					boolean crater = r.next() < 0.12;
					k = 1 + round(5.0 * Downfall.vnoise(q[0], q[2], 40.0, g.seed ^ 0x6b)) + (crater ? 3 + (int) (4.0 * r.next()) : 0);
					spareTerrain(ts, surf(bx, bz, f("fill ~-%d ~ ~-%d ~%d ~-%d ~%d minecraft:air", rr, rr, s1, k, s1)));
				}
				String gr = ground[(int) (r.next() * ground.length) % ground.length];
				float tl = ts + 0.5f;
				spareTerrain(tl, surf(bx, bz, f("fill ~-%d ~-%d ~-%d ~%d ~-%d ~%d minecraft:%s replace #minecraft:dirt", rr, k + 4, rr, s1, Math.max(k, 1), s1, gr)));
				if (r.next() < 0.35) {
					String rb = rubble[(int) (r.next() * rubble.length) % rubble.length];
					int dx = (int) (r.next() * 6.0) - 3, dz = (int) (r.next() * 6.0) - 3;
					int hgt = (int) (r.next() * 2.0);
					int dz2 = dz + (int) (r.next() * 2.0);
					spareTerrain(tl, surf(bx, bz, f("fill ~%d ~ ~%d ~%d ~%d ~%d minecraft:%s", dx, dz, dx + 1, hgt, dz2, rb)));
				}
			}
		}
	}

	/** The wreck strewn round it: heaps along the gouge's lips, and the pieces lying where the black hole will tear them up. */
	private void dfWreck(Rng r, Downfall.Geo g) {
		float t = Downfall.DF_FALL1 + Downfall.DF_SLIDE + 0.3f;
		String[] wreck = {"polished_blackstone", "polished_deepslate", "obsidian", "deepslate_tiles"};
		for (int i = 0; i < Downfall.DFD_N; i++) {
			Downfall.Torn tn = g.torn(i);
			if (tn.wreck()) {
				String blk = pickOf(r, wreck);
				int y = g.ground(tn.x(), tn.z()) + 1;
				if (tn.big()) {
					terrain(t + 0.2f, f("fill %d %d %d %d %d %d minecraft:%s", tn.x() - 1, y, tn.z() - 1, tn.x(), y + 1, tn.z(), blk));
				} else {
					terrain(t + 0.2f, f("setblock %d %d %d minecraft:%s", tn.x(), y, tn.z(), blk));
				}
			}
		}
		Downfall.Pose rest = g.pose(Downfall.DF_FALL1 + Downfall.DF_SLIDE);
		for (int k = 0; k < 28; k++) {
			double x = r.uniform(-560.0, -100.0);
			double z = r.uniform(78.0, 115.0) * (k % 2 == 0 ? 1.0 : -1.0);
			double[] q = rest.world(x, 0.0, z);
			if (Math.hypot(q[0] - g.ps[0], q[2] - g.ps[1]) < 100.0) {
				continue;
			}
			int s = r.pick(1, 1, 2);
			float dt = (float) r.uniform(0.0, 0.8);
			dfPile(r, (int) Math.floor(q[0]), (int) Math.floor(q[2]), t + dt, s);
		}
	}

	/** The black hole's crater: a bowl falling away steeper towards its middle, dug in layers of three, each a ragged disc. */
	private void dfCrater(Rng r, double rCap, float t0, float dt) {
		int by = hit.getY();
		for (int d = 0; d < Downfall.DF_CRATER_D; d += 3) {
			double rr = Math.min(Downfall.DF_CRATER_R * Math.pow(1.0 - (double) d / Downfall.DF_CRATER_D, 1.0 / 1.6), rCap);
			if (rr >= 3.0) {
				float tl = t0 + dt * d / Downfall.DF_CRATER_D;
				for (String c : fillCmds(rects(r, (int) rr, 0.14), by - d - 2, by - d, "air", null, 0)) {
					terrain(tl, c);
				}
			}
		}
	}

	private void dfHoleTear(Rng r, Downfall.Geo g) {
		float t = Downfall.DF_OPEN;
		int by = hit.getY();
		for (int i = 0; i < Downfall.DFD_N; i++) {
			Downfall.Torn tn = g.torn(i);
			float tl = t + tn.t();
			int gy = g.ground(tn.x(), tn.z());
			int y = tn.wreck() ? gy + 1 : gy - (tn.big() ? 1 : 0);
			if (tn.big()) {
				terrain(tl, f("fill %d %d %d %d %d %d minecraft:air", tn.x() - 1, y, tn.z() - 1, tn.x(), y + 1, tn.z()));
			} else {
				terrain(tl, f("setblock %d %d %d minecraft:air", tn.x(), y, tn.z()));
			}
			if (i % 6 == 0) {
				terrain(tl, f("particle minecraft:block{block_state:\"minecraft:blackstone\"} %d %d %d 0.8 0.3 0.8 0.3 20 force", tn.x(), by + 1, tn.z()));
			}
		}
		dfCrater(r, 44.0, t + 0.4f, 2.0f);
	}

	/** The land dragged round into spiral arms, from the outside in. */
	private void dfHoleArms(Rng r, int bx, int bz) {
		float t = Downfall.DF_OPEN;
		String[] arms = {"blackstone", "basalt", "sculk", "smooth_basalt", "crying_obsidian"};
		String[] lips = {"gravel", "coarse_dirt", "cobblestone", "blackstone"};
		double a0 = r.uniform(0.0, 2.0 * Math.PI);
		for (int arm = 0; arm < 4; arm++) {
			int lastX = Integer.MIN_VALUE, lastZ = Integer.MIN_VALUE;
			for (int i = 0; i < 150; i++) {
				double u = i / 149.0;
				double rr = 86.0 + 64.0 * u;
				double a = a0 + arm * Math.PI / 2.0 + Math.log(rr / 86.0) * 2.6 + r.uniform(-0.03, 0.03);
				int x = bx + round(Math.cos(a) * rr), z = bz + round(Math.sin(a) * rr);
				if (x == lastX && z == lastZ) {
					continue;
				}
				lastX = x;
				lastZ = z;
				String blk = pickOf(r, arms);
				float tl = t + 0.6f + (float) (1.0 - u) * 5.0f;
				int deep = u < 0.7 ? 3 : 2;
				terrain(tl, surf(x, z, f("fill ~-1 ~-%d ~-1 ~1 ~-1 ~1 minecraft:air", deep)));
				for (String tag : new String[] {"#minecraft:dirt", "#minecraft:base_stone_overworld"}) {
					terrain(tl + 0.05f, surf(x, z, f("fill ~-1 ~-1 ~-1 ~1 ~-1 ~1 minecraft:%s replace %s", blk, tag)));
				}
				if (i % 2 == 0) {
					int ox = bx + round(Math.cos(a) * (rr + 3.0)), oz = bz + round(Math.sin(a) * (rr + 3.0));
					String lip = pickOf(r, lips);
					terrain(tl + 0.1f, surf(ox, oz, f("fill ~-1 ~ ~-1 ~1 ~%d ~1 minecraft:%s keep", u < 0.5 ? 1 : 0, lip)));
				}
			}
		}
	}

	/** Rubble: the ground and the wreck the hole threw back as it collapsed, in heaps in the crater and along the slot, and a lip round the rim. */
	private void dfRubble(Rng r, Downfall.Geo g, float t) {
		String[] rubble = {"gravel", "cobblestone", "coarse_dirt", "blackstone", "cobbled_deepslate", "tuff"};
		String[] wreck = {"polished_blackstone", "deepslate_tiles", "obsidian"};
		java.util.function.Consumer<double[]> heap = q -> {
			int x = (int) Math.floor(q[0]), z = (int) Math.floor(q[1]);
			int s = (int) q[2], h = (int) q[3];
			float dt = (float) q[4];
			String a = pickOf(r, rubble);
			String b = r.next() < 0.25 ? pickOf(r, wreck) : pickOf(r, rubble);
			terrain(t + dt, surf(x, z, f("fill ~-%d ~ ~-%d ~%d ~%d ~%d minecraft:%s keep", s, s, s, h, s, a)));
			if (s > 1) {
				int s2 = s / 2, h2 = h + 1;
				terrain(t + dt + 0.05f, surf(x, z, f("fill ~-%d ~ ~-%d ~%d ~%d ~%d minecraft:%s keep", s2, s2, s2, h2, s2, b)));
			}
		};
		for (int i = 0; i < 70; i++) {
			double a = r.uniform(0.0, 2.0 * Math.PI);
			double rr = Downfall.DF_CRATER_R * Math.sqrt(r.next()) * 0.9;
			int s = r.integer(1, 4), h = r.integer(0, 2);
			double dt = r.next();
			heap.accept(new double[] {g.ps[0] + Math.cos(a) * rr, g.ps[1] + Math.sin(a) * rr, s, h, dt});
		}
		for (int i = 0; i < 90; i++) {
			double a = r.uniform(40.0, Downfall.DF_REAL_A - 10.0);
			double[] sl = Downfall.slot(a);
			double foot = Math.max(sl[0] - sl[1] * Downfall.DF_SLOPE, 4.0);
			double side = r.next() < 0.5 ? -1.0 : 1.0;
			double b = r.next() < 0.6 ? side * (foot - r.uniform(0.0, 5.0)) : r.uniform(-foot, foot);
			double x = g.ps[0] + g.hf[0] * a - g.hf[1] * b, z = g.ps[1] + g.hf[1] * a + g.hf[0] * b;
			int s = r.integer(1, 3), h = r.integer(0, 3);
			double dt = r.next();
			heap.accept(new double[] {x, z, s, h, dt});
		}
		for (int k = 0; k < 64; k++) {
			double a = k / 64.0 * 2.0 * Math.PI + r.uniform(-0.04, 0.04);
			double rr = Downfall.DF_CRATER_R + r.uniform(2.0, 9.0);
			int s = r.integer(2, 4);
			double dt = r.next() * 0.5;
			heap.accept(new double[] {g.ps[0] + Math.cos(a) * rr, g.ps[1] + Math.sin(a) * rr, s, 1, dt});
		}
	}

	/** The site's ground, scarred: patches over the crater, the slot and the gouge of scorched stone, blackstone, basalt, tuff, coarse dirt or gravel. */
	private void dfScar(Rng r, Downfall.Geo g, float t, int side) {
		int seed = g.seed;
		double skid = Math.hypot(g.ps[0] - g.c0[0], g.ps[1] - g.c0[1]);
		double back = Math.min((g.c0[0] - g.ps[0]) * g.hf[0] + (g.c0[1] - g.ps[1]) * g.hf[1], 0.0) - 60.0;
		for (double a = Math.min(-Downfall.DF_CRATER_R - 30.0, back); a < Downfall.DF_REAL_A + 10.0; a += 7.0) {
			double b0 = side == 0 ? -190.0 : 0.0, b1 = side == 0 ? 0.0 : 190.0;
			for (double b = b0; b < b1; b += 7.0) {
				double ja = a + r.uniform(-2.5, 2.5), jb = b + r.uniform(-2.5, 2.5);
				double x = g.ps[0] + g.hf[0] * ja - g.hf[1] * jb, z = g.ps[1] + g.hf[1] * ja + g.hf[0] * jb;
				double rr = Math.hypot(ja, jb);
				boolean inSlot = ja >= -80.0 && ja < Downfall.DF_REAL_A && Downfall.stepDepth(Downfall.slot(ja)[0] + 4.0, 0, jb) >= 0;
				double dx = (g.ps[0] - g.c0[0]) / Math.max(skid, 1.0), dz = (g.ps[1] - g.c0[1]) / Math.max(skid, 1.0);
				double ra = (x - g.c0[0]) * dx + (z - g.c0[1]) * dz;
				double rb = Math.abs((z - g.c0[1]) * dx - (x - g.c0[0]) * dz);
				boolean inSkid = skid > 2.0 && ra >= -10.0 && ra < skid + 10.0 && rb < Downfall.DF_SKID_W + 6.0;
				boolean atStrike = Math.hypot(x - g.c0[0], z - g.c0[1]) < 58.0;
				if (rr < Downfall.DF_CRATER_R + 26.0 || inSlot || inSkid || atStrike) {
					double v = Downfall.vnoise(x, z, 26.0, seed);
					double w = Downfall.vnoise(x, z, 9.0, seed ^ 0x5bd1);
					double hot = Math.max(1.0 - rr / 70.0, 0.0);
					String blk;
					if (hot > 0.2 && w > 0.62) {
						blk = "obsidian";
					} else if (hot > 0.1 && w < 0.08) {
						blk = "magma_block";
					} else if (v < 0.16) {
						blk = "coarse_dirt";
					} else if (v < 0.3) {
						blk = "gravel";
					} else if (v < 0.46) {
						blk = "tuff";
					} else if (v < 0.6) {
						blk = "blackstone";
					} else if (v < 0.72) {
						blk = "basalt";
					} else if (v < 0.84) {
						blk = "deepslate";
					} else if (w > 0.5) {
						blk = "smooth_basalt";
					} else {
						blk = "cobbled_deepslate";
					}
					for (String tag : new String[] {"#minecraft:base_stone_overworld", "#minecraft:dirt", "minecraft:blackstone"}) {
						spareTerrain(t, surf((int) Math.floor(x), (int) Math.floor(z), f("fill ~-3 ~-3 ~-3 ~3 ~-1 ~3 minecraft:%s replace %s", blk, tag)));
					}
				}
			}
		}
	}

	/** It collapses: the shaft bored to bedrock, lined, and what it was still holding thrown out over the land. */
	private void dfHoleCollapse(Rng r, Downfall.Geo g, int floorY, int bowlD, int part) {
		int by = hit.getY();
		float tc = Downfall.DF_OPEN + Downfall.DF_LIFE;
		int yHi = by - bowlD;
		int i = 0;
		int steps = Math.max((yHi - floorY) / 4 + 1, 1);
		while (yHi >= floorY) {
			if (i * 3 / steps == part) {
				int rr = Math.max(round(laser.shaftR - i * 0.2), laser.shaftMin);
				float ts = tc + 0.1f + i * 0.06f;
				dig(r, rr, Math.max(yHi - 3, floorY), yHi, ts, laser.shaftRough, 1);
				mottle(r, rr, Math.max(yHi - 3, floorY), yHi, ts, 3);
			}
			yHi -= 4;
			i++;
		}
		if (part < 2) {
			return;
		}
		for (int k = 0; k < laser.bottom.length; k++) {
			int[] b = laser.bottom[k];
			for (String c : discCmds(r, b[0], floorY + b[1], floorY + b[2], laser.bottomBlock[k], 0.0, null)) {
				terrain(tc + 0.2f + i * 0.06f + 0.1f * k, c);
			}
		}
		String[] flung = {"blackstone", "polished_deepslate", "obsidian", "crying_obsidian", "cobbled_deepslate"};
		double hy = by + Downfall.DF_HOLE_H;
		for (int n = 0; n < 50; n++) {
			double a = r.uniform(0.0, 2.0 * Math.PI);
			double rr = r.uniform(8.0, 20.0);
			double x = g.ps[0] + Math.cos(a) * rr, z = g.ps[1] + Math.sin(a) * rr;
			double sp = r.uniform(1.2, 2.4);
			double vx = Math.cos(a) * sp, vz = Math.sin(a) * sp;
			double vy = r.uniform(0.3, 1.0);
			String blk = pickOf(r, flung);
			terrain(tc + 0.05f, f("summon minecraft:falling_block %.2f %.2f %.2f {BlockState:{Name:\"minecraft:%s\"},Time:1,DropItem:0b,Motion:[%.3fd,%.3fd,%.3fd]}", x, hy, z, blk, vx, vy, vz));
		}
	}

	/** The black hole: its crater and torn blocks, the spiral arms, the charring and the collapse (strike.rs df_hole), in stages. */
	private void dfHole(Rng r, Downfall.Geo g, int floorY, int stage) {
		float t = Downfall.DF_OPEN;
		cx = (int) Math.floor(g.ps[0]);
		cz = (int) Math.floor(g.ps[1]);
		if (stage == 0) {
			dfHoleTear(r, g);
		}
		if (stage == 1) {
			dfHoleArms(r, cx, cz);
		}
		if (stage == 2) {
			dfCrater(r, Double.POSITIVE_INFINITY, t + 8.3f, 2.4f);
		}
		if (stage == 6) {
			dfRubble(r, g, t + 10.7f);
		}
		if (stage == 7 || stage == 8) {
			dfScar(r, g, t + 10.9f, stage - 7);
		}
		if (stage >= 3 && stage < 6) {
			dfHoleCollapse(r, g, floorY, Downfall.DF_CRATER_D, stage - 3);
		}
	}

	/** Everything Downfall does to the land, planned as the original does: each stage worked out just before it starts. */
	private void dfTerrain(Rng p, Downfall.Geo g, int floorY, int sky) {
		for (int[] fl : Downfall.forceload(g, me)) {
			command(0.0f, "forceload add " + fl[0] + " " + fl[1] + " " + fl[2] + " " + fl[3]);
			command(laser.length - 0.2f, "forceload remove " + fl[0] + " " + fl[1] + " " + fl[2] + " " + fl[3]);
		}
		// the chunks: each a crater where it lands, the chunk lying in it, burning
		for (int i = 0; i < Downfall.DF_CHUNKS; i++) {
			double[] land = g.chunkLand(i);
			if (land != null) {
				int x = (int) Math.floor(land[0]), z = (int) Math.floor(land[1]);
				float tl = (float) land[2];
				Rng st = stage(p);
				at(tl - 0.4f, () -> {
					meteorCrater(st, x, z, 1, tl);
					dfPile(st, x, z, tl + 0.25f, 1);
				});
			}
		}
		// the crash: the stern's crater, the land round where it comes to rest levelled, and the gouge it ploughs
		Rng s1 = stage(p);
		at(Downfall.DF_FALL1 - 0.3f, () -> dfImpact(s1, g, sky));
		Rng s2 = stage(p);
		at(Downfall.DF_FALL1 + 0.6f, () -> dfLevel(s2, g, sky));
		double skid = Math.hypot(g.ps[0] - g.c0[0], g.ps[1] - g.c0[1]);
		if (skid > 2.0) {
			double dx = (g.ps[0] - g.c0[0]) / skid, dz = (g.ps[1] - g.c0[1]) / skid;
			for (double d0 = 0.0; d0 < skid; ) {
				double d1 = Math.min(d0 + 15.0, skid), a0 = d0;
				float t0 = Downfall.skidT(d0 / skid);
				Rng st = stage(p);
				at(t0 - 0.3f, () -> dfCut(st, g.c0[0], g.c0[1], dx, dz, a0, d1, null,
					d -> new double[] {Downfall.DF_SKID_W, Downfall.skidDepth(d / skid), Downfall.skidT(d / skid)}));
				d0 = d1;
			}
		}
		// it buries itself: the ground it displaced heaped up along its sides, spilling back against it, and the ground it sank into carved out from under it
		double ba = -80.0;
		for (int i = 0; ba < Downfall.DF_BERM_END; i++) {
			double bb = Math.min(ba + Downfall.DF_BERM_STRETCH, Downfall.DF_BERM_END), a0 = ba;
			Rng st = stage(p);
			at(Downfall.DF_FALL1 - 0.4f + i * 0.1f, () -> dfBerms(st, g, a0, bb));
			ba = bb;
		}
		Rng s3 = stage(p);
		at(Downfall.DF_FALL1 + Downfall.DF_SLIDE, () -> dfSpills(s3, g, 70));
		Rng s4 = stage(p);
		at(Downfall.DF_FALL1 + Downfall.DF_SLIDE + 0.1f, () -> dfSpills(s4, g, 70));
		for (double x0 = -80.0; x0 < Downfall.DF_REAL_A; ) {
			double x1 = Math.min(x0 + 16.0, Downfall.DF_REAL_A), xa = x0;
			float ts = Math.max(g.sunkBy(xa + Downfall.DF_XP, 0.55), g.sunkBy(x1 + Downfall.DF_XP, 0.55));
			Rng st = stage(p);
			at(Downfall.DF_FALL1 - 0.35f, () -> dfCut(st, g.ps[0], g.ps[1], g.hf[0], g.hf[1], xa, x1, ts, a -> {
				double[] sl = Downfall.slot(a);
				return new double[] {sl[0], sl[1], Downfall.DF_FALL1};
			}));
			x0 = x1;
		}
		for (double a0 = -80.0; a0 < 1040.0; ) {
			double a1 = a0 + Downfall.DF_CRUSH_STRETCH, aa = a0;
			Rng st = stage(p);
			at(Downfall.DF_FALL1 - 0.3f + (float) (a0 + 80.0) / 1000.0f, () -> dfSwallowed(st, g, aa, a1));
			a0 = a1;
		}
		// the pieces it shed as it fell, where they came down near the crash
		for (int i = 0; i < Downfall.DF_SHED; i++) {
			double[] sl = g.shedLand(i);
			if (sl[3] == 1 && Math.hypot(sl[0] - me.x, sl[1] - me.z) > 80.0 && Math.hypot(sl[0] - g.ps[0], sl[1] - g.ps[1]) < 700.0) {
				int x = (int) Math.floor(sl[0]), z = (int) Math.floor(sl[1]);
				float tl = (float) sl[2];
				Rng st = stage(p);
				at(tl - 0.4f, () -> {
					meteorCrater(st, x, z, 0, tl);
					dfPile(st, x, z, tl + 0.2f, 1);
				});
			}
		}
		Rng w = stage(p);
		at(Downfall.DF_FALL1 + Downfall.DF_SLIDE + 0.2f, () -> dfWreck(w, g));
		// the black hole: its crater and the land dragged into spiral arms round it, the blocks it tears up, the shaft its collapse bores to bedrock
		int[] stages = {0, 1, 2, 6, 7, 8};
		float[] times = {Downfall.DF_OPEN - 0.3f, Downfall.DF_OPEN + 0.2f, Downfall.DF_OPEN + 5.0f, Downfall.DF_OPEN + 5.05f, Downfall.DF_OPEN + 5.1f, Downfall.DF_OPEN + 5.15f};
		for (int k = 0; k < stages.length; k++) {
			int sg = stages[k];
			Rng st = stage(p);
			at(times[k], () -> dfHole(st, g, floorY, sg));
		}
		for (int k = 0; k < 3; k++) {
			int sg = 3 + k;
			Rng st = stage(p);
			at(Downfall.DF_OPEN + Downfall.DF_LIFE - 0.3f + 0.05f * k, () -> dfHole(st, g, floorY, sg));
		}
	}

	/** The crater where the beam first comes down: the land above it vaporised, the ground charred, a bowl, and a shaft to bedrock. */
	private void mothershipCrater(Rng p, int by, int floorY, int sky) {
		float t = MS_HIT;
		Rng s1 = stage(p), s2 = stage(p), s3 = stage(p);
		at(t - 0.1f, () -> {
			for (int band = 0; band < 2; band++) {
				int y0 = by + 1 + band * 20;
				if (y0 > sky) {
					break;
				}
				disc(s1, t + 0.1f + band * 0.1f, 34, y0, Math.min(y0 + 19, sky), "air", 0.12, null);
			}
			clearAbove(s1, t + 0.3f, 34, by + 41, sky, 0.12);
			for (Laser.Row row : laser.scorch) {
				for (int[] q : rects(s1, row.radius(), row.rough())) {
					float dt = (float) s1.next() * 1.6f;
					fill(t + 0.4f + dt, q[0], by - 3, q[1], q[2], by + 1, q[3], row.block(), row.replaces());
				}
			}
		});
		at(t + 0.1f, () -> {
			for (int d = 0; d < laser.bowlD; d += 2) {
				int r = Math.max((int) (laser.bowlR * Math.sqrt(1.0 - d / (laser.bowlD + 0.5))), 3);
				float tl = t + 0.3f + d * 0.09f;
				dig(s2, r, by - d - 1, by - d, tl, laser.bowlRough, 2);
				mottle(s2, r, by - d - 1, by - d, tl, 12);
				groundSound(tl, "block.stone.break", 8, (float) s2.uniform(0.55, 0.85));
			}
			disc(s2, t + 1.8f, laser.bowlR - 4, by - laser.bowlD, by - laser.bowlD + 1, laser.floorBlock, laser.floorRough, laser.floorReplaces);
		});
		at(t + 0.4f, () -> {
			int yHi = by - laser.bowlD;
			int i = 0;
			while (yHi >= floorY) {
				int r = Math.max(round(laser.shaftR - i * 0.25), laser.shaftMin);
				float ts = t + 0.5f + i * 0.05f;
				dig(s3, r, Math.max(yHi - 3, floorY), yHi, ts, laser.shaftRough, 1);
				mottle(s3, r, Math.max(yHi - 3, floorY), yHi, ts, 3);
				if (i % 3 == 0) {
					groundSound(ts, yHi < 0 ? "block.deepslate.break" : "block.stone.break", 7, (float) s3.uniform(0.5, 0.8));
					command(ts, f("particle minecraft:lava %s %d %s 2 1 2 0 12 force", num(hit.getX() + 0.5), yHi, num(hit.getZ() + 0.5)));
				}
				yHi -= 4;
				i++;
			}
			for (int j = 0; j < laser.bottom.length; j++) {
				int[] b = laser.bottom[j];
				disc(s3, t + 0.6f + i * 0.05f + 0.1f * j, b[0], floorY + b[1], floorY + b[2], laser.bottomBlock[j], 0.0, null);
			}
		});
	}

	private static final String[] TRENCH_NATURAL = {"#base_stone_overworld", "#dirt", "#sand", "gravel", "#terracotta"};
	/** (half-width, top, bottom) of each step of the cut, from the target's block down; the end shallows out. */
	private static final int[][] TRENCH_STEPS = {{7, 0, -5}, {5, -6, -11}, {3, -12, -16}};

	/** A fill across one column of the trench, along whichever of x and z it runs along most. */
	private void trenchFill(float t, boolean alongX, int c, int n0, int n1, int y0, int y1, String state, String only) {
		int lo = Math.min(n0, n1), hi = Math.max(n0, n1);
		if (alongX) {
			fill(t, c, y0, lo, c, y1, hi, state, only);
		} else {
			fill(t, lo, y0, c, hi, y1, c, state, only);
		}
	}

	/** The stretch d0..d1 blocks along the trench: each column cut the moment the beam reaches it. */
	private void trench(Rng rng, double d0, double d1, double ax, double az, int sky) {
		int by = hit.getY();
		String prim = laser.lining[0];
		boolean alongX = Math.abs(ax) >= Math.abs(az);
		double m = alongX ? ax : az, n = alongX ? az : ax;
		double pm = alongX ? point.x : point.z, pn = alongX ? point.z : point.x;
		double ma = pm + m * d0, mb = pm + m * d1;
		int cLo = (int) Math.floor(Math.min(ma, mb) - 0.5) - 1, cHi = (int) Math.ceil(Math.max(ma, mb) - 0.5) + 1;
		for (int c = cLo; c <= cHi; c++) {
			double d = (c + 0.5 - pm) / m;
			if (d < d0 || d >= d1) {
				continue;
			}
			float t = msWhen(d / TRENCH_L);
			double nc = pn + n * d;
			java.util.function.DoubleFunction<int[]> span = hw -> {
				double e = hw / Math.abs(m);
				return new int[] {(int) Math.ceil(nc - e - 0.5), (int) Math.floor(nc + e - 0.5)};
			};
			int steps = d > 95.0 ? 1 : d > 89.0 ? 2 : 3;
			int deepest = by;
			for (int s = 0; s < steps; s++) {
				int[] st = TRENCH_STEPS[s];
				int[] w = span.apply(st[0]);
				int y0 = by + st[2], y1 = by + st[1];
				for (String tag : TRENCH_NATURAL) {
					trenchFill(t - 0.05f, alongX, c, w[0] - 2, w[0] - 1, y0 - 1, y1, prim, tag);
					trenchFill(t - 0.05f, alongX, c, w[1] + 1, w[1] + 2, y0 - 1, y1, prim, tag);
					trenchFill(t - 0.05f, alongX, c, w[0] - 1, w[1] + 1, y0 - 1, y0 - 1, prim, tag);
				}
				trenchFill(t, alongX, c, w[0], w[1], y0, y1, "air", null);
				deepest = y0;
			}
			// everything standing over it up to the sky: the beam cuts a slot through a mountain in its way
			int[] top = span.apply(9.0);
			trenchFill(t, alongX, c, top[0], top[1], by + 1, sky, "air", null);
			for (int i = 0; i < 2; i++) {
				// patches of the other linings over the fused walls
				int[] st = TRENCH_STEPS[Math.min((int) (rng.next() * steps), steps - 1)];
				int[] w = span.apply(st[0]);
				int side = rng.next() < 0.5 ? w[0] - 1 : w[1] + 1;
				int y = rng.integer(by + st[2] - 1, by + st[1]);
				float total = 0;
				for (int j = 1; j < laser.lining.length; j++) {
					total += laser.share[j];
				}
				float left = (float) rng.next() * total;
				String blk = laser.lining[laser.lining.length - 1];
				for (int j = 1; j < laser.lining.length; j++) {
					if (left < laser.share[j]) {
						blk = laser.lining[j];
						break;
					}
					left -= laser.share[j];
				}
				trenchFill(t + 0.05f, alongX, c, side, side, y - 1, y + 1, blk, prim);
			}
			int[] lip = span.apply(7.0);
			for (Laser.Row row : laser.scorch) {
				// the ground along its lips charred
				trenchFill(t + 0.3f, alongX, c, lip[0] - 12, lip[0] - 3, by - 3, by + 1, row.block(), row.replaces());
				trenchFill(t + 0.3f, alongX, c, lip[1] + 3, lip[1] + 12, by - 3, by + 1, row.block(), row.replaces());
			}
			if (Math.floorMod(c, 5) == 0) {
				// molten rock pooling along the floor
				int mid = (int) Math.floor(nc);
				trenchFill(t + 0.6f, alongX, c, mid, mid, deepest, deepest, "lava", null);
			}
			if (Math.floorMod(c, 3) == 0) {
				// fires catching along the lips
				int edge = rng.next() < 0.5 ? lip[0] - rng.integer(2, 6) : lip[1] + rng.integer(2, 6);
				float dt = (float) rng.uniform(0.2, 1.6);
				surfCommand(t + dt, alongX ? c : edge, alongX ? edge : c, "setblock ~ ~ ~ minecraft:fire keep");
			}
			if (Math.floorMod(c, 4) == 0) {
				int mid = (int) Math.floor(nc);
				double pitch = rng.uniform(0.5, 0.8);
				command(t, f("playsound minecraft:block.stone.break block @a %d %d %d 3 %.2f", alongX ? c : mid, by, alongX ? mid : c, pitch));
			}
		}
	}

	/** Runs a command exactly as the original sends it, with the server's authority. */
	private void command(float t, String text) {
		at(t, () -> runCommand(text));
	}

	private void runCommand(String text) {
		CommandSourceStack source = level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput();
		try {
			level.getServer().getCommands().getDispatcher().execute(text, source);
		} catch (CommandSyntaxException e) {
			// nothing to kill, or ground that is not loaded, is as the original has it; anything else is a mistake
			String why = String.valueOf(e.getMessage());
			if (!why.contains("No entity") && !why.contains("not loaded") && !why.contains("too far away")) {
				OrbitalLaser.LOGGER.warn("a strike command did not run: {} ({})", text, why);
			}
		}
	}

	/** A world-changing command, queued to run within a tick's budget (the original's Act::Cmd). */
	private void terrain(float t, String text) {
		at(t, () -> cmds.add(text));
	}

	/** The same on the spare budget: only when nothing else is waiting (the original's Act::Spare). */
	private void spareTerrain(float t, String text) {
		at(t, () -> spareCmds.add(text));
	}

	private static String surf(int x, int z, String text) {
		return "execute positioned " + x + " 0 " + z + " positioned over motion_blocking_no_leaves run " + text;
	}

	/** The original's surf(): run a command with ~ ~ ~ on the ground at column (x, z). */
	private void surfCommand(float t, int x, int z, String text) {
		command(t, "execute positioned " + x + " 0 " + z + " positioned over motion_blocking_no_leaves run " + text);
	}

	/** A number as Rust prints it: no trailing .0. */
	private static String num(double v) {
		return new java.math.BigDecimal(v).setScale(6, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString();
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
		command(te, f("particle minecraft:flash{color:-1} %s %s %s 0 0 0 0 1 force", x, hy, z));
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
