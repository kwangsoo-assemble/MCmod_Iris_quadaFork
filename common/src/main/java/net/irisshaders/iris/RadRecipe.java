package net.irisshaders.iris;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

// quadaFork — 재질 갈래 사본 · 파이프라인 정의 SFX_RECIPE 의 수를 팩 셰이더 글의 상수로 굳힌다
public record RadRecipe(int recipe, int more) {
	private static final String DEFINE = "SFX_RECIPE", DEFINE_MORE = "SFX_RECIPE_MORE";  // 모드 파이프라인의 셰이더 정의
	private static final String DECLARED = "uniform int sfxRecipe;";  // 팩 조각의 선언 — 이 꼴 그대로 한 줄
	// ⚠ 선언은 남긴다(유니폼 자리가 안 바뀌게)
	private static final Pattern NAME = Pattern.compile("(?<!uniform int )\\bsfxRecipe\\b");
	private static final Pattern NAME_MORE = Pattern.compile("(?<!uniform int )\\bsfxRecipeMore\\b");

	// 팩 프로그램이 갈래를 아는가
	public static boolean known(Collection<String> sources) {
		return sources.stream().anyMatch(text -> text.contains(DECLARED));
	}

	// 이 파이프라인의 갈래 — 없으면 null(셰이더는 0 «모름» 으로 돈다)
	public static RadRecipe of(RenderPipeline pipeline) {
		var defines = pipeline.getShaderDefines().values();
		int recipe = number(defines.get(DEFINE)), more = number(defines.get(DEFINE_MORE));
		return recipe > 0 ? new RadRecipe(recipe, more) : null;
	}

	private static int number(String text) {
		try {
			return text == null ? 0 : Math.max(0, Integer.parseInt(text.trim()));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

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
//   모드가 «켜진 모듈» 을 정수 하나로 접어 파이프라인 정의에 싣고, 여기서 글 속의 sfxRecipe 를 그 수로 바꾼다. 상수가 된 if 는 드라이버가 지운다.
//   전처리(#if)로는 안 된다 — Iris 가 팩을 읽을 때 전처리를 먼저 끝낸다.
// [미리 짓기] 모드가 IrisApi.assignPipeline 으로 알린 파이프라인은 다음 프레임에 뒤에서 짓는다(IrisRenderingPipeline.preparePipelines) — 따로 할 일이 없다.
//   그래서 모드는 효과를 읽을 때 쓸 갈래를 모두 알려야 한다 · 처음 그릴 때 알리면 그 프레임이 멈춘다.
// [8판] 입자 한 판(RadOit.ONE)과 겹치면 둘 다 바꾼 사본을 짓는다.
// 계약: 하네스 projects/shader_fx/spec/12_팩_조각_부피.md §3
