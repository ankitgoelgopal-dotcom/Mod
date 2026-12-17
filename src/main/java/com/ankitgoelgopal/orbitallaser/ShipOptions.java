package com.ankitgoelgopal.orbitallaser;

/** The ship lasers' choices (strike.rs: APPROACHES, ARRIVALS, COLOURS): the way the ship comes in, how it arrives and what colour it is lit. */
public final class ShipOptions {
	public record Choice(String key, String label, String button) { }

	public static final Choice[] APPROACHES = {
		new Choice("ahead", "from ahead, towards you", "AHEAD"),
		new Choice("behind", "from behind you", "BEHIND"),
		new Choice("left", "from your left", "LEFT"),
		new Choice("right", "from your right", "RIGHT"),
		new Choice("overhead", "from overhead", "ABOVE"),
	};
	public static final Choice[] ARRIVALS = {
		new Choice("snap", "snaps into place", "SNAP"),
		new Choice("unfold", "unfolds out of a point", "UNFOLD"),
		new Choice("warp", "pulls out of a warp streak", "WARP"),
	};
	public static final Choice[] COLOURS = {
		new Choice("green", "green", "GREEN"),
		new Choice("red", "red", "RED"),
		new Choice("amber", "amber", "AMBER"),
		new Choice("blue", "blue", "BLUE"),
		new Choice("violet", "violet", "VIOLET"),
		new Choice("white", "white", "WHITE"),
	};
	public static final int[] COLOUR_RGB = {0x4CE06A, 0xE0402C, 0xF2A42A, 0x48A0F5, 0xB060F0, 0xE6EAF0};

	/** kind for ShipPick: which choice it sets. */
	public static final int APPROACH = 0, ARRIVAL = 1, COLOUR = 2;

	public int approach, arrival;
	/** Each laser's colour; a laser's colour is its own until one is picked. */
	public final int[] colours = new int[Laser.values().length];

	public ShipOptions() {
		colours[Laser.DOWNFALL.ordinal()] = 1;
	}

	public static Choice[] of(int kind) {
		return kind == APPROACH ? APPROACHES : kind == ARRIVAL ? ARRIVALS : COLOURS;
	}

	public void set(int kind, int value, Laser laser) {
		int v = Math.max(0, Math.min(value, of(kind).length - 1));
		if (kind == APPROACH) {
			approach = v;
		} else if (kind == ARRIVAL) {
			arrival = v;
		} else {
			colours[laser.ordinal()] = v;
		}
	}

	public int get(int kind, Laser laser) {
		return kind == APPROACH ? approach : kind == ARRIVAL ? arrival : colours[laser.ordinal()];
	}
}
