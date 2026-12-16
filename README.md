# RemoteDock 远程工作台

RemoteDock 让 Android 手机或平板成为 Windows 电脑的远程桌面和 USB 扩展坞。两端各安装一个工作台，就可以在移动端操作 Windows 桌面，把插在移动端的 USB 设备交给电脑使用，也可以双向传文件。三项功能共用一套连接配置，退出串流后仍可继续传文件和使用 USB 设备。

## 安装

| 设备 | 本地安装包 | 安装说明 |
| --- | --- | --- |
| Windows x64 电脑 | `artifacts/RemoteDock-Setup-0.2.4-x64.exe` | 运行一体化安装程序并确认管理员提示。安装程序检查并补齐 Sunshine、WireGuard 和 USB/IP 虚拟控制器驱动。缺少 WebView2 时需要联网。 |
| Android 手机或平板 | `artifacts/RemoteDock-Android-dev.apk`（0.1.45-dev） | 支持 Android 9 及以上，包含 arm64-v8a 和 x86_64 架构。APK 内置 Moonlight 和 WireGuard。华为 DMG-W00 的实测环境是卓易通，APK 安装在该容器内。 |
| 第二台 Android 手机或平板（可选） | `artifacts/DockKeys-Android-dev.apk`（0.1.1-dev） | 提供 98 键键盘和触控板。两台移动设备需支持经典蓝牙 RFCOMM。 |

已发布的安装包见 [GitHub Releases](https://github.com/daewaf/RemoteDock/releases/latest)。上表列出源码构建的版本，可能比已发布的版本更新。

`main` 分支包含 RemoteDock 工作台、蓝牙接收端和[共用输入协议](android-usb/input/)。需要独立键盘和触控板应用时，请切换到 [`dockkeys` 分支](https://github.com/daewaf/RemoteDock/tree/dockkeys)，在该分支运行下方的 Android 构建脚本即可同时生成两个 APK。

## 首次连接

**在同一可信局域网使用，选「局域网直连」。跨网络访问，选「WireGuard 隧道」。** 两端工作台的「设置 → 服务器与连接」使用同一对地址，请按界面上的设备名称填写。

| 连接方式 | 操作 |
| --- | --- |
| 局域网直连 | 两端选择「局域网直连」，分别填写电脑和移动端当前的局域网 IPv4，然后在两端点连接。例如，电脑是 `192.168.1.10`，平板是 `192.168.1.20`，两端都把前者填在「电脑 IPv4」。Windows 首次连接可能提示确认防火墙规则。 |
| 工作台内置 WireGuard | 在两端的「设置 → WireGuard 隧道」分别新建或导入**属于本设备**的配置，也可粘贴配置文本。服务器须已登记两端的公钥和隧道地址，并允许它们互访。保存并启用后，核对两端的隧道 IPv4，点连接。移动端首次启用时需要确认系统 VPN 授权。 |
| 使用已有隧道 | 先启动可用的 WireGuard 隧道，再在工作台里选择该连接方式并填两端的隧道 IPv4。移动端使用外部隧道时，关闭「使用工作台内的 WireGuard」。 |

工作台可保存多套命名隧道，每套支持多个 Peer。保存备用配置后，可在需要时点「启用」切换。切换前先等文件传输或 USB 写入结束，再断开当前会话。

### 配对 Windows 桌面

1. 在电脑工作台确认 Sunshine 正在运行，并已发布名为 `Desktop` 或「桌面」的应用。
2. 在手机或平板点「进入桌面」。首次配对时，手机会显示 PIN。
3. 在电脑的「设置 → 远程桌面参数」打开 Sunshine 配对页，输入手机显示的 PIN。首次使用 Sunshine 管理页时，先设置本机管理账号。
4. 配对完成后，再点「进入桌面」即可直达 Windows。以后打开两端工作台会按已保存的配置自动连接。需要电脑登录后自动恢复工作台时，勾选「登录 Windows 后恢复本次连接」。

新移动设备的串流默认值为 **1920 × 1080、30 FPS、目标码率 7.5 Mbps**，使用自动编码选择、优先最低延迟、立体声和直接触控。可在「设置 → 远程桌面参数」单独修改，升级会保留已有选择。

## 用 DockKeys 控制串流桌面

例如用平板看远程画面，用手机当键盘和触控板。两台设备需要在蓝牙范围内，电脑可以在远端。手机无需填写服务器或电脑 IP。

1. 在手机安装 DockKeys，在平板安装或更新 RemoteDock。在两台设备的系统蓝牙设置中完成配对。
2. 平板打开「设置 → 远程桌面参数 → DockKeys 加密转发」，授权附近设备，选择允许的手机，然后进入 Windows 桌面。默认关闭接收，仅在串流画面处于前台并获得输入焦点时启用。
3. 手机打开 DockKeys，点「连接设备」，选择平板。看到「已加密连接」后即可操作远程电脑。保持 DockKeys 在前台。断开或退出串流后，输入不会转向平板系统。
4. 可在双区、键盘和触控板之间切换。轻触 Ctrl 再按 C 可以复制。单指移动，轻触左击，长按拖动，双指轻触右击，双指滑动滚屏。

DockKeys 仅与 RemoteDock 应用通信，不注册系统蓝牙键鼠。RemoteDock 在应用内解密并将输入转给当前 Moonlight 会话，Windows 端继续使用 Sunshine。首次连接依赖系统蓝牙配对和双方的设备选择，握手成功后各自保存对方的应用公钥指纹。连接期间不会把输入内容写入日志。

如果手机一直显示「等待串流」，请先在平板的「串流设置 → DockKeys 加密转发」中手动选择手机，再从工作台点击「进入桌面」。平板不会自动弹出控制授权框。停留在桌面预览页或使用独立的 Moonlight 应用时，工作台不会接收输入。

从旧版升级需要同时更新两台移动设备，并在两边重新选择一次。旧版协议无法接入。若重装应用导致身份变化，先核对设备，再在平板选择「关闭转发并忘记当前控制端」，在手机连接页选择「忘记设备」，然后重新授权。

## 使用扩展坞和文件传输

**USB 设备。** 把扩展坞接到手机或平板，插入外设并允许系统 USB 授权。在「扩展坞 → 设备用途」为每台设备选择「仅平板使用」或「共享给电脑」。电脑勾选「自动接入扩展坞」后，可在 Windows 设备管理器查看导入设备的硬件 ID 或 COM 端口。USB/IP 转发整台设备，Windows 上的应用继续使用对应的设备驱动。切换 U 盘归属前，请先完成写入并安全弹出。

设备能否共享，取决于移动系统是否允许应用访问原始 USB 接口。例如，华为 DMG-W00 的卓易通能收到 SINO WEALTH 2.4 GHz 接收器的键鼠输入，但未向工作台开放整台接收器，界面会显示「系统未开放 USB 直通」。扩展坞页的线路最多显示三台设备的活动，完整清单仍可查看其他设备。

**文件传输。** 两端均可在「文件 → 发送文件」多选图片、压缩包等文件。Windows 也可从资源管理器拖到悬浮圆章；移动端支持系统分享、文件选择器，以及工作台内的「拖放文件」。DMG-W00 上从鸿蒙原生「文件管理」或「图库」直接拖入圆章尚未打通。

- Windows 接收目录可在设置中选择。Android 10 及以上默认保存在「下载 / RemoteDock」，Android 9 使用应用专属下载目录。卓易通内的下载目录可能与鸿蒙宿主分开。
- 保持工作台会话时，临时断网后会从接收端已确认的位置续传，完整文件通过 SHA-256 校验后才发布到收件目录。退出应用或主动取消传输后，需要重新发起。

## 连接排查

| 现象 | 优先检查 |
| --- | --- |
| 两端已连 Wi-Fi，工作台仍显示待连接 | 核对两端当前 IPv4 和所选模式。DHCP 地址变化时同步更新对端地址，并确认 Wi-Fi 允许设备互访。 |
| 串流能用，文件或扩展坞连不上 | 文件接收需要双向可达的 TCP 53317；USB/IP 由电脑连接移动端 TCP 3240。检查 Windows 防火墙、工作台允许的对端 IP，以及 WireGuard 中转的转发规则。把这些端口的访问范围限定在配对设备间。 |
| 工作台能连通，点「进入桌面」仍失败 | 检查 Sunshine 主机、已发布的桌面和首次 PIN 配对。通过中转串流时，还需允许 Sunshine 的媒体 UDP 流量。 |
| 扩展坞列表为空 | 先确认移动系统进入 USB 主机模式，能通过 OTG 识别下游设备，再检查工作台的 USB 授权。USB 相机可能还需要相机权限。 |

## 远程烧录 STM32

1. 连接两端工作台的 WireGuard 会话，将 ST-LINK/V2 接入移动端，用 SWD 连接目标板。在移动端「扩展坞」选「共享给电脑」，等待 Windows 识别烧录器。
2. 从电脑「扩展坞 → 远程烧录」选择 HEX 或 BIN，或在已配置的 Keil 目标中点 **Flash → Download（F8）**。工作台核对固件 SHA-256 和应用向量表后，临时释放对应的 USB/IP 设备，由手机本地烧录。HEX 支持稀疏记录，BIN 从 `0x08000000` 写入。若有多只可用烧录器，可在手机上指定其中一只为「远程烧录」，该显式模式持续独占。
3. 手机回读校验受影响的全部扇区，校验成功后复位运行。临时借用的设备在成功或失败后都会释放给 USB/IP。对于此前已被电脑接入的烧录器，工作台等电脑重新接入才报告完整成功。若回接超时，工具单独提示，避免因重复下载而再次擦写。

**让新 Keil 目标使用 F8 快速烧录。** 在该目标的 `Options for Target → Output` 勾选 `Create HEX File`，重新构建。在 `Utilities` 选择 `Use External Tool for Flash Programming`，Command 浏览选择已安装工作台的 `RemoteDock.Desktop.exe`，Arguments 填 `--flash "#H"`，取消 `Run Independent`。若希望仅手动 Download 时触发，请关闭进入调试前自动下载的选项。Keil 会把当前目标的 HEX 完整路径传给已连接的工作台，并等待退出码。要恢复普通 USB/IP 下载，在该目标的 Utilities 中选回原 Flash 驱动。[Keil Utilities 文档](https://www.keil.com/support/man/docs/uv4cl/uv4cl_dg_flashutil.htm)

当前支持标准 ST-LINK/V2（`0483:3748`）和从主 Flash 起点启动的 STM32F405/407 系列应用，按芯片实际容量检查地址。真机验收使用 STM32F407。

## 已验证的场景

| 环境 | 实测结果 |
| --- | --- |
| Windows 11 沙盒 | 在已有 WebView2 的干净系统上运行一个 EXE，完成工作台、Sunshine、WireGuard 和 USB/IP 驱动安装。隔离测试隧道在沙盒重启后恢复，文件接收和模拟串口回读通过。 |
| 华为 DMG-W00（卓易通）与 Windows | CH340 被识别为 COM8 并成功打开，U 盘被枚举为在线磁盘。约 128 MiB 的 ZIP 在电脑发平板、平板发电脑两个方向分别中断网络后续传，原件与回传文件的 SHA-256 一致。 |
| 一加 Ace 5 至尊版与 Windows | 使用局域网直连，首次 PIN 配对后进入桌面。手机以 HEVC 解码 1920 × 1080 画面；电脑显示移动标尺时，连续 19 个采样均为 30 FPS，解码器报告丢弃帧数为 0。 |

在手机显式选择「远程烧录」的一次跨网 STM32F407 实测中，同一份 43,052 字节固件在手机本地实际擦写 3 个扇区，回读校验成功。手机耗时 2.911 秒，从 Windows 上传到收到结果共 3.5 秒。此前从 Keil 经 USB/IP 烧录该工程约 89 秒。

表中列出可公开的实测结果。原始设备截图、网络配置和调试日志仅保存在测试设备上。

## 从源码构建

以下命令在 Windows PowerShell 中从仓库根目录运行。首次构建需要联网获取依赖。

**Windows 安装包**需要 .NET 8 SDK、WiX 4，以及对应版本的 `WixToolset.Bal.wixext` 和 `WixToolset.Util.wixext` 扩展。

```powershell
.\installer\Build-Windows.ps1
```

**Android APK** 需要 JDK 17、Android SDK 37.1、NDK 29.0.14033849、CMake 3.22.1 和 Build Tools 36.0.0。将示例路径替换为本机安装位置。脚本使用临时目录构建，请确保临时目录的路径仅含 ASCII 字符。

```powershell
New-Item -ItemType Directory -Force artifacts | Out-Null
.\installer\Build-Android.ps1 -Sdk 'D:\Android\android-sdk' -JavaHome 'C:\Program Files\Java\jdk-17'
```

### 源码目录

| 目录 | 内容 |
| --- | --- |
| [desktop/](desktop/) | Windows 工作台、设备状态、桌面预览和悬浮圆章 |
| [windows/](windows/) | Windows 文件传输、断点续传和 USB/IP 命令行工具 |
| [android-usb/](android-usb/) | Android 工作台、USB 导出、内置 Moonlight 和 WireGuard 集成、DockKeys 接收端和共用输入协议 |
| [android-usb/dockkeys/](https://github.com/daewaf/RemoteDock/tree/dockkeys/android-usb/dockkeys) | 独立的 DockKeys 控制端，源码位于 `dockkeys` 分支 |
| [installer/](installer/) | Windows 一体化打包与 Android 构建脚本 |
| [tests/](tests/) | 文件传输、USB 接入、首次安装与会话恢复测试 |

USB 导出基于 Android-Usbipdcpp，串流客户端基于 Moonlight Android，Windows 使用 Sunshine 和 usbip-win2。上游许可随对应源码保留。
