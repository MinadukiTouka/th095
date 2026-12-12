# 东方文花帖 ～ Shoot the Bullet（TH095 1.02a）Android 移植 v1.0.0

把《東方文花帖 ～ Shoot the Bullet》1.02a 移植到 Android 的个人项目。

上游技术底座是 [N0zoM1z0/th095](https://github.com/N0zoM1z0/th095)：
一份对原版日文 1.02a `th095.exe` 的完整源码重建（MIT），
函数级字节匹配完成，Windows i386 构建可完整通关；
仓库还带一份基于 TH08 兼容层的 Linux i386 预览。

本仓库只做**平台移植**：保留重建后的游戏逻辑，替换 Win32 / Direct3D 8 /
DirectSound / DirectInput 运行时，目标为 Android arm64。

> **本仓库不含任何原版游戏数据。** 运行需要自备合法持有的
> `th095.dat` 与 `thbgm.dat`（日文 1.02a）。公开分发时不得内置或分发这些文件。

## 当前状态

| 维度 | 状态 |
| --- | --- |
| 上游调研与许可证 | 完成（MIT，可复用） |
| 本机原版数据 | 已找到：`E:\水無月桐花\游戏\東方project\(TH09.5) ...zip`，`th095.exe` SHA-256 与上游 1.02a 完全一致 |
| ARMv7 源码编译探针 | 84/84 个 `.cpp` 通过 |
| ARM64 源码编译/链接 | 88/88 个 `.cpp` 通过，`libmain.so` 链接成功 |
| APK（无数据） | arm64 5,430,398 字节；armv7 4,451,998 字节 |
| APK（内置数据） | 148,660,022 字节（`-Full`，仅本地自用），已实机验证 |
| 实机运行 | **已验证**：OnePlus PJE110 / Android 16 / arm64，标题、Mission Select、第一关、拍照、60 fps |
| 启动界面 | 已实现（数据检查、导入、左右手切换、开始游戏），并提取原版 `th095.exe` 图标 |

## 操作

**操纵方法：**

- 单指拖动移动，双指切换低速，三指超低速蓄力（移动只跟随第一根手指）
- 非战斗场景下，全屏幕任意地方都是 Z
- 战斗场景下，ESC 对面的黑色区域是 Z（拍照）

启动界面用按钮切换触屏惯用手：右手模式 Esc 在右上、Z 在左侧黑边；
左手模式相反。Esc 按钮和返回键都发 Esc。

公开包与 full 包都先进入启动界面：检查 `th095.dat` / `thbgm.dat`，
可分别通过系统文件选择器导入；full 包首次启动会把内置数据解到
`/sdcard/Android/data/com.zun.th095/files/th095/`。

## 目录

| 路径 | 内容 |
| --- | --- |
| `docs/01-调研与环境勘察.md` | 隔壁工程、工具链、上游、数据与设备结论 |
| `PLAN.md` | 里程碑、架构、风险 |
| `DECISIONS.md` | 技术决策记录 |
| `third_party/th095/` | 上游源码重建（固定提交，保持原样） |
| `third_party/th08/` | 上游 Linux 预览所用的 TH08 兼容层（MIT） |
| `th095-port/platform/android/` | Android 平台层、兼容头、GLES3 D3D8 后端 |
| `th095-port/android/` | Gradle 工程（`com.zun.th095`） |
| `game-data/th095/` | 自备 `th095.dat` / `thbgm.dat`（不提交） |
| `scripts/` | 构建、准备源码、安装脚本 |
| `build/` | 生成源码与中间产物（不提交） |
| `dist/` | APK 产物（不提交） |

## 法律声明

本项目为非官方、非盈利的技术研究项目，与上海爱丽丝幻乐团及 ZUN 无任何关联。
《東方文花帖 ～ Shoot the Bullet》的著作权归上海爱丽丝幻乐团及 ZUN 所有。
本项目不包含原版程序、图像、音乐或文本资源；使用者必须合法持有原作，
仅在个人、非商业环境中使用。上游重建代码以 MIT 许可发布。






