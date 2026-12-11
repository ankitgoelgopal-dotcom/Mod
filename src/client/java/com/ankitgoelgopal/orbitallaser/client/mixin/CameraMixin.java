package com.ankitgoelgopal.orbitallaser.client.mixin;

import com.ankitgoelgopal.orbitallaser.client.ClientStrike;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {
	@Shadow
	protected abstract void move(float forwards, float up, float left);

	@Inject(method = "update", at = @At("TAIL"))
	private void orbitalLaser$shake(DeltaTracker delta, CallbackInfo ci) {
		float[] offset = ClientStrike.shakeOffset();
		if (offset != null) {
			move(0.0f, offset[0], offset[1]);
		}
	}
}
