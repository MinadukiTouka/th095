# DECISIONS

状态标记：**已验证** / **已确认** / **待确认** / **已否决**。

| ID | 决策 | 状态 | 理由 / 证据 |
| --- | --- | --- | --- |
| D-001 | 上游用 `N0zoM1z0/th095` @ `0dac44c`，不自己逆向 | 已验证 | 完整源码重建、函数级字节匹配、Windows i386 可通关、MIT；README 与 `docs/ARCHITECTURE.md` |
| D-002 | 平台层起点用 `N0zoM1z0/th08` `src/modern/linux` @ `55e4aad7` | 已验证 | TH095 官方 Linux 预览就复用它；含 D3D8/DSound/DInput/GDI 兼容实现 |
| D-003 | 首要 ABI 为 `arm64-v8a` | 已确认 | 目标设备为 ARMv9（骁龙 8 Gen 2 / 7 Gen 1 级），不保证 AArch32；用户只要求 Android |
| D-004 | `armeabi-v7a` 作为可选后备，不作为交付门槛 | 已确认 | 32 位布局最接近上游，但目标设备大概率装不上；留作逻辑验证 |
| D-005 | 不修改 `third_party/th095` 与 `third_party/th08` 快照 | 已确认 | 用户要求可参考上游；保持可升级、可对比 |
| D-006 | 构建前生成 `build/gen/th095-src`，在生成树上做移植改动 | 已验证 | 84 个文件需要去布局断言、可移植 FSINCOS；生成脚本可重复 |
| D-007 | 渲染用 **GLES3 重写** D3D8 后端，不接 GL4ES | 待确认 | 依赖更少、可控；若 combine/fog 差异过大再回退 GL4ES |
| D-008 | 窗口/输入/音频用 SDL2 2.32.10 | 已验证 | 上游 Linux 层已用 SDL2；`C:\th08-toolchain` 有源码 |
| D-009 | 文字用 **FreeType 直接排版**，不用 SDL_ttf | 已确认 | 工具链里的 `SDL_ttf.zip` 实际是 SDL3_ttf，与 SDL2 API 不兼容；TH10 的 FreeType 方案已验证 |
| D-010 | CP932→UTF-8 用 bionic `iconv`，`minSdk 28` | 已验证 | NDK r27b sysroot 有 `iconv.h`，符号 `__INTRODUCED_IN(28)` |
| D-011 | 第一版触屏在 native 层处理，不依赖 Java 注入按键 | 待确认 | 避免 SDL 事件与 Java 覆盖层时序问题；布局后续再调 |
| D-012 | 数据外置：`game-data/th095/th095.dat`、`thbgm.dat` | 已确认 | 法律与用户既有工程惯例；公开包不带数据 |
| D-013 | 包名 `com.zun.th095`，`minSdk 28`，`targetSdk 36` | 已确认 | 与兄弟工程命名一致；iconv 需要 28 |
| D-014 | 64 位布局断言在生成阶段剥离 | 已验证 | 断言绑定 i386 `offsetof`，LP64 下必失败；字段级访问不依赖它们 |
| D-015 | ECL/SHT/Stage 偏移表改 64 位影子表 | 待实现 | 上游 `docs/ARCHITECTURE.md` 明确要求“separate runtime storage or offset-based lookup before widening the process” |
| D-016 | 磁盘格式保持固定 32 位字段 | 已确认 | 上游 roadmap 的硬规则；回放/存档兼容 |
| D-017 | 第一版不移植 MIDI | 已确认 | TH095 BGM 走 `thbgm.dat` WAV；MIDI 函数保留空实现 |
| D-018 | 不改隔壁任何工程 | 已确认 | 用户硬约束 |
| D-019 | 没有原版数据也继续编译/打包，运行验证等数据 | 已确认 | 数据缺失是外部阻塞，不应停在调研 |
| D-020 | 构建系统优先 ndk-build，CMake 备选 | 待确认 | TH10 在本机用 ndk-build 成功；CMake 的 C/CXX 崩溃史需实测 |

## 关键事实

- 上游 `main`：`0dac44c22294bc30015d9f330937afe1d2d9806b`（2026-12-07）。
- 目标可执行文件：696,832 字节，SHA-256 `bb54f6fc54f0eeffaec416ca9f64aef32b5f59b7427fa5a6579f6538e0eddc07`。
- 上游平台层固定提交：`55e4aad7cb7d5707f40df86df97530ab5b3830a0`。
- 游戏源码：84 个 `.cpp`，约 1.5 MB；`AnmManager` 运行时对象 0x38314C 字节。
- ARMv7 探针：82/84 直接通过，2 个仅缺 `process.h`。
- `CRITICAL_SECTION` 在原目标里占 24 字节（7 个共 0xA8），bionic 的
  `pthread_mutex_t` 只有 4 字节，必须用 24 字节 union 包住。
