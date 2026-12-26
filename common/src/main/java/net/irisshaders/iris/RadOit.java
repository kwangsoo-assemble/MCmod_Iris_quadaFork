package net.irisshaders.iris;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeFunction;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;

import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

// quadaFork — 반투명 그리기 판 상태 · 팩 셰이더가 radOitPass 를 쓸 때만 돈다
public final class RadOit {
	// 0 한 판(원래) · 1 OIT 아닌 조각 판 · 6 깊이 범위 판 · 7 투과량 판 · 2 색 누적 판 · 3 물 · 유리 맨 앞 한 겹 · 5 맨 위 한 장(시스루 글) · 8 입자 한 판
	public static int pass = 0;
	private static int users = 0;
	private static Consumer<RenderPass> third = null;
	private static final Map<RenderPipeline, RenderPipeline> NO_DEPTH_WRITE = new IdentityHashMap<>();
	// 팩 RaD OIT 버퍼 — 12 깊이 범위(6판 씀) · 13 · 14 투과량 칸(7판 씀)
	private static final int RANGE = 12;
	private static final int[] BINS = {13, 14};

	private RadOit() {
	}

	// ── 판 사이 고리 — 반투명 묶음 판 패스를 닫은 직후 · 판 사이 버퍼 넘기기 앞(ShaderFX 스텐실 포털 · 1.12.4.7) ──
	// 받는 쪽은 그 자리에서 자기 패스를 열어 지금 판(pass)으로 그린다 · 팩이 radOitPass 를 안 쓰면 판 0 으로 한 번
	private static final java.util.List<java.util.function.IntConsumer> WORLD_PASS_HOOKS = new java.util.concurrent.CopyOnWriteArrayList<>();

	public static void addWorldPassHook(java.util.function.IntConsumer hook) {
		WORLD_PASS_HOOKS.add(hook);
	}

	private static void afterWorldPass() {
		for (var hook : WORLD_PASS_HOOKS) {
			try {
				hook.accept(pass);
			} catch (RuntimeException e) {
				Iris.logger.warn("[RAD-OIT] 판 사이 고리가 깨졌다 (판 {})", pass, e);
			}
		}
	}

	// ── 판 건너뛰기 · 재는 칸 — 팩 shaders.properties rad.oitSkip · rad.oitTiming(없으면 둘 다 끔) ──
	private static boolean skip = false;
	private static boolean timing = false;
	private static boolean inHand = false;

	public static void configure(boolean skipDraws, boolean measure) {
		skip = skipDraws;
		timing = measure;
		Timing.reset();
		Iris.logger.info("[RAD-OIT] skip {} · timing {}", skip, timing);
	}

	// 팩이 OIT 조각을 고르는 길 — radOitWrite.glsl 의 부르는 함수(프로그램 글에서 찾는다)
	public static final int ROUTE_BLEND = 0;  // RadOitSplit · RadOitHand — 알파 블렌드(770 · 771)만 OIT
	public static final int ROUTE_VFX = 1;  // RadOitSplitVfx — 알파 · 미리곱 · 가산
	public static final int ROUTE_ALWAYS = 2;  // RadOitSplitWater · RadOitCloud — 블렌드와 상관없이 OIT 일 수 있다
	public static final int ROUTE_FIRST = 3;  // RAD_OIT_FIRST_ONLY — 1판만
	public static final int ROUTE_UNKNOWN = 4;  // 위 어느 것도 아님 — 건너뛰지 않는다

	public static int route(Collection<String> sources) {
		boolean vfx = false, always = false, first = false, blend = false;
		for (var text : sources) {
			vfx |= text.contains("RadOitSplitVfx(albedo");
			always |= text.contains("RadOitSplitWater(albedo") || text.contains("RadOitCloud(albedo");
			first |= text.contains("radOitPass > 1) discard");
			blend |= text.contains("RadOitSplit(albedo") || text.contains("RadOitHand(albedo");
		}
		if (always) return ROUTE_ALWAYS;
		if (vfx) return ROUTE_VFX;
		if (first) return ROUTE_FIRST;
		return blend ? ROUTE_BLEND : ROUTE_UNKNOWN;
	}

	// 블렌드 갈래 — 팩 RadOitSplitVfx 와 같은 가름(blendFunc 색 src · dst GL 값)
	public static final int ALPHA = 0, PREMUL = 1, ADD = 2, OTHER = 3, NONE = 4;
	private static final String[] KIND_NAMES = {"알파", "미리곱", "가산", "그 밖", "블렌드 없음"};

	public static int blendKind(BlendMode blend) {
		if (blend == null) return NONE;
		int src = blend.srcRgb(), dst = blend.dstRgb();
		if (src == 770 && dst == 771) return ALPHA;
		if (src == 1 && dst == 771) return PREMUL;
		if (dst == 1 && (src == 770 || src == 1)) return ADD;
		return OTHER;
	}

	// 이 그리기가 이 판에서 조각을 하나도 남기지 않는가 — 팩이 끝(RadOitRoute)에서 버리는 조건과 같다
	public static boolean drawsNothing(int route, int kind) {
		if (!skip || pass == 0) return false;
		return switch (route) {
			case ROUTE_FIRST -> pass > 1;
			case ROUTE_BLEND -> pass != 1 && kind != ALPHA;
			case ROUTE_VFX -> kind == ADD ? pass != 2 : (kind == OTHER || kind == NONE) && pass != 1;
			default -> false;
		};
	}

	// 그리기 수 — 재는 칸이 켜졌을 때만 · 돌려준 값 그대로 돌려준다
	public static boolean count(boolean skipped, int kind) {
		if (timing) Timing.draw(inHand ? (pass == 1 ? 6 : 7) : slot(pass), kind, skipped);
		return skipped;
	}

	private static int slot(int p) {
		return switch (p) {
			case 1 -> 0;
			case 6 -> 1;
			case 7 -> 2;
			case ONE -> 3;
			case 2 -> 4;
			default -> 5;
		};
	}

	// 판별 GPU 시간 — 타임스탬프 질의 묶음 넷을 돌려 쓴다(값은 몇 프레임 늦게 · 기다리지 않는다)
	private static final class Timing {
		static final int RING = 4, WORLD = 6, MARKS = WORLD + 3;  // 판 여섯 · 경계 일곱 · 손 둘
		static final String[] SLOTS = {"1", "6", "7", "8", "2", "3", "손1", "손2"};
		static GpuQueryPool[] pools;
		static final boolean[][] written = new boolean[RING][MARKS];
		static int frame = -1;
		static final long[] gpu = new long[WORLD + 1];
		static int worldFrames, handFrames;
		static final long[][] drawn = new long[SLOTS.length][5];
		static final long[][] skipped = new long[SLOTS.length][5];
		static long since = System.nanoTime();
		static boolean failed = false;

		static void reset() {
			for (var row : drawn) java.util.Arrays.fill(row, 0);
			for (var row : skipped) java.util.Arrays.fill(row, 0);
			java.util.Arrays.fill(gpu, 0);
			worldFrames = handFrames = 0;
			since = System.nanoTime();
		}

		static void draw(int slot, int kind, boolean skip) {
			(skip ? skipped : drawn)[slot][kind]++;
		}

		static GpuQueryPool pool() {
			return pools == null ? null : pools[Math.floorMod(frame, RING)];
		}

		static void mark(int index) {
			var pool = pool();
			if (pool == null) return;
			try {
				RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, index);
				written[Math.floorMod(frame, RING)][index] = true;
			} catch (RuntimeException e) {
				fail(e);
			}
		}

		static void fail(RuntimeException e) {
			if (!failed) Iris.logger.warn("[RAD-OIT] GPU 시간 없음 — 타임스탬프 질의 실패", e);
			failed = true;
			pools = null;
		}

		// 세계 반투명 묶음마다 한 번 — 이 묶음의 질의 자리를 넘기 전에 네 프레임 전 값을 읽는다
		static void beginFrame() {
			if (!failed && pools == null) {
				try {
					pools = new GpuQueryPool[RING];
					for (int i = 0; i < RING; i++) pools[i] = RenderSystem.getDevice().createTimestampQueryPool(MARKS);
				} catch (RuntimeException e) {
					fail(e);
				}
			}
			frame++;
			var pool = pool();
			if (pool != null) {
				var w = written[Math.floorMod(frame, RING)];
				try {
					var v = pool.getValues(0, MARKS);
					if (w[0] && w[WORLD] && present(v, 0, WORLD)) {
						for (int i = 0; i < WORLD; i++) gpu[i] += v[i + 1].getAsLong() - v[i].getAsLong();
						worldFrames++;
					}
					if (w[WORLD + 1] && w[WORLD + 2] && present(v, WORLD + 1, WORLD + 2)) {
						gpu[WORLD] += v[WORLD + 2].getAsLong() - v[WORLD + 1].getAsLong();
						handFrames++;
					}
				} catch (RuntimeException e) {
					fail(e);
				}
				java.util.Arrays.fill(w, false);
			}
			long now = System.nanoTime();
			if (now - since >= 10_000_000_000L) {
				log((now - since) / 1e9);
				reset();
			}
		}

		static boolean present(java.util.OptionalLong[] v, int from, int to) {
			for (int i = from; i <= to; i++) if (v[i].isEmpty()) return false;
			return true;
		}

		static void log(double seconds) {
			var out = new StringBuilder(String.format("[RAD-OIT] 판별 %.1f초 · 세계 %d프레임", seconds, worldFrames));
			if (pools == null) {
				out.append(" · GPU 시간 없음");
			} else {
				double total = 0;
				out.append(" · GPU ms/프레임");
				for (int i = 0; i < WORLD; i++) {
					double ms = worldFrames == 0 ? 0 : gpu[i] / 1e6 / worldFrames;
					total += ms;
					out.append(String.format(" %s판 %.3f", SLOTS[i], ms));
				}
				out.append(String.format(" · 합 %.3f · 손 %.3f(%d프레임)", total, handFrames == 0 ? 0 : gpu[WORLD] / 1e6 / handFrames, handFrames));
			}
			out.append(String.format(" · 건너뛰기 %s", skip ? "켬" : "끔"));
			int frames = Math.max(worldFrames, 1);
			for (int s = 0; s < SLOTS.length; s++) {
				out.append(" | ").append(SLOTS[s]).append("판 그리기/프레임");
				for (int k = 0; k < 5; k++) {
					if (drawn[s][k] + skipped[s][k] == 0) continue;
					out.append(String.format(" %s %.1f", KIND_NAMES[k], drawn[s][k] / (double) frames));
					if (skipped[s][k] > 0) out.append(String.format("(+건너뜀 %.1f)", skipped[s][k] / (double) frames));
				}
			}
			Iris.logger.info(out.toString());
		}
	}

	public static void addUser() {
		users++;
	}

	public static void removeUser() {
		users = Math.max(0, users - 1);
	}

	public static boolean active() {
		return users > 0 && Iris.isPackInUseQuick();
	}

	// 깊이 범위 · 투과량 · 색 누적 판은 깊이를 안 쓴다
	public static boolean noDepthWritePass() {
		return pass == 6 || pass == 7 || pass == 2;
	}

	// gbuffers 가 OIT 버퍼를 읽을 때는 쓰는 짝의 반대(판 사이 복사본)
	public static ImmutableSet<Integer> readCopySide(ImmutableSet<Integer> flipped) {
		var set = new HashSet<>(flipped);
		toggle(set, RANGE);
		for (int index : BINS) {
			toggle(set, index);
		}
		return ImmutableSet.copyOf(set);
	}

	private static void toggle(HashSet<Integer> set, int index) {
		if (!set.remove(index)) {
			set.add(index);
		}
	}

	// 같은 바닐라 파이프라인을 깊이 쓰기만 끈 사본으로(깊이 비교는 그대로)
	public static RenderPipeline noDepthWrite(RenderPipeline pipeline) {
		var depth = pipeline.getDepthStencilState();
		if (depth == null || !depth.writeDepth()) {
			return pipeline;
		}

		return NO_DEPTH_WRITE.computeIfAbsent(pipeline, NoDepthWrite::new);
	}

	private static final class NoDepthWrite extends RenderPipeline {
		private NoDepthWrite(RenderPipeline source) {
			super(source.getLocation(), source.getShaders(), source.getShaderDefines(), source.getBindGroupLayouts(),
				source.getColorTargetStates().toArray(new ColorTargetState[0]), withoutWrite(source.getDepthStencilState()),
				source.getPolygonMode(), source.isCull(), source.getVertexFormatBindings().toArray(new VertexFormat[0]),
				source.getPrimitiveTopology(), source.pushConstantSize());
		}

		private static DepthStencilState withoutWrite(DepthStencilState depth) {
			return new DepthStencilState(depth.depthTest(), false, depth.depthBiasScaleFactor(), depth.depthBiasConstant(), depth.stencilTest());
		}
	}

	// 색 누적 판 동안 지형 반투명 그리기를 남겨 둔다(3판에서 새 렌더 패스로 다시 부른다)
	public static void keepThird(Consumer<RenderPass> draw) {
		if (pass == 2) {
			third = draw;
		}
	}

	// 세계 반투명 묶음 — 판마다 렌더 패스를 새로 연다(투과량 칸을 다음 판이 읽는다)
	public static void worldPasses(Consumer<RenderPass> draw, Supplier<RenderPass> open, Runnable afterSolid, IntsConsumer copy, IntsConsumer clear, MoveConsumer move) {
		if (!active()) {
			run(draw, open);
			afterWorldPass();
			return;
		}

		try {
			if (timing) {
				Timing.beginFrame();
				Timing.mark(0);
			}
			oneSeen = false;
			oneOwner = null;
			worldPass(1, draw, open);
			afterSolid.run();
			if (timing) Timing.mark(1);
			worldPass(6, draw, open);
			copy.accept(RANGE);
			if (timing) Timing.mark(2);
			worldPass(7, draw, open);
			copy.accept(BINS);
			if (timing) Timing.mark(3);
			if (oneSeen) {
				clear.accept(ONE_RANGE);  // 7판 칸은 반대 짝에 복사해 두었다
				worldPass(ONE, draw, open);
				move.accept(ONE_COLOR, VFX_COLOR);
				move.accept(ONE_RANGE, VFX_RANGE);
				clear.accept(ONE_COLOR);  // 2판이 빈 장에 더한다
			}
			if (timing) Timing.mark(4);
			worldPass(2, draw, open);
			if (timing) Timing.mark(5);
			if (third != null) {
				var last = third;
				third = null;
				worldPass(3, last, open);
			}
			clear.accept(LAYER);  // 7판 칸은 다 읽었다 — 5판이 빈 장에 그린다
			if (timing) Timing.mark(6);
		} finally {
			pass = 0;
			oneOpen = false;
			third = null;
		}
	}

	// ⚠ 판 사이 고리(포털)는 스스로 그린다 — 그동안은 한 판으로 고르지 않고, 8판에서는 부르지 않는다
	private static void worldPass(int next, Consumer<RenderPass> draw, Supplier<RenderPass> open) {
		pass = next;
		oneOpen = true;
		run(draw, open);
		oneOpen = false;
		if (next != ONE) {
			afterWorldPass();
		}
	}

	@FunctionalInterface
	public interface IntsConsumer {
		void accept(int... indices);
	}

	@FunctionalInterface
	public interface MoveConsumer {
		void accept(int from, int to);
	}

	private static void run(Consumer<RenderPass> draw, Supplier<RenderPass> open) {
		try (var renderPass = open.get()) {
			draw.accept(renderPass);
		}
	}

	// ── 입자 한 판(8판) — 1 · 6 · 7 · 2판에서 빼고 7판 뒤에 한 번만 그린다 ──
	public static final int ONE = 8;
	private static final int ONE_COLOR = 11;  // 빌려 쓰는 자리 — 색 누적(2판 전까지 빈다) · 입자 색 · 덮임(미리곱 덮기)
	private static final int ONE_RANGE = 13;  // 빌려 쓰는 자리 — 투과량 칸(7판 뒤 복사해 두었다) · 입자 깊이 범위(1 / 가까운, 먼 · RAD_MAX)
	private static final int VFX_COLOR = 24;  // 팩 버퍼 — 8판 뒤 옮겨 둔 입자 색
	private static final int VFX_RANGE = 25;  // 팩 버퍼 — 8판 뒤 옮겨 둔 입자 깊이 범위
	private static final BlendMode MAX_BLEND = new BlendMode(BlendModeFunction.RAD_MAX_ID, BlendModeFunction.RAD_MAX_ID,
		BlendModeFunction.RAD_MAX_ID, BlendModeFunction.RAD_MAX_ID);
	private static final int DISTORT = 10;  // 팩 버퍼 — ShaderFX 화면 왜곡
	private static final Map<RenderPipeline, RenderPipeline> ONE_COPIES = new IdentityHashMap<>();
	private static boolean oneOpen = false;  // 세계 판 안(손 · 고리 밖)
	private static boolean oneSeen = false;  // 이번 프레임 1판에서 고른 그리기가 있었나
	private static String oneOwner = null;  // 이번 프레임 8판을 쓰는 모드 — 먼저 그린 쪽 하나

	private static final java.util.Set<String> SORTED_MODS = new java.util.concurrent.CopyOnWriteArraySet<>(java.util.Set.of("shaderfx"));

	// 입자를 먼 것부터 그리는 모드 — 이 모드의 파이프라인만 8판을 탄다(다른 모드는 정렬을 갖춘 뒤 반사로 알린다)
	public static void addSortedMod(String namespace) {
		SORTED_MODS.add(namespace);
	}

	// 팩 프로그램이 8판을 아는가
	public static boolean knowsOne(Collection<String> sources) {
		return sources.stream().anyMatch(text -> text.contains("radOitPass == 8"));
	}

	// 8판에 갈 수 있는 파이프라인인가 — 깊이를 쓰는 것은 1판 깊이를 남이 읽으니 옛 길 · 가산은 원래 2판 한 번뿐이라 옛 길
	public static boolean fitsOne(boolean knows, int route, int kind, RenderPipeline pipeline) {
		if (!knows || route != ROUTE_VFX || kind != ALPHA && kind != PREMUL) {
			return false;
		}
		var depth = pipeline.getDepthStencilState();
		return (depth == null || !depth.writeDepth()) && SORTED_MODS.contains(pipeline.getLocation().getNamespace());
	}

	// 이 그리기를 한 판으로 보내는가
	public static boolean takesOne(boolean knows, int route, int kind, RenderPipeline pipeline) {
		if (!oneOpen || !fitsOne(knows, route, kind, pipeline)) {
			return false;
		}
		String owner = pipeline.getLocation().getNamespace();
		if (pass == 1 && oneOwner == null) {
			oneOwner = owner;
			oneSeen = true;
		}
		return owner.equals(oneOwner);
	}

	public static boolean isOne(RenderPipeline pipeline) {
		return pipeline instanceof One;
	}

	// 8판 전용 셰이더 글 — 판 번호를 상수로 굳혀 다른 판 코드가 컴파일에서 사라진다 · ⚠ 선언은 남긴다(유니폼 자리가 안 바뀌게)
	public static Map<PatchShaderType, String> oneSources(Map<PatchShaderType, String> sources) {
		var result = new java.util.EnumMap<>(sources);
		result.replaceAll((stage, text) -> text.replaceAll("(?<!uniform int )\\bradOitPass\\b", "8"));
		return result;
	}

	public static RenderPipeline one(RenderPipeline pipeline) {
		return ONE_COPIES.computeIfAbsent(pipeline, One::new);
	}

	private static final class One extends RenderPipeline {
		private One(RenderPipeline source) {
			super(source.getLocation(), source.getShaders(), source.getShaderDefines(), source.getBindGroupLayouts(),
				source.getColorTargetStates().toArray(new ColorTargetState[0]), source.getDepthStencilState(),
				source.getPolygonMode(), source.isCull(), source.getVertexFormatBindings().toArray(new VertexFormat[0]),
				source.getPrimitiveTopology(), source.pushConstantSize());
		}
	}

	// ── 맨 위 덮기 — 바닐라가 반투명 뒤에 그리는 시스루 글(5판) ──
	public static final int OVER = 5;
	private static final int LAYER = 13;  // 팩 RaD OIT 투과량 칸 — 색 누적 뒤에는 비워서 시스루 글 한 장으로 쓴다
	private static final BlendMode OVER_BLEND = new BlendMode(1, 771, 1, 771);  // ONE · ONE_MINUS_SRC_ALPHA
	private static final Map<RenderPipeline, RenderPipeline> OVER_COPIES = new IdentityHashMap<>();

	// 팩 프로그램이 5판을 아는가 — 모르는 팩 · 프로그램은 판 0 으로 원래처럼 그린다
	public static boolean knowsOver(Collection<String> sources) {
		return sources.stream().anyMatch(text -> text.contains("radOitPass == 5"));
	}

	// 시스루 장 블렌드만 다른 사본 — 파이프라인 키를 가른다
	public static RenderPipeline over(RenderPipeline pipeline) {
		return OVER_COPIES.computeIfAbsent(pipeline, Over::new);
	}

	private static final class Over extends RenderPipeline {
		private Over(RenderPipeline source) {
			super(source.getLocation(), source.getShaders(), source.getShaderDefines(), source.getBindGroupLayouts(),
				source.getColorTargetStates().toArray(new ColorTargetState[0]), source.getDepthStencilState(),
				source.getPolygonMode(), source.isCull(), source.getVertexFormatBindings().toArray(new VertexFormat[0]),
				source.getPrimitiveTopology(), source.pushConstantSize());
		}
	}

	// 출력마다의 블렌드 — 5판은 시스루 장 자리만 덮기로 · 8판은 빌린 두 자리만 바꾸고 안 쓰는 버퍼를 끈다
	public static java.util.List<BlendMode> passBlends(RenderPipeline pipeline, java.util.List<BlendMode> blends, int[] drawBuffers,
		java.util.function.IntUnaryOperator attachment) {
		boolean one = pipeline instanceof One;
		if (!one && !(pipeline instanceof Over)) {
			return blends;
		}

		var result = new java.util.ArrayList<>(blends);
		for (int i = 0; i < drawBuffers.length; i++) {
			int buffer = drawBuffers[i];
			if (one) {
				if (buffer != DISTORT) {
					result.set(attachment.applyAsInt(i), buffer == ONE_COLOR ? OVER_BLEND : buffer == ONE_RANGE ? MAX_BLEND : BlendMode.KEEP);
				}
			} else if (buffer == LAYER) {
				result.set(attachment.applyAsInt(i), OVER_BLEND);
			}
		}
		return java.util.Collections.unmodifiableList(result);
	}

	public static void overPass(Runnable draw) {
		if (!active()) {
			draw.run();
			return;
		}

		try {
			pass = OVER;
			draw.run();
		} finally {
			pass = 0;
		}
	}

	// 손 — 불투명 패스는 1판 · 반투명 패스는 2판(팩이 손 몫 버퍼에 따로 덮는다)
	public static void handPass(boolean solid, Runnable draw) {
		if (!active()) {
			draw.run();
			return;
		}

		try {
			inHand = true;
			if (timing && !solid) Timing.mark(6);
			pass = solid ? 1 : 2;
			draw.run();
			if (timing && !solid) Timing.mark(7);
		} finally {
			pass = 0;
			inHand = false;
		}
	}

	// 손을 조각으로 가르는가 — 켜져 있으면 아이템 단위로 가르지 않고 두 패스에 다 보낸다
	public static boolean splitsHand() {
		return inHand;
	}
}

// ════ 설명 ════
// [판 차례] 왜: 바닐라 26.4 OIT(OitStage)와 같은 «투과 곡선» 생각 — 조각마다 자기 앞에 있는 반투명이 빛을 얼마나 가리는지 곱해 더한다.
//   1판: OIT 아닌 조각(글자 · 불투명 파츠)이 깊이를 쓴다 · 그 뒤 depthtex1 을 다시 복사해 물 안개가 그 깊이를 본다(물 뒤 글자가 물 색에 묻히던 것 · 🙋 2026-12-15).
//   6판: OIT 조각 전부가 깊이 범위 버퍼에 (-가까운, 먼) 선형 깊이를 RAD_MAX 블렌드로 남긴다 — 화소마다 칸을 그 범위에 촘촘히 편다.
//   7판: OIT 조각 전부가 깊이 칸 버퍼에 흡수량을 더한다 — 더하기라 그리는 차례와 상관없다.
//   2판: OIT 조각이 칸에서 «자기 앞 투과량» 을 읽어 색에 곱해 누적 버퍼에 더한다 — 칸을 읽으려고 7판과 렌더 패스를 끊는다.
//   gbuffers 는 읽는 짝 = 쓰는 짝(ExtendedShader 샘플러 · WorldRenderTargets 쓰기가 같은 뒤집힘 집합)이라 그대로면 그리면서 읽는다 →
//   판 사이에 쓴 짝을 반대 짝으로 복사하고, radOitPass 셰이더의 샘플러만 12 · 13 · 14 를 반대 짝으로 읽는다(합성은 쓴 짝 그대로).
//   그 앞 꼴(가중 평균 OIT · rad.3 까지)은 겹의 앞뒤를 몰라 유리 · 물 · 구름이 반반 섞였다(🙋 «물과 구름이 타 반투명 요소와 색이 섞이는게 많이 어색한듯 해»).
// [noDepthWrite] 왜: 반투명 조각이 깊이를 쓰면 그 뒤에 늦게 그려지는 반투명이 깊이 비교로 버려진다 —
//   🙋 2026-12-15 확인: QAT 후광 뒤 슬라임 · 유리 · 파티클 · 구름 · 다른 QAT 글자 … 이 안 보였다(그리는 차례 그대로).
//   6 · 7 · 2판만 깊이 쓰기를 끈 사본 파이프라인으로 그린다(파이프라인 키가 달라 따로 만들어진다).
// [RAD_MAX] 왜: Iris 팩 blend 줄은 계수 넷뿐이고 Vulkan 연산은 ADD 로 박혀 있다 — 바닐라 26.4 깊이 범위처럼 MAX 가 있어야 범위를 순서 없이 모은다.
//   계수 낱말 RAD_MAX(값 GL_MAX)를 표지로 넣어 VulkanGraphicsPipeline · GlPipelineState 가 연산을 바꾼다.
// [3판] 왜: BSL 굴절 · 카메라 물속 안개 · 빛줄기는 맨 앞 물 · 유리 한 겹의 깊이(depthtex0)와 표지(colortex6 · 1)를 읽는다.
//   그 깊이는 모든 OIT 판 뒤에 써야 한다 — 먼저 쓰면 그 뒤 반투명이 물 · 유리 뒤에서 깊이 비교로 버려진다(유리 뒤 연기가 사라지던 것).
//   그래서 2판의 지형 반투명 호출을 남겨 두었다가 끝에 원래(깊이 쓰는) 파이프라인으로 한 번 더 부른다 · 셰이더가 radOitPass 3 에서 깊이 · 표지만 남긴다.
// [감싸는 자리] 왜: executeClassicTransparency 안에 엔티티 · 지형 · 파티클 · 구름 · 날씨 · 월드 경계가 다 있다 — 통째로 감싸야 구름 · 날씨도 칸에 든다.
//   손 반투명은 프레임그래프 뒤 따로(다른 투영으로) 그려져 세계 칸과 깊이 눈금이 맞지 않는다 → 1 · 2판만 · 팩이 손 몫 버퍼에 덮는다.
// [손] 왜: 원래 Iris 는 든 아이템이 반투명 블록인가로 패스를 가른다 — 그 가름을 안 타는 것(Figura FirstPerson 파츠)은 두 패스에 다 그려져,
//   불투명 패스에서 반투명 조각이 깊이를 쓰고 그 뒤 세계 반투명을 통째로 지웠다. 불투명 아이템 · 팔 스킨의 반투명 조각도 같다.
//   조각이 판으로 갈리니 두 패스에 다 보내고, 1판(불투명 패스)은 OIT 아닌 조각 · 2판(반투명 패스)은 OIT 조각만 남긴다.
//   설계: 하네스 projects/mc_repositories/design/OIT_반투명전체_26.4/plan.md 「개발 중 바뀐 것」
// [구름] 왜: rad.3 의 구름 4 · 5판(깊이만 → 맨 앞 면만)은 없앴다 — 투과 곡선에서는 뒤 면이 앞 면 투과량만큼 흐려지고, 구름 깊이를 쓰면 구름 뒤 반투명이 다시 막힌다.
// [판 건너뛰기] 왜: 판마다 묶음 통째를 다시 그려, 블렌드만으로 «이 판에서 조각을 하나도 안 남긴다» 가 정해지는 그리기도 정점 · 조각을 다 돈다(팩이 끝에서 버림).
//   drawsNothing 은 팩 radOitWrite.glsl 의 끝 갈래와 같은 조건이다 — 그 함수를 바꾸면 여기도 같이(갈래는 프로그램 글의 부르는 함수 이름으로 가린다).
//   물 · 구름(ROUTE_ALWAYS)은 블렌드와 상관없이 OIT 라 거르지 않는다 · 알파 · 미리곱 블렌드는 조각 알파로 갈래가 정해져 거르지 않는다.
//   설계: 하네스 projects/mc_repositories/design/OIT_비용줄이기_26.4/plan.md §4
// [재는 칸] 왜: FPS 만으로는 장면 흔들림(효과 순환)에 묻혀 판 하나 몫(1 ms 안팎)을 못 가른다 — 판 사이 GPU 타임스탬프로 판마다 잰다.
//   질의 묶음 넷을 돌려 써 네 프레임 늦은 값을 기다리지 않고 읽는다 · 눈금은 그대로(NVIDIA 1 눈금 = 1 ns) · 판 사이 복사는 앞 판 몫에 든다.
// [맨 위 덮기] 왜: 바닐라는 시스루 글(executeSeeThrough)을 반투명 묶음 뒤에 그려 늘 맨 위에 둔다. 팩은 모아 둔 반투명을 composite 에서 colortex0 위에 얹으므로,
//   그대로(판 0) 두면 글보다 뒤에 있는 반투명이 글을 덮는다(🙋 2026-12-23 «뒤에 보이는 파티클과 반투명 요소들이 글자를 뚫고 보이는 문제»).
//   5판은 글을 비운 colortex13 한 장에 미리곱 «덮기» 로 모으고, 팩 합성이 반투명을 다 얹은 뒤 그 장을 덮는다.
//   ⚠ 색 누적(11)에 바로 덮지 않는다(1.12.4.9 의 4판) — 같은 깊이에 겹친 겹(현수막 무늬)은 누적 알파가 1 을 넘고 합성이 나눠서 고르므로,
//   나누기 전에 덮으면 겹이 많은 자리일수록 글 배경이 옅어진다(🙋 2026-12-23 «배경 뒤의 현수막 패턴에는 색이 제대로 안섞이는 것 같아»).
//   비우는 일은 시스루 글이 없는 프레임에도 한다 — 팩은 매크로 RAD_OIT_OVER_LAYER 가 있으면 늘 그 장을 읽는다.
//   ⚠ 팩 blend.<프로그램>.colortex13 은 더하기(ONE ONE)로 박혀 있어 이 판의 파이프라인 사본만 블렌드를 바꾼다.
//   5판을 모르는 팩(옛 팩 · 다른 팩)의 프로그램은 radOitPass 0 을 받는다 — 5 를 받으면 옛 팩은 글을 버린다.
// [입자 한 판] 왜: 연기처럼 큰 입자가 겹치면 1 · 6 · 7 · 2판이 화면을 겹 수만큼 네 번 칠한다 — 1080p 에서 부드러운 연기 32 장 36.5 ms · 한 판이면 4 ms.
//   입자는 모드가 이미 먼 것부터 그리니 8판에서 미리곱 «덮기» 한 번이면 입자끼리의 앞뒤가 맞고, 다른 반투명과의 앞뒤는 팩이 맞춘다
//   (입자 앞 유리 · 물은 7판이 남긴 앞 겹 · 입자 뒤 유리 · 물은 8판이 남긴 덮임과 깊이 범위).
//   셰이더는 판 번호를 8 로 굳힌 사본을 쓴다 — 나머지 판의 코드가 사라져 Kila 연기 32 장이 21.5 → 16.6 ms(1080p).
//   ⚠ 그 사본은 팩을 읽을 때 미리 짓는다(ExtendedShader.preparePipelines · fitsOne) — 첫 그리기 때 지으면 게임을 켠 뒤 첫 연기에서 화면이 약 2초 멈춘다(1.12.4.12 ~ 13 의 결함).
//   가산(불씨 · 빛)은 8판에 넣지 않는다 — 모드가 늘 알파 묶음 뒤에 그려 연기 뒤 불씨가 연기 위로 나온다 · 2판에서는 입자 덮임 × 깊이로 가려진다.
//   한 프레임에 한 모드만 — 앞뒤는 모드 안에서만 맞춰져 있어, 둘을 한 장에 덮으면 늦게 그리는 쪽의 먼 입자가 앞 모드의 가까운 입자 위로 나온다.
//   먼저 그린 쪽이 8판을 쓰고 나머지는 옛 길로 가서 2판에서 앞뒤가 맞는다 · 혼자 나오면 그 모드가 8판을 쓴다.
//   ⚠ 먼 것부터 그리는 모드만(SORTED_MODS) — 8판은 그린 차례대로 덮는다. QuadaParticles 는 카메라 거리로 정렬하지 않아 그늘진 먼 안개가 밝은 앞 안개 위로 나왔다(1.12.4.12 의 결함).
//   그 모드가 정렬을 갖추면 addSortedMod 로 알린다 · 바닐라 반투명 파티클은 깊이를 써서 어차피 옛 길.
//   ⚠ 손 판(handPass)과 고리 안에서는 8판이 없다 — oneOpen 이 꺼져 있어야 한다(켜져 있으면 그 입자가 어느 판에도 안 그려진다).
//   ⚠ 색 버퍼를 새로 붙이지 않는다 — 입자 셰이더가 여덟 장에 쓰면 NVIDIA 드라이버(621.47)가 뒤쪽 재최적화 중 죽는다
//   (nvgpucomp64.dll · Kila 연기 32 장 · 다시 읽고 11 ~ 16초 · 8판을 안 돌려도 · 일곱 장은 멀쩡). 그래서 11 · 13 을 빌려 그리고 24 · 25 로 옮긴다.
//   ⚠ 안 쓰는 버퍼는 BlendMode.KEEP 으로 쓰기를 끈다 — 32비트 실수 버퍼(12)에 섞는 것만으로 4 ms 넘게 든다.
//   설계: 하네스 projects/shader_fx/design/연기_한판/brief.md
// [users] 왜: radOitPass 를 선언한 셰이더가 없으면(RAD_OIT 끔 · 다른 팩) 한 판 그대로 — 그리기 수가 늘지 않는다.
