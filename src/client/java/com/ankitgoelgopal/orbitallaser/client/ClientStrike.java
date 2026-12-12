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
		if (ticks / 20.0f >= Strike.LENGTH) {
			clear(false);
		}
	}

	/** {up, sideways} camera offset in blocks, or null when still. Jolts add in quadrature and count squared. */
	public static float[] shakeOffset() {
		if (target == null) {
			return null;
		}
		float now = time();
		float sum = 0;
		for (Jolt j : JOLTS) {
			float age = now - j.t();
			if (age >= 0 && age < j.seconds()) {
				float s = j.strength() * (1 - age / j.seconds());
				sum += s * s;
			}
		}
		if (sum <= 0) {
			return null;
		}
		float amount = Math.min(sum, 1.0f) * 0.5f;
		return new float[] {amount * (float) Math.sin(now * 53.0), amount * (float) Math.sin(now * 41.0 + 1.7)};
	}
}
