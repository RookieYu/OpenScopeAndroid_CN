# 示波万用表 · OpenScopeCN

面向 ZOYI ZT703S / ZT706S 等 OpenOSC 固件的**全中文安卓上位机**。参考 Flavio Morsoletto（[@fletto2](https://github.com/fletto2)）的 `zoyi_gui` 桌面端的通信实现与界面布局，重新设计了一套简洁的 Kotlin + Jetpack Compose 应用，术语采用电子测量领域的规范中文表达。

协议实现以 [fletto2/zoyi_gui](https://github.com/fletto2/zoyi_gui) 为唯一蓝本（逐字段状态轮询、`SYST:MODE` 模式切换、`SYST:DMM:RES?` 万用表读数、`WAV:FRAM?` 成帧等）。[OpenOSC-Android](https://github.com/smokkelaar/OpenOSC-Android) 是本项目最初的中文改写起点，其作者为 **Sebastiaan Laro-Tol（GitHub: [@smokkelaar](https://github.com/smokkelaar)）**；由于该项目自身的协议实现存在偏差，本次重写已转而严格按 `zoyi_gui` 对齐。原作者的贡献仍在此致谢（详见文末「致谢」）。

---

> 📖 完整技术文档见 [帮助文档](docs/帮助文档.md)：功能实现方法、关键函数、SCPI 关键字速查。

## 功能

| 页面 | 内容 |
| --- | --- |
| 连接 | 演示模式（无需硬件）、USB-C OTG（免驱动）、Wi-Fi（TCP 5025） |
| 示波器 | 实时双通道波形、时基/垂直档位 1-2-5 步进、触发源/边沿/电平/模式、板载测量值（频率/峰峰值/有效值/周期/占空比）、余辉、双击自动设置 |
| 万用表 | zoyi_gui 同款 13 档（直流/交流电压、毫伏、电阻、通断、二极管、电容、直流/交流电流、毫安、温度）；自动/手动量程、仪表 HOLD/REL、副读数、统计、趋势图 |
| 信号源 | 正弦/方波/三角/半正弦/脉冲/斜坡波形、频率、DAC 电平预设（DED/LOW/HIGH/CUST）与高低电平码、占空比、方波驱动、输出开关 |
| 工具 | 仪表信息、仪表屏幕控制（连接后自动熄灭 / 手动点亮熄灭 / 断开恢复）、SCPI 控制台（查询/发送）、通信日志 |

即使没有硬件，也可选择**演示模式**完整体验所有界面和交互——内置模拟器讲相同的 SCPI 协议子集，自动生成波形和读数。

---

## 编译与安装

### 方式一：GitHub Actions 自动编译（推荐，无需本机环境）

1. 在 GitHub 上新建一个仓库（例如 `OpenScopeCN`），把本目录所有文件上传（含隐藏的 `.github/workflows/build.yml`）。
2. 进入仓库的 **Actions** 页面，确认 "构建 APK" 工作流已触发；首次推送会自动开始构建。
3. 构建完成后，在仓库 **Releases** 页面下载 `dev-build` 中的 APK；或在 Actions 运行记录底部的 Artifacts 下载 `OpenScopeCN-APK`。
4. 把 APK 传到手机安装。系统提示"未知来源"时，允许浏览器或文件管理器安装即可。

> 工作流使用 `ubuntu-latest`，自动配置 JDK 17 与 Gradle 8.14.3，仅编译纯 Kotlin/Compose 代码（不含 NDK），构建稳定。

### 方式二：本地 Android Studio

1. 用 Android Studio（Ladybug 或更高版本）打开本目录。
2. 等待 Gradle 同步完成（需联网下载依赖）。
3. 菜单 **Build → Build Bundle(s)/APK(s) → Build APK(s)**。
4. 产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

### 方式三：命令行

需要本机安装 JDK 17 和 Android SDK（compileSdk 35），并配置 `ANDROID_HOME`：

```bash
./gradlew :app:assembleDebug
```

---

## 连接说明

### USB-C

- 用 OTG 转接线把手机的 USB-C 口接到万用表的 USB 口。
- 首次连接时系统会弹出"允许访问 USB 设备"授权对话框，请勾选"始终允许"并确定。
- 在 App 首页点击"USB-C 连接"。App 通过 Android USB Host API 直接打开设备的 CDC 虚拟串口（VID `0483` / PID `572A`），无需额外驱动。
- 如果列表为空，请检查 OTG 线是否支持数据传输、设备是否已开机、以及授权是否被撤销（系统设置 → 已连接的 USB 设备）。

### Wi-Fi

- 把无线模块设置为 SCPI 服务器模式（默认端口 `5025`），手机与模块处于同一网络。
- 在首页输入模块 IP（默认 `192.168.4.1`）和端口，点击"连接"。
- 若模块以 AP 热点模式工作，请先在手机 Wi-Fi 设置中连接该热点。

### 演示模式

- 首页点"演示模式"即可，无需任何硬件。可用于熟悉界面、验证安装是否正常。

---

## 通信协议

完全照 `zoyi_gui` 的 SCPI 子集实现（不再使用 OpenOSC-Android 的 `ACQ:SETT?` / `ACQ:STAT?` / `DMM:FUNC?` / `DMM:MEAS?`）：

- **模式切换**：底部页面对应仪表模式。USB 下发送 `SYST:MODE SCOP|DMM|GEN` 后关闭链路并等待 USB 重新枚举；无线或 `SYST:PAR ON` 并行会话下只切换屏幕。并行会话中万用表档位命令加 `DMM:` 前缀，其余保持裸命令（否则固件返回 `-113`）。
- **示波器状态**：连接后逐字段读取 21 条查询（`TIM:SCAL?`、`TRIG:EDGE:*`、`CHAN*:*` 等），运行中每帧间隙轮询一条；运行状态取 `TRIG:STAT?`（TD / WAIT / RUN / AUTO / STOP）。
- **波形获取**：`WAV:SNAP` + `WAV:FRAM?` 的 IEEE 488.2 定长块（`#9<9位长度><数据>`），负载为 `帧号,通道数` + 每通道 `CHANn,<preamble>` + 码值；STOP 时用 `WAV:SEQ?` + 逐通道 `WAV:DATA?` 取整段记录。
- **电压换算**：`V = (码值 − yorg − yref) × yinc`，每格 `80/3` 码值。
- **万用表**：读 `SYST:DMM:RES?`（功能序号、主读数、状态、副读数、量程、自动/保持/相对、序号）、`SYST:DMM:STAT?`、`SYST:DMM:RANG:LIST?`；设置用 `CONF:*` / `AUTO` / `RANG` / `FUNC2` / `SYST:DMM:*`。
- **信号源**：`SOUR:FUNC?/FREQ?/PULS:DCYC?/LEV:PROF?/LEV:LOW?/LEV:HIGH?/SQU:DRIV?/LEV:PATH?` 与 `OUTP?/OUTP:STAR?`，波形取值 `SIN/SQU/TRI/HALF/POS/RAMP`。
- **仪表屏幕（连接自动熄屏）**：App 只发一条 `SYST:DISP:HOST ON`，背光的保存与断开恢复**全部由固件负责**。配套的[中文定制固件](https://github.com/RookieYu/OpenOSC-Firmware-CN)在连接时读取当前亮度并保存到运行内存（不写设置、不写 flash）、熄灭屏幕；数据线断开后固件自动恢复。**物理拔线也能恢复，断电重启绝不黑屏**——这是把逻辑放在固件的根本原因。工具页可手动点亮/熄灭或关闭自动熄屏。`SYST:DISP:HOST?` 可查询状态。旧版 `SYST:SET "display.brightness",0` 方案会改持久设置、导致拔线后永久黑屏，已废弃。
- **超时重同步**：链路异常后用 `*ESE` 标记法重新对齐数据流。

---

## 项目结构

```
OpenScopeCN/
├── .github/workflows/build.yml      # GitHub Actions 自动编译
├── app/
│   ├── build.gradle.kts             # 单模块，Kotlin + Compose，无 NDK
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/cn/openscope/meter/
│       │   ├── MainActivity.kt
│       │   ├── AppViewModel.kt      # 连接状态与页面协调
│       │   ├── core/                # 通信内核
│       │   │   ├── Transport.kt     # 传输接口
│       │   │   ├── ReplyReader.kt   # 文本/二进制块解析
│       │   │   ├── ScpiSession.kt   # SCPI 会话、超时重同步
│       │   │   ├── Protocol.kt      # 数据模型与解析器
│       │   │   ├── Instruments.kt   # 示波器/万用表/信号源控制
│       │   │   ├── UsbTransport.kt  # USB CDC
│       │   │   ├── TcpTransport.kt  # Wi-Fi socket
│       │   │   └── DemoTransport.kt # 本地模拟器
│       │   └── ui/                  # 全中文 Compose 界面
│       └── res/                     # 中文字符串与主题
└── gradle/                          # Gradle 8.14.3 wrapper
```

---

## 术语对照（部分）

| 英文 | 本项目中文 |
| --- | --- |
| Timebase / Time scale | 时基 / 秒每格 |
| Vertical scale | 垂直档位 / 伏每格 |
| Offset | 垂直偏移 |
| Coupling (AC/DC) | 耦合（交流/直流） |
| Probe attenuation | 探头衰减 |
| Trigger source / slope / level | 触发源 / 边沿 / 电平 |
| Edge / Pulse / Runt / Slope trigger | 边沿 / 脉宽 / 毛刺 / 斜率触发 |
| Peak-to-peak / RMS | 峰峰值 / 有效值 |
| Persistence | 余辉 |
| Auto setup | 自动设置 |
| Autorange / Relative / Hold | 自动量程 / 相对值 / 保持 |
| Continuity / Diode test | 通断 / 二极管测试 |
| Duty cycle | 占空比 |
| Level preset | 电平预设 |

---

## 已知限制

- 只支持 2 个模拟通道（CH1 / CH2），不含数学运算通道和协议解码。
- USB 下切换示波器/万用表/信号源会让仪表重启 USB 链路，App 会自动等待重新枚举；期间可能需要再次授权 USB 访问。若长时间停住，请重新插拔后用首页的 USB 连接按钮重连。
- 深度存储读取在 STOP 状态下触发，用于查看完整记录；超大存储深度下耗时较长。
- `SYST:PAR ON` 并行会话仅新版固件支持；开启后模式切换不再断链，但关闭后需要重新连接。
- `minSdk 26`（Android 8.0）。

---

## 致谢

本项目站在以下开源工作的肩膀上，谨向各位作者致以诚挚谢意：

- **[Sebastiaan Laro-Tol（GitHub: [@smokkelaar](https://github.com/smokkelaar)）](https://github.com/smokkelaar)** —— 原安卓上位机 [OpenOSC-Android](https://github.com/smokkelaar/OpenOSC-Android) 的作者（资深嵌入式测试工程师）。本项目的 SCPI 会话机制、波形/万用表/信号源控制逻辑、传输层设计以及演示仪器思路均源自他的实现。
- **[Flavio Morsoletto（GitHub: [@fletto2](https://github.com/fletto2)）](https://github.com/fletto2)** —— 桌面端 [zoyi_gui](https://github.com/fletto2/zoyi_gui)（MIT 许可）的作者。本项目的通信协议细节（如 `WAV:FRAM?` 双通道成帧、`WAV:MEAS?` 板载测量、峰值抽取等）和界面布局参考了该项目。
- **[@bve](https://github.com/bve)** —— [OpenOSC 固件](https://github.com/bve/OpenOSC) 的作者。正是固件提供的 SCPI 桌面扩展，使手机成为示波万用表的屏幕与控制器成为可能。

原本项目与参考项目均为开源社区贡献，本项目在其基础上做中文本地化与精简重构，希望能让更多中文用户方便地使用这些出色的工具。

---

## 许可

本项目为 OpenOSC-Android 的中文重写版本，协议实现参考 `zoyi_gui` 桌面端（MIT）。相关版权归原作者所有，本项目仅供学习与个人使用。
