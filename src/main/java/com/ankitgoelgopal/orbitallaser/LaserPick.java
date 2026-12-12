package com.ankitgoelgopal.orbitallaser;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The laser wheel's choice, sent to the server. */
public record LaserPick(int laser) implements CustomPacketPayload {
	public static final Type<LaserPick> TYPE = new Type<>(OrbitalLaser.id("pick"));
	public static final StreamCodec<RegistryFriendlyByteBuf, LaserPick> CODEC = StreamCodec.of(
		(b, p) -> b.writeInt(p.laser), b -> new LaserPick(b.readInt()));

	@Override
	public Type<LaserPick> type() {
		return TYPE;
	}
}
