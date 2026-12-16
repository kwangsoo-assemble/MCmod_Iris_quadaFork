package net.irisshaders.iris.gl.blending;

public record BlendMode(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
	// quadaFork — RAD_MAX 블렌드(깊이 범위)
	public boolean radMax() {
		return this.srcRgb == BlendModeFunction.RAD_MAX_ID;
	}


}
