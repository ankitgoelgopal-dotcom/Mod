package com.ankitgoelgopal.orbitallaser;

/** The lasers ported so far, with their numbers from lasers.rs. */
public enum Laser {
	PLASMA("plasma", 32, 16, 0.14, 9, 3, 0.06,
		new String[] {"obsidian", "black_stained_glass", "tinted_glass", "magma_block", "smooth_basalt"},
		new float[] {0.35f, 0.25f, 0.15f, 0.15f, 0.10f},
		new int[] {46, 42, 39}, new String[] {"blackstone", "smooth_basalt", "coarse_dirt"}, 0.15,
		"magma_block", 0.2, "obsidian"),
	GODLY("godly", 28, 14, 0.0, 6, 6, 0.0,
		new String[] {"smooth_quartz", "calcite", "gold_block", "quartz_bricks"},
		new float[] {0.45f, 0.3f, 0.12f, 0.13f},
		new int[] {42, 38, 36}, new String[] {"smooth_quartz", "smooth_quartz", "calcite"}, 0.0,
		"gold_block", 0.0, "smooth_quartz");

	public final String key;
	final int bowlR, bowlD, shaftR, shaftMin;
	final double bowlRough, shaftRough, scorchRough, floorRough;
	final String[] lining, scorch;
	final float[] share;
	final int[] scorchR;
	final String floorBlock, floorReplaces;

	Laser(String key, int bowlR, int bowlD, double bowlRough, int shaftR, int shaftMin, double shaftRough,
			String[] lining, float[] share, int[] scorchR, String[] scorch, double scorchRough,
			String floorBlock, double floorRough, String floorReplaces) {
		this.key = key;
		this.bowlR = bowlR;
		this.bowlD = bowlD;
		this.bowlRough = bowlRough;
		this.shaftR = shaftR;
		this.shaftMin = shaftMin;
		this.shaftRough = shaftRough;
		this.lining = lining;
		this.share = share;
		this.scorchR = scorchR;
		this.scorch = scorch;
		this.scorchRough = scorchRough;
		this.floorBlock = floorBlock;
		this.floorRough = floorRough;
		this.floorReplaces = floorReplaces;
	}
}
