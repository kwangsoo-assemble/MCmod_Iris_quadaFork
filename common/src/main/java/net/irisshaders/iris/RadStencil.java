package net.irisshaders.iris;

import net.irisshaders.iris.pipeline.GraphicsBackend;
import org.lwjgl.vulkan.VK10;

// quadaFork — 스텐실 · 팩 파이프라인이 바닐라 파이프라인의 스텐실 상태를 따른다(Vulkan · 패스 깊이에 스텐실 면이 있을 때)
public final class RadStencil {
	private RadStencil() {
	}

	// ShaderFX 가 반사로 찾는 표지 — 이름을 바꾸지 않는다
	public static boolean supported() {
		return GraphicsBackend.isVulkan();
	}

	public static boolean hasStencil(int vkFormat) {
		return vkFormat == VK10.VK_FORMAT_S8_UINT || vkFormat == VK10.VK_FORMAT_D16_UNORM_S8_UINT
			|| vkFormat == VK10.VK_FORMAT_D24_UNORM_S8_UINT || vkFormat == VK10.VK_FORMAT_D32_SFLOAT_S8_UINT;
	}
}
