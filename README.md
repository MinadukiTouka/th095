# 東方文花帖 ～ Shoot the Bullet — Android ネイティブ移植 / Android Port (TH095)

**这是 MinadukiTouka 制作的《東方文花帖 ～ Shoot the Bullet》（东方 Project 第 9.5 作，TH095，Touhou 9.5）的 Android 原生移植。**
**This is an unofficial Android native port of Touhou 9.5: Shoot the Bullet (東方文花帖 ～ Shoot the Bullet).**
**本プロジェクトは MinadukiTouka による『東方文花帖 ～ Shoot the Bullet』（東方 Project 第9.5作・TH095）の Android ネイティブ移植です。**

| 项目 / Item | 内容 |
| --- | --- |
| 名称 / Title | 東方文花帖 ～ Shoot the Bullet（Touhou 9.5 / TH095）Android Port |
| 作者 / Author | **MinadukiTouka** |
| 包名 / Package | `com.zun.th095` |
| 版本 / Version | `1.1.2` (`versionCode 10102`) |
| 类型 / Type | 非官方、非盈利的粉丝移植；C++ + SDL2 + OpenGL ES 3，**不是模拟器** |
| 平台 / Platform | Android 9.0+（arm64-v8a / armeabi-v7a） |
| 源码 / Source | <https://github.com/MinadukiTouka/th095> |
| 下载 / Releases | <https://github.com/MinadukiTouka/th095/releases> |
| 测试与交流 QQ 群 | **1074127230** |

---

## 简体中文

**東方文花帖 ～ Shoot the Bullet** 是上海爱丽丝幻乐团（Team Shanghai Alice / ZUN）2005 年发行的东方 Project 第 9.5 作。
本移植基于 [N0zoM1z0/th095](https://github.com/N0zoM1z0/th095) 的 MIT 源码重建（对日文 1.02a `th095.exe`
的函数级重实现），把 Win32 / Direct3D 8 / DirectSound / DirectInput 运行时替换为
SDL2 + OpenGL ES 3 的 Android 平台层；游戏逻辑、ECL、SHT、PBG、存档和回放格式保持原版。

**公开包不含游戏数据。** 需要自备合法持有的日文 1.02a `th095.dat` 与 `thbgm.dat`。

- 源码：<https://github.com/MinadukiTouka/th095>
- 下载：<https://github.com/MinadukiTouka/th095/releases>
- 交流 / 测试 QQ 群：**1074127230**

### 特性

- **连续方向移动**：单指拖动，方向连续（非八方向）；原版速度是上限，上限以下 1:1 跟手
- **三档速度**：单指高速；双指低速/瞄准（X）；三指追加 Z，进入 Z+低速的超低速蓄力
- **非战斗全屏 Z**：标题、Mission Select、剧情对话等非战斗场景，点屏幕任意位置都是 Z
- **战斗黑边 Z**：战斗场景只有 **ESC 对面的黑色区域**是 Z；按住蓄力，松开拍照
- **惯用手按钮**：启动界面一键切换。右手模式 Esc 右上 / Z 左侧黑边；左手模式相反
- **Esc**：细「≡」和圆形「Esc」按钮都等于键盘 Esc，Back 键同 Esc
- **移植菜单**：游戏内长按 Esc / ≡（或实体 Esc）600ms 打开；暂停游戏与音频；
  可继续游戏、设置实体按键、编辑触屏布局
- **实体按键（手柄/键盘）**：默认关闭，在移植菜单手动启用；默认
  D-pad 方向、A=Z、B=X、LB=Shift、X=ESC、Y=Skip、Start/Select=ESC；
  任意键盘键也可重新绑定
- **TH08 式触屏布局编辑器**：默认关闭，在移植菜单开启；控件为
  MOVE / Z / X / S / ESC / Ctrl / MENU（无 Auto）；支持横竖屏独立布局、
  拖动、双指缩放、大小/透明度/显示隐藏、恢复默认、保存/取消
- **关卡结束内存释放**：PhotoGameTask 销毁后清理文本缓存并请求 bionic
  purge；文本解码增加按内容缓存，`cos(pi/4)` 改为等值常量
- **启动界面**：原版 `th095.exe` 图标、数据检查、分别导入 `th095.dat` / `thbgm.dat`、
  惯用手按钮、作弊移动开关、语言下拉卡片
- **界面语言选项卡**：位于副标题下方，支持跟随系统 / 中文 / 日本語 /
  English / Русский / Español / Português；只翻译启动界面，不影响游戏数据语言
- **退出回启动器**：游戏内标题菜单点 Quit 退出后回到启动界面，不再直接关闭 App
- **官网入口**：启动界面最下方显示并链接
  <https://minadukitouka.github.io/touka-touhou-droid/>，点击用浏览器打开
- **语言下拉**：日文原文 / 繁中 / 英语。繁中使用 `th095c.dat`，英语使用原版
  `th095e.dat`；文件放在数据目录或通过启动器导入
- **作弊移动**：启动器开关；开启后触屏拖动取消每帧速度上限、Focus 不再减速
- **资源完整性**：解包时先写 `.part` 再原子替换，并按 APK 内文件的真实长度校验；
  旧版本留下的残缺 `th095.dat` / `thbgm.dat` 会被重新拷贝
- **签名**：同时启用 v1 + v2 + v3，旧设备/不同安装器更容易接受
- **数据合并**：full 包以日文 `th095.dat` 为基底，繁中/英语只带差异文件
  （`th095_zh.zip` / `th095_en.zip`），公共部分只存一份；公开包也内置这两个
  **差异补丁**，但仍不包含 `th095.dat` / `thbgm.dat` 基底数据
- **拍照后连续控制**：黑边手指抬起只清 Z，不会把仍按住的移动手指一起释放
- **60 fps**：请求并锁定 60 Hz 显示模式
- **Android 5.0+**：minSdk 21；arm64-v8a / armeabi-v7a 两套公开 APK，
  同时带 v1 签名，兼容 Android 5 的安装器

### 操纵方法

- 单指拖动移动，双指切换低速，三指超低速蓄力（移动只跟随第一根手指）
- 非战斗场景下，全屏幕任意地方都是 Z
- 战斗场景下，ESC 对面的黑色区域是 Z（拍照）

### 内置数据（full 包）

三个 `th095*.dat` 解包后都是 262 个文件，文件名一致；共同文件只保留日文基底：

| 文件 | 大小 | 内容 |
| --- | --- | --- |
| `th095.dat` | 17,960,600 B | 日文基底，262 个文件全量 |
| `th095_zh.zip` | 1,565,147 B | 繁中不同的 135 个文件 |
| `th095_en.zip` | 1,521,377 B | 英语不同的 134 个文件 |
| `thbgm.dat` | 125,268,784 B | 共用 BGM |

full 包数据约 146.3 MB；如果三份完整 dat 都塞进去约 179.9 MB，公共部分只存一份
省约 33 MB。运行时读日文基底，选中繁中/英语后只叠加对应差异文件。

### 下载

当前版本：[`v1.1.2`](https://github.com/MinadukiTouka/th095/releases/tag/v1.1.2)

| 文件 | 大小 | SHA256 |
| --- | --- | --- |
| `th095-1.1.2-android-apk.apk`（arm64-v8a） | 5,252,919 B | `a4a6d5a49096c04cdcb2a7cb3ab58972b4f5a812403e10530c1b85f6959c1db9` |
| `th095-1.1.2-android-armv7-apk.apk`（armeabi-v7a） | 5,044,027 B | `9ae0a8cb24deb41258b58ee024c214c7639bf339baaa81d56a9806b99928f038` |
| `SHA256SUMS` | — | — |

公开包只含移植代码、SDL2/FreeType、自制启动器和 **繁中/英语差异补丁**，
不含 `th095.dat` / `thbgm.dat` 基底；可以自由传播、转载、镜像。
内置完整数据的 `-full` 包仅用于本地测试，不对外提供。

### 安装

公开包需要自备正版 1.02a 数据。应用不申请存储权限，推荐用启动界面导入：

1. 安装 APK。
2. 打开应用，在启动界面点 **导入 th095.dat**、**导入 thbgm.dat**，用系统文件选择器选中两个文件。
3. 数据会复制到 `Android/data/com.zun.th095/files/th095/`；启动器显示大小后点「开始游戏」。

也可以用 adb 手动放入：

```bash
adb push th095.dat thbgm.dat /sdcard/Android/data/com.zun.th095/files/th095/
adb shell am start -n com.zun.th095/.LauncherActivity
```

首次进入游戏前请确认 `th095.dat` 约 17.9 MB、`thbgm.dat` 约 125 MB。

### 构建

本仓库**不包含**原版游戏数据、APK 和签名文件。Windows 下需要 JDK 17、Android SDK 36、NDK r27b、
Gradle 9.8.2；工具链路径在 `tools/env.ps1` 中配置。

```powershell
Set-ExecutionPolicy -Scope Process Bypass -Force
. .\tools\env.ps1

# 公开包（arm64）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-apk.ps1 -VersionName 1.1.2

# armv7
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-apk.ps1 -VersionName 1.1.2 -Abis armeabi-v7a

# 本地 full 包（把 game-data/th095/ 里的数据放进 APK，仅自用）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-apk.ps1 -VersionName 1.1.2 -Full
```

构建脚本会先运行 `scripts/prepare-source.ps1`，把上游源码复制到 `build/gen/th095-src`
并应用 64 位与 Android 可移植性补丁；`third_party/th095/` 保持原样。
`scripts/extract-icon.py` 从原版 `th095.exe` 提取 32×32 图标并生成 mipmap。

> 注意：本机的 ndk-build 无法处理中文路径，`tools/env.ps1` 会建立 ASCII junction
> `C:\th095ws`，构建实际在该路径下执行。

### 已知问题

- 切后台再回前台偶发 0.5 fps；已请求 60 Hz display mode，生命周期恢复仍在继续磨
- 画面底部少量原版手柄提示是方框（字体缺 PUA 字形，不影响逻辑）
- 三指/多指手势和剧情对话全屏 Z 已实现，但 adb 只能单指，需要玩家手动回归
- 音频设备与 BGM 已能打开，未做延迟/左右声道的主观验证
- 从桌面图标启动时，如果 Android 任务里还留着 GameActivity，会直接回游戏；
  `am force-stop` 后从启动界面进入正常

实机验证记录与截图见 [`docs/03-验证记录.md`](docs/03-验证记录.md) 和
[`docs/screenshots/`](docs/screenshots/)。

### 目录

| 路径 | 内容 |
| --- | --- |
| `third_party/th095/` | 上游 1.02a 源码重建（固定提交，保持原样；MIT） |
| `third_party/th08/` | 上游 Linux 预览所用的 TH08 兼容层（MIT） |
| `third_party/SDL2/`、`third_party/freetype/` | 平台依赖 |
| `th095-port/platform/android/` | Win32/DSound/DInput/GDI 兼容层、GLES3 D3D8 后端、触屏 |
| `th095-port/android/` | Gradle 工程、启动界面、GameActivity |
| `scripts/` | 源码准备、构建、图标提取 |
| `docs/` | 调研、验证、已知问题、截图 |
| `game-data/th095/` | 自备数据（不提交） |
| `build/`、`dist/` | 生成产物（不提交） |

### 法律声明

本项目为非官方、非盈利的技术研究项目，与上海爱丽丝幻乐团及 ZUN 无任何关联。
《東方文花帖 ～ Shoot the Bullet》的著作权归上海爱丽丝幻乐团及 ZUN 所有。
上游源码重建以 MIT 许可发布；本仓库的 Android 平台层同样以 MIT 发布（见 `LICENSE`）。

本仓库不包含原版程序、图像、音乐或文本资源；公开 APK 内置的
`th095_zh.zip` / `th095_en.zip` 只是相对日文基底的差异补丁，不包含
`th095.dat` / `thbgm.dat` 基底。使用者必须合法持有原作，仅在个人、
非商业环境中使用；按 ZUN 对二次创作补丁的公开态度分发差异补丁。


























