package com.ankitgoelgopal.orbitallaser.client.mixin;

import com.ankitgoelgopal.orbitallaser.client.StrikePass;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
	@Inject(method = "renderLevel", at = @At("TAIL"))
	private void orbitalLaser$strikePass(CallbackInfo ci) {
		StrikePass.render();
	}
}
