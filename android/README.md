# Android Low Latency RDP

原生 Android RemoteApp 和完整桌面客户端，使用 FreeRDP 3.33.0 的 aFreeRDP JNI、软件 GDI、触控及键鼠映射。最低 Android 10（API 29），debug APK 只包含 `arm64-v8a`。应用 ID 为 `com.happygame137.androidrdp`。

## 构建与安装

在 x86_64 Linux 上使用 Git、Bash、Python 3、binutils（`readelf`）、GNU make、Perl、pkg-config，以及可访问 GitHub、Google Maven 和 Maven Central 的网络。Gradle 用户缓存、SDK 和 debug 签名密钥位于构建机本地。

| 组件 | 固定版本 |
| --- | --- |
| FreeRDP | [3.33.0](https://github.com/FreeRDP/FreeRDP/releases/tag/3.33.0) · `5a10d7b6b79a2fbc62e8eba77085cd356dc303a6` |
| JDK | Eclipse Temurin 21.0.13+9 |
| Gradle Wrapper / Android Gradle Plugin | 9.6.1 / 9.2.1 |
| SDK Platform / Build Tools | 37.0 revision 2 / 37.0.0 |
| SDK 命令行工具 / Platform Tools | 15859902 / 37.0.1（本次验证版本） |
| NDK / SDK CMake | 29.0.13113456（r29-beta1，上游指定）/ 4.1.2 |
| App | 0.1.6（versionCode 7），target API 35 |

安装 Android SDK Command-line Tools、接受所需 SDK 许可并设置路径，然后从仓库根目录执行。

```bash
export JAVA_HOME=/path/to/jdk-21.0.13+9
export ANDROID_HOME=/path/to/android-sdk
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
sdkmanager --sdk_root="$ANDROID_HOME" --install \
  'platforms;android-37.0' 'build-tools;37.0.0' 'ndk;29.0.13113456' 'cmake;4.1.2' 'platform-tools'
./android/build.sh
adb -s DEVICE_SERIAL install -r android/dist/Android-Low-Latency-RDP-arm64-v8a-debug.apk
adb -s DEVICE_SERIAL shell am start -n com.happygame137.androidrdp/.MainActivity
```

`build.sh` 每次在 `android/.build/` 下新建目录，验证上游提交和 Gradle 分发包 SHA-256，应用本仓库补丁和 App 源码，然后运行 `./gradlew clean :aFreeRDP:assembleDebug`。上游 CMake superbuild 拉取并编译原生依赖。脚本接受额外的 Gradle 参数，例如本机网络所需的 Java 代理参数。APK 输出到 `android/dist/`，并执行 `./android/check-apk.sh` 校验包名、版本、最低 API、签名、ZIP 对齐、ELF 架构及依赖闭包。debug 签名来自构建机，跨机器重建的 APK 使用各自密钥。默认在构建结束时清理临时目录。设置 `ANDROID_KEEP_BUILD=1` 可保留目录，以便排查构建错误或安装测试 APK。

官方基线先独立执行了 3.33.0 原版 `./gradlew :aFreeRDP:assembleDebug`。两次构建均成功，第一次用 `ABI_FILTERS=arm64-v8a` 和 `SPLIT_ENABLED=false`，第二次额外通过上游 `CMAKE_ARGUMENTS` 关闭 FFmpeg，保留 OpenH264。上游的 SQLCipher AAR 仍带入其他 ABI。产品工程在应用层进一步过滤，只交付 ARM64。

## RemoteApp

点「添加 RemoteApp」，填写已发布的应用别名、主机与账号。别名可填写 `||notepad` 或 `notepad`，以实际服务端发布设置为准。保存后点「打开应用」。RemoteApp 需要允许该账号启动已发布应用的服务端。

会话复用 [FreeRDP Android 的 RAIL 窗口路径](https://github.com/FreeRDP/FreeRDP/pull/12887)，显示启动后新增的窗口及对话框。客户端在收到启动成功且实际绘制新顶层窗口后显示「已显示应用窗口」。已有窗口、协议握手或启动返回成功本身都不会触发这个状态。若服务端让应用复用启动前已打开的窗口，客户端可能超时。窗口等比缩放，旋转时在本地适配，连接中的画布分辨率保持固定。

诊断区分服务端未启用 RemoteApp、服务端拒绝别名和等待应用窗口超时。连接页保留「添加桌面连接」，已有桌面连接会继续按桌面模式打开。

从 0.1.5 起，菜单和对话框按服务器通告的窗口顺序叠放。即使焦点留在主窗口，位于它上方的菜单仍然可见。尚未收到堆叠顺序时，客户端按活动窗口调整显示顺序。

## 连接与桌面

- 连接列表支持添加、编辑和删除。端口默认 3389，域可选，用户名可以按 FreeRDP 支持的格式填写。可在编辑页填写要保存的密码，也可在连接时勾选「保存密码」。默认只在本次连接使用。保存的密码使用 Android Keystore 中的 AES-256 密钥和 GCM 加密，绑定该连接的地址、端口与账号。可以在编辑页清除。认证失败后点「重连」可重新输入。
- 新连接默认「自动适配」。根据远程桌面区域的物理像素请求分辨率，长边上限为 2560 像素。旋转、折叠或展开以及窗口大小变化时，若服务器通告了 [RDP Display Control 能力](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-rdpedisp/bdc90b21-4b14-43bc-9c03-b7fecbfc6a1f)，App 会在尺寸稳定后发送新的分辨率请求。软键盘开启时只调整本地显示。服务器分辨率不变时，App 继续等比适配。已有连接保留原来的 1280 × 720 或 1920 × 1080 固定设置，也可手动改成自动适配。
- 完整桌面使用 TCP 和 NLA。OpenSSL 使用 Android 应用可用的 CA 根证书进行标准验证。对需要手动确认的证书显示目标和 SHA-256 指纹。选择「信任并保存」后，由 FreeRDP 按目标保存信任。换证时比较新旧指纹，默认拒绝。要替换，先通过可信渠道核对，再选「重新验证」和「替换并连接」。
- 自动适配会话跟随设备方向，固定分辨率会话使用横屏。桌面等比居中。轻触发送左键点击，单指移动或长按后移动用于拖拽。外接鼠标复用上游按键、移动和滚轮路径。工具栏提供系统键盘和扩展键盘，「更多」提供 Home、End、Esc。系统 IME 提交的文本走 RDP Unicode 输入。外接键盘由 aFreeRDP 映射组合键，Android 系统保留的快捷键受系统处理。
- 「共享文本剪贴板」按连接启用。连接期间支持双向纯文本。点「更多 → 发送手机剪贴板」可主动发送手机上已有的文本。标记为敏感的剪贴板内容和脱敏诊断留在手机。图片和文件可用下方的本地文件夹传输。
- 「共享手机本地文件夹」按连接启用。远程 Windows 可在资源管理器打开 `\\tsclient\Phone`，或者在另存为时选这个位置。它映射到手机上的「RDP 本地文件」专用目录，各启用此选项的连接访问同一个目录。返回连接列表点「手机本地文件」可在系统文件应用打开，使用系统文件应用可复制到 Downloads 等任意获准的位置。App 只将专用目录共享给远端。卸载前可通过系统文件应用复制要保留的文件。
- 可以取消、断开及重连。切到后台会结束当前会话，回到前台可手动重连。网络连接、结束线程等待和 JNI 释放在后台执行。
- 诊断包含已加载的 FreeRDP 版本、阶段、目标与实际分辨率、服务器通告的动态调整能力、首次绘制耗时、服务器确认的 RDPGFX 版本和 flags，以及实际观测到的 AVC420 解码输出及后端。首帧耗时从启动原生会话起计，包含手动确认指纹的时间。「复制脱敏诊断」只输出阶段、版本、分辨率、固定错误码和图形状态。
- 软件 GDI 和 OpenH264 是当前图形路径。诊断中的「未知」表示该会话没有观测到对应信号。实验性的 MediaCodec、AVC444/AVC444v2、4K60 和 UDP 另行验证。

## App 内更新

通过本机配置启用更新入口。将下列内容保存至 `android/.local/update-channel.json`，用自己的 HTTPS 地址替换示例。只配置一个入口时可省略 `fallback`。使用系统信任的 HTTPS 证书时可省略 `ca_file`。自签 CA 的 PEM 文件可放在同一个目录，App 只为这些更新域名信任它。该目录由 Git 忽略。未配置更新通道的构建可直接使用 RDP 功能，连接列表不显示「检查更新」。

```json
{
  "primary": "https://[2001:db8::4]:18445",
  "fallback": "https://updates-lan.example.com:18445",
  "ca_file": "update-ca.pem"
}
```

检查更新时优先访问首选入口。连接不可达或超时时自动尝试备用入口。证书验证失败会提示错误。旧版 0.1.2 至 0.1.4 需要连接到能访问原局域网入口的网络。点「下载并更新」后，App 校验包名、版本、签名和 SHA-256，再打开系统安装器。首次使用时，Android 可能要求先允许本应用安装更新。版本比较使用 Android `versionCode`。

`GET /v1/app/version` 返回当前版本和 APK 路径，更新文件由 `GET /download/rdp-<versionCode>.apk` 提供。新版本的 APK 和元数据由发布脚本原子替换。服务允许同时处理 16 个连接，套接字读写超时为 20 秒。

部署时用 Python 3.11 或更新版本。在用户的 `~/.config/android-rdp-updates/service.env` 中填写以下配置，修改证书和私钥路径为实际的绝对路径。`UPDATE_BIND=::` 监听 IPv4 和 IPv6，可按部署环境收窄绑定地址与防火墙放行范围。

```ini
UPDATE_BIND=::
UPDATE_PORT=18445
UPDATE_DIRECTORY=/absolute/path/to/android-rdp-updates
UPDATE_CERTIFICATE=/absolute/path/to/server.crt
UPDATE_KEY=/absolute/path/to/server.key
```

```bash
install -D -m 644 android/updates/serve.py \
  "$HOME/.local/libexec/android-rdp-updates/serve.py"
install -D -m 644 android/updates/android-rdp-updates.service \
  "$HOME/.config/systemd/user/android-rdp-updates.service"
systemctl --user daemon-reload
systemctl --user enable --now android-rdp-updates.service
```

更新已运行的服务时，复制新文件并执行 `daemon-reload` 后，再运行 `systemctl --user restart android-rdp-updates.service`。

构建新版时递增 `VERSION_CODE`，沿用已发布 APK 的签名。用与服务配置相同的更新目录发布，并从配置的 HTTPS 入口查询版本、完整下载 APK，校验大小和 SHA-256。

```bash
python3 android/updates/prepare.py \
  --apk android/dist/Android-Low-Latency-RDP-arm64-v8a-debug.apk \
  --previous-apk /path/to/previous-rdp.apk \
  --notes-file /path/to/update-notes.txt \
  --directory /absolute/path/to/android-rdp-updates
```

回环 HTTPS 测试中，空通道显示暂无版本，错误 SHA-256 会拒绝安装。恢复正确元数据后，系统安装器将 0.1.1 测试包覆盖更新为 0.1.2。

2026-11-08，0.1.3（versionCode 4）发布到 Kitbox。OnePlus 9R 在家庭 Wi-Fi 上通过 IPv6 HTTPS 获取版本信息并完整下载 27,374,836 字节，SHA-256 为 `b1c04995c83bfd4ffd8140c53e4692f0f2e53efb0abdc37357b2aa86e671600b`。同一设备上的原版 0.1.2 通过局域网 IPv4 入口检查更新、下载并用系统安装器覆盖到 0.1.3，保存的连接和首次安装时间均保留。异地网络到 IPv6 入口的可达性待验证。

0.1.4（versionCode 5）已发布到同一服务。两个 HTTPS 入口的版本信息和完整 APK 均与发布包一致。OnePlus 9R 上的 0.1.3 通过 App 内更新覆盖安装到 0.1.4，连接配置保留。安装后可打开 RemoteApp 首页入口。同一台手机在家庭 Wi-Fi 上通过 IPv6 下载了完整 APK，SHA-256 为 `d98c56f6f7d108b195784a411a09aee8df2cb667a9e3a11b497a6b29f83e1e80`。

2026-11-26，0.1.5（versionCode 6）已发布。OnePlus 9R 上的 0.1.4 在 App 内发现新版并通过系统安装器覆盖升级。升级前后的连接配置文件摘要和首次安装时间一致。0.1.5 在同一 Wi-Fi 上通过 IPv6 查询版本并完整下载 27,391,704 字节，SHA-256 为 `d5ed7fb54ecb75e81ef446e434ea9d4c5c821737810a0f208185bfae106a37f4`。将测试中的首选入口指向拒绝连接的本机端口后，客户端通过局域网入口取得了相同的版本信息。

2026-11-26，0.1.6（versionCode 7）已发布。两个 HTTPS 入口均返回此版本，完整下载的 27,391,711 字节与发布包 SHA-256 一致。OnePlus 9R 通过 ADB 从 0.1.5 覆盖安装，连接配置和首次安装时间一致。窗口叠放及更新入口回退共三项真机回归通过。

## 本地验收记录

可在 ARM64 设备上重跑窗口覆盖、隐藏恢复及点按区域测试。下面的命令还会通过两个真实服务入口查询版本，并完整下载 APK 校验。仅运行窗口测试时，去掉 `-e checkUpdateService true` 即可。

```bash
ANDROID_KEEP_BUILD=1 ./android/build.sh :aFreeRDP:assembleDebugAndroidTest
# 将 STUDIO 指向构建输出首行所示目录下的 FreeRDP/client/Android/Studio
adb -s DEVICE_SERIAL install -r android/dist/Android-Low-Latency-RDP-arm64-v8a-debug.apk
adb -s DEVICE_SERIAL install -r -t "$STUDIO/aFreeRDP/build/outputs/apk/androidTest/debug/aFreeRDP-debug-androidTest.apk"
adb -s DEVICE_SERIAL shell am instrument -w -e checkUpdateService true \
  com.happygame137.androidrdp.test/androidx.test.runner.AndroidJUnitRunner
```

2026-11-08，OnePlus 9R（Android 15 / API 35 / ARM64）。通过 ADB 反向端口连接 Kitbox 回环地址上的隔离 FreeRDP Shadow / Xvfb 桌面。该环境用于验证 RDP 客户端，Windows 互操作另有下方验收步骤。

| 项目 | 结果 |
| --- | --- |
| 从干净目录构建 | Gradle `clean :aFreeRDP:assembleDebug` 成功。APK 约 27 MB，仅 ARM64，debug v2 签名通过，原生依赖闭包与 ZIP 对齐检查通过。 |
| 安装与连接配置 | ADB 真机安装、启动、保存、编辑、重启后加载和删除均通过。1920 × 1080 配置连接时，正确显示测试服务端实际返回的 1280 × 720。 |
| 证书与认证 | 首次拒绝、比对 SHA-256 后持久信任、重启后复用、换证拒绝及显式替换均通过。未知测试账户返回 `ERRCONNECT_LOGON_FAILURE`，UI 显示「认证失败」。 |
| 桌面与指针 | TCP/NLA 登录，真机录像确认完整测试桌面可见。在约 1.108 倍等比缩放下点击命中远端 (999,399)，拖动在 (1098,438) 释放，黑边点击未移动指针。 |
| 输入 | 英文测试串进入远程文本窗口。ADB 模拟键盘的 Ctrl+A 和工具栏 Home、End、Esc 已在远程端收到。SwiftKey 拼音提交「中文」时，服务端记录 U+4E2D、U+6587 的 RDP Unicode 按下及释放。Shadow X11 的 Unicode 回调仅记录事件，Windows 端实际输入显示待验收。 |
| 图形 | 启用 H.264 的 Shadow 服务端确认 RDPGFX `0x00080105`（flags `0x00000012`），客户端观测到 AVC420 像素输出及 OpenH264 后端。使用已有信任的一次连接首次绘制耗时 424 ms。 |
| 生命周期 | 主动断开和重连、横屏 90° 翻到 270°、前后台切换、模拟 TCP 中断及恢复均通过。连续点三次开始连接后，可在服务端握手停滞时取消并重连。 |

上述 RDP 会话测试使用 0.1.0。实体外接键鼠、Windows 记事本完整验收和 Android 10 真机运行待验证。macOS 源码与构建入口可从同一分支使用，macOS 构建需在 macOS 环境复验。

0.1.3 在同一台 OnePlus 9R 覆盖安装，并连接启用了 Display Control、CLIPRDR 和 RDPDR 的隔离测试服务端。

| 项目 | 结果 |
| --- | --- |
| 密码 | 测试连接写入密文。强制停止后启动，直接登录并显示桌面。清除密码后恢复手动输入。 |
| 自动适配 | 服务端收到 1080 × 2074、1800 × 1884、2086 × 1496 的请求，对应手机初始窗口、模拟宽屏窗口及旋转。开关软键盘未发送额外请求。测试端保持 1280 × 720，手机等比显示，诊断分别记录请求和实际尺寸。 |
| 剪贴板 | 手机与测试服务端双向收到了完全匹配的测试文本，覆盖中英文及手机发往服务端的 emoji。 |
| 本地文件 | 服务端通过 `Phone` 写入 25 字节并读回校验。Android 系统文件应用中可见该文件。 |

实际折叠屏切换和 Windows 服务端应用新分辨率的行为待验证。

0.1.4 使用 OnePlus 9R 和隔离的 FreeRDP RAIL 测试服务验证。服务端先发送已有窗口，App 保持等待。测试别名收到成功结果后，真机录像确认新窗口及其上方的对话框可见。窗口内点按经缩放后命中服务端坐标，对话框可打开和关闭，服务端收到字母和回车。断开重连、拒绝未发布的别名、只提供桌面的服务端提示均通过。另用完整桌面连接显示了同一测试服务的桌面。RAIL 测试使用合成窗口。真实 Windows 发布应用、登录后的应用身份及文件对话框交互需要在 Windows 主机上验收。

0.1.5 的真机回归测试直接向 Android 的 RAIL 窗口管理器提供窗口顺序和像素。在菜单位于有焦点的主窗口上方、菜单图像先到的用例中，0.1.4 将重叠区域画成了主窗口。0.1.5 通过了重叠像素、菜单隐藏和恢复、层级反转、点按区域及清理断言。仅收到活动窗口时的置顶行为也通过。此次未连通 Windows 测试主机。

MediaCodec 在 3.33.0 中优先尝试由 `AMediaCodec_createDecoderByType` 打开系统选择的解码器。候选初始化失败时会尝试下一软件后端，已选中后端的运行中解码错误缺少同一帧内的跨后端重试。首版构建使用软件解码，MediaCodec 的实际设备选择、出帧和回退留给独立实验。

## Windows 真机验收步骤

1. 用上面的 ADB 命令安装并启动。添加一个已授权且已启用 RDP/NLA 的 Windows 局域网目标。保存后重启 App，确认地址、用户、域及分辨率仍在。编辑分辨率并验证保存。
2. 点「连接」，在 App 内输入密码。遇到证书提示时，先测试拒绝能回到「证书已拒绝」，再连接并比对指纹后保存。等待「已显示桌面」，打开记事本。诊断应显示实际分辨率与首次绘制耗时。
3. 在留有黑边的屏幕上点击远程窗口靠近四角的可见控件，点黑边确认远端未收到点击。长按并拖动记事本窗口。用软键盘输入中英文，在外接键鼠上试 Ctrl+A、Ctrl+C、Shift+方向键、左右键和滚轮。试 Home、End、Esc，并核对远程窗口表现。
4. 主动断开并重连，确认同一指纹无需再次确认。用错误密码测试「认证失败」。连接过程中快速点多次开始与取消，清理后再连。横屏翻转和开关软键盘时再次测试点击位置。切到后台再回前台，手动重连。
5. 会话中从 Android 端暂时失去到测试主机的网络，观察断开状态并在恢复网络后重连。通过隔离转发让同一测试地址和端口先后指向两台证书不同的专用服务端，确认拒绝后旧信任保持，再显式验证替换。复制脱敏诊断，核对其中没有地址、用户名、域、密码或证书指纹。
6. 勾选「保存密码」连接，断开后退出 App，再启动并确认可直接连接。在编辑页清除密码后再次连接，确认要求输入。选择「自动适配」，在会话中折叠、展开及旋转设备，比较诊断里的目标与实际分辨率，并确认软键盘开关不会改变目标分辨率。
7. 启用「共享文本剪贴板」，在 Windows 复制一段中英文到手机，再通过「发送手机剪贴板」将手机文本送到 Windows 并粘贴。启用「共享手机本地文件夹」，在 Windows 将测试文件保存到 `\\tsclient\Phone`，用手机的系统文件应用打开并复制到另一个手机本地位置。从手机复制另一文件到「RDP 本地文件」，在 Windows 验证可读取。
8. 添加 Windows 管理员已发布的 RemoteApp 别名。连接后确认指定应用确实可见，输入文字，打开并关闭文件对话框，切换窗口焦点，验证缩放下的触控位置，再断开重连。使用已存在其他窗口的远程会话，确认启动前已有窗口不会触发成功提示。用一个未发布别名验证失败提示。

## 源码和许可

上游源码从指定 FreeRDP 提交获取，`patches/desktop.patch` 包含本项目对上游文件的改动。补丁涉及的 aFreeRDP 文件保留原 MPL-2.0 文件头，FreeRDP 和 WinPR 保留上游许可和署名。源代码获取方式、补丁与独立 Android 源码合在一起可重建本 APK。

原生构建使用 OpenSSL 4.0.1（Apache-2.0）、OpenH264 2.6.0（`652bdb7719f30b52b08e506645a7322ff1b2cc6f`，BSD-2-Clause，源码编译）和 uriparser 1.0.2（BSD-3-Clause）。上游 Java 模块仍包含 AndroidX 依赖和 SQLCipher Android 4.17.0 AAR。本地源码与 APK 资产中提供相关许可文本。分发 APK 时，随同提供本目录、对应的 FreeRDP 源码获取地址及许可证。OpenH264 的源码构建有其代码许可证，Cisco 提供的二进制分发条款另见 [OpenH264 项目](https://github.com/cisco/openh264/tree/v2.6.0)。
