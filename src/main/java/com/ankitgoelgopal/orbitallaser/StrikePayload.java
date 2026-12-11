package com.ankitgoelgopal.orbitallaser;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Tells clients a strike has started (or was stopped) so they can play its sounds and draw it. */
public record StrikePayload(boolean stop, double x, double y, double z, int seed, int laser) implements CustomPacketPayload {
	public static final Type<StrikePayload> TYPE = new Type<>(OrbitalLaser.id("strike"));
	public static final StreamCodec<RegistryFriendlyByteBuf, StrikePayload> CODEC = StreamCodec.of(
		(b, p) -> {
			b.writeBoolean(p.stop);
			b.writeDouble(p.x);
			b.writeDouble(p.y);
			b.writeDouble(p.z);
			b.writeInt(p.seed);
			b.writeInt(p.laser);
		},
		b -> new StrikePayload(b.readBoolean(), b.readDouble(), b.readDouble(), b.readDouble(), b.readInt(), b.readInt()));

	@Override
	public Type<StrikePayload> type() {
		return TYPE;
	}
}
