package com.ankitgoelgopal.orbitallaser.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.OrbitalLaser;
import com.ankitgoelgopal.orbitallaser.Strike;
import com.ankitgoelgopal.orbitallaser.StrikePayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** The client's copy of the strike clock: sounds that follow the player, and camera jolts. */
public final class ClientStrike {
	private record Cue(float t, Identifier sound, float volume, float pitch) { }

	private record Jolt(float t, float strength, float seconds) { }

	public static Vec3 target;
	public static int seed;
	public static Laser laser = Laser.PLASMA;
	public static int blockX, blockY, blockZ;
	private static int ticks;
	private static int next;
	private static final List<Cue> CUES = new ArrayList<>();
	private static final List<Jolt> JOLTS = new ArrayList<>();
	private static final List<SoundInstance> PLAYING = new ArrayList<>();

	private ClientStrike() { }

	/** Whole ticks of the strike so far. */
	public static int ticks() {
		return ticks;
	}

	/** Seconds since the strike began, between ticks. */
	public static float time() {
		return (ticks + Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false)) / 20.0f;
	}

	/** The ship's choices for this strike (frame.mod_params[3].x, .y and .w). */
	public static int approach, arrival, colour;

	public static void receive(StrikePayload p) {
		clear(p.stop());
		if (p.stop()) {
			return;
		}
		target = new Vec3(p.x(), p.y(), p.z());
		seed = p.seed();
		blockX = p.blockX();
		blockY = p.blockY();
		blockZ = p.blockZ();
		laser = Laser.values()[p.laser()];
		approach = p.approach();
		arrival = p.arrival();
		colour = p.colour();
		if (laser == Laser.METEOR) {
			receiveMeteor();
			return;
		}
		if (laser == Laser.MOTHERSHIP) {
			receiveMothership();
			return;
		}
		boolean plasma = laser == Laser.PLASMA, blackhole = laser == Laser.BLACKHOLE;
		String own = plasma ? "" : laser.key + ".";
		float t = Strike.FIRE;
		own(0.0f, own + "charge", 10, 1);
		own(3.4f, own + "lockon", 8, 1);
		own(t, own + "fire", 10, 1);
		for (float[] boom : new float[][] {{0, 0.42f}, {0.06f, 0.55f}, {0.2f, 0.7f}, {0.5f, 0.5f}}) {
			vanilla(t + boom[0], "entity.generic.explode", 10, boom[1]);
		}
		vanilla(t + 0.05f, "entity.lightning_bolt.thunder", 9, 0.55f);
		vanilla(t + 0.9f, "entity.lightning_bolt.thunder", 6, 0.75f);
		for (int i = 0; i < 3; i++) {
			own(t + 0.2f + i * 3.4f, own + "beam", 9, 1);
			own(t + 1.2f + i * 2.6f, "collapse", 8, 0.92f + 0.08f * i);
		}
		own(t + 0.6f, own + "rumble", 9, 0.95f);
		own(t + 4.2f, own + "rumble", 8, 0.85f);
		float[] accents = plasma ? new float[] {1.1f, 2.4f, 3.9f, 5.3f, 6.8f} : new float[] {1.4f, 3.9f, 6.6f};
		for (int i = 0; i < accents.length; i++) {
			own(t + accents[i], plasma ? "crackle" : own + "accent", 7 + i % 2, 0.85f + 0.12f * ((i * 3) % 4));
		}
		own(t + 9.2f, own + "shutdown", 9, 1);
		if (blackhole) {
			float te = t + 10.0f;
			vanilla(0.2f, "block.portal.trigger", 8, 0.5f);
			vanilla(t, "entity.warden.sonic_boom", 10, 0.5f);
			vanilla(t + 0.1f, "block.end_portal.spawn", 10, 0.6f);
			vanilla(te, "entity.generic.explode", 10, 0.45f);
			vanilla(te + 0.02f, "entity.lightning_bolt.thunder", 10, 0.5f);
			vanilla(te + 0.1f, "block.beacon.deactivate", 10, 0.5f);
		}
		CUES.sort(Comparator.comparingDouble(Cue::t));
		for (Cue c : CUES) {
			if (Minecraft.getInstance().getSoundManager().getSoundEvent(c.sound()) == null) {
				OrbitalLaser.LOGGER.warn("no sound registered for {}", c.sound());
			}
		}
		OrbitalLaser.LOGGER.info("{} sound cues for {}", CUES.size(), laser);

		// The blast reaches the player at the speed of sound and fades with distance.
		Minecraft mc = Minecraft.getInstance();
		double distance = mc.player == null ? 0 : mc.player.position().distanceTo(target);
		float late = (float) (distance / 343.0);
		float falloff = (float) Math.min(1.4 / (1.0 + distance / 100.0), 1.0);
		JOLTS.add(new Jolt(t + late, (plasma ? 0.95f : blackhole ? 0.9f : 0.8f) * falloff, 3.0f));
		if (plasma) {
			for (int i = 0; i < 9; i++) {
				JOLTS.add(new Jolt(t + late + 0.6f + i, 0.22f * falloff, 1.3f));
			}
		} else if (blackhole) {
			JOLTS.add(new Jolt(t - 1.0f, 0.3f * falloff, 1.2f));
			for (int i = 0; i < 9; i++) {
				JOLTS.add(new Jolt(t + late + 0.5f + i, 0.18f * falloff, 1.2f));
			}
			// the evaporation's blast, from the hole 28 blocks up
			double toHole = mc.player == null ? 0 : mc.player.position().distanceTo(target.add(0, 28, 0));
			JOLTS.add(new Jolt(t + 10.0f + (float) (toHole / 343.0), 0.95f * (float) Math.min(1.4 / (1.0 + toHole / 100.0), 1.0), 3.0f));
		} else {
			for (int i = 0; i < 6; i++) {
				JOLTS.add(new Jolt(t + late + 0.8f + i * 1.4f, 0.12f * falloff, 1.6f));
			}
		}
	}

	/** meteor_plan's sounds and shakes: the warning, each meteor's hit shaking the ground, the big one, the aftermath. */
	private static void receiveMeteor() {
		Minecraft mc = Minecraft.getInstance();
		Vec3 me = mc.player == null ? target : mc.player.position();
		float t = Strike.FIRE, tb = t + com.ankitgoelgopal.orbitallaser.Meteors.BIG_T;
		double ty = Math.round(target.y * 100) / 100.0;
		float late = (float) (me.distanceTo(new Vec3(Math.round(target.x * 100) / 100.0, ty, Math.round(target.z * 100) / 100.0)) / 343.0);
		own(0.0f, "meteor.charge", 10, 1);
		own(3.4f, "meteor.lockon", 8, 1);
		own(t, "meteor.fire", 10, 1);
		own(t + 0.3f, "meteor.storm", 8, 1);
		own(t + 3.0f, "meteor.rumble", 6, 1);
		own(t + 8.0f, "meteor.rumble", 6, 0.9f);
		float heard = tb + late;
		own(tb - 6.5f, "meteor.approach", 10, 1);
		own(heard, "meteor.impact", 10, 1);
		float[] ramp = {0.25f, 0.35f, 0.45f};
		for (int k = 0; k < 3; k++) {
			JOLTS.add(new Jolt(tb - 3.0f + k, ramp[k], 1.6f));
		}
		JOLTS.add(new Jolt(heard, 1.0f, 6.0f));
		JOLTS.add(new Jolt(heard + 2.5f, 0.55f, 4.0f));
		JOLTS.add(new Jolt(heard + 6.0f, 0.35f, 4.0f));
		for (int i = 0; i < 5; i++) {
			JOLTS.add(new Jolt(t + 1.0f + i * 2.0f, 0.15f, 2.0f));
		}
		own(heard + 6.0f, "meteor.rumble", 9, 0.75f);
		own(heard + 12.0f, "meteor.shutdown", 9, 1);
		for (int i = 0; i < com.ankitgoelgopal.orbitallaser.Meteors.COUNT; i++) {
			double[] w = com.ankitgoelgopal.orbitallaser.Meteors.where(i, seed);
			int x = (int) Math.floor(target.x + w[0]), z = (int) Math.floor(target.z + w[1]);
			int cls = com.ankitgoelgopal.orbitallaser.Meteors.size(i, seed);
			double dist = Math.sqrt((x - me.x) * (x - me.x) + (z - me.z) * (z - me.z));
			float heardAt = t + (float) w[2] + (float) (Math.sqrt(dist * dist + (ty - me.y) * (ty - me.y)) / 343.0);
			float falloff = (float) Math.min(1.4 / (1.0 + dist / 100.0), 1.0);
			JOLTS.add(new Jolt(heardAt, new float[] {0.3f, 0.5f, 0.75f}[cls] * falloff, new float[] {0.8f, 1.4f, 2.2f}[cls]));
		}
		CUES.sort(Comparator.comparingDouble(Cue::t));
		for (Cue c : CUES) {
			if (mc.getSoundManager().getSoundEvent(c.sound()) == null) {
				OrbitalLaser.LOGGER.warn("no sound registered for {}", c.sound());
			}
		}
		OrbitalLaser.LOGGER.info("{} sound cues for {}", CUES.size(), laser);
	}

	/** How much of a blast's jolt reaches the player d blocks off (strike.rs falloff). */
	private static float falloff(double d) {
		return (float) Math.min(1.4 / (1.0 + d / 100.0), 1.0);
	}

	/** mothership_plan's sounds and shakes: it drops in, charges, fires, its beam sweeps and cuts off, and it leaves. */
	private static void receiveMothership() {
		Minecraft mc = Minecraft.getInstance();
		Vec3 me = mc.player == null ? target : mc.player.position();
		double tx = Math.round(target.x * 100) / 100.0, ty = Math.round(target.y * 100) / 100.0, tz = Math.round(target.z * 100) / 100.0;
		float arrive = Strike.MS_ARRIVE, hit = Strike.MS_HIT, cut = Strike.MS_CUT, leave = Strike.MS_LEAVE;
		float ship = (float) (me.distanceTo(new Vec3(tx, ty + Strike.MS_H, tz)) / 343.0);
		float t = Strike.FIRE;
		// it drops in: a deep shove of displaced air the instant it stops; its boom comes down after the light
		own(arrive - 0.02f, "mothership.arrival", 10, 1);
		own(arrive + ship, "mothership.boom", 10, 1);
		JOLTS.add(new Jolt(arrive + 0.2f, 0.35f, 1.0f));
		JOLTS.add(new Jolt(arrive + ship, 0.85f, 3.5f));
		own(arrive + ship + 0.3f, "mothership.hum", 8, 1);
		// it charges, and fires: the blast reaches the player after the flash
		own(t, "mothership.charge", 10, 1);
		double toGround = me.distanceTo(new Vec3(tx, ty, tz));
		float heard = hit + (float) (toGround / 343.0);
		own(heard, "mothership.fire", 10, 1);
		float fo = Math.max(falloff(me.distanceTo(target)), 0.5f);
		JOLTS.add(new Jolt(t + 2.0f, 0.15f, 1.5f));
		JOLTS.add(new Jolt(t + 3.0f, 0.22f, 1.5f));
		JOLTS.add(new Jolt(heard, fo, 4.0f));
		for (float tk = hit + 1.0f; tk < cut; tk += 1.0f) {
			JOLTS.add(new Jolt(tk + (heard - hit), 0.22f * Math.max(fo, 0.6f), 1.3f));
		}
		// the beam's roar, two takes end to end, and the rumble under it
		own(hit + 0.15f, "mothership.beam1", 10, 1);
		own(hit + 5.9f, "mothership.beam2", 10, 1);
		own(heard + 1.2f, "mothership.rumble", 9, 1);
		own(heard + 7.4f, "mothership.rumble", 8, 1);
		// where the beam ends up, from the target away from the player
		float wing = (float) Math.atan2(me.z - target.z, me.x - target.x);
		double ex = target.x - Math.cos((double) wing) * Strike.msSweep(cut) * Strike.TRENCH_L;
		double ez = target.z - Math.sin((double) wing) * Strike.msSweep(cut) * Strike.TRENCH_L;
		float endLate = (float) (me.distanceTo(new Vec3(ex, ty, ez)) / 343.0);
		own(cut + endLate, "mothership.cutoff", 9, 1);
		JOLTS.add(new Jolt(cut + endLate, 0.45f, 2.0f));
		// a still moment, then it is gone, and its boom follows it out
		own(leave - 0.8f, "mothership.depart", 10, 1);
		own(leave + ship, "mothership.boom", 8, 1);
		JOLTS.add(new Jolt(leave, 0.55f, 2.0f));
		JOLTS.add(new Jolt(leave + ship, 0.6f, 3.0f));
		CUES.sort(Comparator.comparingDouble(Cue::t));
		for (Cue c : CUES) {
			if (mc.getSoundManager().getSoundEvent(c.sound()) == null) {
				OrbitalLaser.LOGGER.warn("no sound registered for {}", c.sound());
			}
		}
		OrbitalLaser.LOGGER.info("{} sound cues for {}", CUES.size(), laser);
	}

	private static void own(float t, String name, float vol, float pitch) {
		CUES.add(new Cue(t, OrbitalLaser.id(name), Math.min(vol / 10, 1), pitch));
	}

	private static void vanilla(float t, String name, float vol, float pitch) {
		CUES.add(new Cue(t, Identifier.withDefaultNamespace(name), Math.min(vol / 10, 1), pitch));
	}

	private static void clear(boolean silence) {
		if (silence) {
			PLAYING.forEach(Minecraft.getInstance().getSoundManager()::stop);
		}
		PLAYING.clear();
		CUES.clear();
		JOLTS.clear();
		target = null;
		ticks = 0;
		next = 0;
	}

	public static void reset() {
		clear(true);
	}

	public static void tick(Minecraft mc) {
		if (target == null || mc.isPaused()) {
			return;
		}
		float clock = ticks / 20.0f;
		while (next < CUES.size() && CUES.get(next).t() <= clock) {
			Cue c = CUES.get(next++);
			SoundInstance sound = SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(c.sound()), c.pitch(), c.volume());
			PLAYING.add(sound);
			mc.getSoundManager().play(sound);
		}
		ticks++;
		if (ticks / 20.0f >= laser.length) {
			clear(false);
		}
	}

	/** The most the view turns at full strength: pitch, yaw and roll in degrees (glue.rs SHAKE_DEGREES). */
	private static final float[] SHAKE_DEGREES = {3.2f, 3.6f, 2.4f};

	private static float trauma(float now) {
		float sum = 0;
		for (Jolt j : JOLTS) {
			if (now >= j.t()) {
				float u = Mth.clamp((now - j.t()) / j.seconds(), 0, 1);
				float left = Mth.clamp(j.strength(), 0, 1) * (1 - u) * (1 - u);
				sum += left * left;
			}
		}
		return Math.min((float) Math.sqrt(sum), 1.0f);
	}

	private static float grad(float i) {
		float h = (float) Math.sin(i * 127.1f) * 43758.547f;
		return (h - (float) Math.floor(h)) * 2 - 1;
	}

	private static float noise(float x) {
		float i = (float) Math.floor(x), f = x - i;
		float u = f * f * (3 - 2 * f);
		float a = grad(i) * f, b = grad(i + 1) * (f - 1);
		return a + (b - a) * u;
	}

	/** {pitch, yaw, roll} in degrees to add to the camera, or null when still (glue.rs Shake::turn). */
	public static float[] shake() {
		if (target == null) {
			return null;
		}
		float now = time();
		float amount = trauma(now);
		amount *= amount;
		if (amount <= 0) {
			return null;
		}
		float slow = 1 - 0.35f * amount;
		float[] turn = new float[3];
		for (int k = 0; k < 3; k++) {
			float axis = (noise(now * 2.1f * slow + k * 17.3f) * 0.55f + noise(now * 6.3f * slow + k * 31.7f) * 0.35f
				+ noise(now * 13.0f + k * 53.1f) * 0.1f) * 1.6f;
			turn[k] = axis * SHAKE_DEGREES[k] * amount;
		}
		return turn;
	}
}
