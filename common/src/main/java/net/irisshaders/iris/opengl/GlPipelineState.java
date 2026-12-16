package net.irisshaders.iris.opengl;

import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.gl.blending.BlendMode;
import org.lwjgl.opengl.ARBDrawBuffersBlend;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL40C;

public class GlPipelineState {
	private static boolean indexedBlend;

	public static boolean supportsIndexedBlend() {
		var capabilities = GL.getCapabilities();

		return capabilities.glBlendFuncSeparatei != 0 || capabilities.glBlendFuncSeparateiARB != 0;
	}

	public static void blendFunction(int attachment, BlendMode blend) {
		var capabilities = GL.getCapabilities();

		// quadaFork — RAD_MAX 는 식 MAX · 계수 ONE ONE(낱낱 식을 못 바꾸는 GL 은 더하기로 남는다)
		if (capabilities.glBlendEquationSeparatei != 0) {
			int equation = blend.radMax() ? GL14C.GL_MAX : GL14C.GL_FUNC_ADD;
			GL40C.glBlendEquationSeparatei(attachment, equation, equation);
		}
		if (blend.radMax()) {
			blend = new BlendMode(GL11C.GL_ONE, GL11C.GL_ONE, GL11C.GL_ONE, GL11C.GL_ONE);
		}

		if (capabilities.glBlendFuncSeparatei != 0) {
			GL40C.glBlendFuncSeparatei(attachment, blend.srcRgb(), blend.dstRgb(), blend.srcAlpha(), blend.dstAlpha());
			indexedBlend = true;
		} else if (capabilities.glBlendFuncSeparateiARB != 0) {
			ARBDrawBuffersBlend.glBlendFuncSeparateiARB(attachment, blend.srcRgb(), blend.dstRgb(), blend.srcAlpha(), blend.dstAlpha());
			indexedBlend = true;
		} else {
			IrisRenderSystem.getGlStateManager()._blendFuncSeparate(blend.srcRgb(), blend.dstRgb(), blend.srcAlpha(), blend.dstAlpha());
		}
	}

	public static void beforeVanillaPipeline() {
		if (indexedBlend) {
			indexedBlend = false;
			var stateManager = IrisRenderSystem.getGlStateManager();
			stateManager._blendFuncSeparate(GL11C.GL_ZERO, GL11C.GL_ZERO, GL11C.GL_ZERO, GL11C.GL_ZERO);
			stateManager._blendFuncSeparate(GL11C.GL_ONE, GL11C.GL_ZERO, GL11C.GL_ONE, GL11C.GL_ZERO);
			stateManager._blendEquationSeparate(GL14C.GL_FUNC_ADD, GL14C.GL_FUNC_ADD);
		}
	}
}
