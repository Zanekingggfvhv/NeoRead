# NeoRead Android

这是 NeoRead 的 Android 客户端。应用在本机启动与桌面端相同的 Go 本地服务，再用系统 WebView 加载现有 React 阅读界面。书库、进度、批注和笔记保存在应用私有目录，退出后仍然保留。

完整的源码分析、架构取舍、已知限制和验证步骤见仓库根目录的 [ANDROID.md](../../ANDROID.md)。

## 构建

需要：

- Node.js 22+、pnpm 10.30.3
- Go 1.26.5+
- JDK 17+
- Android SDK Platform 35、Build-Tools 35、Platform-Tools

在仓库根目录执行：

```sh
pnpm install
export ANDROID_HOME="$HOME/Android/Sdk"   # 按本机 SDK 路径调整
apps/android/scripts/build.sh
```

成功后生成：

```text
apps/android/app/build/outputs/apk/debug/app-debug.apk
```

安装到已连接的设备或模拟器：

```sh
adb install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
```

## 运行方式

应用启动后会：

1. 把打包进去的 Web 资源解压到 `filesDir/web`
2. 在 `127.0.0.1` 随机端口启动 `libneoread_server.so`
3. 用带 token 的本地地址打开 WebView

不需要桌面端，也不需要电脑上的 `17840` 端口。导入 EPUB / PDF 使用系统文件选择器，不申请广泛存储权限。

手机上默认单栏阅读。目录、助手和阅读外观从底部工具条打开，以全宽抽屉覆盖正文。设置里的本地 PaddleOCR 模型下载在 Android 上不可用，请使用带文字层的 PDF 或已配置的 AI API。
