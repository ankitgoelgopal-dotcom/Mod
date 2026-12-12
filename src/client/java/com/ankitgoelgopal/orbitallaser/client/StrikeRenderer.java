package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.Strike;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** The beam, ground reticle and shockwave rings, as additive geometry. Radii and timings follow strike.wgsl. */
public final class StrikeRenderer {
	private static final int SIDES = 32;
	private static final float FULL = Mth.TWO_PI;
	/** The target of the frame being drawn, for laying flat shapes on the ground. */
	private static Vec3 origin;

	private StrikeRenderer() { }

	public static void render(LevelRenderContext context) {
		Vec3 target = ClientStrike.target;
		if (target == null || StrikePass.working) {
			return;
		}
		Vec3 rel = target.subtract(context.levelState().cameraRenderState.pos);
		float time = ClientStrike.time();
		origin = target;
		PoseStack matrices = context.poseStack();
		matrices.pushPose();
		matrices.translate(rel.x, rel.y, rel.z);
		context.submitNodeCollector().submitCustomGeometry(matrices, RenderTypes.lightning(),
			(pose, out) -> draw(pose, out, time, ClientStrike.seed));
		matrices.popPose();
	}

	private static float smooth(float a, float b, float v) {
		float u = Mth.clamp((v - a) / (b - a), 0, 1);
		return u * u * (3 - 2 * u);
	}

	private static void draw(PoseStack.Pose pose, VertexConsumer out, float time, int seed) {
		float fireTime = time - Strike.FIRE;
		boolean fired = fireTime > 0;
		float charging = fired ? 0 : Mth.clamp(time / Strike.FIRE, 0, 1);

		// designator line while charging
		if (!fired) {
			column(pose, out, 0.07f, 0, 800, 1.0f, 0.08f, 0.04f, charging * (0.7f + 0.3f * Mth.sin(time * 40)));
		}

		// reticle
		float reticle = Math.max(charging, fired ? (float) Math.exp(-fireTime * 2.5) : 0);
		if (reticle > 0.001f) {
			float mix = charging * charging;
			float g = Mth.lerp(mix, 0.05f, 0.9f), b = Mth.lerp(mix, 0.03f, 0.8f);
			float closing = Mth.lerp(1 - (1 - charging) * (1 - charging) * (1 - charging), 30, 5);
			ring(pose, out, closing, 0.35f, 0, 0, g, b, reticle);
			ring(pose, out, 9, 0.22f, 24, time * 0.35f, g, b, reticle);
			ring(pose, out, 14, 0.2f, 12, -time * 0.6f, g, b, reticle * 0.9f);
			ring(pose, out, 3, 0.2f, 0, 0, g, b, reticle);
			if (charging > 0) {
				ring(pose, out, (time * 0.7f % 1) * 30, 0.5f, 0, 0, g, b, reticle * 0.7f);
			}
		}

		boolean godly = ClientStrike.laser == Laser.GODLY;
		if (godly) {
			sigil(pose, out, time);
		}

		if (!fired) {
			return;
		}

		// the crater's glow, widening as it is dug
		float glow = smooth(0, 0.8f, fireTime) * (1 - smooth(10, 20, fireTime));
		if (glow > 0.001f) {
			float reach = (1.2f + 7.5f * (1 - (float) Math.exp(-fireTime * 0.45))) * 1.8f;
			for (float r = 1; r < reach; r += 1.5f) {
				ring(pose, out, r, 0.75f, 0, 0, godly ? 0.75f : 0.35f, godly ? 0.3f : 0.04f, glow * 0.5f * (1 - r / reach));
			}
		}

		// shockwave, then the four slower rings behind it
		float fade = (float) Math.exp(-fireTime * 0.55);
		if (fade > 0.02f) {
			ring(pose, out, fireTime * 62, 2.8f, 0, 0, 0.75f, 0.45f, fade);
		}
		for (int q = 0; q < 4; q++) {
			float age = fireTime - (1.3f + q * 2.2f + 1.5f * hash(seed, q + 41));
			float alpha = (float) Math.exp(-age * 0.8);
			if (age >= 0 && alpha > 0.02f) {
				ring(pose, out, age * (24 + 20 * hash(seed, q + 7)), 1.2f, 0, 0, 0.75f, 0.45f, alpha * 0.9f);
			}
		}

		// the beam: white core, coloured sheath and halo, flaring at the ground
		float beam = smooth(0, 0.1f, fireTime) * (1 - smooth(9, 11, fireTime));
		if (beam <= 0.001f) {
			return;
		}
		float pal = hash(seed, 3.7f);
		if (godly) {
			pillars(pose, out, time, fireTime, beam);
			return;
		}
		float[] tint = pal < 0.34f ? new float[] {0.07f, 0.3f, 1} : pal < 0.67f ? new float[] {1, 0.15f, 0.76f} : new float[] {0.16f, 1, 0.28f};
		float base = 0.9f + 1.1f * (float) Math.exp(-fireTime * 1.3) + 0.2f * Mth.sin(time * 23);
		float[] heights = {0, 3, 6, 10, 15, 22, 32, 800};
		for (int i = 0; i + 1 < heights.length; i++) {
			float lo = heights[i], hi = heights[i + 1];
			float r = base * (1 + 3.2f * (float) Math.exp(-lo / 9));
			column(pose, out, r * 0.5f, lo, hi, 1, 1, 1, beam * 0.85f);
			column(pose, out, r * 1.3f, lo, hi, tint[0], tint[1], tint[2], beam * 0.45f);
			column(pose, out, r * 2.6f, lo, hi, tint[0], tint[1], tint[2], beam * 0.15f);
		}
	}

	/** The two rings and the hexagram, burning in while it charges. */
	private static void sigil(PoseStack.Pose pose, VertexConsumer out, float time) {
		float fireTime = time - Strike.FIRE;
		float env = Math.max(fireTime <= 0 ? time / Strike.FIRE : (float) Math.exp(-fireTime * 2.5),
			smooth(0, 0.8f, fireTime) * (1 - smooth(10, 20, fireTime)));
		if (env <= 0.001f) {
			return;
		}
		ring(pose, out, 31, 0.45f, 0, 0, 0.8f, 0.3f, env);
		ring(pose, out, 40, 0.45f, 0, 0, 0.8f, 0.3f, env);
		float lines = env * smooth(1.2f, 3.8f, time);
		for (int k = 0; k < 6; k++) {
			float a = Mth.PI / 6 + k * Mth.PI / 3, b = a + FULL / 3;
			float x0 = Mth.cos(a) * 40, z0 = Mth.sin(a) * 40, x1 = Mth.cos(b) * 40, z1 = Mth.sin(b) * 40;
			float len = Mth.sqrt((x1 - x0) * (x1 - x0) + (z1 - z0) * (z1 - z0));
			float sx = -(z1 - z0) / len * 0.45f, sz = (x1 - x0) / len * 0.45f;
			for (int i = 0; i < 48; i++) {
				float u = i / 48.0f, v = (i + 1) / 48.0f;
				float ax = Mth.lerp(u, x0, x1), az = Mth.lerp(u, z0, z1), bx = Mth.lerp(v, x0, x1), bz = Mth.lerp(v, z0, z1);
				quad(pose, out, ax - sx, ground(ax, az), az - sz, ax + sx, ground(ax, az), az + sz,
					bx + sx, ground(bx, bz), bz + sz, bx - sx, ground(bx, bz), bz - sz, 1, 0.8f, 0.3f, lines);
			}
		}
	}

	/** Godly's pillar of light, coming down just before it lands, and the six round the sigil. */
	private static void pillars(PoseStack.Pose pose, VertexConsumer out, float time, float fireTime, float beam) {
		float early = Mth.clamp((fireTime + 0.6f) / 0.6f, 0, 1);
		float head = 800 * (1 - early) * (1 - early);
		float r = 2.2f + 1.6f * (float) Math.exp(-Math.max(fireTime, 0) * 1.5);
		column(pose, out, r * 0.55f, head, 800, 1, 0.95f, 0.75f, beam * 0.85f);
		column(pose, out, r * 1.4f, head, 800, 1, 0.77f, 0.33f, beam * 0.4f);
		column(pose, out, r * 3.0f, head, 800, 1, 0.8f, 0.4f, beam * 0.12f);
		for (float y = 24 - (time * 26) % 24; y < 200; y += 24) {
			if (y > head) {
				column(pose, out, r * 1.3f, y, y + 0.8f, 1, 0.85f, 0.45f, beam * 0.7f);
			}
		}
		for (int k = 0; k < 6; k++) {
			if (fireTime < 0.45f + 0.25f * k) {
				continue;
			}
			float a = Mth.PI / 6 + k * Mth.PI / 3;
			pose = pose.copy();
			pose.translate(Mth.cos(a) * 40, 0, Mth.sin(a) * 40);
			column(pose, out, 0.7f, -4, 200, 1, 0.9f, 0.6f, beam * 0.7f);
			column(pose, out, 1.8f, -4, 200, 1, 0.77f, 0.33f, beam * 0.25f);
			pose.translate(-Mth.cos(a) * 40, 0, -Mth.sin(a) * 40);
		}
	}

	/** Height of the ground at an offset from the target, relative to it. */
	private static float ground(float x, float z) {
		ClientLevel level = Minecraft.getInstance().level;
		if (level == null) {
			return 0.15f;
		}
		int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(origin.x + x), Mth.floor(origin.z + z));
		return y <= level.getMinY() ? 0.15f : (float) (y - origin.y) + 0.12f;
	}

	private static float hash(float a, float b) {
		double v = Math.sin(a * 127.1 + b * 311.7) * 43758.5453;
		return (float) (v - Math.floor(v));
	}

	private static void column(PoseStack.Pose pose, VertexConsumer out, float radius, float lo, float hi, float r, float g, float b, float a) {
		for (int i = 0; i < SIDES; i++) {
			float a0 = FULL * i / SIDES, a1 = FULL * (i + 1) / SIDES;
			float x0 = Mth.cos(a0) * radius, z0 = Mth.sin(a0) * radius, x1 = Mth.cos(a1) * radius, z1 = Mth.sin(a1) * radius;
			quad(pose, out, x0, lo, z0, x1, lo, z1, x1, hi, z1, x0, hi, z0, r, g, b, a);
		}
	}

	/** A flat ring of red 1; dashes of 0 is unbroken. */
	private static void ring(PoseStack.Pose pose, VertexConsumer out, float radius, float width, int dashes, float spin, float g, float b, float a) {
		int parts = Math.max(96, dashes * 4);
		float inner = Math.max(radius - width, 0), outer = radius + width;
		for (int i = 0; i < parts; i++) {
			if (dashes > 0 && (i * dashes % parts) * 2 >= parts) {
				continue;
			}
			float a0 = FULL * ((float) i / parts - spin), a1 = FULL * ((float) (i + 1) / parts - spin);
			// laid on the ground, like the original's paint on the surface
			float mid = (a0 + a1) / 2;
			float y = ground(Mth.cos(mid) * radius, Mth.sin(mid) * radius);
			quad(pose, out,
				Mth.cos(a0) * inner, y, Mth.sin(a0) * inner, Mth.cos(a0) * outer, y, Mth.sin(a0) * outer,
				Mth.cos(a1) * outer, y, Mth.sin(a1) * outer, Mth.cos(a1) * inner, y, Mth.sin(a1) * inner,
				1, g, b, a);
		}
	}

	/** Both windings, so it shows from either side. */
	private static void quad(PoseStack.Pose pose, VertexConsumer out, float x0, float y0, float z0, float x1, float y1, float z1,
			float x2, float y2, float z2, float x3, float y3, float z3, float r, float g, float b, float a) {
		float alpha = Mth.clamp(a, 0, 1);
		float[][] v = {{x0, y0, z0}, {x1, y1, z1}, {x2, y2, z2}, {x3, y3, z3}};
		for (int i = 0; i < 4; i++) {
			out.addVertex(pose, v[i][0], v[i][1], v[i][2]).setColor(r, g, b, alpha);
		}
		for (int i = 3; i >= 0; i--) {
			out.addVertex(pose, v[i][0], v[i][1], v[i][2]).setColor(r, g, b, alpha);
		}
	}
}
