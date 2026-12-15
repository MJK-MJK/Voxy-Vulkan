# Voxy

Voxy 是一款借助细节层级（LoD，Level of Detail）技术为 Minecraft 渲染远景的模组。近景仍由原版渲染管线负责；远处则交由 Voxy 生成并绘制简化模型，从而在拓宽可视范围的同时减轻渲染负担。

## 本分支说明

本分支以最新版 Iris 与 Sodium 为目标，在原项目基础上完成了渲染 API 迁移、光影包兼容增强，以及 BSL 场景下远景 LoD 渲染问题的持续修复；同时开始 RenderPearl 多后端迁移：新增后端识别，Vulkan 不再被硬性拒绝。当前构建配置对应：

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
  - **Vulkan**：Voxy 会记录警告并自动禁用 LoD，避免调用不兼容的 OpenGL API；游戏可正常使用 Vulkan 后端。
- 资源层已开始后端无关化：新增 `core.gpu` 包，提供 `VoxyBuffer`、`VoxyTexture`、`VoxyTextureView` 与 `VoxySampler` 接口；OpenGL 实现继续复用原有 raw GL 资源，Vulkan 实现通过 RenderPearl 的 `GpuDevice` 创建 buffer、texture、view 与 sampler，并完成 GL 格式/usage 标识到 RenderPearl 的映射。
- framebuffer 层新增 `VoxyFramebuffer` / `VoxyRenderPass` 抽象：OpenGL 实现沿用 `GlFramebuffer`，Vulkan 实现基于 RenderPearl 的 `RenderPassDescriptor` 创建显式 render pass，避免依赖全局 FBO 绑定状态。
- compute 管线新增 `VoxyComputePipeline` / `VoxyCompute` 抽象：OpenGL 实现沿用现有 GLSL program 与 `glDispatchCompute`；Vulkan 实现直接复用 RenderPearl 持有的 Vulkan device，从 SPIR-V 创建 compute pipeline、descriptor set，并支持 direct 与 indirect dispatch。
- 已将全部 35 个着色器阶段源文件（另加 12 个仅用于 `#import` 的 GLSL 头文件）离线编译为 Vulkan SPIR-V，并覆盖 TAA、半透明、光影补丁、统计、调试、SSAO 等实际运行变体，共生成 49 个 `.spv` 文件。`tools/compile_shaders.py` 会复用 Voxy 的 import 展开规则，处理 `layout(location=...) uniform` 到 Vulkan push constant 的转换，并通过 glslang 以 Vulkan 1.2 语义生成二进制；原始 GLSL 不受影响。
- 新增 `VoxySpirv` 资源加载器，可按需读取离线生成的 `.spv`；`VoxyCompute` 也提供了按 shader id / variant 自动加载 SPIR-V 的入口。Vulkan compute pipeline 现支持 push constant，覆盖了离线编译时由 `layout(location=...) uniform` 转换而来的参数。
- 新增 `VoxyGraphicsPipeline` 与 `VulkanFullscreenBlit`：图形管线直接走 RenderPearl 的 `RenderPipeline` / `CompiledRenderPipeline` 与 `RenderPass`，而非 raw Vulkan，因此可与 Minecraft/Iris 的 Vulkan 渲染通道处于同一同步范围。`VoxyShaderSource` 负责把预处理后的 Vulkan GLSL 提供给 RenderPearl 编译器。
- 新增后端无关的 `VoxyStaging` 上传/下载流：OpenGL 实现逐调用委托原有的 `UploadStream` / `DownloadStream` 单例，保证零回归；Vulkan 实现基于 RenderPearl 的持久映射缓冲与命令编码器拷贝。`AsyncNodeManager`、`NodeCleaner` 与 `HierarchicalOcclusionTraverser` 三个核心计算类的 compute pass 已切换到 `VoxyComputePipeline` + `VoxyBuffer` + `VoxyStaging`：`scatter`、`memcpy`、`sort_visibility`、`result_transformer`、`batch_visibility_set` 与层级遍历均按 shader id / variant 加载离线 SPIR-V，buffer 绑定、UBO、标量 uniform 与 direct/indirect dispatch 统一走抽象管线。GL 实现精确复现原先的 `bind → 绑定 → uniform → dispatch` 调用顺序，OpenGL 路径行为不变。`GlBufferView` 提供对既有 raw GL buffer 的非拥有视图，便于渐进迁移。
- 本轮继续打通 Vulkan LoD：层级遍历已完成后端无关化，HiZ binding 改为 combined image sampler；新增 `VoxyVk` 管理 Vulkan 图像布局，`PearlComputePipeline` 在 dispatch 前后插入全局 memory barrier、支持 combined sampler 并修正遍历队列索引 push constant 偏移。`HiZBuffer` 新增 Vulkan 实现，使用 RenderPearl 显式 render pass 逐级降采样深度图。几何缓冲、模型缓冲/图集、共享索引缓冲均改为 `VoxyBuffer`/`VoxyTexture` 创建，相关上传改走 `VoxyStaging`。
- 完整的 Vulkan LoD 绘制仍未打通：`MDICSectionRenderer` 的地形与剔除 pass 仍依赖 raw GL 状态和 `glMultiDrawElementsIndirectCountARB`，RenderPearl 26.3 的公开 `RenderPass` 未暴露 multi-draw-indirect-count。下一步需要在 RenderPearl 设备上实现带 SSBO + draw-indirect-count 的 raw Vulkan graphics pass，并把 `VoxyRenderSystem`/`AbstractRenderPipeline` 的帧级 GL 状态改成后端分支。因此在这些工作完成前，Vulkan 下 LoD 仍自动禁用；OpenGL / Iris / 光影包 / Sodium 路径未受影响，离线构建与 jar 导出已验证通过。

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
