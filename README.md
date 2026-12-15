# 小米便签维护版

本项目基于 [MiCode Notes](https://github.com/MiCode/Notes) 开源代码维护，是一款采用 Java/XML 开发、以 SQLite 保存便签的 Android 应用。项目保留便签记录、文件夹、搜索、清单和提醒等基础能力，扩展了分类模板、回收站、图片文字识别、置顶排序、附件及 AI 内容辅助。

AI 能力通过独立 Python 网关连接 DeepSeek 等模型服务。基础便签及本地图片识别可独立使用。启用 AI 助手时需要额外配置网关和模型密钥。

[版本对照](#版本对照) · [课程成果](#课程成果) · [功能与源码](#功能与源码) · [运行 Android 应用](#运行-android-应用) · [启用小笺 AI 助手](#启用小笺-ai-助手) · [测试与验证](#测试与验证)

## 版本对照

| 项目阶段 | 分支地址 | 查阅重点 |
| --- | --- | --- |
| 原项目缺陷修复版 | [YLJ_action](https://github.com/Software-Outline-test/bianqian/tree/YLJ_action) | 对照原版查看编译兼容、便签编辑和删除流程的修复 |
| 原项目代码标注版 | [ZL_action](https://github.com/Software-Outline-test/bianqian/tree/ZL_action) | 结合源码注释了解原有类的职责和关键流程 |
| 维护与新增功能版 | [LSX_action](https://github.com/Software-Outline-test/bianqian/tree/LSX_action) | 查看六组新增功能、测试代码和课程成果，运行维护后的应用 |

**首次运行请选择 `LSX_action` 分支。** 下文的文件链接、工程结构和构建步骤均以该分支为准。前两个分支保留了早期工程布局。

## 课程成果

建议先浏览汇报幻灯片了解整体工作，再结合两份报告核对原版质量、维护设计和测试结果。办公文档如无法在线预览，可在 GitHub 文件页下载后查看。

| 成果 | 主要内容 |
| --- | --- |
| [小米便签开源软件汇报 PPT](doc/小米便签开源软件汇报PPT.pptx) | 项目概览、维护前后的架构与用例对照、核心代码示例 |
| [小米便签泛读、标注和维护报告](doc/小米便签泛读标注和维护报告.docx) | 源码阅读与标注、缺陷修复和新增功能设计。第 3.3 节记录代码质量与测试情况，第 3.4 节展示操作流程和运行截图 |
| [小米便签质量分析报告](doc/小米便签质量分析报告.docx) | 原版代码的质量分析、主要问题及改进建议 |
| [小米便签阅读维护团队自评报告](doc/小米便签阅读维护团队自评报告.xlsx) | 团队工作量统计、交付成果和成员贡献度 |

### 缺陷修复记录

1. [第一轮修复](doc/bug修复说明/bug修复.md) 涵盖 SDK 编译兼容、编辑页保存与退出、删除后界面状态及静态分析问题。
2. [第二轮修复](doc/bug修复说明/bug修复_2.md) 关注保存、删除或移动失败时的处理，以及应用返回前台后的状态判断。

## 功能与源码

编辑页支持分别填写标题和正文、切换清单模式，以及在退出时选择保存或放弃修改。阅读源码时，可从 [`NotesListActivity`](src/android/net/micode/notes/ui/NotesListActivity.java) 和 [`NoteEditActivity`](src/android/net/micode/notes/ui/NoteEditActivity.java) 入手，再通过 [`WorkingNote`](src/android/net/micode/notes/model/WorkingNote.java) 和 [`NotesProvider`](src/android/net/micode/notes/data/NotesProvider.java) 了解编辑状态与数据存储。下表左侧链接指向各功能的设计与验证记录，右侧链接直接打开对应源码。

| 功能说明 | 用户操作 | 核心类 |
| --- | --- | --- |
| [1. 多标签与便签模板](doc/新增功能说明/新增功能1_添加标签与便签模板功能.md) | 从八类标签中多选，按匹配结果使用模板，也可直接新建空白便签 | [`NoteTags`](src/android/net/micode/notes/model/NoteTags.java)、[`NoteTemplate`](src/android/net/micode/notes/model/NoteTemplate.java) |
| [2. 可恢复回收站](doc/新增功能说明/新增功能2_新增回收站功能.md) | 预览已删除的便签，逐条恢复或确认永久删除 | [`RecycleBin`](src/android/net/micode/notes/model/RecycleBin.java)、[`RecycleBinActivity`](src/android/net/micode/notes/ui/RecycleBinActivity.java) |
| [3. OCR 图片转便签](doc/新增功能说明/新增功能3_图片转便签功能.md) | 在设备上识别图片中的中文，校对文字后生成便签草稿 | [`OcrController`](src/android/net/micode/notes/ocr/OcrController.java)、[`OcrImportActivity`](src/android/net/micode/notes/ui/OcrImportActivity.java) |
| [4. 便签置顶与排序](doc/新增功能说明/新增功能4_便签置顶与排序功能.md) | 置顶便签或文件夹，按修改时间或标题排序，重命名文件夹 | [`NoteOrdering`](src/android/net/micode/notes/model/NoteOrdering.java) |
| [5. 附件与字数统计](doc/新增功能说明/新增功能5_便签附件与字数统计功能.md) | 添加、打开或移除附件，查看附件数量和正文字数 | [`NoteAttachments`](src/android/net/micode/notes/model/NoteAttachments.java)、[`NoteWordCount`](src/android/net/micode/notes/tool/NoteWordCount.java) |
| [6. 小笺 AI 助手](doc/新增功能说明/新增功能6_小笺智能体与LLM便签管家功能.md) | 整理便签、生成摘要、提取待办、跨便签分析，预览并选择是否插入思维导图 | [`AgentSession`](src/android/net/micode/notes/ai/AgentSession.java)、[`AgentWritePolicy`](src/android/net/micode/notes/ai/AgentWritePolicy.java) |

AI 普通问答只在聊天中输出。明确要求保存后，首页入口默认新建便签，编辑页入口默认针对当前便签确认追加或覆盖。也支持明确指定其他便签。思维导图先预览，再由用户决定是否插入。聊天历史按钮目前为未启用的占位入口。

## 目录结构

远程仓库的顶层目录为 `src`、`doc`、`res`，根目录另保留说明、版权和 Git 配置文件。

```text
bianqian/
├─ src/                           完整工程入口，Android Studio 打开此目录
│  ├─ android/net/micode/notes/     Android 正式源码
│  │  ├─ ui/                      页面、编辑器和交互组件
│  │  ├─ ai/                      AI 会话、工具调用及本机写入策略
│  │  ├─ model/                   便签、标签、模板、回收站和导图模型
│  │  ├─ data/                    ContentProvider、SQLite 与字段定义
│  │  ├─ ocr/                     图片读取、识别及草稿导入
│  │  ├─ tool/                    公共工具
│  │  ├─ widget/                  桌面组件
│  │  └─ gtask/                   原项目的历史同步模块
│  ├─ server/                     Python AI 网关、依赖及服务端测试
│  ├─ scripts/                    开发环境初始化、本地 AI 启停工具及脚本测试
│  ├─ tests/                      Android 仪器化测试及 unit 独立 JVM 检查
│  ├─ gradle/wrapper/              共享 Gradle Wrapper
│  ├─ AndroidManifest.xml
│  ├─ build.gradle                Android 源码、外部资源及构建输出配置
│  ├─ settings.gradle             工程名称及依赖仓库配置
│  ├─ ocr.gradle                  本地 OCR 依赖配置
│  └─ gradlew、gradlew.bat、*.cmd  构建及 Windows 开发入口
├─ doc/
│  ├─ bug修复说明/                 缺陷定位与修复记录
│  ├─ 新增功能说明/                六组新增功能的设计及阶段验证记录
│  ├─ *.docx                      泛读、标注和维护报告及质量分析报告
│  ├─ *.pptx                      项目汇报幻灯片
│  └─ *.xlsx                      团队自评报告
├─ res/                           Android 布局、图片、菜单、主题和多语言文字
├─ README.md
├─ NOTICE                         原项目版权及 Apache License 2.0 文本
├─ .gitignore
└─ .gitattributes
```

Gradle 只将 `src/android` 纳入正式 Java 源码，将 `res` 作为界面资源，服务端、脚本和测试不会因位于 `src` 中而进入正式应用。

`build/`、`work/`、IDE 配置、SDK 路径、实际 `.env` 和证书属于本机文件，不包含在远程仓库中。运行后出现这些目录是正常现象。

## 运行 Android 应用

### 1. 准备环境

| 项目 | 当前配置 |
| --- | --- |
| 开发工具 | 支持当前工程 AGP 9.1.0 的 Android Studio |
| JDK | 21，需在 Android Studio 的 Gradle JDK 中选择对应版本 |
| Gradle | 9.3.1，由仓库内 Wrapper 使用 |
| Android SDK | Platform 36.1、Build Tools 36.0.0、Platform Tools |
| 最低 Android 版本 | 工程声明为 Android 6.0（API 23） |
| targetSdk | 22，保留原有兼容行为，尚未完成目标版本升级 |
| 可选 AI 开发环境 | Python 3.12+，本地已使用 Python 3.14 验证 |

首次构建需要网络下载 Gradle 和依赖。本地 OCR 使用随应用集成的中文模型，无需模型 API Key。

### 2. 获取代码

```powershell
git clone --branch LSX_action https://github.com/Software-Outline-test/bianqian.git
cd bianqian
```

### 3. 在 Android Studio 中运行

1. 选择 **Open**，打开仓库下的 **`src` 文件夹**，即包含 `settings.gradle` 的目录。
2. 设置 Gradle JDK 为 JDK 21，并通过 SDK Manager 安装上述 SDK 组件。SDK 路径由各自环境生成到 `src/local.properties`。
3. 完成 Gradle Sync。首次同步不使用离线模式。
4. 启动模拟器或连接开启 USB 调试的 Android 设备，选择应用运行配置后点击 Run。

基础功能测试可先使用 Android 9—13 模拟器。较新的 Android 系统可能因当前较低的 `targetSdk` 拒绝安装，这是现有兼容限制，并非目录缺失。需要在对应调试设备上安装时，可在 `src` 中使用：

```powershell
adb -s <设备序列号> install -r --bypass-low-target-sdk-block ..\build\outputs\apk\debug\MiNotes-debug.apk
```

### 4. 命令行构建

从仓库根目录进入 `src` 后执行：

```powershell
cd src
.\gradlew.bat assembleDebug
```

macOS/Linux 可在相同目录执行 `./gradlew assembleDebug`。依赖已缓存后可添加 `--offline`。

调试 APK 输出到仓库根目录的 `build/outputs/apk/debug/MiNotes-debug.apk`。标签、模板、回收站、置顶、附件和图片转便签不需要先启动 AI 网关。

## 启用小笺 AI 助手

### Windows 本地调试

本地工具适合在开发电脑上运行 HTTPS 网关，并连接专用的 `NotesAiTest` Android 模拟器。

1. 安装 Python 3.12+、JDK 21、Android SDK Command-line Tools，本地 HTTPS 工具需要 OpenSSL，Git for Windows 通常自带该工具。
2. 在 `src` 目录运行 `初始化开发环境.cmd`。该入口准备依赖、私有配置和专用模拟器，缺少 SDK 组件时可能下载组件，SDK 许可证需事先接受。使用自定义 SDK/JDK 目录时，可改为显式传参：

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\Initialize-Dev.ps1 -SdkRoot "你的Android SDK目录" -JavaHome "你的JDK 21目录"
   ```

3. 打开自动创建的 **`src/server/.env`**，填写 `AI_MODEL_API_KEY`。初始化会生成个人网关凭证，DeepSeek 默认接口已写在示例配置中，模型名称可留空。实际密钥和网关凭证不应提交到仓库。
4. 运行 `启动AI测试.cmd`。该入口启动本地网关、构建并安装应用与测试辅助包、配置专用模拟器的连接。默认专用环境会写入合成演示数据，宜使用该独立测试模拟器。
5. 应用内通过菜单召唤小笺，点击头像打开聊天。结束调试时运行 `停止AI测试.cmd`，关闭对应本地网关与专用模拟器，保留本机配置。

默认启动入口使用 `emulator-5554`。若该编号被其他模拟器占用，可在 `src` 中指定独立端口，例如：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\Start-AiTest.ps1 -Serial emulator-5560
```

这些脚本的虚拟环境、证书、模拟器和日志均保存在仓库根目录 `work/`，构建输出仍位于 `build/`。它们不会作为共享源码上传。

### 连接自行部署的网关

需要使用其他设备或部署服务器时，按[服务端说明](src/server/README.md)安装 `src/server` 的依赖、配置自己的模型密钥和个人访问凭证，并部署设备可以访问的 HTTPS 网关。

客户端在“设置 → AI服务设置”中填写 **网关根地址**、个人访问凭证并启用服务。客户端地址应指向本项目网关，DeepSeek API Key 则保存在服务端。可用模型从网关目录获取。OCR 原图在本地识别，AI 分析涉及的文字会发送至所配置的模型服务。

## 测试与验证

从 `src` 目录构建 Android 应用及仪器化测试包：

```powershell
.\gradlew.bat assembleDebug assembleDebugAndroidTest
```

使用初始化生成的 Python 环境运行网关与脚本测试：

```powershell
$env:PYTHONPATH = Join-Path (Get-Location) 'server'
..\work\ai-venv\Scripts\python.exe -m pytest server/tests scripts/tests -q
```

`src/tests/unit` 提供无需设备的独立 JVM 检查，`src/tests/net` 提供需要设备的 Android 测试源码。Android 测试应使用独立测试环境，带显式开关的本地配置、合成数据及真实模型验证工具按其说明单独执行。

目录迁移时，应用和 Android 测试包均构建成功，移除本机配置及调试证书后的工程副本也通过了构建。该阶段另有 110 项 Python 测试和 5 组独立 JVM 检查通过。上述构建结果不代表已在设备上执行全部 Android 测试。

## 常见问题

- **Android Studio 无法识别工程：** 检查是否打开了 `bianqian/src`，并确认 Gradle JDK 为21。
- **提示缺少本地配置或密钥：** 本仓库不分发个人配置。基础构建由 Android Studio 生成 SDK 路径，AI 环境通过初始化工具生成私有 `.env` 后填写自己的密钥。
- **模拟器无法连接电脑上的网关：** Windows 本地启动工具通过 ADB 端口转发连接专用模拟器，自行部署时需检查设备能否访问 HTTPS 地址及证书是否受信任。
- **AI 请求失败：** 检查网关日志、网络、访问凭证和供应商返回结果。日志位于本机 `work/local-ai/`，反馈问题时不要附带密钥或便签隐私内容。

## 开源声明

项目基于 MiCode 开源社区贡献的 MiCode Notes 进行维护，原项目版权归属及 Apache License 2.0 条款保留在 [NOTICE](NOTICE) 和源码文件头中。原 Google Tasks 同步代码仍作为历史模块保留，其外部服务可用性不属于本次维护版已完成的验证范围。
