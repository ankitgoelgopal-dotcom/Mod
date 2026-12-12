package com.ankitgoelgopal.orbitallaser.client;

import com.ankitgoelgopal.orbitallaser.OrbitalLaser;
import com.ankitgoelgopal.orbitallaser.StrikePayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

public class OrbitalLaserClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(StrikePayload.TYPE, (payload, context) -> ClientStrike.receive(payload));
		ClientTickEvents.END_CLIENT_TICK.register(ClientStrike::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientStrike.reset());
		LevelRenderEvents.COLLECT_SUBMITS.register(StrikeRenderer::render);
		LevelRenderEvents.COLLECT_SUBMITS.register(StrikePass::collect);
		HudElementRegistry.addFirst(OrbitalLaser.id("strike_light"), ScreenLight::draw);
	}
}
