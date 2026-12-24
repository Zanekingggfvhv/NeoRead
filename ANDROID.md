# NeoRead Android 移植说明

本文说明如何把桌面端 NeoRead 做成可安装、可独立运行的 Android 客户端，以及当前已经落地的范围。

## 1. 源码分析与可行性

NeoRead 是本地优先的 EPUB / PDF 阅读器，桌面形态为：

| 模块 | 职责 | Android 结论 |
| --- | --- | --- |
| `apps/web` | React 阅读界面、PDF.js、EPUB 章节渲染 | 可直接复用。生产环境由本地 Go 服务以同源方式提供静态资源、`/api` 和 `/pub`。 |
| `apps/server` | Go 回环 HTTP 服务、SQLite、Readium EPUB 解析 | 可交叉编译到 Android。SQLite 使用纯 Go 的 `modernc.org/sqlite`，无需 CGO。 |
| `apps/desktop` | Electron 窗口、生命周期、原生对话框、自动更新 | 不能复用。由 `apps/android` 的 Activity + WebView 替代。 |
| `apps/processor` | Node + PDFium + ONNX 版面识别 / OCR | 桌面原生模块没有 Android ABI，不打包。PDF 仍用 PDF.js 阅读；有文字层的页面走 Go 文字层回退，扫描页走应用内 ML Kit 离线 OCR。 |
| `apps/agent` | Node Pi worker，负责账号登录和部分对话 | 第一版不打包 Node。自定义 API 密钥的翻译和问答仍由 Go 直接请求模型。 |
| `apps/connector`、`apps/cite-plugins` | 浏览器扩展、Word / WPS 引用 | 桌面专属，Android 关闭。 |
| `packages/*` | UI、核心类型、API 客户端 | 随 Web 前端一起复用。 |

桌面强绑定项：

- Electron IPC、`window.neoreadDesktop`、隐藏标题栏和 traffic lights
- `neoread://` 由桌面协议处理；Android 用 Intent 打开应用，完整深链仍待后续
- 本机目录选择、Finder / 资源管理器定位、命令行安装
- PDFium / ONNX / `@napi-rs/canvas` / `onnxruntime-node`
- Pi 账号 OAuth 与 Work 模式本地文件夹
- Connector 的 `127.0.0.1:17841`、Word / WPS 插件

可直接复用：

- EPUB 导入与阅读（Readium Go + 现有章节 API）
- PDF 打开与 PDF.js 渲染、文本层、批注导出链路中不依赖 processor 的部分
- SQLite 书库、进度、批注、笔记
- 自定义 API 的翻译和助读接口

需要适配：

- 书库路径改为 Android `filesDir/library`
- 文件导入改为 Storage Access Framework / WebView 文件选择
- 返回键、安全区、深色模式、前后台切换
- 无 processor 时的 PDF 文字层解析

需要降级：

- 桌面版面块、图表裁剪、本地 ONNX / PaddleOCR 模型
- ChatGPT / Claude / Kimi 账号登录（依赖 Pi worker）
- Work 模式、Zotero / EndNote 本机目录扫描、自动更新

结论：在 Android 上复用 Web 前端 + 内嵌 Go 服务是可行的，并且能做出可安装 APK。第一版优先保证“导入、阅读、批注、数据保留、自定义 API 翻译 / 问答”；桌面原生解析和账号体系作为后续迭代。

## 2. 技术选型

比较过三条路线：

| 方案 | 体积 | 性能 | 开发成本 | 功能完整性 | 构建可靠性 |
| --- | --- | --- | --- | --- | --- |
| WebView + 内嵌 Go 服务 | 中等，主要是 Web 资源和 Go 二进制 | 阅读性能接近桌面 WebView / Chromium | 最低，复用现有 UI 和 API | 核心阅读可完整保留 | 高，Go `CGO_ENABLED=0` 可交叉编译 |
| Tauri v2 Android | 较小 | 好 | 高，要重写桌面壳并重新接 Go | 与 WebView 方案接近 | 中，工具链和插件生态仍在变化 |
| 原生 Kotlin 重写阅读器 | 可控 | 最好 | 很高，EPUB / PDF / 批注都要重做 | 短期很难对齐现有功能 | 中 |

选定路线：**Android WebView 复用 `apps/web`，把 `neoread-server` 交叉编译成 `libneoread_server.so`，放在 `jniLibs` 里由应用进程拉起。**

原因：

1. 前端已经通过同源 `/api` 工作，WebView 加载 `http://127.0.0.1:<port>/#token=...` 即可，不必重写阅读器。
2. Go 服务无 CGO，Android 10+ 不能执行应用可写目录里的二进制，因此把 ELF 伪装成 `.so` 放到 `nativeLibraryDir`。
3. 服务只监听回环地址，应用不依赖电脑或桌面端口。
4. 桌面工程保持原样；Android 代码集中在 `apps/android`。

```text
┌─────────────────────────────────────────┐
│ Android App                             │
│  MainActivity + WebView                 │
│       │  http://127.0.0.1:<port>        │
│       ▼                                 │
│  libneoread_server.so                   │
│   ├─ SQLite / filesDir/library          │
│   ├─ Readium EPUB                       │
│   ├─ PDF 文字层回退                      │
│   └─ 127.0.0.1 OCR 桥 ──► ML Kit        │
│         PdfRenderer 逐页渲染后立即释放    │
└─────────────────────────────────────────┘
```

分阶段：

1. 可安装宿主：启动 Go、WebView、导入、返回键、数据目录。
2. 核心阅读：EPUB / PDF 打开、进度和批注落盘。
3. 文字层回退：让 PDF 搜索和翻译在没有 ONNX 时仍有正文。
4. 扫描页 OCR：Kotlin 回环桥 + ML Kit 中英文离线识别 + PdfRenderer。
5. 后续：Android PDFium 页面图、Pi 或纯 API 助读补齐、平板分栏。

## 3. 移植范围

已经实现：

- 独立 Android 工程 `apps/android`
- 启动本地 Go 服务并注入会话 token
- EPUB / PDF 通过系统文件选择器导入
- EPUB 阅读、PDF.js 阅读
- 批注、进度、书库写入应用私有目录
- 自定义 API 翻译和问答接口保持不变
- 无 processor 时用 PDF 文字层生成段落块
- 返回键、深色模式、安全区、分享 / 打开 PDF 与 EPUB
- 桌面构建路径不启用文字层回退，除非设置 `NEOREAD_PDF_TEXT_FALLBACK=1`
- 手机单栏阅读：目录、助手、阅读外观以抽屉打开；底部工具条提供返回、翻页、缩放和设置
- 书卡和论文卡片提供可点按的更多操作，不依赖悬停或右键
- 设置中隐藏 Android 不可用的本机 Zotero / EndNote 迁移，并拦截桌面 PaddleOCR 模型下载
- 扫描 PDF 使用应用内置的 ML Kit 中英文离线 OCR，结果写入现有版面索引，供选字、搜索、翻译和批注使用

## 3.1 Android 离线 OCR

扫描页没有可用文字层时，Android 不再停在“暂不支持”。解析流程是：

1. 应用启动时在 `127.0.0.1` 随机端口拉起 OCR 桥，生成一次性 Bearer token。
2. Go 服务通过 `NEOREAD_ANDROID_OCR_URL` / `NEOREAD_ANDROID_OCR_TOKEN` 调用该桥。`NEOREAD_ANDROID_OCR=0` 或 `NEOREAD_OCR=0` 可关闭并回退到仅文字层。
3. 桥只接受 `filesDir/library` 内的 PDF 路径。每页用 `android.graphics.pdf.PdfRenderer` 在后台线程渲染，交给 `TextRecognition.getClient(ChineseTextRecognizerOptions)`，识别后立刻 `recycle` 位图并 `close` 页面。
4. 返回的块 / 行坐标按页面宽高归一化到 0–1，写入现有 `PDFBlock`（`ocr`、`ocrLines`、`text`、`bounds`），前端继续走 PDF.js 扫描文字层。
5. 完成页缓存在 `filesDir/library/cache/<documentId>/ocr/pN.json`，键为文件 SHA-256 + 页码 + 引擎 `mlkit`。版面结果仍发布到 `cache/<documentId>/analysis/manifest.json`。杀掉进程再打开会直接复用，不再二次识别。删除图书时随 `cache/<documentId>` 一起清理。

候选方案比较：

| 方案 | 离线 | 中文小字 / 混排 | 接入成本 | 结论 |
| --- | --- | --- | --- | --- |
| ML Kit Text Recognition v2 中文包 `com.google.mlkit:text-recognition-chinese:16.0.1` | 模型打进 APK，不依赖 Play 服务，首次不用下载 | 约 95%，原生返回块 / 行框 | 低，直接配合系统 PdfRenderer | 采用 |
| Tesseract / Tesseract4Android | `chi_sim.traineddata` 约 15 MB | 约 88%，框和混排较弱 | 中 | 不采用 |
| ONNX Runtime + PP-OCR mobile | 模型约 20 MB，最接近桌面 PaddleOCR | 高，但要自维护检测后处理、方向分类、CTC 解码和 JNI | 高，崩溃面大 | 不采用 |
| 白描、Text Fairy、PaperForge、FairScan、OSS Document Scanner | 独立应用 | 白描闭源；其余是基于 Tesseract / ML Kit 的扫描 App | 不能作为应用内引擎嵌入 | 不采用 |

已知 OCR 限制：复杂多栏论文、公式和表格的阅读顺序可能不如桌面 PaddleOCR；竖排中文支持有限；首次调用要加载模型，会比桌面已预热的引擎更慢。本环境没有 KVM，不能做模拟器点击验收，需在真机上按第 5 节检查。

已知限制：

- 没有桌面版面识别和图表裁剪。扫描页可以识别文字，但不会生成桌面那种图表块。
- 没有打包 Node Pi worker，因此不能在应用内走 ChatGPT / Claude / Kimi 账号登录。请在设置里填写 OpenAI / Anthropic / Gemini 等 API。
- Word / WPS 插件、浏览器 Connector、Zotero / EndNote 本机库扫描、自动更新、`neoread` 命令行安装不可用。
- 本地 PaddleOCR / ONNX 模型仅桌面版可用。Android 设置页改为说明内置离线引擎，服务端仍拒绝下载桌面模型。
- `neoread://` 深链目前只会打开应用，不会自动跳到对应批注。
- 当前提供 debug APK，使用 Android 默认 debug 签名，便于安装测试。

## 4. 构建与运行

见 [apps/android/README.md](apps/android/README.md)。

常用命令：

```sh
pnpm install
export ANDROID_HOME="$HOME/Android/Sdk"
apps/android/scripts/build.sh
adb install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
```

只验证服务端文字层回退和 Android OCR：

```sh
cd apps/server
go test ./internal/neoread -run 'TestPDFTextFallback|TestRunLayoutUsesTextFallback|TestAndroidOCR|TestOCRRuntimeSupportedAndroid'
```

## 5. 手机验证清单

1. 安装 APK 并打开，确认进入书库而不是报错页。
2. 在书库导入一份 EPUB，打开后翻章、改字号，退出应用再进入，确认仍在原书和原位置。
3. 导入一份带文字层的 PDF，确认可以翻页、选字、添加高亮。
4. 给 EPUB 或 PDF 添加批注和笔记，杀掉应用后重进，确认还在。
5. 如已配置 API 密钥，对 EPUB 章节或 PDF 正文发起翻译 / 提问。
6. 切换系统深色模式，确认界面和状态栏可读。
7. 用返回键依次关闭设置、抽屉和阅读页，回到书库后再按返回键把应用放到后台。
8. 从系统文件管理器分享一份 PDF 到 NeoRead，确认能导入。
9. 打开设置中的文字识别，确认没有 PaddleOCR 下载按钮，并看到本机离线文字识别已内置的说明。
10. 在阅读页确认左右面板默认关闭；打开目录或助手后，点遮罩或关闭按钮能回到正文。书卡上的更多操作无需长按即可点到。
11. 导入一份没有文字层的扫描 PDF，等待解析完成后确认可以选字、搜索，并能添加高亮。杀掉应用再打开，确认文字仍在且不会重新长时间识别。
12. 导入一份带文字层的 PDF，确认仍使用原文字层，不会被 OCR 结果替换。

## 6. 后续迭代

- 用 Android PDFium 或 PDF.js 页面图补页面渲染给 Agent
- 把 Pi worker 换成纯 API 会话，或评估 Android 上的 JS 运行时
- 补齐 `neoread://` 深链和正式签名发布
