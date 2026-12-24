# REK 3.0 — MToon real (patch conceitual completo)

Substitui o fallback `KHR_materials_unlit` por shading MToon de verdade para
VRM 1.0 (`VRMC_materials_mtoon`) e VRM 0.x (`extensions.VRM.materialProperties`,
shader `VRM/MToon`). **Não há caminho unlit neste patch**: se um material não
conseguir o material customizado (falha de compile do shader, textura
indecodificável), ele mantém o material PBR lit do ubershader do gltfio e a
falha vai pro log (`REK-MToon`). PBR é lit, nunca unlit.

**Estado: não compilado, não testado, não validado em device.** Foi produzido
só com leitura plain-text da branch `feature/rek-3.0-live-studio` (c75b7c5) +
pesquisa web (guia de materiais do Filament, `MaterialBuilder.java` do
filamat, spec `VRMC_materials_mtoon`, conversão V0→V1 do three-vrm). Não
mergear/publicar sem build no Actions + validação do Pedro no A54.

## Arquivos (espelham os caminhos do repo)

| Arquivo | Tipo | O quê |
|---|---|---|
| `android/app/src/main/java/com/poise/android/rek/StudioMToon.kt` | novo | Parser V1/V0, rewrite do doc, decode/upload de texturas, compile de materiais via filamat, runtime (swap de primitivas + outline) |
| `android/app/src/main/java/com/poise/android/rek/StudioVrmExpressions.kt` | modificado completo | Remove `StudioVrmMaterialFallback` (unlit); integra `StudioMToonParser`; `StudioVrmModel.mtoon`; `StudioVrmFace` aceita resolver de entidade |
| `android/app/src/main/java/com/poise/android/rek/StudioVrmSpring.kt` | modificado completo | Só o construtor do runtime: aceita resolver de entidade (resto idêntico) |
| `android/app/src/main/java/com/poise/android/rek/StudioAvatar3DRenderer.kt` | modificado completo | Segunda instância gltfio p/ outline, runtime MToon, sync anim/morph/spring nas duas instâncias, material global 0 = altura ortho |
| `android/app/src/test/java/com/poise/android/rek/StudioMToonTest.kt` | novo | Testes de parser/conversão/rewrite/mapeamento/ramp (JSON only) |

`build.gradle.kts` **sem mudança**: `filamat-android:1.56.0` já é dependência
(junto de `filament-android` e `gltfio-android` 1.56.0). ProGuard sem mudança
(JNI já mantido pela regra existente).

## Decisões de arquitetura

### Shading model: lit + customSurfaceShading (não unlit, não PBR)
`customSurfaceShading` só existe no modelo `lit` do Filament. O fragment
implementa `material()` + `surfaceShading()`: o callback roda por luz e faz o
ramp toon de verdade — `mix(shade, lit, smoothstep(-w, w, dot(N,L)+shift))`
com `w = max(1-toony, 0.02)`. Sem especular PBR vazando (metallic 0,
roughness 1, reflectance 0, clearCoat 0, e o retorno do `surfaceShading`
substitui o BRDF inteiro). Rim paramétrico, matcap, emissão e o ambient de
GI-equalization entram via `postLightingColor` com blending aditivo.

### Parse → spec unificada
`MToonSpec` em semântica VRM 1.0, cores lineares. V0 é convertido:
cores sRGB→linear, `_ShadeShift/_ShadeToony` pela fórmula do three-vrm
(`toony' = lerp(toony,1,0.5+0.5·shift)`, `shift' = -shift-(1-toony')`),
`giEqualization = 1 - _IndirectLightIntensity`, `_SphereAdd`→matcap,
`_OutlineWidth × 0.01`, keywordMap `_ALPHABLEND_ON/_ALPHATEST_ON`, `_ZWrite`,
`_CullMode`, transforms `_MainTex_ST` etc. Campos V1 cobertos: shade
color/texture, shading shift factor/texture+scale, toony, GI equalization,
matcap factor/texture, rim paramétrico (cor/lift/power) + rim multiply +
rim lighting mix, outline (mode/width/width texture/cor/lighting mix),
transparentWithZWrite, renderQueueOffsetNumber, UV animation
(scroll X/Y/rotação + mask), base/normal/emissive (+
`KHR_materials_emissive_strength` dobrado no fator), alphaMode/cutoff,
doubleSided, `KHR_texture_transform` e texCoord 0/1 por textura.

### Rewrite do documento p/ gltfio
Remove `VRMC_materials_mtoon` (gltfio não conhece), remove
`KHR_materials_unlit`/`KHR_materials_pbrSpecularGlossiness`/
`KHR_materials_emissive_strength` dos materiais MToon, preenche campos
standard (base/normal/emissive/alpha/doubleSided, metallic 0, roughness 1)
para o gltfio gerar tangentes e ter um fallback PBR decente, dropa
`COLOR_0/COLOR_1` das primitivas MToon (MToon ignora vertex color) e limpa
`extensionsUsed/Required`. Nós são renomeados (`rek_vrm_node_<i>`) sempre que
há MToon, mesmo sem expressões/springs, para mapeamento exato.

### Mapeamento primitiva → material
Parser registra `(nodeIndex, primitiveIndex, materialIndex)` de todas as
primitivas. Em runtime: entidade pelo nome renomeado →
`renderableManager.setMaterialInstanceAt(instance, primitiveIndex, mtoon)`,
uma `MaterialInstance` compartilhada por material glTF, blend order =
`16 + renderQueueOffset` (clamp 1..63). Primitivas não-MToon não são tocadas.
**Premissa**: ordem das primitivas do renderable = ordem das primitivas glTF.

### Texturas: limitação real da API Java
O gltfio **não expõe** os `Texture` que cria (`FilamentAsset` não tem
`getTextures()`), e não há getter de textura verificado no `MaterialInstance`
Java do 1.56 para copiar os bindings do ubershader. Os mapas extras do MToon
(shade/rim/matcap/shift/outline-width/uv-mask) nem são slots standard, o
gltfio nunca os carregaria. Então o patch decodifica as imagens embutidas por
conta própria (chunk BIN do GLB / data URI, PNG/JPEG via `BitmapFactory`,
`inPremultiplied=false`) e sobe texturas próprias: sRGB p/ base/shade/
emissive/rim/matcap, linear p/ normal/shift/outline-width/uv-mask, sampler a
partir da definição glTF, mipmaps gerados, cache por `(textureIndex, srgb)`.
Custos/limites:
- base/normal/emissive de materiais MToon existem **2× na GPU** (a cópia do
  gltfio continua necessária p/ tangentes + fallback PBR).
- **KTX2/BasisU não decodifica** (`BitmapFactory` não lê): o slot fica sem
  sampler, usa só o fator, com log. Não vira unlit.
- Samplers só são declarados p/ slots com textura decodificada (lit tem teto
  de 9 samplers em FL1/2; material típico usa 4–6). Material com os 9 mapas
  pode falhar compile em alguns devices → fica no PBR, com log.
- UV: upload top-first + `flipUV(false)` ⇒ UV glTF (0,0) = topo-esquerda,
  como autorado. **Conferir no device** (se sair de cabeça pra baixo, inverter
  num lugar só).

### Outline: segunda instância, casco invertido
A API Java pública não expõe vertex/index/skin/morph buffers do gltfio, então
não dá pra duplicar um renderable compartilhando geometria. A saída é
`AssetLoader.createInstancedAsset(buffer, arrayOfNulls(2))`: instância [0] é
o modelo, [1] só outline — primitivas MToon com outline ganham a variante
outline (culling FRONT, deslocamento ao longo da normal world já
skinned/morphed no `materialVertex`), todo o resto ganha material "hidden"
(cull front+back, sem color/depth write; layer mask é por-renderable, não
serve p/ esconder primitiva). Width/mode são **constantes assadas no shader**
(parâmetro do `MaterialBuilder` Java é fragment-stage; vertex não lê uniform).
Modo screen multiplica pela altura ortho via `View.setMaterialGlobal(0, …)`
por frame. `outlineWidthMultiplyTexture` tenta `textureLod` no vertex; se o
compile falhar, retry sem a textura (width uniforme), com log.
Correspondência de entidades entre instâncias é por índice em
`asset.entities`/`instance.entities` (**premissa a verificar**).

### Morph/spring
Swap de material não afeta morph/skin: variantes skinning/morphing do
Filament valem p/ material custom, e morphing standard roda antes do
`materialVertex` (outline segue a superfície morphed). Springs mexem
transforms de nós: `StudioVrmFace`/`StudioVrmSpringRuntime` ganharam
resolver `(nodeIndex) -> entity`, e o renderer cria face/spring separados p/
instância outline, aplicando animação/morph/spring idênticos nas duas, todo
frame, com add/remove de cena juntos.

### Transparência/emissão/rim/matcap/shift
Alpha OPAQUE/MASK (cutoff vira `maskThreshold`, variante por valor de cutoff)
/BLEND; `transparentWithZWrite` → depthWrite no transparente. Emissão =
fator × textura no postLighting. Rim = cor × textura ×
`pow(clamp(1-NdotV+lift), power)` × `mix(1, rampAprox, rimLightingMix)`
(ramp aproximado pela direção da luz principal, constante conhecida do rig).
Matcap = fator × textura em UV de normal view-space. Shift = fator +
`(shiftTex.r - 0.5) × 2 × scale`. UV animation aplicada (com máscara) em
base/shade/emissive/rim/shift, não em normal/matcap. Cores premultiplicadas
por alpha no shader (composição translúcida do renderer).

## Limitações reais / aproximações honestas

1. **Calibração de luz não validada.** Rig atual: 3 direcionais
   (100k/35k/25k), exposição f/16 1/125 ISO100, pós-processamento desligado,
   sem IBL. O ramp roda por luz e soma; `LIGHT_SCALE = 0.21`
   (≈1/(π·1.6)) tenta manter a soma perto de 1.0. Pode sair claro/escuro —
   ajustar a constante comparando com render VRM conhecido no A54.
2. **GI equalization é aproximação**: sem IBL não há luz indireta pra
   equalizar; vira um ambient lift pequeno em direção à média lit/shade.
3. **Rim lighting mix é aproximação** via ramp da luz principal (rim roda no
   postLighting, sem acesso às luzes reais).
4. **Stash em campos do MaterialInputs**: shade vai em `sheenColor`, shift
   texture em `ambientOcclusion`, p/ o `surfaceShading` não reamostrar. Sem
   IBL isso não tem efeito colateral; se IBL entrar um dia, mover p/ custom
   variables.
5. **Sombras**: renderer não tem shadow casters; `_ReceiveShadowRate`,
   `_ShadingGradeRate/Texture`, `_LightColorAttenuation` (V0) são ignorados.
   `visibility` do `LightData` já entra na fórmula se sombras forem ligadas.
6. **Outline screen-space** interpreta o fator como fração da altura do
   frame ortho; **outline V0** usa ×0.01 nos dois modos. Conferir espessura.
7. **Memória**: texturas duplicadas (item acima) + instância outline duplica
   entidades/draw calls (geometria é compartilhada). O budget de 96 MB do
   renderer continua contando só bytes do arquivo.
8. **Compile de material em runtime** na thread de render, lazy por variante
   (cache compartilhado entre modelos). Primeiro load de um VRM MToon pode
   demorar (filamat compila GLSL); loads seguintes reusam.
9. Modelos com >20000 nós ou >4096 materiais caem fora do parse (comportamento
   herdado) e ficam no PBR do gltfio — lit, não unlit.

## Riscos de compile (API Java/Kotlin Filament 1.56 não verificada em build)

Alto/incerto — conferir primeiro se o Actions quebrar:
- `AssetLoader.createInstancedAsset(ByteBuffer, Array<FilamentInstance?>)`
  assinatura exata e se `ResourceLoader.loadResources(asset)` carrega as duas
  instâncias; se `asset.entities` inclui entidades da instância outline
  (add/remove duplicado na cena pode ser inofensivo ou não).
- `FilamentInstance.entities`, `animator` (propriedades Kotlin vs getters).
- `RenderableManager.getPrimitiveCount`, `setMaterialInstanceAt`,
  `setBlendOrderAt` assinaturas Java.
- `MaterialPackage.isValid` / `.buffer`; `Material.Builder().payload(buffer, remaining)`.
- `MaterialBuilder`: enums `Shading.LIT`, `BlendingMode.{OPAQUE,MASKED,TRANSPARENT,ADD}`,
  `CullingMode.{NONE,FRONT,BACK,FRONT_AND_BACK}`, `VertexAttribute.{UV0,UV1,TANGENTS}`,
  `UniformType.{FLOAT3,FLOAT4}`, `SamplerType.SAMPLER_2D`,
  `SamplerFormat.FLOAT`, `ParameterPrecision.DEFAULT`, `Platform.MOBILE`,
  `TargetApi.OPENGL`; métodos `customSurfaceShading`, `postLightingBlending`,
  `maskThreshold`, `flipUV`, `require`, `build(engine)` como job-system provider.
  (Evitei `variantFilter`/`useLegacyMorphing`: podem ser mais novos que 1.56.)
- `Texture.Builder` (`width/height/levels/sampler/format/build`),
  `Texture.InternalFormat.{SRGB8_A8,RGBA8}`, `Texture.Sampler.SAMPLER_2D`,
  `PixelBufferDescriptor(buffer, Format.RGBA, Type.UBYTE)` de 3 args,
  `setImage`, `generateMipmaps`.
- `TextureSampler(min, mag, wrapS, wrapT, wrapR)` e enums
  `MinFilter/MagFilter/WrapMode`.
- `MaterialInstance.setParameter` overloads float3/float4 e
  `(String, Texture, TextureSampler)`.
- `Engine.destroyMaterial/destroyMaterialInstance/destroyTexture`.
- `View.setMaterialGlobal(0, floatArrayOf(x, y, z, w))`.

Shader (filamat valida na compilação do material, em runtime):
- Assinatura exata de `surfaceShading` e acesso a `materialParams.*` dentro
  dele; samplers como `materialParams_<nome>`.
- `getWorldNormalVector()` dentro de `surfaceShading` (signed dotNL; se não
  compilar, fallback é `lightData.NdotL * 2 - 1`, perdendo o sinal atrás).
- `getUV1()`, `getNdotV()`, `getViewFromWorldMatrix()`, `getMaterialGlobal0()`
  no vertex, `material.uv0`/`worldNormal`/`worldPosition` no `materialVertex`.
- `textureLod` no vertex p/ outline width texture (há retry sem ela).
- Campos `sheenColor`/`ambientOcclusion`/`clearCoat`/`reflectance` do
  `MaterialInputs` no modelo lit.

## Checklist de validação no device (A54) — nada disso foi feito

1. VRM 1.0 com MToon: lit/shade nos lugares certos, terminator duro com
   toony alto, shift desloca; comparar brilho geral (ajustar `LIGHT_SCALE`).
2. Texturas não invertidas (base/shade), normal map sem relevo invertido
   (canal verde), matcap acompanha a órbita da câmera sem espelhar.
3. Outline world e screen: espessura, sem vazar em cabelo/roupa transparente,
   some/aparece junto ao trocar de layer, segue morph (blink/lips) e spring.
4. Alpha MASK (cabelo cutout) e BLEND (transparência + ordenação), double-sided.
5. Emissão, rim, UV animation (scroll/rotação/máscara) em modelo que use.
6. VRM 0.x antigo: cores, outline, matcap `_SphereAdd`, alpha blend/test.
7. Modelo não-VRM (PBR puro) continua igual; modelo MToon sem outline não
   cria segunda instância.
8. Tempo do primeiro load (compile filamat) e memória com modelo grande.
9. Log `REK-MToon`: nenhum fallback inesperado p/ PBR.

## Fontes consultadas (2026-12-24)

- Filament Materials Guide — custom surface shading, `LightData`/`ShadingData`,
  exemplo toon, APIs de fragment/vertex, limite de samplers, postLighting.
- `MaterialBuilder.java` (filamat, GitHub google/filament) — API Java.
- Spec `VRMC_materials_mtoon` (campos/defaults) e conversão V0→V1 do
  three-vrm (`v0compat`) — shift/toony, GI, outline, cores.
- Headers gltfio `FilamentAsset`/`FilamentInstance` — ausência de acesso a
  texturas/buffers, instâncias.
