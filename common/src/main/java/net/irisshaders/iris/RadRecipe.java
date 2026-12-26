package net.irisshaders.iris;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.vulkan.VulkanShaderCompiler;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkSpecializationInfo;
import org.lwjgl.vulkan.VkSpecializationMapEntry;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

// quadaFork — 재질 갈래 사본 · 파이프라인 정의 SFX_RECIPE 의 수를 팩 셰이더의 상수로 굳힌다
public record RadRecipe(int recipe, int more) {
	private static final String DEFINE = "SFX_RECIPE", DEFINE_MORE = "SFX_RECIPE_MORE";  // 모드 파이프라인의 셰이더 정의
	private static final String DECLARED = "uniform int sfxRecipe;";  // 팩 조각의 선언 — 이 꼴 그대로 한 줄
	// ⚠ 선언은 남긴다(유니폼 자리가 안 바뀌게)
	private static final Pattern NAME = Pattern.compile("(?<!uniform int )\\bsfxRecipe\\b");
	private static final Pattern NAME_MORE = Pattern.compile("(?<!uniform int )\\bsfxRecipeMore\\b");

	public static final RadRecipe NONE = new RadRecipe(1, 0);  // 재질 없음 — 팩 조각의 갈래 종류 1
	// Vulkan 특수화 상수의 번호 — 팩 조각이 쓰지 않는 수
	private static final int ID = 90, ID_MORE = 91;

	// 팩 프로그램이 갈래를 아는가
	public static boolean known(Collection<String> sources) {
		return sources.stream().anyMatch(text -> text.contains(DECLARED));
	}

	// 이 파이프라인의 갈래 — 정의가 없으면 null(재질 없음) · 0 은 «모름»(모든 모듈이 든 길)
	public static RadRecipe of(RenderPipeline pipeline) {
		var defines = pipeline.getShaderDefines().values();
		String recipe = defines.get(DEFINE);
		return recipe == null ? null : new RadRecipe(number(recipe), number(defines.get(DEFINE_MORE)));
	}

	private static int number(String text) {
		try {
			return text == null ? 0 : Math.max(0, Integer.parseInt(text.trim()));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	// 팩 프로그램의 글을 갖춘다 — 입자가 아닌 프로그램은 재질 없음으로 굳힌다 · 갈래를 모르는 팩은 입자의 조각 셰이더를 변환할 때 최적화한다
	public static Map<PatchShaderType, String> prepare(Map<PatchShaderType, String> sources, boolean particles, boolean vulkan) {
		if (known(sources.values())) return !particles ? NONE.sources(sources) : vulkan ? constants(sources) : sources;
		if (!particles || !vulkan) return sources;
		var result = new EnumMap<>(sources);
		result.computeIfPresent(PatchShaderType.FRAGMENT, (stage, text) -> text + VulkanShaderCompiler.TUNED);
		return result;
	}

	// Vulkan — 이름을 특수화 상수로 바꾼다 · 기본값은 «재질 없음» 이라 갈래를 안 알린 파이프라인(바닐라 · 다른 모드의 입자)도 같은 글을 쓴다
	private static Map<PatchShaderType, String> constants(Map<PatchShaderType, String> sources) {
		var result = new EnumMap<>(sources);
		result.computeIfPresent(PatchShaderType.FRAGMENT, (stage, text) -> !text.contains(DECLARED) ? text
			: NAME_MORE.matcher(NAME.matcher(text).replaceAll("radRecipe")).replaceAll("radRecipeMore").replace(DECLARED, DECLARED
			+ "\nlayout(constant_id = " + ID + ") const int radRecipe = " + NONE.recipe + ";\nlayout(constant_id = " + ID_MORE + ") const int radRecipeMore = 0;"));
		return result;
	}

	// 조각 단계에 주는 상수 값 — 글에 그 번호가 없으면 드라이버가 무시한다
	public VkSpecializationInfo specialization(MemoryStack stack) {
		var entries = VkSpecializationMapEntry.calloc(2, stack);
		entries.get(0).constantID(ID).offset(0).size(4);
		entries.get(1).constantID(ID_MORE).offset(4).size(4);
		return VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(stack.malloc(8).putInt(0, this.recipe).putInt(4, this.more));
	}

	// OpenGL — 수를 글에 바로 넣는다
	public Map<PatchShaderType, String> sources(Map<PatchShaderType, String> sources) {
		var result = new EnumMap<>(sources);
		result.replaceAll((stage, text) -> NAME_MORE.matcher(NAME.matcher(text).replaceAll(Integer.toString(this.recipe)))
			.replaceAll(Integer.toString(this.more)));
		return result;
	}
}

// ════ 설명 ════
// [갈래 사본] 왜: 셰이더팩의 입자 프로그램은 하나라, 재질의 모듈을 다 품은 채로 모든 입자를 그린다. 안 켠 모듈도 값을 치른다 —
//   화면 가득 32 겹에서 재질 연기 14.3 ms · 켜진 모듈만 남기면 7.0 · 재질 없는 입자도 6.3 → 5.8(시험 틀 · RTX 5060 Ti).
//   모드가 «켜진 모듈» 을 정수 하나로 접어 파이프라인 정의에 싣고, 여기서 sfxRecipe 를 그 수의 상수로 바꾼다. 상수가 된 if 는 드라이버가 지운다.
//   전처리(#if)로는 안 된다 — Iris 가 팩을 읽을 때 전처리를 먼저 끝낸다.
// [특수화 상수] 왜: 수를 글에 바로 넣으면 갈래마다 글이 달라 SPIR-V 변환을 다시 한다 — 효과 169 개 · 갈래 서른에서 짓는 스레드 여섯이 27 초(게임이 그동안 멈췄다 · 2026-12-26).
//   Vulkan 은 글 하나를 한 번만 변환하고 수는 파이프라인을 지을 때 준다. 갈래 사본은 뒤쪽 스레드에서 짓는다(VulkanGraphicsShader.compilePipeline).
// [재질 없음] 왜: gbuffers_textured 하나를 글자 · 날씨 · 블록 개체 프로그램 스물쯤이 되풀이해 쓴다. 재질 조각이 다 딸려 가 팩을 읽는 시간이 두 배가 된다(8 → 16 초).
//   ShaderFX 는 입자 프로그램에만 그리니 나머지는 글을 변환하기 앞에서 재질을 지운다.
// [입자만 최적화] 왜: 변환의 최적화를 다 끄면 팩은 빨리 읽히지만 입자의 그리기가 3 ~ 5 % 느려진다(배포 팩 · 재질 연기 32 개 · 켬 16.6 · 다 끔 17.2 · 입자만 켬 16.3 ms). 입자의 조각 셰이더에만 켠다.
//   갈래를 아는 팩은 안 켠다 — 모든 재질이 든 글이라 최적화에 10 초가 들고, 쓰는 갈래만 남기는 일은 드라이버가 한다.
// [기본값] 왜 0 이 아닌가: «모름» 은 모든 모듈이 든 길이라 드라이버가 하나를 짓는 데 5 초가 든다. 우리 재질은 늘 갈래를 알리고, 예순네 가지를 넘었을 때만 0 을 알린다.
// [미리 짓기] 모드가 IrisApi.assignPipeline 으로 알린 파이프라인은 다음 프레임에 뒤에서 짓는다(IrisRenderingPipeline.preparePipelines) — 따로 할 일이 없다.
//   그래서 모드는 효과를 읽을 때 쓸 갈래를 모두 알려야 한다 · 처음 그릴 때 알리면 그 프레임이 멈춘다.
// [8판] 입자 한 판(RadOit.ONE)과 겹치면 둘 다 바꾼 사본을 짓는다.
// 계약: 하네스 projects/shader_fx/spec/12_팩_조각_부피.md §3
