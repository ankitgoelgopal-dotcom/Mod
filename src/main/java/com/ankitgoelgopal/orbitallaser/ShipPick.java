package com.ankitgoelgopal.orbitallaser;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** A ship option chosen in the wheel (ShipOptions.APPROACH, ARRIVAL or COLOUR), sent to the server. */
public record ShipPick(int kind, int value) implements CustomPacketPayload {
	public static final Type<ShipPick> TYPE = new Type<>(OrbitalLaser.id("ship_pick"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipPick> CODEC = StreamCodec.of(
		(b, p) -> {
			b.writeInt(p.kind);
			b.writeInt(p.value);
		}, b -> new ShipPick(b.readInt(), b.readInt()));

	@Override
	public Type<ShipPick> type() {
		return TYPE;
	}
}
