# Voxy

Voxy 是一款借助细节层级（LoD，Level of Detail）技术为 Minecraft 渲染远景的模组。近景仍由原版渲染管线负责；远处则交由 Voxy 生成并绘制简化模型，从而在拓宽可视范围的同时减轻渲染负担。

## 本分支说明

本分支以最新版 Iris 与 Sodium 为目标，在原项目基础上完成了渲染 API 迁移、光影包兼容增强，以及 BSL 场景下远景 LoD 渲染问题的持续修复。当前构建配置对应：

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

### 2. 光影包兼容性增强

- `voxy.json` 中的 `uniforms`、draw buffer 列表及 `opaquePatchData` 现为可选项；新增 `images` 声明，且采样器与图像均支持数组或对象两种写法。
- 阴影采样器类型推断覆盖 `shadowtex*`、`watershadow*` 等变体；旧逻辑仅精确匹配 `shadowtex`。
- 注册 `voxy_taa.glsl` 为合法光影包源码名，并补齐 OPAQUE 阶段的 gbuffer 与阴影采样器收集。
- 修复 BSL 下的 `C1038` 重复声明问题：Voxy 仍按 Iris 帧 UBO 的原始字节布局整体拷贝，但只暴露光影包明确请求的 uniform，其余字段改为内部名称，避免与 BSL 自身的声明冲突。

### 3. 深度纹理与采样器稳定性

- 修正 `GlTextureViewBridge` 中 `GlTexture` 构造参数的顺序：第一个参数是 usage，第八个才是 OpenGL 纹理 id。旧写法会让 Iris 绑定到错误纹理，从而触发 target mismatch。
- 缓存命中时检查 view 与底层 texture 是否已关闭，必要时自动重建。
- 当渲染管线正在重建、Voxy 自身深度目标尚未分配时，返回稳定的 1×1 深度占位视图，避免 “missing or closed sampler texture” 报错。

### 4. 诊断支持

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

## 光影包补丁

光影包可通过 `voxy.json` 声明 `uniforms`、`samplers`、`images`、draw buffers 以及补丁源码，由 Voxy 注入 Iris 渲染管线。补丁 GLSL 包括 `voxy_opaque.glsl`、`voxy_translucent.glsl` 与 `voxy_taa.glsl`。采样器和图像既可使用字符串数组采用默认类型，也可使用对象显式指定 GLSL 类型。

## 反馈

如遇兼容性问题，请附上 Minecraft、Fabric Loader、Iris、Sodium 及光影包版本，并提供完整的 `latest.log`。
