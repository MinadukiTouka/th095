# TH095 Android 移植计划

> 状态：调研完成，进入 arm64 编译与平台层阶段
> 目标：`com.zun.th095` / `arm64-v8a` / `minSdk 28` / `targetSdk 36`
> 技术底座：`N0zoM1z0/th095`（MIT）+ `N0zoM1z0/th08` Linux 兼容层（MIT）
> 硬约束：移植相关文件只放本工作区；不改动隔壁工程与 `third_party` 上游快照

## 0. 总体路线

**保留重建后的游戏逻辑，重写平台层。**

不把游戏改写成 Rust，也不从零重写玩法。上游源码已经是“可在 i386 上跑通”的
C++98 代码；本项目的工程量集中在：

1. 让同一份源码在 **arm64 LP64** 下编译、布局自洽、指针不截断；
2. 用 **SDL2 + OpenGL ES 3** 重写 D3D8 兼容后端；
3. 用 **SDL2 + FreeType + AAudio** 重写 Win32/DSound/DInput/GDI 平台层；
4. 用 Gradle 打包，处理资产解包、触屏、生命周期、签名。

## 1. 架构

```
┌────────────────────────────────────────────────────────────┐
│ Gradle app (com.zun.th095)                                 │
│  LauncherActivity: 解包 assets/th095/* → filesDir           │
│  GameActivity extends org.libsdl.app.SDLActivity            │
└──────────────────────────┬─────────────────────────────────┘
                           │ libmain.so (SDL_main)
┌──────────────────────────▼─────────────────────────────────┐
│ 游戏逻辑（build/gen/th095-src，源自 third_party/th095/src） │
│  WinMain / Supervisor / Chain / ECL / ANM / Photo* / Score  │
├────────────────────────────────────────────────────────────┤
│ platform/android                                            │
│  android_compat.cpp   Win32 文件/线程/时间/GDI/字体/音频    │
│  d3d8_gles.cpp        D3D8 设备/纹理/Surface/Present        │
│  d3dx8_compat         矩阵/纹理加载                         │
│  entry.cpp runtime.cpp paths.cpp upload.cpp                 │
├────────────────────────────────────────────────────────────┤
│ SDL2 2.32.10 │ GLES3 │ FreeType 2.15 │ AAudio │ EGL         │
└────────────────────────────────────────────────────────────┘
```

### 1.1 源码生成

`third_party/th095` 保持上游快照不动。构建前运行
`scripts/prepare-source.ps1` 生成 `build/gen/th095-src`：

| 步骤 | 原因 |
| --- | --- |
| 复制 `src/` 与必要平台头 | 隔离修改，便于上游升级时重放 |
| `AnmManager::FromAngleMagnitude` 换 C 的 `cos/sin` | 唯一未加 `_MSC_VER` 保护的 x87 汇编 |
| 去掉 `typedef char ... ? 1 : -1` 与 `C_ASSERT` | 绑定 i386 偏移/指针宽度，LP64 下必然失败 |
| ECL/SHT/Stage 偏移表改为 `uintptr_t` 影子数组 | 文件里是 32 位偏移，运行时指针是 64 位 |
| 需要时补 `#pragma`/类型修正 | 以编译错误为准，逐条记录 |

生成脚本必须可重复执行；所有偏离上游的改动都要在 `DECISIONS.md` 有对应条目。

### 1.2 渲染

D3D8 后端（`third_party/th08/src/modern/linux/d3d8_compat.cpp`，969 行）的
关键事实：

- 顶点在 CPU 侧已经做过世界/视图/投影变换，输出屏幕像素坐标；
- 绘制只有一条 `Draw()` 路径：`glBegin` + 每顶点 `glColor4ub/glTexCoord2f/
  glFogCoordf/glVertex3f`；
- 纹理阶段用 `glTexEnvi(GL_COMBINE)`（MODULATE / ADD / SELECTARG1）；
- 状态包括 alpha test、blend、depth、linear fog、scissor、viewport；
- 渲染到 FBO 的颜色纹理，`Present()` 再画到默认 framebuffer；
- `Clear()` 用 scissor 清 viewport。

GLES3 重写方案：

- 一个顶点着色器 + 一个片元着色器；顶点属性 `pos/uv/color/fog`；
- 每帧/每次 Draw 用 orphan VBO 上传顶点，`glDrawArrays`；
- 片元着色器按 uniform 复现纹理 combine、alpha test（discard）、fog；
- FBO 用 `GL_DEPTH_COMPONENT24` renderbuffer；
- `Present` 用第二个简单着色器把 FBO 纹理缩放到窗口（保持 4:3 letterbox）；
- `ReadPixels` 仍从 FBO 读，截图路径不变。

不使用 GL4ES：少一个第三方依赖，性能和可控性更好；代价是要自己保证
combine/fog 的像素级近似。

### 1.3 平台层

以 `third_party/th08/src/modern/linux/linux_compat.cpp`（956 行）为蓝本，
逐块替换：

| 块 | Linux 版 | Android 版 |
| --- | --- | --- |
| 窗口/消息 | SDL2 窗口 + `PumpSdlEvents` | 同左；Back → Esc，生命周期事件 |
| 文件 | POSIX + `Z:\` 路径 wrap | 同左；cwd 指向应用私有目录 |
| 线程/同步 | pthread | 同左；`CRITICAL_SECTION` 固定 24 字节存储 |
| 音频 | SDL2 音频回调 + DSound 模拟 | 同左（AAudio/OpenSL） |
| 键盘 | SDL 键盘状态 → DirectInput | 同左 + 原生触摸虚拟键 |
| 手柄 | 空实现 | 第一版空实现 |
| MIDI | 空实现 | 空实现（TH095 BGM 走 WAV） |
| GDI 文字 | fontconfig + SDL2_ttf | 系统 CJK 字体 + FreeType 直接排版 |
| 图标/COM | 桌面相关 | 空实现 |

字体路径按顺序探测：

```
/system/fonts/NotoSansCJK-Regular.ttc
/system/fonts/NotoSansCJKjp-Regular.otf
/system/fonts/NotoSansCJKsc-Regular.otf
/system/fonts/DroidSansJapanese.ttf
```

若都缺失，回退到 APK 内置的 OFL 字体（后续再加）。

### 1.4 触屏

TH095 的输入只有：方向、Z（拍照）、X（瞄准/低速）、Esc（菜单）、
Enter、Ctrl（跳过）。第一版：

- 左下虚拟方向键（或浮动摇杆）；
- 右下 Z / X 两个大按钮；
- 顶部/侧边 Esc；
- 原生层直接读 SDL 触摸事件，维护一个虚拟键位图，`FillKeyboard()` 合并
  物理键盘与虚拟键，避免 Java 注入按键的时序问题；
- 后续再加惯用手镜像与安全区。

## 2. 里程碑

### M0 调研（完成）

- 上游、许可证、构建方式、数据需求、设备约束、工具链盘点。

### M1 arm64 源码编译通过

验收：

- `scripts/prepare-source.ps1` 可重复生成源码树；
- 84 个 `.cpp` 在 `aarch64-linux-android28` 下全部编译；
- 与平台层一起链接成 `libmain.so`（允许平台层先返回空实现）；
- 记录所有与上游不同的改动及原因。

### M2 Android 平台层点亮

验收：

- APK 可安装、启动不崩；
- SDL2 创建窗口与 GLES3 上下文；
- 清屏颜色正确、FBO 到窗口的 Present 正确；
- 能读到 `th095.dat`（需要用户数据）；
- 启动日志能走到 `WinMain` 的 D3D 初始化之后。

### M3 标题与摄影场景可玩

验收：

- 标题 → 场景选择 → 摄影场景；
- 自机移动、拍照、瞄准、菜单；
- 背景/敌人/弹幕/照片 HUD 显示正确；
- 日文文本不缺字；
- 音效与 BGM 可听。

### M4 完整流程

验收：

- 死亡/失败/Retry/回标题；
- Options、Music Room、Help；
- 存档、回放、BestShot 的读写；
- 切后台/恢复不崩。

### M5 打包与发布

验收：

- Release APK 签名、版本号、图标；
- 自用包可内置数据；公开包不含数据；
- 文档记录构建命令、已知问题、验证设备。

## 3. 64 位专项

| 位置 | 现状 | 处理 |
| --- | --- | --- |
| `EnemyManagerUpdate.cpp:62,69` | `timelineLocations[i] += (u32)eclFile` | 改影子 `uintptr_t` 表，或加载时转成索引 |
| `PhotoGame.cpp:267` | `descriptorLocation += (u32)shotFile` | 同上 |
| `Background::LoadStageDataInner` | `objectOffsets` 原地转指针 | 同上，文件字段保持 32 位 |
| 布局断言 | 100+ 处 i386 偏移 | 生成阶段剥离；字段访问不变 |
| `PbgArchiveEntry` | 含 `char*`，32 位 0x10 | 运行时对象，LP64 自动变大；确认没有按 0x10 步进 |
| 存档/回放 | `ResultSaveData`、`ReplayFileHeader` | 检查是否含指针；按固定宽度读写 |
| 变参/日志 | `Log("%p")` 等 | 编译告警 + 运行抽查 |

原则：**磁盘格式保持 32 位字段，运行时地址用 64 位影子表**。

## 4. 风险与回退

| 风险 | 回退 |
| --- | --- |
| GLES3 重写工作量超预期 | 临时接 GL4ES（MIT），保留固定管线代码 |
| 64 位语义问题过多 | 先出 armv7 包在支持 AArch32 的设备/模拟器验证逻辑，再继续 arm64 |
| Android 音频回调卡顿 | 增大缓冲、改用 SDL 队列音频 |
| 字体渲染慢 | 字形缓存 + 只在文本变化时重排 |
| 数据缺失 | 先做“无数据也能到错误提示”的启动路径 |

## 5. 验证方式

- 编译：NDK clang，`-Wall -Wextra` 记录新增告警；
- 静态：`llvm-readelf` 检查 `.so` 是 `AArch64`、无 32 位截断崩溃点；
- 运行：设备 `adb logcat` + 游戏内 `log.txt`；
- 画面：固定场景截图对比（有数据后）；
- 存档：写入后重启读取，检查 `scoreth095.dat` 与回放文件。
