package com.ankitgoelgopal.orbitallaser;

import java.util.ArrayList;
import java.util.List;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.phys.Vec3;

public class OrbitalLaser implements ModInitializer {
	public static final String MOD_ID = "orbital-laser";
	private static final List<PlasmaStrike> STRIKES = new ArrayList<>();
	public static Item designator;

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	/** One strike's timeline at a time, as in the original. */
	public static boolean busy() {
		return STRIKES.stream().anyMatch(s -> !s.timelineDone());
	}

	public static void fire(ServerLevel level, Vec3 point, BlockPos block) {
		if (!busy()) {
			STRIKES.add(new PlasmaStrike(level, point, block));
			int seed = (int) (level.getGameTime() % 997) + 1;
			StrikePayload payload = new StrikePayload(false, point.x, point.y, point.z, seed);
			level.players().forEach(p -> ServerPlayNetworking.send(p, payload));
		}
	}

	@Override
	public void onInitialize() {
		PayloadTypeRegistry.clientboundPlay().register(StrikePayload.TYPE, StrikePayload.CODEC);

		ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id("laser_designator"));
		designator = Registry.register(BuiltInRegistries.ITEM, key,
			new DesignatorItem(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC).setId(key)));

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			STRIKES.forEach(PlasmaStrike::tick);
			STRIKES.removeIf(PlasmaStrike::finished);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> STRIKES.clear());

		CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> dispatcher.register(
			Commands.literal("orbital")
				.then(Commands.literal("give").executes(c -> {
					c.getSource().getPlayerOrException().getInventory().add(new ItemStack(designator));
					return 1;
				}))
				.then(Commands.literal("stop").executes(c -> {
					STRIKES.clear();
					StrikePayload stop = new StrikePayload(true, 0, 0, 0, 0);
					c.getSource().getServer().getPlayerList().getPlayers().forEach(p -> ServerPlayNetworking.send(p, stop));
					return 1;
				}))));
	}
}
