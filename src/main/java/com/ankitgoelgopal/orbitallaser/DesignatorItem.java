package com.ankitgoelgopal.orbitallaser;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpyglassItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Hold use on a target for 14 ticks to fire (lib.rs LOCK_TICKS). */
public class DesignatorItem extends SpyglassItem {
	private static final int LOCK_TICKS = 14;

	public DesignatorItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (!level.isClientSide() && OrbitalLaser.busy()) {
			player.sendOverlayMessage(Component.literal("STRIKE IN PROGRESS"));
			return InteractionResult.FAIL;
		}
		return super.use(level, player, hand);
	}

	@Override
	public void onUseTick(Level level, LivingEntity user, ItemStack stack, int remaining) {
		if (!(level instanceof ServerLevel server) || !(user instanceof ServerPlayer player)) {
			return;
		}
		int held = getUseDuration(stack, user) - remaining;
		if (held < LOCK_TICKS) {
			String dots = ".".repeat(Math.min(1 + held / 4, 4));
			player.sendOverlayMessage(Component.literal("ACQUIRING TARGET " + dots));
			return;
		}
		player.stopUsingItem();
		HitResult hit = player.pick(OrbitalLaser.loaded(player).range(), 1.0f, false);
		if (hit.getType() == HitResult.Type.BLOCK) {
			OrbitalLaser.fire(server, player, hit.getLocation(), ((BlockHitResult) hit).getBlockPos());
		} else {
			player.sendOverlayMessage(Component.literal("NO TARGET IN RANGE"));
		}
	}
}
