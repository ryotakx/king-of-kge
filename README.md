![K歌之王图标](assets/readme/app-icon.png)

# K歌之王 · King of Kge

把想练的一句唱熟。为 Android、iOS、macOS 和 Windows 做的离线练唱播放器。

[开始使用](#开始使用) · [功能](#功能) · [依赖与致谢](#依赖与致谢) · [GPL-3.0-or-later](LICENSE)

<p align="center">
  <img src="assets/readme/macos-practice.png" width="780" alt="macOS 左侧曲库与右侧练唱工作区，显示同步歌词、AB 区间及变调变速控制" />
</p>

<p align="center"><sub>macOS 练唱工作区。画面使用合成音频和演示歌词。</sub></p>

## 功能

- **一句一句练**。导入本地音频和同名 LRC，点歌词跳转，选一句或手动设定 A、B 点循环。可设置提前播放、轮次间隔和循环次数；支持播完行为模式（播完停止 / 单曲循环 / 顺序连播）、上一首/下一首切歌（含系统锁屏、通知栏、控制中心 / SMTC 与耳机线控）、桌面端快捷播控，以及练唱播放期间自动防息屏。曲库列表紧凑显示伴奏、生成进度/失败与歌词状态标。
- **找到适合自己的调和速度**。升降调和变速可以独立调节。改变速度时，歌词与循环仍使用原曲的时间轴。
- **从原唱过渡到伴奏**。安装包不再内置模型，伴奏生成默认关闭；在设置页按需下载并通过 SHA-256 校验后启用（移动端提供 HT-Demucs，macOS / Windows 桌面端默认 HT-Demucs 并可选 Mel-Band RoFormer Kim），或导入同名的 `.instrumental.flac`。模型保存在各端持久目录中，覆盖升级不会丢失；在原唱、半开麦、纯伴奏和纯人声示范之间切换并调节原声比例，无伴奏曲目仍可点开「原唱 / 伴奏」面板查看状态引导并一键前往下载、生成或导入伴奏。
- **在手机和电脑之间接着练**。Android / iOS 与 macOS / Windows 同一 Wi-Fi 下扫码或输入 6 位数字配对，手动传送曲目、歌词、伴奏与罗马音。应用在本机保存每首歌的播放位置和练习设置。
- **自动匹配歌词与日文罗马音**。本地导入无歌词歌曲时自动匹配在线同步歌词，也可在曲目菜单中删除当前歌词后重新匹配或手动导入；若为日语歌词，自动对齐日文罗马音并在歌词下方展示（可用 `あ` 开关切换）。设备间本地互传不触发联网请求，已获取的罗马音会随曲目一并离线同步。
- **手动检查更新**。四端（Android / iOS / macOS / Windows）设置页均支持手动检查 GitHub 最新版本更新并校验 `SHA256SUMS.txt`，Android / macOS / Windows 支持下载校验后直接打开或调起安装程序，iOS 可跳转发布页或分享 `.ipa` 链接给电脑端 Sideloadly 更新。

<p align="center">
  <img src="assets/readme/android-library.png" width="250" alt="Android 曲库，支持搜索、排序和伴奏筛选" />
  <img src="assets/readme/android-practice.png" width="250" alt="Android 练唱页，显示同步歌词、AB 区间及变调变速控制" />
</p>

<p align="center"><sub>Android 曲库与练唱页，使用同一组合成素材。</sub></p>

## 开始使用

可直接从 [GitHub Releases](https://github.com/ryotakx/king-of-kge/releases) 下载预编译安装包（Windows `.exe`、macOS `.dmg`、Android `.apk` 与 iOS 未签名 `.ipa`）。如从源码构建，以下命令在下载或克隆后的项目根目录运行；首次构建仅需联网拉取共享 C++ 源码依赖与 ONNX Runtime 运行时（不内置 `.onnx` 模型）。伴奏模型在安装后按需下载校验，之后播放和伴奏生成在设备上离线完成。

### iOS（iPhone）

需要 iOS 17.0 或更新版本的 iPhone，构建端需要 Apple Silicon 或 Intel Mac 以及已初始化的 [Xcode](https://developer.apple.com/xcode/)（已验证 Xcode 27.2）。

```sh
# 构建供 Sideloadly 使用的未签名 arm64 .ipa
./deploy.sh ios

# 或在 iOS Simulator 中构建并打开预览
./deploy.sh ios --simulator --open
```

未签名安装包会生成到 `ios/.build/KingOfKge-1.7.0-ios-unsigned.ipa`。

#### 使用 Sideloadly 安装到 iPhone（无需付费 Apple 开发者账号）

1. 在 Windows 或 macOS 电脑安装 [Sideloadly](https://sideloadly.io/)，用数据线将 iPhone 连接到电脑并信任此电脑（开启 Wi-Fi 自动续签还需先配置好无线配对：macOS 在访达勾选「在 Wi-Fi 上显示此 iPhone」；Windows 需安装非商店版官方 iTunes / Apple Devices 与 Bonjour 服务）。
2. 打开 Sideloadly，将 `KingOfKge-1.7.0-ios-unsigned.ipa` 拖入窗口，填入自己的免费 Apple ID 账号，建议勾选 **Automatic Refresh（自动刷新）** 后点击 **Start** 开始签名安装（首次需要按提示输入 Apple ID 密码与双重验证码）。
3. 首次安装后，在 iPhone 上完成两次系统授权：
   - 打开「设置 → 通用 → VPN 与设备管理」，信任你自己的 Apple ID 开发者证书；
   - 打开「设置 → 隐私与安全性 → 开发者模式」并开启（需按系统提示重启一次手机）。
4. 首次在 App 内使用「与电脑互传」或「从浏览器导入」时，请允许「相机」和「本地网络」权限。
5. **7 天续签与 Wi-Fi 自动续期**：
   - **Wi-Fi 自动续签**：安装时若已勾选 **Automatic Refresh**，且电脑保持开机唤醒、系统托盘/菜单栏中的 **Sideloadly Daemon** 处于运行状态、手机与电脑处于同一 Wi-Fi 下，临近 7 天到期时会自动通过 Wi-Fi 在后台完成续签，无需再次插线，也不占用手机上免费账号的 3 个自签应用名额。
   - **手动兜底续签**：若 7 天内电脑未开机或未同连 Wi-Fi 导致过期，只需保持同一 Apple ID 和默认 Bundle ID，在 Sideloadly 里重新覆盖安装一次 `.ipa` 即可恢复使用，**应用内已导入的曲库、歌词、伴奏和练唱记录都会完整保留**。

### macOS

需要 Apple 芯片、macOS 14 或更新版本，以及已初始化的 [Xcode](https://developer.apple.com/xcode/)（已验证 Xcode 27.2）。

```sh
./deploy.sh macos --open
```

应用会构建到 `macos/.build/Build/Products/Debug/K歌之王.app`。省略 `--open` 可只构建。若装了多套 Xcode，可通过 `DEVELOPER_DIR` 指定所用版本。

### Windows

需要 Windows 10 / 11（`x86_64`），直接复用系统内置 Edge WebView2 运行时；从源码构建需要 Rust stable、Node.js 22+、Visual Studio Build Tools（MSVC C++）与 Git Bash。

```sh
# 1. 在 Git Bash 中准备共享 C++ 依赖（Rubber Band / dr_libs）
./deploy.sh prepare
```

```powershell
# 2. 在 PowerShell 中校验拉取 ONNX Runtime 1.23.2 并构建 NSIS 安装包
.\windows\build.ps1
```

安装包输出到 `windows/src-tauri/target/release/bundle/nsis/`（同样不含 `.onnx` 模型）。已导入曲库与按需下载的模型持久化保存在 `%LOCALAPPDATA%\KingOfKge\`，覆盖安装或卸载重装不会丢失。在非 Windows 宿主机上运行 `./deploy.sh windows` 可执行跨平台核心与前端离线单测。

### Android

需要 Android 8.1（API 27）或更新版本的 `arm64-v8a` / `x86_64` 设备或模拟器。构建端需要 Bash、Git、`curl`、JDK 17 或 21，以及 [Android SDK Command-line Tools](https://developer.android.com/tools/sdkmanager)。使用自定义 SDK 路径时设置 `ANDROID_HOME`。通过 USB 安装前，在设备上打开 USB 调试并确认授权。

```sh
./deploy.sh android --install
```

脚本会补齐 SDK 35、Build Tools 34.0.0、NDK `29.0.14206865`、CMake `3.22.1` 和 Platform Tools 中缺少的组件。首次安装可能需要确认 SDK 许可。省略 `--install` 可只生成 `android/app/build/outputs/apk/debug/app-debug.apk`。连接多台设备时，用 `ANDROID_SERIAL` 指定安装目标。

### 练第一首歌

把音频和同名 `.lrc` 放在同一目录后导入。先播放确认歌词对齐，再点歌词定位，或者选一段循环；如需本地生成伴奏，在设置页下载并校验伴奏模型即可开启。手机和电脑（macOS / Windows）互传时，在桌面端打开「设备互传」，用手机应用内的扫一扫扫描二维码或输入 6 位数字配对。

### 从源码调试

```sh
./deploy.sh prepare
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug
```

直接运行 `./gradlew` 时需确保当前 `JAVA_HOME` 指向 JDK 17 或 21（`./deploy.sh android` 会自动检测）。`./deploy.sh prepare` 仅拉取四端共用的 C++ 源码依赖（Rubber Band 与 dr_libs，不再向源码目录或安装包下载内置 `htdemucs.onnx`）。Mac 开发者可运行 `./deploy.sh macos` 准备 ONNX Runtime，再打开 `macos/Kareoke.xcodeproj` 的 `Kareoke` scheme。

伴奏模型（全端默认 `ht-demucs-unified-v1.onnx`，macOS / Windows 桌面端可选 `mel-band-roformer-kim-unified-v1.onnx`）在应用内从 [GitHub Releases](https://github.com/ryotakx/king-of-kge/releases) 按需拉取并完成 SHA-256 校验，存入各端应用持久目录中。也可本地运行全端离线回归与核心单测：

```sh
python3 tools/verify_v17.py
cargo test --manifest-path windows/src-tauri/kareoke-core/Cargo.toml
```

## 依赖与致谢

| 用途 | 依赖 |
| --- | --- |
| 变调、变速与解码 | [Rubber Band](https://breakfastquay.com/rubberband/)（GPL-2.0-or-later）、其依赖 [KissFFT](https://github.com/mborgerding/kissfft)（BSD-3-Clause）、[dr_libs](https://github.com/mackron/dr_libs)（MIT-0 或 Unlicense） |
| 设备端伴奏生成 | [ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT，Android `1.32.0`、macOS / iOS / Windows `1.23.2`）、[HT Demucs](https://github.com/facebookresearch/demucs) 和 [StemSplit ONNX 导出](https://huggingface.co/StemSplitio/htdemucs-onnx)（MIT）、[Mel-Band RoFormer](https://github.com/ZFTurbo/Music-Source-Separation-Training)（MIT） |
| 界面、曲库与互传 | Android：`AppCompat`、`RecyclerView`、`DynamicAnimation`、`Room`、`Material Components`、`ZXing`（Apache-2.0）；Apple 端：SwiftUI、AVFoundation、Network、SQLite3；Windows：[Tauri v2](https://tauri.app/)（Apache-2.0 / MIT）、React / Vite / Lucide（MIT / ISC）、Symphonia（MPL-2.0）、cpal（Apache-2.0）、rusqlite（MIT）、rustls / tokio-rustls / rcgen / mdns-sd（Apache-2.0 / MIT / ISC） |
| 格式兼容 | [ncmc](https://github.com/magic-akari/ncmc)（MIT，实现参考），[MDX-Net](https://github.com/kuielab/mdx-net)（MIT，音源分离相关参考） |
| Android 构建和测试 | [Gradle](https://gradle.org/) `8.10.2`、[Android Gradle Plugin](https://developer.android.com/build/releases/agp-8-7-0-release-notes) `8.7.3`、AndroidX Test、Room Testing 和 JUnit 4 |
| 可选桌面伴奏工具 | Python 3.11+、[uv](https://docs.astral.sh/uv/)、[MelBand-RoFormer-Infer](https://pypi.org/project/melband-roformer-infer/)、PyTorch、NumPy、SciPy、SoundFile、PyYAML、ML Collections、Mutagen、Requests 和 requests-toolbelt。处理 `.ncm` 时还需要 `ncmc` CLI。参见[桌面伴奏指南](tools/accompaniment/README.md)。 |

## 许可证

King of Kge 项目代码采用 [GNU GPL 第 3 版或任何后续版本](LICENSE)（`GPL-3.0-or-later`）。第三方组件和模型沿用各自许可证。已随项目保存的第三方许可文本见 [licenses](android/app/src/main/assets/licenses/)。`.ncm` 格式兼容仅用于读取用户本人合法获得的本地音频文件。
