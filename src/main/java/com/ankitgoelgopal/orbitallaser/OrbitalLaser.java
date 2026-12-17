package com.ankitgoelgopal.orbitallaser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.phys.Vec3;

public class OrbitalLaser implements ModInitializer {
	public static final String MOD_ID = "orbital-laser";
	public static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(MOD_ID);
	private static final List<Strike> STRIKES = new ArrayList<>();
	public static Item designator;
	/** The laser each player has loaded; plasma until they pick. */
	private static final Map<UUID, Laser> LOADED = new HashMap<>();

	/** Each player's ship choices. */
	private static final Map<UUID, ShipOptions> SHIP = new HashMap<>();

	public static ShipOptions ship(net.minecraft.world.entity.player.Player player) {
		return SHIP.computeIfAbsent(player.getUUID(), k -> new ShipOptions());
	}

	/** The laser this player has loaded. */
	public static Laser loaded(net.minecraft.world.entity.player.Player player) {
		return LOADED.getOrDefault(player.getUUID(), Laser.PLASMA);
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	/** One strike's timeline at a time, as in the original. */
	public static boolean busy() {
		return STRIKES.stream().anyMatch(s -> !s.timelineDone());
	}

	public static void fire(ServerLevel level, ServerPlayer player, Vec3 point, BlockPos block) {
		if (!busy()) {
			Laser laser = LOADED.getOrDefault(player.getUUID(), Laser.PLASMA);
			int seed = (int) (level.getGameTime() % 997) + 1;
			STRIKES.add(new Strike(level, point, block, laser, seed, player.position(), ship(player).approach));
			StrikePayload payload = new StrikePayload(false, point.x, point.y, point.z, seed, laser.ordinal(), block.getX(), block.getY(), block.getZ(),
				ship(player).approach, ship(player).arrival, ship(player).colours[laser.ordinal()]);
			level.players().forEach(p -> ServerPlayNetworking.send(p, payload));
		}
	}

	public static void load(ServerPlayer player, Laser laser) {
		LOADED.put(player.getUUID(), laser);
	}

	private static LiteralArgumentBuilder<CommandSourceStack> loadCommand(Laser laser) {
		return Commands.literal(laser.key).executes(c -> {
			load(c.getSource().getPlayerOrException(), laser);
			c.getSource().sendSuccess(() -> Component.literal("Loaded: " + laser.name()), false);
			return 1;
		});
	}

	private static LiteralArgumentBuilder<CommandSourceStack> orbital() {
		LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("orbital")
			.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
		for (Laser laser : Laser.values()) {
			root.then(loadCommand(laser));
		}
		String[] names = {"approach", "arrival", "colour"};
		for (int kind = 0; kind < 3; kind++) {
			int k = kind;
			LiteralArgumentBuilder<CommandSourceStack> sub = Commands.literal(names[kind]);
			ShipOptions.Choice[] choices = ShipOptions.of(kind);
			for (int v = 0; v < choices.length; v++) {
				int value = v;
				sub.then(Commands.literal(choices[v].key()).executes(c -> {
					ServerPlayer p = c.getSource().getPlayerOrException();
					if (k == ShipOptions.COLOUR && !loaded(p).isShip()) {
						c.getSource().sendFailure(Component.literal("The colour is the ship's: load the Mothership first"));
						return 0;
					}
					ship(p).set(k, value, loaded(p));
					c.getSource().sendSuccess(() -> Component.literal(k == ShipOptions.COLOUR ? "The ship is lit " + choices[value].label()
						: k == ShipOptions.APPROACH ? "The ship comes in " + choices[value].label() : "The ship " + choices[value].label()), false);
					return 1;
				}));
			}
			root.then(sub);
		}
		return root;
	}

	@Override
	public void onInitialize() {
		PayloadTypeRegistry.clientboundPlay().register(StrikePayload.TYPE, StrikePayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(LaserPick.TYPE, LaserPick.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(LaserPick.TYPE, (payload, context) -> {
			Laser[] all = Laser.values();
			if (payload.laser() >= 0 && payload.laser() < all.length) {
				load(context.player(), all[payload.laser()]);
				context.player().sendOverlayMessage(Component.literal("LOADED: " + all[payload.laser()].title()));
			}
		});

		PayloadTypeRegistry.serverboundPlay().register(ShipPick.TYPE, ShipPick.CODEC);
		ServerPlayNetworking.registerGlobalReceiver(ShipPick.TYPE, (payload, context) -> {
			if (payload.kind() >= 0 && payload.kind() <= 2) {
				ship(context.player()).set(payload.kind(), payload.value(), loaded(context.player()));
			}
		});

		ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id("laser_designator"));
		designator = Registry.register(BuiltInRegistries.ITEM, key,
			new DesignatorItem(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC).setId(key)));

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			STRIKES.forEach(Strike::tick);
			STRIKES.removeIf(Strike::finished);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			STRIKES.clear();
			LOADED.clear();
			SHIP.clear();
		});

		CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> dispatcher.register(
			orbital()
				.then(Commands.literal("give").executes(c -> {
					c.getSource().getPlayerOrException().getInventory().add(new ItemStack(designator));
					return 1;
				}))
				.then(Commands.literal("stop").executes(c -> {
					STRIKES.clear();
					StrikePayload stop = StrikePayload.halt();
					c.getSource().getServer().getPlayerList().getPlayers().forEach(p -> ServerPlayNetworking.send(p, stop));
					return 1;
				}))));
	}
}
