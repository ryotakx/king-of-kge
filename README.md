![K歌之王图标](assets/readme/app-icon.png)

# K歌之王 · King of Kge

把想练的一句唱熟。为 Android 和 macOS 做的离线练唱播放器。

[开始使用](#开始使用) · [功能](#功能) · [依赖与致谢](#依赖与致谢) · [GPL-3.0-or-later](LICENSE)

<p align="center">
  <img src="assets/readme/macos-practice.png" width="780" alt="macOS 左侧曲库与右侧练唱工作区，显示同步歌词、AB 区间及变调变速控制" />
</p>

<p align="center"><sub>macOS 练唱工作区。画面使用合成音频和演示歌词。</sub></p>

## 功能

- **一句一句练**。导入本地音频和同名 LRC，点歌词跳转，选一句或手动设定 A、B 点循环。可设置提前播放、轮次间隔和循环次数。
- **找到适合自己的调和速度**。升降调和变速可以独立调节。改变速度时，歌词与循环仍使用原曲的时间轴。
- **从原唱过渡到伴奏**。在设备上生成伴奏，或导入同名的 `.instrumental.flac`。在原唱、半开麦和纯伴奏之间切换，也可以调节原声比例。
- **在手机和电脑之间接着练**。同一 Wi-Fi 下扫码配对，手动传送曲目、歌词和伴奏。应用在本机保存每首歌的播放位置和练习设置。

<p align="center">
  <img src="assets/readme/android-library.png" width="250" alt="Android 曲库，支持搜索、排序和伴奏筛选" />
  <img src="assets/readme/android-practice.png" width="250" alt="Android 练唱页，显示同步歌词、AB 区间及变调变速控制" />
</p>

<p align="center"><sub>Android 曲库与练唱页，使用同一组合成素材。</sub></p>

## 开始使用

可直接从 [GitHub Releases](https://github.com/ryotakx/king-of-kge/releases) 下载预编译安装包（macOS `.dmg` 与 Android `.apk`）。如从源码构建，以下命令在下载或克隆后的项目根目录运行；首次构建需要联网下载工具和模型，安装后播放和伴奏生成在设备上离线完成。

### macOS

需要 Apple 芯片、macOS 14 或更新版本，以及已初始化的 [Xcode](https://developer.apple.com/xcode/)（已验证 Xcode 27.2）。

```sh
./deploy.sh macos --open
```

应用会构建到 `macos/.build/Build/Products/Debug/K歌之王.app`。省略 `--open` 可只构建。若装了多套 Xcode，可通过 `DEVELOPER_DIR` 指定所用版本。

### Android

需要 Android 8.1（API 27）或更新版本的 `arm64-v8a` / `x86_64` 设备或模拟器。构建端需要 Bash、Git、`curl`、JDK 17 或 21，以及 [Android SDK Command-line Tools](https://developer.android.com/tools/sdkmanager)。使用自定义 SDK 路径时设置 `ANDROID_HOME`。通过 USB 安装前，在设备上打开 USB 调试并确认授权。

```sh
./deploy.sh android --install
```

脚本会补齐 SDK 35、Build Tools 34.0.0、NDK `29.0.14206865`、CMake `3.22.1` 和 Platform Tools 中缺少的组件。首次安装可能需要确认 SDK 许可。省略 `--install` 可只生成 `android/app/build/outputs/apk/debug/app-debug.apk`。连接多台设备时，用 `ANDROID_SERIAL` 指定安装目标。

### 练第一首歌

把音频和同名 `.lrc` 放在同一目录后导入。先播放确认歌词对齐，再点歌词定位，或者选一段循环。手机和 Mac 互传时，在 Mac 打开「设备互传」，用 Android 应用内的扫一扫扫描二维码。

### 从源码调试

```sh
./deploy.sh prepare
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug
```

直接运行 `./gradlew` 时需确保当前 `JAVA_HOME` 指向 JDK 17 或 21（`./deploy.sh android` 会自动检测）。`prepare` 会准备双端共用的 C++ 依赖和模型。Mac 开发者可先运行一次 `./deploy.sh macos` 准备 ONNX Runtime，再打开 `macos/Kareoke.xcodeproj` 的 `Kareoke` scheme。

脚本从固定的 [HT Demucs ONNX 上游版本](https://huggingface.co/StemSplitio/htdemucs-onnx/tree/d54ed9eb60e258ea82131c6ee14578628816456a) 下载约 158 MiB 的模型，校验 SHA-256 后放到 `android/app/src/main/assets/models/htdemucs.onnx`，由双端构建共用。也可以用 `KAREOKE_HTDEMUCS_FILE` 指定已有的本地副本，校验规则相同。

## 依赖与致谢

| 用途 | 依赖 |
| --- | --- |
| 变调、变速与解码 | [Rubber Band](https://breakfastquay.com/rubberband/)（GPL-2.0-or-later）、其依赖 [KissFFT](https://github.com/mborgerding/kissfft)（BSD-3-Clause）、[dr_libs](https://github.com/mackron/dr_libs)（MIT-0 或 Unlicense） |
| 设备端伴奏生成 | [ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT，Android `1.32.0`、macOS `1.23.2`）、[HT Demucs](https://github.com/facebookresearch/demucs) 和 [StemSplit ONNX 导出](https://huggingface.co/StemSplitio/htdemucs-onnx)（MIT） |
| Android 界面与曲库 | [AndroidX AppCompat、RecyclerView、DynamicAnimation、Room](https://developer.android.com/jetpack/androidx/releases)、[Material Components](https://github.com/material-components/material-components-android) 和 [ZXing](https://github.com/zxing/zxing)（Apache-2.0） |
| 格式兼容 | [ncmc](https://github.com/magic-akari/ncmc)（MIT，实现参考），[MDX-Net](https://github.com/kuielab/mdx-net)（MIT，音源分离相关参考） |
| Android 构建和测试 | [Gradle](https://gradle.org/) `8.10.2`、[Android Gradle Plugin](https://developer.android.com/build/releases/agp-8-7-0-release-notes) `8.7.3`、AndroidX Test、Room Testing 和 JUnit 4 |
| 可选桌面伴奏工具 | Python 3.11+、[uv](https://docs.astral.sh/uv/)、[MelBand-RoFormer-Infer](https://pypi.org/project/melband-roformer-infer/)、PyTorch、NumPy、SciPy、SoundFile、PyYAML、ML Collections、Mutagen、Requests 和 requests-toolbelt。处理 `.ncm` 时还需要 `ncmc` CLI。参见[桌面伴奏指南](tools/accompaniment/README.md)。 |

## 许可证

King of Kge 项目代码采用 [GNU GPL 第 3 版或任何后续版本](LICENSE)（`GPL-3.0-or-later`）。第三方组件和模型沿用各自许可证。已随项目保存的第三方许可文本见 [licenses](android/app/src/main/assets/licenses/)。`.ncm` 格式兼容仅用于读取用户本人合法获得的本地音频文件。
