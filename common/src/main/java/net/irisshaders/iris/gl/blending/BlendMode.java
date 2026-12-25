package net.irisshaders.iris.gl.blending;

public record BlendMode(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
	// quadaFork — 대상을 그대로 두는 블렌드(ZERO · ONE) · Vulkan 은 쓰기 자체를 끈다
	public static final BlendMode KEEP = new BlendMode(0, 1, 0, 1);

	// quadaFork — RAD_MAX 블렌드(깊이 범위)
	public boolean radMax() {
		return this.srcRgb == BlendModeFunction.RAD_MAX_ID;
	}


}
