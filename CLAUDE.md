# MCmod_Iris_quadaFork — 작업 안내

Iris 1.12.6(Minecraft 26.4.1 · 원작 가지 `26.4` · 첫 커밋은 `4f8a33f` · 지금 기준은 아래 «원작 기준»)의 포크다. 셰이더팩 OIT 를 위해 반투명 그리기를 여러 판으로 나눈다. 쓰는 사람 쪽 설명은 `README.md`(겉장) · 위키(원본은 하네스 `projects/mc_repositories/wiki/MCmod_Iris_quadaFork/`).

- 설계 정본: 하네스 `projects/mc_repositories/design/` — `Iris_OIT_두판/brief.md`(두 판) · `OIT_반투명전체_26.4/plan.md`(바닐라 반투명 전부 · 투과 곡선) · `OIT_비용줄이기_26.4/plan.md`(판 건너뛰기 · 재는 칸) · `OIT_앞겹정확_26.4/`
- 빌드: `JAVA_HOME="C:/Program Files/Java/jdk-25.0.4.1+1" ./gradlew --no-daemon -q build` → `build/libs/iris-fabric-<판>.jar` · NeoForge 는 `settings.gradle.kts` 에서 뺐다
- 판: `기본버전.N+mc26.4.1` — `gradle.properties` `quada_fork_version` 넷째 자리를 jar 코드가 바뀔 때마다 올린다(하네스 저장소 규칙 «기본버전.N» · 옛 꼬리 `-rad.N` · rad.5 = 5)
- 배포: 26.4.1 본계 · 부계 프로필 `mods/` 둘 다(셰이더팩 · ShaderFX 와 짝) · 옛 jar 는 하네스 `projects/_shared/rollback/` 로
- 원격: `origin` = 우리 저장소(원작 이력 없이 — 첫 커밋 = 원작 `4f8a33f` 의 파일 그대로) · `upstream` = `IrisShaders/Iris`
- 원작 기준: **`5b05d58`**(가지 `26.4`) — 원작을 받을 때 `git fetch upstream` → `git diff <원작 기준> upstream/26.4 | git apply -3` → 커밋 «원작 받기 <옛> → <새>» → 이 줄의 원작 기준을 새 해시로(이력이 이어지지 않아 merge 는 쓰지 않는다)

## 고친 자리

| 자리 | 무엇 |
|---|---|
| `RadOit.java`(새) | 판 상태(`pass` · 0 한 판 · 1 · 6 · 7 · 2 · 3 · 5 시스루 글 한 장 · 8 입자 한 판) · 8판 고르기(`takesOne` — 먼 것부터 그리는 모드만 `SORTED_MODS` · 한 프레임에 한 모드만)와 전용 셰이더 글(`oneSources` — 팩을 읽을 때 `ExtendedShader.preparePipelines` 가 미리 짓는다 · `fitsOne`) · 판 건너뛰기 판정(`route` · `drawsNothing`) · 재는 칸(`Timing` · 타임스탬프 질의) · 깊이 안 쓰는 파이프라인 사본 · 판 사이 고리(`addWorldPassHook` · 판 패스를 닫은 직후 · 버퍼 넘기기 앞) |
| `mixin/vertices/MixinBufferBuilder` | Sodium 묶음 복사(`sodium$push`) 앞에서 덜 끝난 꼭짓점을 마무리하고 뒤에 표시를 남긴다 — 원작은 옛 이름 `push` 를 찾아 끼우지 못했고, 한 묶음에 두 길(`addVertex` · 묶음 복사)이 섞이면 꼭짓점 하나의 법선이 빈 채 남아 삼각형이 어두워졌다. ⚠ `require = 1` 이라 Sodium 이 이름을 또 바꾸면 게임이 켜질 때 멈춘다(말없이 깨지지 않게) |
| `RadOit.handPass` · `splitsHand` · `mixin/MixinLevelRenderer` · `mixin/MixinItemInHandRenderer` · `pathways/HandRenderer` | 1인칭 손을 조각으로 가른다 — 불투명 손 패스는 1판(OIT 아닌 조각)만, 반투명 손 패스는 2판(OIT 조각)만. 원작은 든 아이템이 반투명 블록인가로만 갈라서 Figura `FirstPerson` 반투명 파츠가 불투명 패스에서 깊이를 써 뒤 반투명을 통째로 지웠다. `radOitPass` 를 아는 팩에서만 돈다(다른 팩은 원작 그대로) |
| `mixin/MixinLevelRenderer` | 반투명 묶음을 판마다 다시 그림 · 손 반투명 1 · 2판 · 지형 반투명 3판 · 시스루 글 5판(`executeSeeThrough`) |
| `pipeline/IrisRenderingPipeline` | 판 사이 버퍼 짝 넘기기 · 8판이 빌린 11 · 13 을 24 · 25 로 옮기기(`radMoveOitTarget`) · 1판 뒤 `depthtex1` 다시 복사 |
| `pipeline/WorldRenderPass` · `backend/ForwardingRenderPass` | 그리기 건너뛰기(`skipDraw`) |
| `pipeline/programs/ExtendedShader` | 프로그램이 `radOitPass` 를 쓰는지 · 조각 고르는 길(`radOitRoute`) · 투과량 · 색 판 깊이 끔 · 5판 시스루 장(colortex13) 블렌드 덮기 · 5판을 모르는 프로그램은 판 0 |
| `gl/blending/BlendMode` · `BlendModeFunction` · `opengl/GlPipelineState` · `vulkan/VulkanGraphicsPipeline` | 블렌드 `RAD_MAX`(식 MAX · 계수 ONE ONE) · `KEEP`(그 버퍼에 쓰지 않음) |
| `shaderpack/properties/ShaderProperties` · `PackDirectives` | 팩 키 `rad.oitSkip` · `rad.oitTiming` |
| `uniforms/CommonUniforms` | 유니폼 `radOitPass` |
| `vertices/IrisVertexFormats`(`useParticleIds` · `particle`) · `mixin/vertices/MixinBufferBuilder` · `immediate/MixinBufferSource` · `mixin/MixinWeatherRenderer` · `pipeline/programs/ShaderKey` · `shaderpack/IdMap` | 원작 1.12.6 의 입자 번호 — 팩에 `particle.properties` 가 있을 때만 입자 정점을 늘린다. 늘 늘리면 ShaderFX 의 정점 바로 쓰기와 셰이더 켬 포털 창이 꺼진다(`DirectVertices.accepts` · `VfxDraw.plain`) |
| `RadRecipe.java`(새) · `pipeline/programs/ExtendedShader` · `vulkan/VulkanGraphicsPipeline` · `vulkan/VulkanGraphicsShader` | 재질 갈래 — 파이프라인 정의 `SFX_RECIPE` · `SFX_RECIPE_MORE` 의 수를 팩 글의 `sfxRecipe` · `sfxRecipeMore` 자리에 상수로 준다. Vulkan 은 특수화 상수(번호 90 · 91)라 글은 한 번만 변환하고 갈래마다 파이프라인만 뒤쪽 스레드에서 짓는다 · OpenGL 은 글에 수를 넣은 사본을 짓는다 · 입자가 아닌 프로그램은 «재질 없음»(1)으로 굳혀 재질 코드를 지운다 · 미리 짓기는 모드가 `IrisApi.assignPipeline` 으로 알린 것을 원래 길이 짓는다 |
| `vulkan/VulkanShaderCompiler` | 셰이더 글 → SPIR-V 변환의 최적화를 끈다(맥은 모두 켬) — 드라이버가 스스로 최적화하고, 이 단계가 팩 읽는 시간의 95 % 다. 재질 갈래를 모르는 팩의 입자 조각 셰이더만 켠다: 글에 `RadRecipe.prepare` 가 붙인 `radTuned` 가 있으면 켠다(다 끄면 입자 그리기가 3 ~ 5 % 느리다) |
| `RadStencil.java`(새) · `vulkan/VulkanGraphicsPipeline` · `vulkan/VulkanRenderPassCache` | 스텐실 — 팩 파이프라인이 바닐라 파이프라인의 스텐실을 따른다(패스 깊이에 스텐실 면이 있을 때만) · 그 패스는 스텐실을 남긴다 · 조각 라이브러리 열쇠에 스텐실 칸 |

## 계약 — 이름을 바꾸지 않는다

- 유니폼 `radOitPass` · 팩 키 `rad.oitSkip` · `rad.oitTiming` · 블렌드 `RAD_MAX` · 팩 함수 이름(`RadOitSplit*` · `RadOitHand` · `RadOitCloud`) · 팩 버퍼 12 · 13 · 14 · 로그 `[RAD-OIT]` — 팀 셰이더팩 `BSL_v10.1.8_quadaFork` 와 맞물린다(RaD 는 팀 접두어)
- `RadOit.addWorldPassHook(IntConsumer)` — ShaderFX 가 반사로 등록한다(셰이더 켬 포털 안 · 밖을 판마다) · 이름 · 인자를 바꾸지 않는다
- `RadStencil.supported()` — ShaderFX 가 반사로 찾는다(셰이더 켬 스텐실 포털 · 없으면 셰이더 끔 모습) · 클래스 · 함수 이름을 바꾸지 않는다
- ⚠ 팩이 5판을 아는지는 셰이더 글의 `radOitPass == 5` 로 가린다 — 팩에서 이 꼴을 바꾸면 시스루 글이 다시 반투명에 덮인다
- ⚠ 팩이 8판을 아는지는 `radOitPass == 8` 로 가린다 · 매크로 `RAD_OIT_ONE_PASS` 가 있으면 팩은 24(색 · 덮임) · 25(1 / 가까운 깊이 · 먼 깊이)를 읽는다
- 재질 갈래 — 파이프라인 정의 `SFX_RECIPE` · `SFX_RECIPE_MORE`(정수 · 0 «모름» 도 적어 보낸다 · 정의가 없으면 1 «재질 없음») · 팩 선언 `uniform int sfxRecipe;` · `uniform int sfxRecipeMore;`(이 꼴 그대로 한 줄) — ShaderFX 새 판 · 팩 `material.glsl` 과 맞물린다(하네스 `projects/shader_fx/spec/12_팩_조각_부피.md` §3) · 선언이 없는 팩이면 아무 일도 없다
- ⚠ 입자 프로그램의 출력을 여덟 장으로 늘리지 않는다 — NVIDIA 621.47 드라이버가 죽는다(그래서 8판은 11 · 13 을 빌려 쓴다 · 이유는 `RadOit.java` 끝 «입자 한 판»)
- ⚠ `RadOit.route` 는 팩 셰이더 글에서 함수 호출 문자열을 찾는다 — 팩 함수 이름을 바꾸면 판 건너뛰기가 조용히 꺼진다(`ROUTE_UNKNOWN` = 건너뛰지 않음)
