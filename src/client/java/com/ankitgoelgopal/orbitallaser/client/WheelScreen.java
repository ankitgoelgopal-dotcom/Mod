package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.LaserPick;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

/** The laser wheel (R): click a laser, or press its number, to load it into the designator. */
public class WheelScreen extends Screen {
	private static final int BOX_W = 100, BOX_H = 30;

	/** The ring shrinks to fit a small window. */
	private int ring() {
		return Math.max(40, Math.min(90, height / 2 - 45));
	}
	private static Laser loaded = Laser.PLASMA;

	public WheelScreen() {
		super(Component.literal("Laser wheel"));
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private int boxX(int i) {
		double a = -Math.PI / 2 + i * 2 * Math.PI / Laser.values().length;
		return (int) (width / 2 + Math.cos(a) * ring()) - BOX_W / 2;
	}

	private int boxY(int i) {
		double a = -Math.PI / 2 + i * 2 * Math.PI / Laser.values().length;
		return (int) (height / 2 - 20 + Math.sin(a) * ring()) - BOX_H / 2;
	}

	private int hovered(double mx, double my) {
		for (int i = 0; i < Laser.values().length; i++) {
			if (mx >= boxX(i) && mx < boxX(i) + BOX_W && my >= boxY(i) && my < boxY(i) + BOX_H) {
				return i;
			}
		}
		return -1;
	}

	private void pick(int i) {
		loaded = Laser.values()[i];
		ClientPlayNetworking.send(new LaserPick(i));
		onClose();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		int over = hovered(mouseX, mouseY);
		Laser[] all = Laser.values();
		for (int i = 0; i < all.length; i++) {
			int x = boxX(i), y = boxY(i), rgb = 0xFF000000 | all[i].rgb();
			boolean on = i == over, current = all[i] == loaded;
			graphics.fill(x, y, x + BOX_W, y + BOX_H, on ? 0xE0202028 : 0xC0101018);
			graphics.outline(x, y, BOX_W, BOX_H, rgb);
			if (current) {
				graphics.fill(x, y + BOX_H - 3, x + BOX_W, y + BOX_H, rgb);
			}
			graphics.centeredText(font, (i + 1) + "  " + all[i].title(), x + BOX_W / 2, y + 11, on ? rgb : 0xFFFFFFFF);
		}
		Laser shown = over >= 0 ? all[over] : loaded;
		int bottom = height / 2 - 20 + ring() / 2 + BOX_H / 2 + 6;
		graphics.centeredText(font, Component.literal(shown.title()), width / 2, bottom, 0xFF000000 | shown.rgb());
		graphics.textWithWordWrap(font, FormattedText.of(shown.blurb()), width / 2 - 130, bottom + 14, 260, 0xFFCCCCCC);
		graphics.centeredText(font, "Click a laser or press its number to load it",
			width / 2, height - 12, 0xFF888888);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		int i = hovered(event.x(), event.y());
		if (i >= 0) {
			pick(i);
			return true;
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int n = event.key() - 49;
		if (n >= 0 && n < Laser.values().length) {
			pick(n);
			return true;
		}
		return super.keyPressed(event);
	}
}
