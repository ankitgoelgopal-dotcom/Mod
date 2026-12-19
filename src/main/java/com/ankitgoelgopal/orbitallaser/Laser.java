package com.ankitgoelgopal.orbitallaser;

/** The lasers ported so far, with their numbers from lasers.rs. */
public enum Laser {
	PLASMA("plasma", 0, 26.0f,
		rows(r(46, "blackstone", 0.15, "grass_block"), r(42, "smooth_basalt", 0.15, "sand"), r(39, "coarse_dirt", 0.15, "dirt")),
		32, 16, 0.14, 9, 3, 0.06,
		lining("obsidian", 0.35, "black_stained_glass", 0.25, "tinted_glass", 0.15, "magma_block", 0.15, "smooth_basalt", 0.10),
		"magma_block", 0.2, "obsidian",
		new int[][] {{3, 0, 0}, {2, 1, 3}}, new String[] {"magma_block", "lava"},
		new Part("flame", 3, 0.25, 60), new Part("lava", 1, 0, 25), "blackstone"),
	GODLY("godly", 1, 26.0f,
		rows(r(42, "smooth_quartz", 0, "grass_block"), r(38, "smooth_quartz", 0, "sand"), r(36, "calcite", 0, "dirt")),
		28, 14, 0.0, 6, 6, 0.0,
		lining("smooth_quartz", 0.45, "calcite", 0.3, "gold_block", 0.12, "quartz_bricks", 0.13),
		"gold_block", 0.0, "smooth_quartz",
		new int[][] {{4, 0, 0}, {3, 1, 1}, {1, 2, 8}}, new String[] {"gold_block", "sea_lantern", "glowstone"},
		new Part("end_rod", 3, 0.15, 80), new Part("wax_on", 2, 0.5, 40), "calcite"),
	BLACKHOLE("blackhole", 2, 26.0f,
		rows(r(48, "sculk", 0.12, "grass_block"), r(44, "tuff", 0.12, "sand"), r(41, "deepslate", 0.12, "dirt")),
		34, 20, 0.05, 8, 8, 0.0,
		lining("obsidian", 0.35, "crying_obsidian", 0.25, "black_concrete", 0.2, "sculk", 0.12, "amethyst_block", 0.08),
		"crying_obsidian", 0.1, "obsidian",
		new int[][] {{4, 0, 0}, {2, 1, 1}, {1, 2, 3}}, new String[] {"crying_obsidian", "amethyst_block", "obsidian"},
		new Part("portal", 3, 3, 220), new Part("reverse_portal", 2, 0.2, 60), "crying_obsidian"),
	METEOR("meteor", 3, 38.0f,
		rows(r(135, "coarse_dirt", 0.1, "grass_block"), r(130, "smooth_basalt", 0.1, "sand"), r(110, "blackstone", 0.12, "coarse_dirt"),
			r(110, "blackstone", 0.12, "dirt"), r(84, "magma_block", 0.15, "blackstone")),
		62, 34, 0.08, 11, 8, 0.05,
		lining("blackstone", 0.35, "magma_block", 0.25, "obsidian", 0.2, "basalt", 0.1, "tuff", 0.1),
		"magma_block", 0.25, "blackstone",
		new int[][] {{6, 0, 0}, {5, 1, 4}}, new String[] {"magma_block", "lava"},
		new Part("lava", 2, 0, 50), new Part("flame", 2, 0.1, 60), "blackstone"),
	MOTHERSHIP("mothership", 4, 34.0f,
		rows(r(40, "blackstone", 0.12, "grass_block"), r(36, "smooth_basalt", 0.12, "sand"), r(34, "coarse_dirt", 0.12, "dirt")),
		22, 14, 0.08, 7, 5, 0.04,
		lining("obsidian", 0.35, "magma_block", 0.22, "tinted_glass", 0.18, "smooth_basalt", 0.15, "cyan_stained_glass", 0.1),
		"magma_block", 0.25, "obsidian",
		new int[][] {{4, 0, 0}, {3, 1, 3}}, new String[] {"magma_block", "lava"},
		new Part("flame", 3, 0.2, 50), new Part("lava", 1, 0, 20), "obsidian"),
	DOWNFALL("downfall", 5, 64.0f,
		rows(r(60, "sculk", 0.12, "grass_block"), r(56, "tuff", 0.12, "sand"), r(52, "deepslate", 0.12, "dirt")),
		30, 18, 0.06, 8, 7, 0.03,
		lining("blackstone", 0.3, "basalt", 0.2, "obsidian", 0.15, "tuff", 0.2, "magma_block", 0.05, "cobbled_deepslate", 0.1),
		"crying_obsidian", 0.1, "obsidian",
		new int[][] {{4, 0, 0}, {2, 1, 2}}, new String[] {"crying_obsidian", "obsidian"},
		new Part("portal", 3, 3, 120), new Part("reverse_portal", 2, 0.2, 40), "blackstone"),
	PLANETKILLER("planetkiller", 6, 30.5f,
		rows(r(280, "coarse_dirt", 0.08, "grass_block"), r(250, "smooth_basalt", 0.08, "sand"), r(220, "blackstone", 0.1, "dirt"), r(200, "blackstone", 0.1, "coarse_dirt")),
		240, 80, 0.06, 40, 36, 0.04,
		lining("obsidian", 0.3, "blackstone", 0.2, "tinted_glass", 0.15, "magma_block", 0.15, "blue_stained_glass", 0.1, "smooth_basalt", 0.1),
		"magma_block", 0.2, "obsidian",
		new int[][] {{10, 0, 0}, {9, 1, 5}}, new String[] {"magma_block", "lava"},
		new Part("soul_fire_flame", 3, 0.2, 60), new Part("lava", 1, 0, 25), "obsidian");

	/** A scorch ring: radius, what it turns into, how rough its edge is, and what it replaces. */
	record Row(int radius, String block, double rough, String replaces) { }

	/** A particle burst down the shaft: its kind, vertical spread, speed and count (the horizontal spread follows the shaft). */
	record Part(String type, double dy, double speed, int count) { }

	public String title() {
		return switch (this) {
			case PLASMA -> "PLASMA";
			case GODLY -> "GODLY";
			case BLACKHOLE -> "BLACK HOLE";
			case METEOR -> "METEOR STORM";
			case MOTHERSHIP -> "MOTHERSHIP";
			case DOWNFALL -> "DOWNFALL";
			case PLANETKILLER -> "PLANET KILLER";
		};
	}

	public int rgb() {
		return switch (this) {
			case PLASMA -> 0x55D8FF;
			case GODLY -> 0xFFD55A;
			case BLACKHOLE -> 0xB070FF;
			case METEOR -> 0xFF7A3A;
			case MOTHERSHIP -> 0x3FE05A;
			case DOWNFALL -> 0xE8424F;
			case PLANETKILLER -> 0x4D7CFF;
		};
	}

	public String blurb() {
		return switch (this) {
			case PLASMA -> "A raging plasma beam and forked lightning. Leaves a crater of glass and obsidian ringed in fire.";
			case GODLY -> "A pillar of light through parted clouds. Leaves a crater of quartz and gold, with flowers.";
			case BLACKHOLE -> "A singularity tears open, bores to bedrock and drags the land into spiral arms.";
			case METEOR -> "A storm of meteors, then one the size of a hill: a crater 125 blocks across.";
			case MOTHERSHIP -> "A kilometre-long ship drops in over the target and cuts a molten trench with its beam.";
			case PLANETKILLER -> "Seven towers strike a ring in the sky with lightning. Its beam leaves a crater 480 across.";
			case DOWNFALL -> "A meteor brings the mothership down into the land, and a black hole swallows the wreck.";
		};
	}

	/** How far the designator reaches for this laser (lasers.rs range): the mothership aims across the distant terrain. */
	public double range() {
		return this == MOTHERSHIP || this == DOWNFALL || this == PLANETKILLER ? 1000.0 : 200.0;
	}

	/** The wheel's classes, in the order the arrows turn through them (catalog.rs CLASSES). */
	public static final String[] CLASSES = {"BEAMS", "ORBIT", "BOMBS", "STORMS", "EARTH"};

	/** The class the wheel puts this laser in (catalog.rs entry). */
	public int wheelClass() {
		return switch (this) {
			case PLASMA, GODLY, BLACKHOLE, PLANETKILLER -> 0;
			case METEOR, MOTHERSHIP, DOWNFALL -> 1;
		};
	}

	/** What the strike leaves, as the wheel's plate says it. */
	public String crater() {
		return switch (this) {
			case PLASMA -> "64 wide, to bedrock";
			case GODLY -> "56 wide, to bedrock";
			case BLACKHOLE -> "68 wide, to bedrock";
			case METEOR -> "124 wide, to bedrock";
			case MOTHERSHIP -> "44 wide, a trench 100 long";
			case DOWNFALL -> "a wreck 1,120 long";
			case PLANETKILLER -> "480 wide, 80 deep";
		};
	}

	/** The ship lasers take the approach, arrival and colour choices (lasers.rs is_ship): the Mothership so far. */
	public boolean isShip() {
		return this == MOTHERSHIP || this == DOWNFALL;
	}

	public final String key;
	public final int index;
	public final float length;
	final Row[] scorch;
	final int bowlR, bowlD, shaftR, shaftMin;
	final double bowlRough, shaftRough, floorRough;
	final String[] lining;
	final float[] share;
	final String floorBlock, floorReplaces, shard;
	final int[][] bottom;
	final String[] bottomBlock;
	final Part partA, partB;

	Laser(String key, int index, float length, Row[] scorch, int bowlR, int bowlD, double bowlRough, int shaftR, int shaftMin,
			double shaftRough, Object[] lining, String floorBlock, double floorRough, String floorReplaces,
			int[][] bottom, String[] bottomBlock, Part partA, Part partB, String shard) {
		this.key = key;
		this.index = index;
		this.length = length;
		this.scorch = scorch;
		this.bowlR = bowlR;
		this.bowlD = bowlD;
		this.bowlRough = bowlRough;
		this.shaftR = shaftR;
		this.shaftMin = shaftMin;
		this.shaftRough = shaftRough;
		this.lining = new String[lining.length / 2];
		this.share = new float[lining.length / 2];
		for (int i = 0; i < this.lining.length; i++) {
			this.lining[i] = (String) lining[2 * i];
			this.share[i] = ((Double) lining[2 * i + 1]).floatValue();
		}
		this.floorBlock = floorBlock;
		this.floorRough = floorRough;
		this.floorReplaces = floorReplaces;
		this.bottom = bottom;
		this.bottomBlock = bottomBlock;
		this.partA = partA;
		this.partB = partB;
		this.shard = shard;
	}

	private static Row[] rows(Row... rows) {
		return rows;
	}

	private static Row r(int radius, String block, double rough, String replaces) {
		return new Row(radius, block, rough, replaces);
	}

	private static Object[] lining(Object... pairs) {
		return pairs;
	}
}
