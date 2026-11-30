# 首页 3D 本地运行时

本工程固定使用官方 `@google/model-viewer@4.0.0` 发布包中的完整 UMD，不重打包、不裁剪。分发来源、长度、SHA-256、内嵌组件和许可证原文索引记录在 [浏览器资源清单](../app-shell/webnext/src/main/assets/third-party-notices/vehicle-viewer-assets.json)。

## 固定来源与依赖

官方 [npm 4.0.0 元数据](https://registry.npmjs.org/@google/model-viewer/4.0.0) 指向 [发布归档](https://registry.npmjs.org/@google/model-viewer/-/model-viewer-4.0.0.tgz)。归档确实包含 `package/dist/model-viewer-umd.min.js`（956,456 字节）；[本地 UMD](../app-shell/webnext/src/main/assets/vehicle-viewer/model-viewer-umd.min.js) 与 [原 CDN 固定 URL](https://cdn.jsdelivr.net/npm/@google/model-viewer@4.0.0/dist/model-viewer-umd.min.js) 独立下载结果字节相等。SHA-256 为 `b976392eabff7e3a3e57601cb5eefdfde9ba568ce480e485506d7aba84e93e2f`。发布归档 SHA-256 为 `f00f50081aaa5ea094c405f5ec29df38e175a4665e1b63242d174fb1e2358e13`，并已按 npm 元数据中的 SHA-512 integrity 验证。

依据固定上游提交 [a54cc246f70bb9d47c94ddd544a743649793257f 的 loading.ts](https://github.com/google/model-viewer/blob/a54cc246f70bb9d47c94ddd544a743649793257f/packages/model-viewer/src/features/loading.ts) 及 [CachingGLTFLoader.ts](https://github.com/google/model-viewer/blob/a54cc246f70bb9d47c94ddd544a743649793257f/packages/model-viewer/src/three-components/CachingGLTFLoader.ts)：

- Draco 默认目录为 `https://www.gstatic.com/draco/versioned/decoders/1.5.6/`。内置原位置的 `draco_wasm_wrapper.js`、`draco_decoder.wasm` 及 `draco_decoder.js`（JS fallback）。
- KTX2 默认目录为 `https://www.gstatic.com/basis-universal/versioned/2021-04-15-ba1c3e4/`。内置 `basis_transcoder.js` 和 `basis_transcoder.wasm`。
- Meshopt 在 4.0.0 中没有默认 URL，仅在显式配置后启用。本工程另固定官方 npm `meshoptimizer@0.18.1` 的 `package/meshopt_decoder.js`，WASM 已内嵌。它提供加载器需要的全局 `MeshoptDecoder` 和 `ready`；不能换成 ES module 文件。0.18.1 是本工程选择的可选固定版本，不代表 model-viewer 声明了这个精确依赖，也不与 Three 自带 ESM 拷贝字节等同。
- Three 0.169.0、Lit 2.8.0、lit-element 3.3.3、lit-html 2.8.0、@lit/reactive-element 1.6.3、@monogrid/gainmap-js 3.0.6、ktx-parse 0.7.1、zstddec 0.1.0、fflate 0.8.2 已包含在完整 UMD 中，不另加载脚本。版本来自固定提交依赖锁、发布包 source map 以及内嵌源文件版本标识；资源清单保留取证来源和各自许可。

## 宿主集成接口

以下示例约定宿主把 APK `assets/` 映射到同源虚拟 HTTPS 根 `https://appassets.androidplatform.net/assets/`。宿主可选择自己的固定本地 HTTPS origin，必须覆盖所有解码资源，且在创建首个模型之前设置静态属性。

```html
<script src="https://appassets.androidplatform.net/assets/vehicle-viewer/model-viewer-umd.min.js"></script>
<script>
  const Viewer = customElements.get('model-viewer');
  const base = 'https://appassets.androidplatform.net/assets/vehicle-viewer/';
  Viewer.dracoDecoderLocation = base + 'draco/1.5.6/';
  Viewer.ktx2TranscoderLocation = base + 'basis/2021-04-15-ba1c3e4/';
  Viewer.meshoptDecoderLocation = base + 'meshopt/0.18.1/meshopt_decoder.js';
  // 随后才创建 model-viewer 或设置 src。
</script>
```

准确公开属性为 `dracoDecoderLocation`、`ktx2TranscoderLocation`、`meshoptDecoderLocation`；4.0.0 没有公开的 `decoderLocation` 属性。底层 Three 的 `setDecoderPath` 由第一项间接调用。这些是元素构造函数的静态属性，不是 HTML attribute。Draco/KTX2 的值为**以斜杠结束的目录 URL**，Meshopt 的值为**完整脚本 URL**。UMD 的 `self.ModelViewerElement` 是导出命名空间，应使用 `customElements.get('model-viewer')` 取得实际构造函数。

实际需要能读取的 APK 相对路径：

- `vehicle-viewer/model-viewer-umd.min.js`
- `vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js`
- `vehicle-viewer/draco/1.5.6/draco_decoder.wasm`
- `vehicle-viewer/draco/1.5.6/draco_decoder.js`
- `vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.js`
- `vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.wasm`
- `vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js`

JS 响应使用 `application/javascript` 和 UTF-8；WASM 使用 `application/wasm` 并保持二进制流。目录本身不要求可浏览，但拼接后的文件 URL 必须命中准确资源；映射应允许 Worker/fetch/XHR 同源读取，宿主 CSP 须允许该运行库的 Blob Worker 和 WebAssembly。仅拦截顶层 UMD 不会自动改变解码器默认公网地址。

## 许可证与校验

[原始许可目录](../app-shell/webnext/src/main/assets/third-party-notices/vehicle-viewer/model-viewer-4.0.0-LICENSE.txt) 保留 14 份上游 LICENSE/版权材料，包括 Draco/Basis 原文、内嵌依赖许可及从完整 UMD 原样提取的 54 段版权/许可注释。没有杜撰上游不存在的单独 NOTICE；汇编材料标明注释来源。

[许可证工具](../tools/coui-third-party-notices.py) 的 generate/check 将浏览器依赖作为独立附录加入 [THIRD-PARTY-NOTICES](../app-shell/webnext/src/main/assets/third-party-notices/THIRD-PARTY-NOTICES.txt)，保持既有 Maven 计数。`check --apk` 同时核对 APK 的许可证资产集合/字节和 7 个浏览器资产集合/长度/SHA-256。更新时须重新获取官方发布物、验证 integrity、核对解码器默认值并更新全部许可证据，不通过重新哈希任意脚本替代来源校验。

```bash
node tools/vehicle-viewer-assets.mjs
node tools/coui-third-party-notices.mjs generate
node tools/coui-third-party-notices.mjs check
node test/coui-third-party-notices-contract.mjs
# 宿主完成构建后继续：
node tools/coui-third-party-notices.mjs check --runtime <本次完整导出> --apk <本次安装包>
```

[离线资源校验器](../tools/vehicle-viewer-assets.mjs) 仅用 Node 标准库，检查文件长度/SHA-256、classic JS 语法、WASM 格式，并初始化 Draco WASM/JS fallback、Basis KTX2 API 和 Meshopt 官方合成索引向量解码。它不启动 WebView/WebGL，不覆盖 Android Worker/资源映射、真实模型或设备验收；许可证契约 APK 为合成 ZIP，最终实包需另行验证。
