package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.Strike;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Mth;

/** The world dimming so the light reads, and the flash at impact (strike.wgsl's grading), drawn under the HUD. */
public final class ScreenLight {
	private ScreenLight() { }

	public static void draw(GuiGraphicsExtractor graphics, DeltaTracker delta) {
		if (ClientStrike.target == null || StrikePass.working) {
			return;
		}
		float time = ClientStrike.time();
		float fireTime = time - Strike.FIRE;
		float charging = fireTime < 0 ? Mth.clamp(time / Strike.FIRE, 0, 1) : 0;
		float beam = fireTime < 0 ? 0 : Mth.clamp(fireTime / 0.1f, 0, 1) * Mth.clamp((11 - fireTime) / 2, 0, 1);
		float crater = fireTime < 0 ? 0 : Mth.clamp(fireTime / 0.8f, 0, 1) * Mth.clamp((20 - fireTime) / 10, 0, 1);
		float dim = (0.45f * charging * charging + 0.4f * beam + 0.2f * crater) * (ClientStrike.laser == Laser.GODLY ? 0.75f : 1);
		fill(graphics, 0x05000A, Math.min(dim, 0.8f));
		if (fireTime > 0) {
			fill(graphics, 0xFFFFFF, (float) Math.exp(-fireTime * 9) * 0.85f);
		}
	}

	private static void fill(GuiGraphicsExtractor graphics, int rgb, float alpha) {
		int a = (int) (alpha * 255);
		if (a > 0) {
			graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), a << 24 | rgb);
		}
	}
}
