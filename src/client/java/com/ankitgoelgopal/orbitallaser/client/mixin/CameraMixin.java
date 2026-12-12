package com.ankitgoelgopal.orbitallaser.client.mixin;

import com.ankitgoelgopal.orbitallaser.client.ClientStrike;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {
	@Shadow
	private float xRot;
	@Shadow
	private float yRot;
	@Shadow
	@Final
	private Quaternionf rotation;

	@Shadow
	protected abstract void setRotation(float yRot, float xRot);

	/** The original's camera shake turns the view in pitch, yaw and roll; see ClientStrike.shake. */
	@Inject(method = "update", at = @At("TAIL"))
	private void orbitalLaser$shake(DeltaTracker delta, CallbackInfo ci) {
		float[] turn = ClientStrike.shake();
		if (turn != null) {
			setRotation(yRot + turn[1], xRot + turn[0]);
			rotation.rotateZ((float) Math.toRadians(turn[2]));
		}
	}
}
