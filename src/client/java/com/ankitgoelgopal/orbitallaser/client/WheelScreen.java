package com.ankitgoelgopal.orbitallaser.client;

import java.util.ArrayList;
import java.util.List;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.LaserPick;
import com.ankitgoelgopal.orbitallaser.ShipOptions;
import com.ankitgoelgopal.orbitallaser.ShipPick;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

/**
 * The laser wheel (R), after the original's Uplink: one class of lasers at a time (BEAMS, ORBIT, BOMBS, STORMS, EARTH; arrows or a click
 * turn the class), a laser to point at and click to load it, a plate under them saying what the pointed laser leaves, and the loaded
 * ship laser's own choices (approach, arrival, colour) in a band under that.
 */
public class WheelScreen extends Screen {
	private static final int BW = 96, BH = 24, GAP = 6, TAB_H = 16;
	private static Laser loaded = Laser.PLASMA;
	private static int shownClass = -1;
	/** The ship choices as the wheel last set them (the server has the same). */
	private static final ShipOptions MINE = new ShipOptions();

	private record Opt(int kind, int value, int x, int y, int w, int h) { }

	public WheelScreen() {
		super(Component.literal("Laser wheel"));
		if (shownClass < 0) {
			shownClass = loaded.wheelClass();
		}
	}

	/** Opens the wheel as if this laser were loaded (for the screenshots). */
	public static void preview(Laser laser) {
		loaded = laser;
		shownClass = laser.wheelClass();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private List<Laser> members() {
		List<Laser> out = new ArrayList<>();
		for (Laser l : Laser.values()) {
			if (l.wheelClass() == shownClass) {
				out.add(l);
			}
		}
		return out;
	}

	private int cols() {
		return Math.max(1, Math.min(4, (width - 16) / (BW + GAP)));
	}

	private int bladeX(int k, int n) {
		int cols = cols(), row = k / cols, inRow = Math.min(cols, n - row * cols);
		return width / 2 - (inRow * (BW + GAP) - GAP) / 2 + (k % cols) * (BW + GAP);
	}

	private int bladeY(int k) {
		return 30 + (k / cols()) * (BH + GAP);
	}

	private int plateY(int n) {
		return 30 + ((n + cols() - 1) / cols()) * (BH + GAP) + 6;
	}

	private int tabW() {
		return Math.min(90, (width - 24) / Laser.CLASSES.length);
	}

	private int tabX(int i) {
		return width / 2 - Laser.CLASSES.length * tabW() / 2 + i * tabW();
	}

	private int hovered(double mx, double my) {
		List<Laser> in = members();
		for (int k = 0; k < in.size(); k++) {
			int x = bladeX(k, in.size()), y = bladeY(k);
			if (mx >= x && mx < x + BW && my >= y && my < y + BH) {
				return k;
			}
		}
		return -1;
	}

	private int tabAt(double mx, double my) {
		for (int i = 0; i < Laser.CLASSES.length; i++) {
			if (mx >= tabX(i) && mx < tabX(i) + tabW() && my >= 8 && my < 8 + TAB_H) {
				return i;
			}
		}
		return -1;
	}

	/** The loaded ship laser's choice buttons, under the plate. */
	private List<Opt> options(int top) {
		List<Opt> out = new ArrayList<>();
		if (!loaded.isShip()) {
			return out;
		}
		for (int kind = 0; kind < 3; kind++) {
			ShipOptions.Choice[] cs = ShipOptions.of(kind);
			int bw = kind == ShipOptions.COLOUR ? 22 : kind == ShipOptions.ARRIVAL ? 50 : 46;
			int x = width / 2 - (cs.length * (bw + 3) - 3) / 2 + 20;
			for (int v = 0; v < cs.length; v++) {
				out.add(new Opt(kind, v, x + v * (bw + 3), top + kind * 17, bw, 14));
			}
		}
		return out;
	}

	private int optionsTop(int n) {
		return plateY(n) + 12 + 30 + 32;
	}

	private void pick(Laser laser) {
		loaded = laser;
		ClientPlayNetworking.send(new LaserPick(laser.ordinal()));
		onClose();
	}

	private void turn(int by) {
		shownClass = Math.floorMod(shownClass + by, Laser.CLASSES.length);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		for (int i = 0; i < Laser.CLASSES.length; i++) {
			boolean on = i == shownClass;
			int x = tabX(i);
			graphics.fill(x + 1, 8, x + tabW() - 1, 8 + TAB_H, on ? 0xE0303848 : 0xB0101018);
			if (on) {
				graphics.fill(x + 1, 8 + TAB_H - 2, x + tabW() - 1, 8 + TAB_H, 0xFFFFFFFF);
			}
			graphics.centeredText(font, Laser.CLASSES[i], x + tabW() / 2, 8 + 4, on ? 0xFFFFFFFF : 0xFF909098);
		}
		List<Laser> in = members();
		int over = hovered(mouseX, mouseY);
		for (int k = 0; k < in.size(); k++) {
			Laser l = in.get(k);
			int x = bladeX(k, in.size()), y = bladeY(k), rgb = 0xFF000000 | l.rgb();
			boolean on = k == over, current = l == loaded;
			graphics.fill(x, y, x + BW, y + BH, on ? 0xE0202028 : 0xC0101018);
			graphics.outline(x, y, BW, BH, rgb);
			if (current) {
				graphics.fill(x, y + BH - 3, x + BW, y + BH, rgb);
			}
			graphics.centeredText(font, (k + 1) + "  " + l.title(), x + BW / 2, y + 8, on ? rgb : 0xFFFFFFFF);
		}
		Laser shown = over >= 0 ? in.get(over) : in.contains(loaded) ? loaded : in.isEmpty() ? loaded : in.get(0);
		int py = plateY(in.size());
		graphics.centeredText(font, Component.literal(shown.title()), width / 2, py, 0xFF000000 | shown.rgb());
		int tw = Math.min(320, width - 20);
		graphics.textWithWordWrap(font, FormattedText.of(shown.blurb()), width / 2 - tw / 2, py + 12, tw, 0xFFCCCCCC);
		graphics.centeredText(font, "LEAVES  " + shown.crater(), width / 2, py + 12 + 30, 0xFFE0C080);
		if (loaded.isShip()) {
			int top = optionsTop(in.size());
			graphics.centeredText(font, "SETTINGS  " + loaded.title(), width / 2, top - 11, 0xFF000000 | loaded.rgb());
			String[] names = {"APPROACH", "ARRIVAL", "COLOUR"};
			for (int kind = 0; kind < 3; kind++) {
				Opt first = options(top).stream().filter(o -> o.value() == 0).skip(kind).findFirst().orElseThrow();
				graphics.centeredText(font, names[kind], first.x() - 34, first.y() + 3, 0xFFAAAAAA);
			}
			for (Opt o : options(top)) {
				boolean sel = MINE.get(o.kind(), loaded) == o.value();
				boolean hot = mouseX >= o.x() && mouseX < o.x() + o.w() && mouseY >= o.y() && mouseY < o.y() + o.h();
				int fillc = o.kind() == ShipOptions.COLOUR ? 0xFF000000 | ShipOptions.COLOUR_RGB[o.value()] : hot ? 0xE0303848 : 0xC0101018;
				graphics.fill(o.x(), o.y(), o.x() + o.w(), o.y() + o.h(), fillc);
				graphics.outline(o.x(), o.y(), o.w(), o.h(), sel ? 0xFFFFFFFF : 0xFF505058);
				if (o.kind() != ShipOptions.COLOUR) {
					graphics.centeredText(font, ShipOptions.of(o.kind())[o.value()].button(), o.x() + o.w() / 2, o.y() + 3, sel ? 0xFFFFFFFF : 0xFFB0B0B8);
				}
			}
		}
		graphics.centeredText(font, "Click a laser or press its number to load it. Left and right turn the class.", width / 2, height - 12, 0xFF888888);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		int t = tabAt(event.x(), event.y());
		if (t >= 0) {
			shownClass = t;
			return true;
		}
		List<Laser> in = members();
		int i = hovered(event.x(), event.y());
		if (i >= 0) {
			pick(in.get(i));
			return true;
		}
		for (Opt o : options(optionsTop(in.size()))) {
			if (event.x() >= o.x() && event.x() < o.x() + o.w() && event.y() >= o.y() && event.y() < o.y() + o.h()) {
				MINE.set(o.kind(), o.value(), loaded);
				ClientPlayNetworking.send(new ShipPick(o.kind(), o.value()));
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.key() == 262) {
			turn(1);
			return true;
		}
		if (event.key() == 263) {
			turn(-1);
			return true;
		}
		List<Laser> in = members();
		int n = event.key() - 49;
		if (n >= 0 && n < in.size()) {
			pick(in.get(n));
			return true;
		}
		return super.keyPressed(event);
	}
}
