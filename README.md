# MCmod_Iris_quadaFork

> A fork of [Iris](https://github.com/IrisShaders/Iris) (IrisShaders). On top of Iris `1.12.4` for Minecraft **26.4**, it splits translucent drawing into several passes so a shader pack can blend translucency **order-independently (OIT)** — weighted average with a transmittance curve.

> The changes in this fork were written with an AI coding tool (Claude Code) and checked in real use by the maintainer.
> The first commit is upstream branch `26.4` at `4f8a33f` as is, and the fork commits sit on top of it — the upstream history is not included (see [IrisShaders/Iris](https://github.com/IrisShaders/Iris)).

## At a glance

| Item | Value |
|---|---|
| Version | `1.12.4.5+mc26.4` (upstream `1.12.4` + fork build 5) |
| Target | Minecraft 26.4 · Fabric · client only (NeoForge is not built) |
| Swapping in | Remove the upstream `iris-fabric-*.jar` and add this jar (same mod id `iris` · settings kept) |
| Shader packs | Packs that do not use "What a pack uses" below run exactly as on upstream |
| License | LGPL-3.0 (same as upstream · `LICENSE`) |

## What the fork adds

### ① Translucent drawing in several passes

When a pack shader uses the uniform `radOitPass`, the translucent batch (terrain · entities · particles · hand · clouds · water) is drawn again for each pass.

| Pass | What it does |
|---|---|
| 1 | Non-OIT fragments (painted as opaque) — writes depth |
| 6 | Depth range (pack buffer 12 · MAX blend) |
| 7 | Transmittance (pack buffers 13 · 14) — no depth write |
| 2 | Color accumulation — no depth write |
| 3 | The single front layer of water · glass |

- If the pack does not use `radOitPass`, there is one pass (upstream behavior).
- After pass 1, `depthtex1` is copied again so later passes see the opaque fragments as depth.
- Between passes, the written buffer of each pair becomes the read side.

### ② Pass skipping · per-pass timing

Two keys in the pack's `shaders.properties` (both off when absent).

| Key | Value | What it does |
|---|---|---|
| `rad.oitSkip` | `true` · `false` | Skips draws that would draw nothing in that pass (decided by finding the OIT routing function in the pack shader source) |
| `rad.oitTiming` | `true` · `false` | Logs per-pass GPU time and draw counts per blend kind every 10 s as `[RAD-OIT] 판별 …` |

### ③ MAX blend

Adds the blend name `RAD_MAX` — equation MAX · factors ONE ONE (used by the depth range pass).

## What a pack uses

- Uniform `uniform int radOitPass;` — the current pass number (table above · 0 = single pass)
- Routing function names (pack `radOitWrite.glsl`) — `RadOitSplit` · `RadOitHand` (OIT for alpha blend only) · `RadOitSplitVfx` (alpha · premultiplied · additive) · `RadOitSplitWater` · `RadOitCloud` (regardless of blend) · `radOitPass > 1) discard` (pass 1 only)
- Pack using this fork: the team shader pack `BSL_quadaFork` (private · built on BSL 10.1.9)

## Build

```
JAVA_HOME=<JDK 25> ./gradlew build
```

Output `build/libs/iris-fabric-1.12.4.5+mc26.4.jar`. The fork version is `quada_fork_version` in `gradle.properties`.

# 한국어

> [Iris](https://github.com/IrisShaders/Iris)(IrisShaders)의 포크다 — Minecraft **26.4** 용 Iris `1.12.4` 위에서, 셰이더팩이 **반투명을 순서와 상관없이 섞어 그리는 OIT**(가중 평균 · 투과 곡선)를 쓸 수 있게 반투명 그리기를 여러 판으로 나눈다.

> 이 포크의 바뀐 부분은 AI 코딩 도구(Claude Code)로 작성했고 유지보수자가 실제 사용으로 확인했다.
> 원작 가지 `26.4` 의 `4f8a33f` 를 첫 커밋(원작 그대로)으로 두고, 그 위에 포크 커밋을 올렸다 — 원작 이력은 싣지 않았다(원작 저장소 [IrisShaders/Iris](https://github.com/IrisShaders/Iris) 에서 본다).

## 한눈에

| 항목 | 값 |
|---|---|
| 버전 | `1.12.4.5+mc26.4`(원작 `1.12.4` + 포크 판 5) |
| 타깃 | Minecraft 26.4 · Fabric · 클라이언트 전용(NeoForge 는 빌드하지 않는다) |
| 바꿔 끼우기 | 원작 `iris-fabric-*.jar` 를 빼고 이 jar 를 넣는다(모드 id `iris` 같음 · 설정 그대로) |
| 셰이더팩 | 아래 «팩이 쓰는 것» 을 쓰지 않는 팩에서는 원작과 똑같이 돈다 |
| 라이선스 | LGPL-3.0(원작과 같음 · `LICENSE`) |

## 포크가 더한 것

### ① 반투명 여러 판 그리기

팩 셰이더가 유니폼 `radOitPass` 를 쓰면, 반투명 묶음(지형 · 엔티티 · 파티클 · 손 · 구름 · 물)을 판마다 다시 그린다.

| 판 | 하는 일 |
|---|---|
| 1 | OIT 가 아닌 조각(불투명하게 칠할 것) — 깊이를 쓴다 |
| 6 | 깊이 범위(팩 버퍼 12 · 블렌드 MAX) |
| 7 | 투과량(팩 버퍼 13 · 14) — 깊이를 안 쓴다 |
| 2 | 색 누적 — 깊이를 안 쓴다 |
| 3 | 물 · 유리 맨 앞 한 겹 |

- 팩이 `radOitPass` 를 쓰지 않으면 한 판(원작 그대로)이다.
- 1판 뒤에 `depthtex1` 을 다시 복사해, 뒤 판이 불투명 조각을 깊이로 본다.
- 판 사이에는 쓴 버퍼 짝을 읽는 짝으로 넘긴다.

### ② 판 건너뛰기 · 판별 재는 칸

팩 `shaders.properties` 키 둘이다(없으면 둘 다 끔).

| 키 | 값 | 하는 일 |
|---|---|---|
| `rad.oitSkip` | `true` · `false` | 그 판에서 아무것도 안 그릴 그리기를 건너뛴다(팩 셰이더 글에서 OIT 조각을 고르는 함수를 찾아 가른다) |
| `rad.oitTiming` | `true` · `false` | 판별 GPU 시간 · 블렌드별 그리기 수를 10 초마다 로그 `[RAD-OIT] 판별 …` 로 찍는다 |

### ③ 블렌드 MAX

블렌드 이름 `RAD_MAX` 를 더했다 — 식 MAX · 계수 ONE ONE(깊이 범위 판이 쓴다).

## 팩이 쓰는 것

- 유니폼 `uniform int radOitPass;` — 지금 판 번호(위 표 · 0 = 한 판)
- 조각을 고르는 함수 이름(팩 `radOitWrite.glsl`) — `RadOitSplit` · `RadOitHand`(알파 블렌드만 OIT) · `RadOitSplitVfx`(알파 · 미리곱 · 가산) · `RadOitSplitWater` · `RadOitCloud`(블렌드와 상관없이) · `radOitPass > 1) discard`(1판만)
- 이 포크를 쓰는 팩: 팀 셰이더팩 `BSL_quadaFork`(비공개 · BSL 10.1.9 위)

## 빌드

```
JAVA_HOME=<JDK 25> ./gradlew build
```

산출물 `build/libs/iris-fabric-1.12.4.5+mc26.4.jar`. 포크 판 번호는 `gradle.properties` 의 `quada_fork_version`.
