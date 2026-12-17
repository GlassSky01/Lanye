# 蓝页 · Android 文件编辑器与查看器

蓝页是一款中文界面的轻量文件工具，适用于 Android 8.0 及以上。可以直接编辑文本、代码、Markdown、JSON 和 CSV，也能在文档、图片、PDF 与音视频之间跳转。应用使用原生 Android 视图，文件处理在本机完成，无广告和统计 SDK。

<p>
  <img src="docs/screenshots/home.png" width="30%" alt="首页与示例文件">
  <img src="docs/screenshots/reading.png" width="30%" alt="Markdown 阅读与文内链接">
  <img src="docs/screenshots/editor.png" width="30%" alt="代码编辑与语法着色">
</p>

## 开始使用

安装签名版 `Lanye-1.0.0.apk` 后，点首页的“从这里开始.md”，可以试用目录、跨文件跳转和预览。内置示例可编辑、另存，下一次打开仍然是初始内容。

1. 点“打开文件”选择单个文件。管理笔记库或代码目录时，点“文件夹”选择共同的上级目录，以便解析相对链接。
2. 点“新建”可选常用扩展名，也可直接改文件名。首次保存由系统询问保存位置。需要保留原件时，使用“更多操作 → 另存为”。
3. 底栏切换阅读与编辑，右侧字号按钮调整字号、行距、行号和自动换行。点击编辑器下方的行列信息可以跳到指定行。
4. 查找支持区分大小写、上下一处、单个替换和全部替换。键盘展开后，Markdown 和代码等模式可用快捷符号栏。
5. 在首页“设置 → 本地与隐私”管理最近记录、草稿和已授权文件夹。保存或放弃编辑后，对应的草稿会移除。

## 格式与边界

| 类型 | 功能 |
| --- | --- |
| TXT、日志、字幕、配置、代码 | 读写、撤销重做、行号、查找替换、常用语法着色、编码和换行转换 |
| Markdown、HTML | 编辑源码、排版阅读、标题目录、表格与链接。HTML 只显示静态内容，图片以链接呈现 |
| JSON | 语法校验及错误定位、两空格缩进、一行压缩。保留原始数值写法、键顺序与重复键 |
| CSV、TSV | 表格与源码切换、点单元格编辑、跳到指定单元格、末尾添加行列。支持引号、转义和字段内换行 |
| PDF | 只读分页、缩放、跳页。能识别的网页与页内目标可点按，支持范围取决于系统和 PDF 结构 |
| DOCX、XLSX、PPTX、ODT、ODS、ODP、EPUB | 提取正文、已有单元格值、幻灯片或章节供阅读。复杂版式、公式重算、宏、受保护内容和原格式编辑不支持 |
| 图片、音频、视频 | 图片缩放与旋转，媒体播放、进度拖动、前后跳转、视频全屏。具体格式取决于系统解码器 |
| ZIP、JAR、APK、CBZ | 列出条目并预览支持的文件。包内文本可另存，不修改原压缩包，不展开嵌套压缩包 |
| 老式 DOC、XLS、PPT 等二进制文件 | 十六进制开头预览，可选择其他应用查看原件 |

文本编辑与保存上限为 4 MiB，超过后按每段最多 128 KiB 只读浏览。超过 20 万字符时关闭语法着色和行号，大型 Markdown 或 HTML 超过 40 万字符后切换为纯文本阅读。CSV 表格每组显示 36 行、12 列，超过 12 万个单元格或 2048 列时可使用源码模式。PDF 预览上限为 192 MiB，ZIP 类容器上限为 128 MiB，打开包内单个文件上限为 16 MiB。受内存、文件结构和解压后大小限制，部分文件可能提前停止预览。

编码会优先识别 BOM，再尝试 UTF-8、GB18030 等。遇到乱码可在“更多操作 → 编码与换行”中重新指定，包括 GBK、Big5、UTF-16LE 和 UTF-16BE 等设备可用字符集。若目标编码无法表示当前字符，应用会停止保存并提示更换编码。

## 链接

在阅读模式点击链接，或在编辑器的“文中链接”中选择目标。

| 文档中的写法 | 结果 |
| --- | --- |
| `[回到本节](#操作说明)` | 定位当前文档中的标题 |
| `[下一章](notes/第二章.md#小结)` | 打开授权目录中的另一篇文档并定位标题 |
| `[调用处](../src/Main.kt#L42)` | 跳到源文件第 42 行，父目录须在授权范围内 |
| `[附录](资料.pdf#page=3)` | 打开 PDF 第 3 页 |
| `[帮助](https://example.org/help)` | 展示域名和完整网址，经确认后交给系统应用 |

网页、邮件和拨号须手动确认。蓝页不会自动加载外部资源。单文件授权时，首次跳转到其他本地文件会提示关联目录或选择目标文件。选择云盘文件或其他应用时，相关服务可能自行联网。详见[数据与安全说明](SECURITY.md)。

## 外接键盘

| 快捷键 | 用途 |
| --- | --- |
| `Ctrl+O` / `Ctrl+N` | 打开 / 新建 |
| `Ctrl+S` / `Ctrl+Shift+S` | 保存 / 另存为 |
| `Ctrl+Z` / `Ctrl+Y` 或 `Ctrl+Shift+Z` | 撤销 / 重做 |
| `Ctrl+F` / `Ctrl+H` / `Ctrl+G` | 查找 / 替换 / 跳到行 |

## 从源码构建

准备 JDK 17 或 21、Android SDK Platform 36、Build Tools 35.0.0 和 Platform-Tools。将 `ANDROID_HOME` 指向 SDK，或在本地 `local.properties` 中设定 `sdk.dir`。项目提供带分发包 SHA-256 校验的 Gradle 8.13 Wrapper。第一次构建需访问 Gradle、Google Maven 和 Maven Central 下载依赖。

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

macOS 和 Linux 使用 `./gradlew testDebugUnitTest lintDebug assembleDebug`。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`，包名 `app.lanye.editor.debug`。正式包名为 `app.lanye.editor`。

在 Windows PowerShell 7 中，指定一台已解锁的测试设备或模拟器。设备脚本会安装调试版与测试包，使用内置样例和临时文件检查草稿、PDF、Markdown、编辑器、CSV 和外部跳转。测试会拦截浏览器请求。

```powershell
adb devices
.\tools\Test-Device.ps1 -Serial emulator-5554
```

将示例序列号换成自己的测试设备。需要生成正式签名包时，运行以下命令。

```powershell
.\tools\Build-Release.ps1
```

签名助手运行单元测试、Lint、R8 优化、权限检查、签名验证及对齐检查。首次运行会在 `%USERPROFILE%\.android\lanye-release` 创建专用签名材料，口令使用当前 Windows 用户的 DPAPI 保护。签名包和校验文件写入 `dist/`。密钥、构建产物和设备数据均不进入 Git。依赖缓存完整后，两个脚本都支持 `-Offline`。其他平台可用 `./gradlew assembleRelease` 生成未签名包，再使用自己的 Android 签名配置。

## 工程结构

- `app/src/main/java/app/lanye/editor/core` 包含编码、语法处理、链接、表格、文档提取和分页逻辑。
- `data` 管理系统文件授权、校验写入、最近记录和草稿。
- `ui` 包含首页、文件浏览、编辑器和各预览界面。
- `app/src/test`、`app/src/androidTest`、`app/src/sharedTest` 包含单元测试、设备测试与共享样例。
- [第三方组件许可](app/src/main/assets/notices.txt)也可在应用设置中阅读。运行时使用 Kotlin 标准库、CommonMark 及其表格和删除线扩展、jsoup。
