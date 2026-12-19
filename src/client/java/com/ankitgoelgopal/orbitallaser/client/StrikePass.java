package com.ankitgoelgopal.orbitallaser.client;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Optional;

import com.ankitgoelgopal.orbitallaser.Laser;
import com.ankitgoelgopal.orbitallaser.OrbitalLaser;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;

/**
 * Orbital Laser's own full-screen pass: the original strike.wgsl, translated to GLSL by tools/build_shader.py, run over
 * the world with its colour and depth and the sixteen numbers the original hands it (strike.wgsl's header).
 */
public final class StrikePass {
	private static final int FRAME_BYTES = 4 * 64 + 12 * 16;
	private static RenderPipeline pipeline(String shader) {
		return RenderPipeline.builder()
			.withLocation("pipeline/orbital_laser_" + shader)
			.withVertexShader("core/screenquad")
			.withFragmentShader(OrbitalLaser.id("core/" + shader))
			.withBindGroupLayout(BindGroupLayout.builder()
				.withUniform("SceneColor", UniformType.COMBINED_IMAGE_SAMPLER)
				.withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER)
				.withUniform("StrikeFrame", UniformType.UNIFORM_BUFFER)
				.build())
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withColorTargetState(ColorTargetState.DEFAULT)
			.build();
	}

	/** The first five lasers share strike.wgsl's pass; the Downfall has its own (downfall.wgsl). */
	private static final RenderPipeline PIPELINE = pipeline("strike");
	private static final RenderPipeline DOWNFALL = pipeline("downfall");
	private static final RenderPipeline PLANETKILLER = pipeline("planetkiller");

	private static RenderPipeline pipelineFor(Laser laser) {
		return laser == Laser.DOWNFALL ? DOWNFALL : laser == Laser.PLANETKILLER ? PLANETKILLER : PIPELINE;
	}

	/** False once the pass has failed, so the simple shapes in StrikeRenderer take over. */
	public static boolean working = true;
	private static GpuTexture copy;
	private static GpuTextureView copyView;
	private static final ArrayDeque<GpuBuffer> BUFFERS = new ArrayDeque<>();
	private static int frames;

	private StrikePass() { }

	/** The camera of the frame being built, taken while the level is collected (END_MAIN is too early to draw). */
	private static CameraRenderState latest;
	private static SkyRenderState sky;
	private static boolean loggedSky;

	public static void collect(LevelRenderContext context) {
		latest = context.levelState().cameraRenderState;
		sky = context.levelState().skyRenderState;
	}

	/** Called once the level has really been drawn, before the HUD (LevelRendererMixin). */
	public static void render() {
		if (!working || ClientStrike.target == null || latest == null) {
			return;
		}
		try {
			draw(latest);
		} catch (RuntimeException | LinkageError e) {
			working = false;
			OrbitalLaser.LOGGER.error("The strike's full-screen pass failed; drawing the simple version instead", e);
		}
	}

	private static void draw(CameraRenderState camera) {
		Minecraft mc = Minecraft.getInstance();
		RenderTarget main = mc.gameRenderer.mainRenderTarget();
		GpuDevice device = RenderSystem.getDevice();
		CommandEncoder encoder = device.createCommandEncoder();
		int w = main.width, h = main.height;
		GpuTexture color = main.getColorTexture();
		if (copy == null || copy.getWidth(0) != w || copy.getHeight(0) != h) {
			release();
			copy = device.createTexture("orbital_laser_scene", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				color.getFormat(), w, h, 1, 1);
			copyView = device.createTextureView(copy);
		}
		encoder.copyTextureToTexture(color, copy, 0, 0, 0, 0, 0, w, h);

		GpuBuffer frame;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			Std140Builder b = Std140Builder.onStack(stack, FRAME_BYTES);
			write(b, camera, w, h);
			ByteBuffer data = b.get();
			frame = device.createBuffer(() -> "orbital laser strike frame", GpuBuffer.USAGE_UNIFORM, data);
		}
		BUFFERS.add(frame);
		while (BUFFERS.size() > 4) {
			BUFFERS.poll().close();
		}

		try (RenderPass pass = encoder.createRenderPass(() -> "orbital laser strike", main.getColorTextureView(), Optional.empty())) {
			pass.setPipeline(RenderSystem.getCompiledPipeline(pipelineFor(ClientStrike.laser)));
			pass.setUniform("SceneColor", copyView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
			pass.setUniform("SceneDepth", main.getDepthTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			pass.setUniform("StrikeFrame", frame);
			pass.draw(3, 1, 0, 0);
		}
		frames++;
	}

	private static void release() {
		if (copyView != null) {
			copyView.close();
			copy.close();
			copy = null;
			copyView = null;
		}
	}

	/** frame.* in strike.wgsl's prelude (mod_post.wgsl), in its order. */
	private static void write(Std140Builder b, CameraRenderState camera, int w, int h) {
		Matrix4f proj = camera.projectionMatrix;
		float near = 0.05f, far = Math.max(camera.depthFar, 64.0f);
		float tanHalf = 1.0f / proj.m11();
		float aspect = proj.m11() / proj.m00();
		// is the game's own depth reversed (1 at the near plane)? Then the shader can read it as it is.
		Vector4f probe = proj.transform(new Vector4f(0, 0, -near, 1));
		boolean reversed = probe.z / probe.w > 0.5f;
		// the projection the shader expects: depth 1 at the near plane, 0 at the far plane
		float a = near / (far - near), c = near * far / (far - near);
		Matrix4f virtual = new Matrix4f(
			1.0f / (aspect * tanHalf), 0, 0, 0,
			0, 1.0f / tanHalf, 0, 0,
			0, 0, a, -1,
			0, 0, c, 0);
		Matrix4f view = new Matrix4f(camera.viewRotationMatrix);

		Vec3 t = ClientStrike.target;
		Minecraft mc = Minecraft.getInstance();
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Vec3 me = mc.player == null ? t : mc.player.position();
		float wing = (float) Math.atan2(me.z - ClientStrike.target.z, me.x - ClientStrike.target.x);
		float seconds = (System.nanoTime() / 1.0e9f) % 100000.0f;

		b.putMat4f(view).putMat4f(virtual).putMat4f(new Matrix4f(view).invert()).putMat4f(new Matrix4f(virtual).invert());
		b.putVec4((float) camera.pos.x, (float) camera.pos.y, (float) camera.pos.z, 1);
		b.putVec4(w, h, 1.0f / w, 1.0f / h);
		// the sky as the game has it now: the sun where it is drawn (post_hooks.rs: the direction is (0, cos, -sin)), and the sky's own colour
		// (the game keeps the sun's angle in degrees, 0 at noon; the shader wants radians)
		float sunDegrees = sky == null ? 0 : sky.sunAngle;
		float sunAngle = (float) Math.toRadians(sunDegrees);
		float timeOfDay = (float) (((sunDegrees / 360.0 + 0.25) % 1 + 1) % 1);
		if (!loggedSky) {
			loggedSky = true;
			OrbitalLaser.LOGGER.info("sky: sun angle {} degrees, sky colour {}", sunDegrees, sky == null ? null : sky.skyColor);
		}
		b.putVec4(seconds, frames, timeOfDay, partial);
		b.putVec4(0, Mth.cos(sunAngle), -Mth.sin(sunAngle), sunAngle);
		b.putVec4(sky == null ? 0.47f : sky.skyColor.x(), sky == null ? 0.66f : sky.skyColor.y(), sky == null ? 1.0f : sky.skyColor.z(), 1);
		b.putVec4(reversed ? 1 : 0, 0, 0, 1);
		b.putVec4(near, far, mc.options.renderDistance().get() * 16.0f, 2.0f * (float) Math.atan(tanHalf));
		b.putVec4((float) t.x, (float) t.y, (float) t.z, ClientStrike.ticks() / 20.0f);
		b.putVec4(ClientStrike.blockX + 0.5f, ClientStrike.blockZ + 0.5f, wing, ClientStrike.laser.index);
		b.putVec4(ClientStrike.seed, 1.0f, 0, ClientStrike.blockY);
		b.putVec4(ClientStrike.approach, ClientStrike.arrival, ClientStrike.reach, ClientStrike.colour);
		b.putVec4(0, 0, 0, 0);
	}
}
