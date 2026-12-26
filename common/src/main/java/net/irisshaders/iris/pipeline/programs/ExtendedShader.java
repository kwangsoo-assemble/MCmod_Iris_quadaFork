package net.irisshaders.iris.pipeline.programs;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.backend.opengl.GlConst;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.backend.FramebufferDescription;
import net.irisshaders.iris.backend.GraphicsPipeline;
import net.irisshaders.iris.backend.GraphicsShader;
import net.irisshaders.iris.backend.IrisRenderPass;
import net.irisshaders.iris.backend.PipelineState;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder.TextureBinding;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.GraphicsBackend;
import net.irisshaders.iris.pipeline.IrisRenderPipeline;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.pipeline.transform.ShaderResourceLayout;
import net.irisshaders.iris.pipeline.transform.TransformPatcher;
import net.irisshaders.iris.pipeline.transform.WorldShaderTransformer;
import net.irisshaders.iris.pipeline.transform.vulkan.VulkanShaderPatcher;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.CommonUniforms;
import net.irisshaders.iris.uniforms.buffer.DrawUniforms;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ExtendedShader implements AutoCloseable {
	private final IrisRenderingPipeline parent;
	private final String name;
	private final Map<PatchShaderType, String> sources;
	private final ProgramDirectives directives;
	private final int[] drawBuffers;
	private final BlendModeOverride blendOverride;
	private final AlphaTest alpha;
	private final VertexFormat vertexFormat;
	private final Map<List<VertexFormat>, Map<PatchShaderType, String>> inputSources = new HashMap<>();
	private final Map<OverrideKey, FrontendRenderPipeline> overrides = new HashMap<>();
	private final Map<WorldRenderTargets.Phase, Variant> variants = new EnumMap<>(WorldRenderTargets.Phase.class);
	private Map<String, Object> drawResources = Map.of();
	private Map<String, List<GpuBufferSlice>> uniformBuffers = Map.of();
	private boolean closed;
	private GpuBuffer zeroVertices;
	private final boolean usesRadOitPass;  // quadaFork — 반투명 두 판
	private final int radOitRoute;  // quadaFork — 팩이 OIT 조각을 고르는 길(RadOit.ROUTE_*)
	private final boolean knowsRadOver;  // quadaFork — 팩이 5판(맨 위 한 장)을 아는가
	private final boolean knowsRadOne;  // quadaFork — 팩이 8판(입자 한 판)을 아는가
	private final boolean knowsRadRecipe;  // quadaFork — 재질 갈래마다 글을 따로 짓는가(RadRecipe · OpenGL 만)
	private final java.util.IdentityHashMap<RenderPipeline, Integer> radBlendKinds = new java.util.IdentityHashMap<>();

	public ExtendedShader(IrisRenderingPipeline parent, String name, Map<PatchShaderType, String> sources, ProgramDirectives directives,
		int[] drawBuffers, BlendModeOverride blendOverride, AlphaTest alpha, ShaderAttributeInputs inputs, VertexFormat vertexFormat,
		ShaderKey shaderKey) {
		this.parent = parent;
		this.name = name;
		this.directives = directives;
		this.drawBuffers = drawBuffers.clone();
		this.blendOverride = blendOverride;
		this.alpha = alpha;
		this.vertexFormat = vertexFormat;

		var filtered = new EnumMap<PatchShaderType, String>(PatchShaderType.class);
		sources.forEach((stage, text) -> {
			if (text != null) {
				filtered.put(stage, text);
			}
		});
		var patched = WorldShaderTransformer.patchMatrices(filtered, shaderKey.isIntensity());
		// quadaFork — 재질 갈래 · Vulkan 은 특수화 상수라 갈래마다 글을 새로 짓지 않는다
		boolean particles = shaderKey == ShaderKey.PARTICLES || shaderKey == ShaderKey.PARTICLES_TRANS;
		this.sources = net.irisshaders.iris.RadRecipe.prepare(patched, particles, GraphicsBackend.isVulkan());
		this.knowsRadRecipe = particles && GraphicsBackend.isOpenGL() && net.irisshaders.iris.RadRecipe.known(patched.values());
		this.usesRadOitPass = this.sources.values().stream().anyMatch(text -> text.contains("radOitPass"));
		this.radOitRoute = net.irisshaders.iris.RadOit.route(this.sources.values());
		this.knowsRadOver = net.irisshaders.iris.RadOit.knowsOver(this.sources.values());
		this.knowsRadOne = net.irisshaders.iris.RadOit.knowsOne(this.sources.values());
		if (this.usesRadOitPass) {
			net.irisshaders.iris.RadOit.addUser();
			net.irisshaders.iris.Iris.logger.info("[RAD-OIT] two-pass program {}{}", name,
				this.knowsRadOne && this.radOitRoute == net.irisshaders.iris.RadOit.ROUTE_VFX ? " · 입자 한 판" : "");
		}

		var layout = VulkanShaderPatcher.discover(this.sources).layout();

		for (var resource : layout.descriptors()) {
			if (resource.kind() != ShaderResourceLayout.Kind.STORAGE_BUFFER && resource.kind() != ShaderResourceLayout.Kind.SAMPLER && resource.kind() != ShaderResourceLayout.Kind.UNIFORM_BUFFER && resource.kind() != ShaderResourceLayout.Kind.IMAGE) {
				throw new UnsupportedOperationException("world resource is not implemented: " + name + ": " + resource.name());
			}
		}

		boolean shadow = shaderKey.isShadow();
		var phases = shaderKey.getRenderPhases();
		parent.getWorldTargets().register(name, drawBuffers, phases);

		try {
			for (var phase : phases) {
				var samplers = new ProgramSamplers(parent.getPackSamplers(), layout);
				var uniforms = new DrawUniforms(layout);
				this.variants.put(phase, new Variant(uniforms, samplers, layout));
				uniforms.useFrameUniforms(parent.getFrameUniforms());
				CommonUniforms.addDrawUniforms(uniforms);

				uniforms.setUniformBuffers(() -> this.uniformBuffers);
				samplers.setExternalBindings(unit -> new TextureBinding("world/texture/" + unit,
					() -> this.texture(unit) == null ? parent.getBiggerWhitePixel().getTextureView() : this.texture(unit).view(),
					() -> GlSampler.NEAREST, () -> this.texture(unit) == null ? null : this.texture(unit).sampler()));

				var flipped = ImmutableSet.copyOf(shadow ? parent.getFlippedBeforeShadow() : parent.getWorldTargets().getFlippedBuffers(phase));
				if (this.usesRadOitPass && !shadow) {
					flipped = net.irisshaders.iris.RadOit.readCopySide(flipped);  // quadaFork — OIT 버퍼는 복사본 짝을 읽는다
				}
				var readFlipped = flipped;
				parent.addGbufferOrShadowSamplers(samplers, samplers, () -> readFlipped, shadow, inputs.hasTex(), inputs.hasLight(),
					inputs.hasOverlay(), phase);

				samplers.addDrawTextureSampler(new TextureBinding("world/glint",
					() -> inputs.isGlint() && inputs.hasOverlay() && this.drawResources.get(
						"GlintSampler") instanceof TextureViewAndSampler texture ? texture.view() : parent.getWhitePixel().getTextureView(),
					() -> GlSampler.NEAREST, () -> inputs.isGlint() && inputs.hasOverlay() && this.drawResources.get(
					"GlintSampler") instanceof TextureViewAndSampler texture ? texture.sampler() : null), false, "glintTexture");

				for (var descriptor : layout.descriptors()) {
					if (descriptor.kind() == ShaderResourceLayout.Kind.SAMPLER && descriptor.type().endsWith("BUFFER")) {
						samplers.addTexelSampler(descriptor.name(), "world/texel/" + descriptor.name(), () -> {
							var view = this.drawResources.get(descriptor.name());

							if (!(view instanceof Long)) {
								throw new IllegalStateException("missing world texel buffer: " + descriptor.name());
							}

							return (Long) view;
						});
					}
				}

				samplers.finish();
			}
		} catch (RuntimeException | Error failure) {
			this.variants.values().forEach(variant -> variant.uniforms.close());
			throw failure;
		}
	}

	private TextureViewAndSampler texture(int unit) {
		var names = switch (unit) {
			case 0 -> List.of("Sampler0", "u_BlockTex", "u_MainSampler");
			case 1 -> List.of("Sampler1");
			case 2 -> List.of("Sampler2", "u_LightTex", "u_Lightmap");
			default -> throw new IllegalArgumentException("unknown world sampler unit " + unit);
		};

		for (var key : names) {
			if (this.drawResources.get(key) instanceof TextureViewAndSampler texture) {
				return texture;
			}
		}

		if (unit != 0) {
			return null;
		}

		throw new IllegalStateException("missing world texture for " + this.name + ": " + names);
	}

	public String getName() {
		return this.name;
	}

	public boolean usesRadOitPass() {
		return this.usesRadOitPass;
	}

	public int radOitRoute() {
		return this.radOitRoute;
	}

	// quadaFork — 이 그리기를 8판 한 번으로 보내는가
	public boolean takesRadOne(RenderPipeline vanilla, int kind) {
		return net.irisshaders.iris.RadOit.takesOne(this.knowsRadOne, this.radOitRoute, kind, vanilla);
	}

	// quadaFork — 팩 blendFunc 와 같은 값(blend(vanilla))의 갈래 · 그리기마다 부르니 파이프라인마다 한 번만 셈
	public int radBlendKind(RenderPipeline vanilla) {
		return this.radBlendKinds.computeIfAbsent(vanilla, v -> net.irisshaders.iris.RadOit.blendKind(this.blend(v)));
	}

	public boolean isClosed() {
		return this.closed;
	}

	public FrontendRenderPipeline override(RenderPipeline source, FrontendRenderPipeline original) {
		return this.override(source, original, source.getVertexFormatBindings());
	}

	public FrontendRenderPipeline override(RenderPipeline source, FrontendRenderPipeline original, List<VertexFormat> vertexFormats) {
		if (this.closed) {
			throw new IllegalStateException("world shader is closed: " + this.name);
		}

		var formats = Collections.unmodifiableList(new ArrayList<>(vertexFormats));
		return this.overrides.computeIfAbsent(new OverrideKey(source, original, formats),
			key -> new FrontendRenderPipeline(original.name(), new IrisRenderPipeline(this, source, formats), original.usedVertexBufferSlots(),
				original.uniformIndices(), original.uniforms(), original.colorTargetStates(), original.wantsDepthTexture(),
				original.pushConstantSize(), original.subpass()));
	}

	public void apply(IrisRenderPass context, IrisRenderPipeline override, WorldRenderTargets.Phase phase, GpuFormat depthFormat,
		Map<String, Object> resources, ByteBuffer pushConstants, long tick, long frame) {
		if (this.closed) {
			throw new IllegalStateException("world program is closed: " + this.name);
		}

		// quadaFork — 투과량 · 색 누적 판은 깊이를 안 쓴다
		var vanilla = this.usesRadOitPass && net.irisshaders.iris.RadOit.noDepthWritePass()
			? net.irisshaders.iris.RadOit.noDepthWrite(override.source()) : override.source();
		// quadaFork — 5판을 모르는 프로그램은 이 그리기 동안 판 0
		int radPass = net.irisshaders.iris.RadOit.pass;
		if (radPass == net.irisshaders.iris.RadOit.OVER) {
			if (this.knowsRadOver) {
				vanilla = net.irisshaders.iris.RadOit.over(vanilla);
			} else {
				net.irisshaders.iris.RadOit.pass = 0;
			}
		} else if (radPass == net.irisshaders.iris.RadOit.ONE) {
			vanilla = net.irisshaders.iris.RadOit.one(vanilla);
		}
		var drawn = vanilla;
		var variant = Objects.requireNonNull(this.variants.get(phase), "world shader used in wrong phase");
		this.drawResources = resources;

		try {
			var key = new PipelineKey(drawn, override.vertexFormats(), depthFormat);
			var pipeline = variant.pipelines.computeIfAbsent(key,
				unused -> this.prepare(variant, drawn, override.vertexFormats(), phase, depthFormat, false));
			CapturedRenderingState.INSTANCE.setCurrentAlphaTest(this.alpha.reference());
			CapturedRenderingState.INSTANCE.setBlendMode(this.blend(drawn));
			CommonUniforms.writeDrawUniforms(variant.uniforms);

			var bindings = new LinkedHashMap<String, List<GpuBufferSlice>>();

			for (var block : variant.layout.descriptors()) {
				if (block.kind() == ShaderResourceLayout.Kind.UNIFORM_BUFFER && !block.name().equals(ShaderResourceLayout.FRAME_BLOCK)) {
					GpuBufferSlice slice;

					if (block.name().equals("iris_SodiumPushConstants")) {
						if (pushConstants == null) {
							throw new IllegalStateException("missing Sodium push constants for " + this.name);
						}

						continue;
					} else {
						String keyName = block.name().startsWith("iris_") ? block.name().substring(5) : block.name();
						Object buffer = resources.get(keyName);

						if (!(buffer instanceof GpuBufferSlice)) {
							throw new IllegalStateException("missing world UBO for " + this.name + ": " + keyName);
						}

						slice = (GpuBufferSlice) buffer;
					}

					bindings.put(block.name(), List.of(slice));
				}
			}

			this.uniformBuffers = bindings;
			context.bindPipeline(pipeline);

			if (pushConstants != null) {
				context.pushConstants(pushConstants);
			}
		} finally {
			net.irisshaders.iris.RadOit.pass = radPass;
			this.drawResources = Map.of();
			this.uniformBuffers = Map.of();
		}
	}

	public void prepare() {
		this.prepare(List.of(this.vertexFormat));
	}

	public void prepare(List<VertexFormat> formats) {
		if (this.closed) {
			throw new IllegalStateException("world program is closed: " + this.name);
		}

		var inputs = this.inputSources(formats);
		this.variants.forEach((phase, variant) -> this.prepareShader(variant, phase, inputs).attributes(formats));
	}

	public void preparePipelines(RenderPipeline pipeline) {
		if (this.closed) {
			throw new IllegalStateException("world program is closed: " + this.name);
		}
		this.preparePipelines(pipeline, this.variants);
		// quadaFork — 8판 전용 셰이더도 미리 짓는다(첫 연기에서 멈추지 않게)
		var translucent = this.variants.get(WorldRenderTargets.Phase.TRANSLUCENT);
		if (translucent != null && net.irisshaders.iris.RadOit.fitsOne(this.knowsRadOne, this.radOitRoute, this.radBlendKind(pipeline), pipeline)) {
			this.preparePipelines(net.irisshaders.iris.RadOit.one(pipeline), Map.of(WorldRenderTargets.Phase.TRANSLUCENT, translucent));
		}
	}

	private void preparePipelines(RenderPipeline pipeline, Map<WorldRenderTargets.Phase, Variant> variants) {
		var formats = Collections.unmodifiableList(new ArrayList<>(IrisVertexFormats.getExtendedFormats(pipeline)));
		variants.forEach((phase, variant) -> {
			var depth = this.parent.getWorldTargets().getFramebuffer(phase, this.name).getDepthView();
			GpuFormat depthFormat = depth == null ? null : depth.texture().getFormat();
			variant.pipelines.computeIfAbsent(new PipelineKey(pipeline, formats, depthFormat),
				_ -> this.prepare(variant, pipeline, formats, phase, depthFormat, true));
			if (depthFormat != null && phase != WorldRenderTargets.Phase.SHADOW) {
				variant.pipelines.computeIfAbsent(new PipelineKey(pipeline, formats, null),
					_ -> this.prepare(variant, pipeline, formats, phase, null, true));
			}
		});
	}

	private Map<PatchShaderType, String> inputSources(List<VertexFormat> formats) {
		if (GraphicsBackend.isOpenGL()) {
			formats = List.of(this.vertexFormat);
		}
		return this.inputSources.computeIfAbsent(Collections.unmodifiableList(new ArrayList<>(formats)),
			key -> WorldShaderTransformer.vertexInputs(this.sources, WorldShaderTransformer.availableFormats(key)));
	}

	private PreparedShader prepareShader(Variant variant, WorldRenderTargets.Phase phase, Map<PatchShaderType, String> inputs) {
		return this.prepareShader(variant, phase, inputs, inputs.get(PatchShaderType.VERTEX));
	}

	private PreparedShader prepareShader(Variant variant, WorldRenderTargets.Phase phase, Map<PatchShaderType, String> inputs, String key) {
		return variant.shaders.computeIfAbsent(key, unused -> {
			var outputs = this.parent.getWorldTargets().getAttachmentPlan(phase, this.name).program(this.name);
			var patched = TransformPatcher.patchProgram(this.name, inputs, variant.samplers, variant.uniforms,
				GraphicsBackend.isOpenGL() ? outputs.withoutRemapping() : outputs);
			var shader = Iris.getRenderBackend().createGraphicsShader(this.name, patched, variant.samplers, variant.uniforms);
			variant.uniforms.resolveLayout(shader.getSource().layout());
			variant.layout = shader.getSource().layout();

			return new PreparedShader(shader, new HashMap<>());
		});
	}

	private GraphicsPipeline prepare(Variant variant, RenderPipeline vanilla, List<VertexFormat> formats, WorldRenderTargets.Phase phase,
		GpuFormat depthFormat, boolean background) {
		var inputs = this.inputSources(formats);
		// quadaFork — 8판 · 재질 갈래 전용 셰이더
		var texts = inputs;
		String key = inputs.get(PatchShaderType.VERTEX);
		if (net.irisshaders.iris.RadOit.isOne(vanilla)) {
			texts = net.irisshaders.iris.RadOit.oneSources(texts);
			key += "\n// 8";
		}
		if (this.knowsRadRecipe) {
			var recipe = Objects.requireNonNullElse(net.irisshaders.iris.RadRecipe.of(vanilla), net.irisshaders.iris.RadRecipe.NONE);
			texts = recipe.sources(texts);
			key += "\n// " + recipe;
		}
		var prepared = this.prepareShader(variant, phase, texts, key);
		var attributes = prepared.attributes(formats);
		int fallbackBinding = WorldShaderTransformer.fallbackVertexBinding(formats);
		boolean needsFallback = attributes.stream().anyMatch(attribute -> attribute.binding() == fallbackBinding);

		if (needsFallback && this.zeroVertices == null) {
			var data = MemoryUtil.memAlloc(32);
			try {
				MemoryUtil.memSet(data, 0);
				this.zeroVertices = RenderSystem.getDevice()
					.createBuffer(() -> "Iris zero vertex attributes", GpuBuffer.USAGE_VERTEX, data);
			} finally {
				MemoryUtil.memFree(data);
			}
		}

		var outputs = this.parent.getWorldTargets().getAttachmentPlan(phase, this.name).program(this.name);
		BlendMode blend = this.blend(vanilla);
		var blends = this.directives == null ? outputs.remapBlends(Collections.nCopies(this.drawBuffers.length, blend)) : outputs.blends(
			this.directives, blend);
		if (this.directives != null) {
			blends = net.irisshaders.iris.RadOit.passBlends(vanilla, blends, this.directives.getDrawBuffers(), outputs::attachment);
		}
		var targets = this.parent.getWorldTargets().getFramebuffer(phase, this.name).getColorViews();

		return prepared.shader().createPipeline(
			new PipelineState(new FramebufferDescription(targets, depthFormat), blends,
				attributes, 0, vanilla, phase == WorldRenderTargets.Phase.SHADOW, needsFallback ? this.zeroVertices : null, formats,
				GraphicsBackend.isOpenGL() ? outputs.outputLocations() : null), background);
	}

	private BlendMode blend(RenderPipeline vanilla) {
		BlendMode blend = null;

		if (this.blendOverride != null) {
			blend = this.blendOverride.blendMode();
		} else if (!vanilla.getColorTargetStates().isEmpty()) {
			var state = vanilla.getColorTargetStates().getFirst();

			if (state != null && state.blendFunction().isPresent()) {
				var function = state.blendFunction().get();
				blend = new BlendMode(GlConst.toGl(function.color().sourceFactor()), GlConst.toGl(function.color().destFactor()),
					GlConst.toGl(function.alpha().sourceFactor()), GlConst.toGl(function.alpha().destFactor()));
			}
		}

		return blend;
	}

	@Override
	public void close() {
		if (this.closed) {
			return;
		}

		this.closed = true;
		this.overrides.clear();
		if (this.usesRadOitPass) {
			net.irisshaders.iris.RadOit.removeUser();
		}

		if (this.zeroVertices != null) {
			this.zeroVertices.close();
		}

		var backend = Iris.getRenderBackend();

		for (var variant : this.variants.values()) {
			variant.shaders.values().forEach(shader -> shader.shader().cancelCompilation());
			variant.uniforms.close();
			variant.pipelines.values().forEach(p -> backend.retire(p::close));
			variant.shaders.values().forEach(shader -> backend.retire(shader.shader()::close));
		}
	}

	public record OverrideKey(RenderPipeline source, FrontendRenderPipeline pipeline, List<VertexFormat> vertexFormats) {
	}

	public record PipelineKey(RenderPipeline pipeline, List<VertexFormat> vertexFormats, GpuFormat depthFormat) {
	}

	public record PreparedShader(GraphicsShader shader, Map<List<VertexFormat>, List<PipelineState.Attribute>> vertexAttributes) {
		private List<PipelineState.Attribute> attributes(List<VertexFormat> formats) {
			return this.vertexAttributes.computeIfAbsent(Collections.unmodifiableList(new ArrayList<>(formats)),
				key -> WorldShaderTransformer.attributes(this.shader.getSource().sources().get(PatchShaderType.VERTEX), key));
		}
	}

	public static class Variant {
		private final DrawUniforms uniforms;
		private final ProgramSamplers samplers;
		private final Map<PipelineKey, GraphicsPipeline> pipelines = new HashMap<>();
		private final Map<String, PreparedShader> shaders = new HashMap<>();
		private ShaderResourceLayout layout;

		public Variant(DrawUniforms uniforms, ProgramSamplers samplers, ShaderResourceLayout layout) {
			this.uniforms = uniforms;
			this.samplers = samplers;
			this.layout = layout;
		}
	}

}
