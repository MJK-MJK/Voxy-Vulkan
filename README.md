# Voxy

Voxy 是一款借助细节层级（LoD，Level of Detail）技术为 Minecraft 渲染远景的模组。近景仍由原版渲染管线负责；远处则交由 Voxy 生成并绘制简化模型，从而在拓宽可视范围的同时减轻渲染负担。

## 本分支说明

本分支以最新版 Iris 与 Sodium 为目标，在原项目基础上完成了渲染 API 迁移、光影包兼容增强，以及 BSL 场景下远景 LoD 渲染问题的持续修复；同时完成 RenderPearl 多后端迁移：Vulkan LoD 已接入当前 RenderPearl 渲染通道，OpenGL / Iris / Sodium 路径保持不变。当前构建配置对应：

| 组件 | 版本 |
| --- | --- |
| Minecraft | 26.3 |
| Fabric Loader | 0.19.5（构建目标） |
| Fabric API | 0.169.0+26.3 |
| Sodium | 0.9.4（同时允许 0.9.3） |
| Iris | 1.12.3+26.3-fabric（编译期依赖） |
| Java | 25 |

## 主要改动

### 1. Iris 1.12.3 / Sodium 0.9.4 适配

- 将 Iris 旧版渲染管线 API 迁移至 1.12.3 的 RenderPearl 抽象，包括 `GpuTextureView`、`GpuTexture`、`GlTextureView` 与 `GlBuffer`，并适配 `FrameUniforms`、`ShaderResourceLayout`、`Std140Type`、`TextureBinding`、`ImageHolder` 及 SSBO 访问方式。
- 从 `fabric.mod.json` 移除会阻止新版 Iris 加载的 `breaks` 声明；Sodium 版本范围保持对 0.9.4 与 0.9.3 的兼容。
- 构建脚本增加本地 Maven/Ivy 镜像回退：网络受限时优先使用 `.analysis/mavenrepo` 与 `.analysis/localgithub`，其他机器仍沿用原有远程仓库。

### 2. RenderPearl 后端识别与 Vulkan 迁移状态

- 新增 `VoxyBackend`，在 `RenderSystem.initRenderer(GpuDevice)` 时读取 `DeviceInfo.backendName()` 识别当前后端。
- 移除 `MixinMinecraft` 中对 `VulkanBackend` 的硬性拒绝。选择 Vulkan 时，Minecraft 不再因 Voxy 而创建后端失败。
- 当前渲染支持矩阵：
  - **OpenGL**：Voxy LoD 完整可用，Iris / 光影包兼容修复均在此路径生效。
  - **Vulkan**：Voxy LoD 已启用。LoD 直接在 Sodium/Iris 已打开的 RenderPearl pass 中绘制，不再创建 OpenGL FBO、blit 或全局状态；游戏仍可正常使用 Vulkan 后端。
- 资源层已开始后端无关化：新增 `core.gpu` 包，提供 `VoxyBuffer`、`VoxyTexture`、`VoxyTextureView` 与 `VoxySampler` 接口；OpenGL 实现继续复用原有 raw GL 资源，Vulkan 实现通过 RenderPearl 的 `GpuDevice` 创建 buffer、texture、view 与 sampler，并完成 GL 格式/usage 标识到 RenderPearl 的映射。
- framebuffer 层新增 `VoxyFramebuffer` / `VoxyRenderPass` 抽象：OpenGL 实现沿用 `GlFramebuffer`，Vulkan 实现基于 RenderPearl 的 `RenderPassDescriptor` 创建显式 render pass，避免依赖全局 FBO 绑定状态。
- compute 管线新增 `VoxyComputePipeline` / `VoxyCompute` 抽象：OpenGL 实现沿用现有 GLSL program 与 `glDispatchCompute`；Vulkan 实现直接复用 RenderPearl 持有的 Vulkan device，从 SPIR-V 创建 compute pipeline、descriptor set，并支持 direct 与 indirect dispatch。
- 已将全部 35 个着色器阶段源文件（另加 12 个仅用于 `#import` 的 GLSL 头文件）离线编译为 Vulkan SPIR-V，并覆盖 TAA、半透明、光影补丁、统计、调试、SSAO 等实际运行变体，共生成 49 个 `.spv` 文件。`tools/compile_shaders.py` 会复用 Voxy 的 import 展开规则，处理 `layout(location=...) uniform` 到 Vulkan push constant 的转换，并通过 glslang 以 Vulkan 1.2 语义生成二进制；原始 GLSL 不受影响。
- 新增 `VoxySpirv` 资源加载器，可按需读取离线生成的 `.spv`；`VoxyCompute` 也提供了按 shader id / variant 自动加载 SPIR-V 的入口。Vulkan compute pipeline 现支持 push constant，覆盖了离线编译时由 `layout(location=...) uniform` 转换而来的参数。
- 新增 `VoxyGraphicsPipeline` 与 `VulkanFullscreenBlit`：图形管线直接走 RenderPearl 的 `RenderPipeline` / `CompiledRenderPipeline` 与 `RenderPass`，而非 raw Vulkan，因此可与 Minecraft/Iris 的 Vulkan 渲染通道处于同一同步范围。`VoxyShaderSource` 负责把预处理后的 Vulkan GLSL 提供给 RenderPearl 编译器。
- 新增后端无关的 `VoxyStaging` 上传/下载流：OpenGL 实现逐调用委托原有的 `UploadStream` / `DownloadStream` 单例，保证零回归；Vulkan 实现基于 RenderPearl 的持久映射缓冲与命令编码器拷贝。`AsyncNodeManager`、`NodeCleaner` 与 `HierarchicalOcclusionTraverser` 三个核心计算类的 compute pass 已切换到 `VoxyComputePipeline` + `VoxyBuffer` + `VoxyStaging`：`scatter`、`memcpy`、`sort_visibility`、`result_transformer`、`batch_visibility_set` 与层级遍历均按 shader id / variant 加载离线 SPIR-V，buffer 绑定、UBO、标量 uniform 与 direct/indirect dispatch 统一走抽象管线。GL 实现精确复现原先的 `bind → 绑定 → uniform → dispatch` 调用顺序，OpenGL 路径行为不变。`GlBufferView` 提供对既有 raw GL buffer 的非拥有视图，便于渐进迁移。
- 本轮继续打通 Vulkan LoD：层级遍历已完成后端无关化，HiZ binding 改为 combined image sampler；新增 `VoxyVk` 管理 Vulkan 图像布局与当前命令缓冲，`PearlComputePipeline` 在 dispatch 前后插入全局 memory barrier、支持 combined sampler，并可把 compute dispatch 直接录进现有 Vulkan 命令缓冲。这样 prep、cull、commandgen、prefix sum、半透明排序与地形绘制可在同一 pass 内严格按帧同步。
- 新增 `RawVulkanBuffer`：复用 RenderPearl 的 VMA 分配器，但补上公共 API 无法表达的 `STORAGE_BUFFER` / `INDIRECT_BUFFER` usage，使所有 SSBO、indirect 参数与 draw call buffer 都能被 raw graphics pass 绑定。新增 `VulkanLoDPipelines`：用 dynamic rendering 创建 cull / opaque / translucent 三套 raw Vulkan 图形管线，提供 UBO、SSBO 与 combined sampler descriptor，并用 `vkCmdDrawIndexedIndirectCount` 替代 `glMultiDrawElementsIndirectCountARB`。颜色附件格式直接读取当前 RenderPearl pass，可覆盖 Iris 多 render target 布局；未使用的附件以 `VK_FORMAT_UNDEFINED` 传入。
- `MDICSectionRenderer` 改为双路径：OpenGL 仍走原有 GL shader、GL buffer 与 `glMultiDrawElementsIndirectCountARB`；Vulkan 走 compute 生成 draw call + raw graphics 直接绘制。新增 `VulkanRenderPipeline`，Vulkan 下不创建 GL framebuffer/sampler/blit，不构造 GL-only 的 Iris pipeline，也不调用 `GlStateManager`；Sodium mixin 改为传入 `RenderPass` 与 `RenderTarget`。`VoxyBackend.supportsVoxyRendering()` 现已允许 Vulkan。
- 实机联调修复了 Vulkan 路径的一连串运行时卡点：`RawVulkanBuffer` 向 RenderPearl 上报独立的 API usage 位（区分 Vulkan 原生 usage 与 RenderPearl 的 `USAGE_COPY_DST` 等）；`PearlStaging` 的 `copyToBuffer(source, destination)` 两处参数顺序纠正；Vulkan + Iris 下跳过会触发无 GL context 原生中止的 GL 深度 sampler，并注册有效的 1×1 Vulkan 深度占位视图以保证光影包 shader 正常编译；软件模型烘焙器在 Vulkan 下改用 RenderPearl 的 `copyTextureToBuffer` 同步回读 block atlas，并在关闭 readback buffer 前先 unmap；OpenGL 路径恢复 `glPixelStorei` 解包状态复位，修复 BSL 下模型图集上传导致的 NVIDIA 驱动崩溃。
- **HiZ 占位方案**：RenderPearl 的 command encoder 是共享单例，Sodium/Iris 保持 render pass 打开时调用 Voxy（`end()` 之前），此时既不能 `createRenderPass` 也不能 `writeToTexture`。因此 Vulkan 下不再在 pass 内构建 HiZ 金字塔，改由 `VulkanRenderPipeline` 在构造阶段（pass 外）创建两个 1×1 R32F 常量深度占位纹理：HiZ 填最远深度（FAR），使层级遮挡剔除退化为"全部可见"；地形片元深度采样填最近深度（NEAR），使片元级深度丢弃失效，由硬件深度测试保证与vanilla地形的正确合成。代价是 Vulkan 下暂未启用 HiZ 遮挡剔除性能收益，画面正确性优先；OpenGL 路径的 HiZ 构建与剔除完全不变。
- **Pass 内缓冲区传输修复**：RenderPearl 的共享 `FrontendCommandEncoder` 在 render pass 打开期间会拒绝一切非绘制命令（`writeToBuffer`、`copyToBuffer`、`copyTextureToBuffer` 等），而 Voxy 的层级遍历恰好在 Sodium/Iris 的 pass 内执行。新增 `RawVulkanCommands`，用独立的 Vulkan command buffer / fence / staging buffer 完成 buffer 写入、buffer 复制、纹理上传与回读，绕过前端编码器限制；`PearlBufferResource`、`PearlStaging`、`PearlTextureResource` 与 `VoxyGpu.readTexture` 均已切换到该路径。由此进存档首帧不再因 `Close the existing render pass before performing additional commands` 崩溃。OpenGL 路径完全不受影响。
- 验证结果：49/49 个 Vulkan GLSL 变体成功编译为 SPIR-V，`./gradlew.bat build --offline` 成功，jar 已包含 LoD cull / opaque / translucent 的 `.spv` 资源。由于当前环境无法运行实机客户端，Vulkan LoD 的最终画面表现仍需在实际游戏/驱动上确认；已知限制是 Vulkan 路径使用预编译的 Voxy SPIR-V，并不会把 Iris 光影包的 `voxy_opaque.glsl` / `voxy_translucent.glsl` 注入 Voxy 的地形片元，光影包后处理仍会作用于最终 pass。若特定驱动出现问题，可通过禁用 Voxy 回退到原版渲染。

### 3. 光影包兼容性增强

- `voxy.json` 中的 `uniforms`、draw buffer 列表及 `opaquePatchData` 现为可选项；新增 `images` 声明，且采样器与图像均支持数组或对象两种写法。
- 阴影采样器类型推断覆盖 `shadowtex*`、`watershadow*` 等变体；旧逻辑仅精确匹配 `shadowtex`。
- 注册 `voxy_taa.glsl` 为合法光影包源码名，并补齐 OPAQUE 阶段的 gbuffer 与阴影采样器收集。
- 修复 BSL 下的 `C1038` 重复声明问题：Voxy 仍按 Iris 帧 UBO 的原始字节布局整体拷贝，但只暴露光影包明确请求的 uniform，其余字段改为内部名称，避免与 BSL 自身的声明冲突。

### 4. 深度纹理与采样器稳定性

- 修正 `GlTextureViewBridge` 中 `GlTexture` 构造参数的顺序：第一个参数是 usage，第八个才是 OpenGL 纹理 id。旧写法会让 Iris 绑定到错误纹理，从而触发 target mismatch。
- 缓存命中时检查 view 与底层 texture 是否已关闭，必要时自动重建。
- 当渲染管线正在重建、Voxy 自身深度目标尚未分配时，返回稳定的 1×1 深度占位视图，避免 “missing or closed sampler texture” 报错。

### 5. 诊断支持

- GL debug 日志中若出现 `Target doesn't match the texture's target`，前三次会在日志中附加 `VOXY_TARGET_MISMATCH_STACK` Java 调用栈，便于定位非法绑定的来源。
- 已知问题：在 BSL 配合 OpenGL（Iris）渲染时，远处由 Voxy LoD 绘制的区域仍可能出现渲染异常。若遇到该问题，请提供包含上述堆栈标记的 `latest.log`，以便继续排查。

## 构建

```bash
./gradlew build
```

Windows 用户可使用：

```bat
gradlew.bat build
```

构建产物位于 `build/libs/`。开发过程中生成的测试 jar 属于构建产物，不纳入版本控制。

如需重新生成 Vulkan SPIR-V 着色器，可执行：

```bash
python tools/compile_shaders.py
```

该命令需要 glslang；可通过 `GLSLANG` 环境变量指定编译器路径。生成的 `.spv` 文件位于 `src/main/resources/assets/voxy/shaders/spirv/`，RenderPearl 使用的预处理 GLSL 位于 `src/main/resources/assets/voxy/shaders/vulkan/`。正常构建无需重新编译着色器。

## 光影包补丁

光影包可通过 `voxy.json` 声明 `uniforms`、`samplers`、`images`、draw buffers 以及补丁源码，由 Voxy 注入 Iris 渲染管线。补丁 GLSL 包括 `voxy_opaque.glsl`、`voxy_translucent.glsl` 与 `voxy_taa.glsl`。采样器和图像既可使用字符串数组采用默认类型，也可使用对象显式指定 GLSL 类型。

## 反馈

如遇兼容性问题，请附上 Minecraft、Fabric Loader、Iris、Sodium 及光影包版本，并提供完整的 `latest.log`。
