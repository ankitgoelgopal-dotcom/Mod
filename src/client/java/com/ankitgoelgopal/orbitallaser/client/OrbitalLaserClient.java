package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.OrbitalLaser;
import com.ankitgoelgopal.orbitallaser.StrikePayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

public class OrbitalLaserClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(StrikePayload.TYPE, (payload, context) -> ClientStrike.receive(payload));
		KeyMapping wheel = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.orbital-laser.wheel", InputConstants.KEY_R,
			KeyMapping.Category.register(OrbitalLaser.id("orbital_laser"))));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (wheel.consumeClick()) {
				if (client.gui.screen() == null && client.player != null) {
					client.gui.setScreen(new WheelScreen());
				}
			}
			ClientStrike.tick(client);
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientStrike.reset());
		LevelRenderEvents.COLLECT_SUBMITS.register(StrikeRenderer::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(StrikePass::collect);
		HudElementRegistry.addFirst(OrbitalLaser.id("strike_light"), ScreenLight::draw);
	}
}
