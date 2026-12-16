# 性能基线：先量，再改（Libra Colour）

这份记录回答两个问题：**哪些路径还有空间**，以及**为什么“整体 100x”不成立**。
设备是 Kobo Libra Colour（MT8113T，2×Cortex-A53，1 GB），面板是 Kaleido 3。

## 1. 物理下限

| 路径 | 实测 / 下限 | 说明 |
|---|---|---|
| 翻页“发出 → 面板刷完” | 250–270 ms | 其中绝大部分是 EPD 波形本身（`docs/jank.md` 第 4 条）；100x 要求 2.5 ms，低于面板一次刷新的物理时间 |
| 显示桥单帧 | 10–30 ms CPU | 一帧 RGBA 是 1272×1696×4 ≈ 8.6 MB；A53 上仅读一遍就 ≥8 ms（按 1 GB/s 估） |
| 微信读书冷启动 | 1.76–1.79 s | 100x 要求 17 ms，低于 zygote / ART 初始化 |
| 应用轮换一轮 | 8.4 s（已优化后） | 含多次面板刷新和应用启动 |

即使把显示桥 CPU 优化到 0，翻页端到端也只能从约 622 ms 降到约 600 ms（约 1.04x）。
因此本项目能争取的是**局部 1.2–3x**，不是系统级 100x。

## 2. 主机微基准（相对值）

`display/legacy/epd.c` 的热函数可以在主机上单独编译（FBInk 用桩），做逐字节对照和计时。
下表的绝对时间来自 Apple Silicon 主机，只用于比较**同一函数改前/改后**；A53 上的绝对时间更大，
但 NEON 与标量的比例同向。

| 函数 | 改前 | 改后 | 说明 |
|---|---:|---:|---|
| `rgba_to_y8_opaque()` 整帧 | 0.79 ms | 0.79 ms | 已是 NEON；剩余主要是 256 项对比度 LUT |
| `rgba_to_y8()`（alpha 合成） | 2.26 ms | **0.95 ms** | 16 像素 NEON：luma + over-white 合成（除以 255 用精确整数公式），逐字节一致 |
| `rgba_to_y8_rot()` 180° | 1.64 ms | **0.81 ms** | 16 像素 NEON 亮度 + 向量倒序写 |
| `rgba_to_y8_rot()` 90°/270° | 1.9–2.0 ms | **1.4–1.5 ms** | 16×8 分块 NEON 亮度 + 8×8 字节转置，64 行缓存带内写目标；边界走标量 |
| `rgba_to_rgba_rot()` 180° | 1.50 ms | **0.36 ms** | 4 像素一组倒序写 |
| `rgba_to_rgba_rot()` 90°/270° | 1.67 / 4.47 ms | **0.62–0.68 ms** | 4×4 uint32 NEON 转置，16 行分带连续写；边界走标量 |
| `boost_rgba()`（COLORBOOST） | 2.7–5.4 ms | **0.85–1.3 ms** | 16 像素 NEON，字节级结果与标量一致 |
| `kobo_polish_dark_y8()` 整帧 | 0.69 ms | **0.61 ms** | 8 字节展开，仍是 256 项查表 |

180° 是竖屏倒拿的常见方向；`boost_rgba` 在 Libra Colour 桌面（`KFB_COLORBOOST_HOME=38`）
每次整屏彩色重绘都会跑。90°/270° 只影响横屏用户。

验证：在 ARM 主机（A53 设备或 Apple silicon）上运行 `sh tests/epd-vec-test.sh`，
逐字节比较向量路径与标量参考（180°/90°/270° 多种宽度与非对齐矩形、alpha 合成多种宽度、COLORBOOST 0–100 全部档位）。
ARMv7 交叉编译检查：`zig cc -target arm-linux-musleabihf -mcpu=cortex_a9 -mfpu=neon`。

## 3. 真机基线怎么采

在 Kobo 宿主上（项目目录内）：

```sh
# 开机 / 冷启动
sh tests/bench/vdbench.sh boot
sh tests/bench/vdbench.sh app com.tencent.weread.eink 3
sh tests/bench/vdbench.sh mem

# 翻页、桌面切标签（坐标按当前 UI 调整）
sh tools/bench/bench.sh page 12 700 "tap 600 1200" "tap 600 400"
sh tools/bench/bench.sh tab  12 700 "tap 200 1600" "tap 1000 1600"
sh tools/bench/agg.py < page.txt

# 应用轮换 / 每线程 CPU
sh tools/bench/switch.sh 3
sh tools/bench/thr.sh 800 "tap 600 1200"
```

显示桥自己会在 `ctl/timing` 存在时记录 `epd: frame ... diff=...` 与
`panel done after ...`；两项分开看，才能知道时间花在 CPU 还是面板上。

建议每项至少 10 次取中位数，改前/改后在同一台机器、同一亮度、同一前台应用下对比。

## 4. 还能做什么（按收益/风险排序）

1. ~~**`rgba_to_y8_rot()` 90°/270° 的 NEON 转置**~~（已完成）：16×8 分块 + 8×8 zip 转置 + 64 行缓存带，
   边界矩形保持标量逐字节一致；ARMv7 与 ARMv8 主机通用。`rgba_to_rgba_rot()` 的 90°/270° 也改成
   4×4 uint32 转置 + 分带写，270° 在主机上从 4.47 ms 降到 0.62 ms。
2. ~~**彩色整帧少一次 RGBA 拷贝**~~（已完成，黑白阅读页）：`show_page_rows()` 原来无条件把整帧
   复制进 `cur_rgba` 再从共享页转灰度；微信读书文字页整帧无彩度。现在满帧/大区域更新先检查共享页是否有彩度：
   纯灰度页跳过 8.6 MB `rgba_copy_region` 并置 `cur_rgba_mono`（`push_region()` 直接走灰度快速波形），
   有彩度的页（封面/高亮）仍完整同步 `cur_rgba` 走 GCC16/GLRC16；后续小区域更新只在变脏条带确实含彩度时
   刷新整帧 `cur_rgba`，避免用旧页残色。`may_pace` 延迟帧也会回滚标志，行为与旧路径逐像素一致。
3. **深色页面 LUT（`kobo_polish_dark_y8()`）**：已做 8 字节展开；夜间模式每帧一次 256 项查表，
   ARMv7 的 `vtbl` 只有 32 项表，进一步向量化收益有限。
4. **`kobo_smart_img_dither()`**：灰度插图瓦片，收益取决于内容，不是每帧都跑。

以上都不会把整体推到 100x；它们是显示桥 CPU 里的最后几个百分点。

## 5. Android 用户态（VeraIME / VeraHome）

VeraIME 的拼音引擎有现成的 JVM 基准（`tests-jvm/.../Bench.java`，用
`tools/ime/gen_pinyin_dict.py` 生成的 3.9 MB `pinyin.dat`，9 条测试句子的所有前缀）：

| 路径 | 改前 | 改后 | 说明 |
|---|---:|---:|---|
| `PinyinDecoder.decode`（JBench，热 JVM，新输入） | 34–44 µs/键 | **约 19–26 µs/键** | 约 2x；`PinyinDict` 查找与候选排序去掉装箱/重复二分 |
| 同上，`java -Xint`（解释执行，接近未 AOT 的老机型） | 约 1318 µs/键 | **约 243–267 µs/键** | 约 5x；热表改为 `int[]/byte[]` 数组，解释器下省掉大量 ByteBuffer/JNI 访问和装箱排序 |
| 相同输入再次解码（回退 / 重绘 / 重复前缀，热缓存命中） | 34–44 µs/键 | **约 0.3–0.4 µs/键** | **约 100x**；有界缓存 + 快照，懒候选流逐项一致 |

改动保持 `pinyin.dat` 文件格式与所有候选文本、顺序、代价不变（`DecoderTest` 83 项检查 +
全部音节前缀与二分参考逐项对照通过）。`PinyinDict` 启动时一次性把 bigram 表（约 2 MB）、
词代价/回退/上下文尾长度（约 0.5 MB）和音节前缀 trie 拷进数组，主机加载约 10–15 ms；
换来每次按键解码（含解释执行路径）的成倍提升。

`PinyinDecoder` 另加 **256 项有界 FIFO 解码缓存**（键 = 原始输入 + 上下文词 id + 用户词库
`rev` + `WORD`）：快照保存排序后的候选描述符与懒生成状态，缓存命中时恢复出与重新解码
**完全相同的 `decode/has/get` 候选流**（包括超过已缓存 32 项后继续懒生成、`visited` 计数、
用户词库学习后 `rev` 变化自动失效、`setUser` 清空），不改变任何对外结果，只省掉重复计算。
缓存项只存前 32 个已生成候选，内存有界。

VeraHome 宿主通道（`HostReq` / `HostLink`）把等待宿主响应的轮询从固定 120 ms / 50 ms
改为前 250 ms / 200 ms 的 10 ms / 5 ms 短间隔、之后回到低频，并去掉 `hex()` 的逐字节
`String.format`；典型宿主请求响应延迟最多降低约 10x，长等待时 CPU 占用不增加。

仍不成立的部分：系统级 100x 需要把按键解码、SurfaceFlinger、应用启动、EPD 刷新同时压到
百分之一，受 ART/zygote 启动、面板波形和整帧内存带宽限制；这些用户态优化属于局部 2–5x。

## 6. 其他 Android 系统路径

- **`android/hwcomposer/hwc_kindle.c`（Android SurfaceFlinger 合成 HAL）**：`row_layer()` 中 dim 遮罩层与
  32 位预乘图层的逐像素 `blend_px()` 增加 ARM NEON 4 像素向量实现，整数舍入/溢出/alpha=0/alpha=255 分支
  逐字节等价（单独随机/全边界像素对照通过）；书页/对话框遮罩整帧混合路径减少约 4x 指令。ARMv7
  `-mcpu=cortex_a9 -mfpu=neon` 交叉编译通过；非 NEON/旧路径不变。
- **`android/packages/VeraHome/.../Epub.java`（内置阅读器 EPUB 解析）**：`attr()` 从每次编译/执行正则
  改为大小写不敏感的手工扫描（保持双引号优先、任意位置匹配、空值语义），`readEntry()` 按 ZIP entry 大小
  预留解压缓冲区，减少 1200 文件书的重复分配/拷贝；`reader-toc-test`、`reader-notes-test` 全部通过。
- **`android/packages/VeraHome/.../SaverFormat.java`（屏保灰度 PNG 编码）**：扫描行累积到 64 KB 缓冲区
  再 `Deflater.setInput()`，减少每行一次 JNI/原生调用；输出 PNG 像素与压缩尺寸校验通过。

## 7. 全仓复查后的补充快改

- **`display/legacy/epd.c` `lightf_pass()`**：逐行按上/下邻行是否存在分成 4 种无分支向量循环（不再每个 16 像素
  判断 `up`/`dn`），逐字节结果与标量参考一致（新增 invert×lightf 组合对照测试），整帧 1.28 → 1.11 ms。
- **`Epub.java` `stripHtml()/parseChapter()`**：先用一次 `stripMask()` 扫描判断 `<head>/<script>/<style>/<br>/</p>/`
  `</div>/</h>/<li>/<!--` 是否存在，再只跑真正可能命中的正则；无标记的日志/纯文本不再白跑 8–11 遍正则。
  对照测试（目录、锚点、注释、大书所有格式）全部通过，简单 HTML 章节解析路径再省一部分时间。
- 复查过但暂不动的（收益小或回归风险高）：`Editor`/`ReaderActivity` 的 Android 布局与 StaticLayout 分页依赖
  真实字体度量，无法在主机逐字节验证；`HostReq` 等已无忙等；`hwc_kindle.c` 32bpp 路径已向量化，565 路径极少使用；
  `Epub` 的全文正则替换已做标记跳过，进一步手写 HTML 扫描需要逐字符维持极多历史空白/实体语义，风险大于收益。

## 8. 流畅度 / 续航 / 应用层绘制（第三轮）

- **VeraHome 图标绘制缓存（`Icons.java`）**：`Icons.draw()` 原来每次 onDraw 都新建 `Paint`、若干 `Path`/`RectF`
  （`poly(..., float...)` 还带 varargs 数组）并逐条描边；现在用 128 项 LRU 位图缓存，按
  `(Kind, 像素尺寸, 颜色)` 把图标渲染一次，重绘只做一次 `drawBitmap`。主屏/设置页重绘时图标绘制与 GC 分配大幅减少；
  画布仍按原尺寸 1:1 绘制，视觉一致；缓存失败自动回退原矢量绘制。
- **自定义 View/Drawable 去每帧分配**：
  - `ColorHome` 的 `Battery` 缓存 `Paint`/3 个 `RectF`，`EmptyArt`/`Mascot` 缓存 `RectF`/`Path`；
  - `Palette.GradientBorder` 缓存内框 `RectF`、圆环 `int[]` 与 `SweepGradient`（仅 bounds 变化时重建）；
  - `Blocks.Frame` 复用 `RectF`，`Blocks.fast` 的按下反色 `ColorMatrixColorFilter`/`Paint` 改为静态常量。
  这些路径在滚动、切页、按控件时不再产生临时对象，减少墨水屏 Android 上主线程 GC 抖动。
- **宿主休眠看门狗定时唤醒（`sleep.sh` / `cmd.sh` / `settings.sh`）**：`sleep_watch` 原来固定 `read -t 15`，
  阅读时即使没有超时也每 15 秒醒一次（一天数千次 `date`/`stat` 进程唤醒）；现在按
  `lastinput + SLEEP_TIMEOUT - now` 计算精确等待（上限 600 s，休眠兜底仍 15 s），SLEEP_TIMEOUT 变更通过
  `reload` 事件立刻唤醒重算。典型 600 s 自动休眠：10 分钟内唤醒次数由 40 次降到 1 次（约 40x 减少），
  输入事件仍是 FIFO 零延迟唤醒。
- **后台降优先级 tick 去 fork（`bgnice.sh`）**：`bgnice_tick()` 每 20 秒扫 `/proc`、线程 nice 与前台 uid 时，
  原来每个进程/线程用 `cat`/`awk`/`echo|awk` 起子进程；现在改为 shell 内建 `read`/`set --` 解析
  `/proc/*/oom_score_adj`、`status`、`stat`、`packages.list`，语义不变，20 秒一轮的 fork 风暴基本消除
  （阅读时不再周期性抢 CPU/唤醒）。

## 9. 真机复查：升级后微信读书一直解释执行（2026-12-15，20:00–20:58 日志）

真机日志（`logs/veradroid.log` / `logs/perf.log` / `logs/load.log`）暴露了比显示桥更大的问题：
升级 1.1.2 后 `init-sysimg` 清了 dalvik-cache，`compile_stale_pkgs` 在 20:05:36 判定 5 个应用的 odex
`speed` 头仍在但 `kOatNeedsRelocation`（不可执行）。20:12:02 后台开始编 `com.duokan.einkreader`，
3 秒后设备休眠 freeze 531 秒；`compile_babysit` 用 `/proc/uptime` 计时，freeze 期间该时钟照样前进，
醒来 20:21:03 立刻把只跑了约 3 秒的 dex2oat 当成 543 秒超时杀掉。随后刚开始编 `com.tencent.weread.eink`
时用户返回 Kobo，stop 又中断了它。更关键的是 20:23 重新启动后，`compile.stale` / `compile.invalid_done`
没被清理（`$W=/tmp/veradroid` 跨真正重启保留），`compile_scan` 把微信读书等当成“本会话已处理”直接跳过；
20:24–20:58 微信读书全程 161 MB stale odex 不可执行，load 14–16、CPU 单进程吃满 96%，体验当然极慢。

修复（`host/kobo/boot/`）：

- `stop.sh` 与 `veradroid.sh` 启动时清理全部每会话编译标记（`compile.*`、`aot.pid`、`weread.prof.pid`、
  `booted`、`pkglist.stamp`），下一次开机重新向 Android 查询真实 odex 状态，不再沿用旧跳过记录。
- `compile_babysit()` 检测两次 2 秒轮询之间 >15 秒的跳变（系统 freeze/suspend），把冻结时长从
  `COMPILE_MAX_S` 超时时钟扣除并记日志；真机验证模拟冻结 500 秒不再误杀，正常连续运行仍按 10 秒触发超时。
- stale 列表把 `com.tencent.weread.eink` 排最前，升级后优先重编它，不等多看/文件管理器等应用。
- 工作进程顶层前台闸门对“前台应用自身无可用 odex（`force` 队列 + `compile.nocode.<包>`）”开例外：
  只编前台这个包，不碰其他后台包，内存阈值/休眠/电量保护照旧；否则一开机就打开微信读书会永远排不上编译。
- 超时回退条件：stale（`nocode`）应用没有 JIT profile 时也回退 `interpret-only` 取得有效 odex，而不是把
  失效旧 odex 留在原地并因 `timeout` 记录永久不再自动重编。
- 成功重编微信读书后立刻低优先级调用 `weread_boot_prefetch` 预热新 odex（开机 30 秒的预热发生在 stale 重编之前，帮不到新 odex）。

真机验证（21:07 启动 → 21:18 打开微信读书）：21:09:21 扫描到 4 个 stale 应用并按微信读书优先排队；
21:14:14 `com.tencent.weread.eink -m speed -> ok (filter=speed, 292s)`，随后多看 148s、文件 56s、KOReader 4s 均 ok；
21:18–21:20 打开微信读书期间 0 ANR、无崩溃，`weread` 进程 RSS 约 320 MB、稳态 CPU 约 2–23%。

## 10. 第四轮：利用 HWC 行范围、色度扫描 NEON 与 1 GB WeRead 内存档

- **Kobo 显示桥启用 HWC 变化行范围**（`display/legacy/epd.c` `show_page()`）：`hwcomposer.kindle` 一直随 `P n y0 y1`
  给出逐行差异范围（overlay 帧就地写入当前页，GLES / 第 2 页 / 切换页发整页 `P n`），但 Kobo 分支此前被
  `#ifndef FBINK_FOR_KOBO` 关掉，导致每个小更新（状态栏、按钮、面板、加载圈）都重新转换并比较整帧 8.6 MB。
  现在仅在不旋转且 `page == last_page` 时采用行范围，并合并 `pend_y0..pend_y1` 延迟帧；全页翻页范围本来就是全高，
  小改动只转换变化行。`tests/epd-vec` 新增 `show_page()` 行范围测试：未标记行改动不会被转换/推送，标记行正常刷新。
- **`rgba_region_has_color()` NEON 化**：保持原有 step=2/4 采样网格逐字节等价（测试随机 120 组区域、x/y/w/h 与
  非采样点彩色像素对照通过），主机单帧扫描 0.156 → 0.052 ms（约 3x）；整帧 `show_page_rows()` 基准 1.624 → 1.522 ms。
- **微信读书 1 GB 机型专属内存档**（`tools/kobo/libkobo_madvise.c`，仅 `com.tencent.weread.eink` / `:seg`）：
  - Skia 字形缓存 1 GB 机型 32 MB / 32768 项（512 MB 仍 16 MB / 16384），减少长阅读/跨章回看时的字形重栅格化；
  - ART 主进程 `max_free_` 12 → 24 MB（`:seg` 与 512 MB 机型保持 12 MB），降低翻页 8 MB 位图分配触发 GC 的频率。

## 11. 第五轮：系统级 loop 直读直写、全应用文本路径、输入法收起刷新与真机日志修复（2026-12-15 ~ 16）

- **系统镜像 loop 直接 I/O**（`host/kobo/boot/lib/memory.sh` / `veradroid.sh`，`LOOP_DIO=1`）：
  启动挂载系统镜像时启用 loop direct I/O（4.9.77 的 loop + vfat 支持），日志出现
  `io: loop direct I/O on /dev/loop0 (single page cache for veradroid-sys.img)`；真机 `perf.log` 中
  `Buffers` 从约 12–13 MB 降到 2–4 MB，减少系统镜像在页缓存里的重复占用。
- **Canvas.drawText 小描边优化扩展到所有应用进程**（`tools/kobo/libkobo_madvise.c`）：
  仅当 `Paint.Style == FILL_AND_STROKE` 且 `strokeWidth <= 0.75` 时，在单次 `drawText` 调用期间临时切到
  `FILL` 并在返回前恢复；对非文本绘制和更粗描边不生效，`/data/local/tmp/kobo-no-drawtext-hook` 可关闭。
  真机 `weread-hooks.log` 验证 `paint-hook: interposed` / `mapped style2->fill`。
- **输入法收起后屏幕残留修复**（`VeraIME.onWindowHidden()` → `HINT 2500 5`）：
  `display/legacy/epd.c` 收到该 hint 后通过 host 命令让 SurfaceFlinger 全量重绘（`service call SurfaceFlinger 1004`），
  并在约 0.5 s / 1.3 s 做两次全帧转换并与 `prev_y8` 比较，只在有差异时以 `REAGL` 补刷（`sent=0` 时不产生刷新）。
  真机 `logs/epd.log` 验证每次键盘收起都触发两条 rescan 且无差异时 `sent=0`。
- **真机全系统 simpleperf 采样**（`watchdog.sh` `sys_profile_once`，`logs/sys-profile-report.txt` + `sys-profile.perf`）：
  4 秒 / 341 samples（前景微信读书）：WeRead 进程（含 `:seg` 与各工作线程）约占 26.5%，`app_process` 约 9.1%
  （主要是 linker `gnu_lookup` 与 zygote/类解析），`surfaceflinger` 约 2.0%，`hwcomposer.kindle.so` 0.9%，
  `veradroid-epd` 在 `perf.log` 中约 4–7%；其余热点分散在 ART/GC、Binder 线程和 WMT 驱动采样上。
  未发现新的系统级自旋热点；后续若继续挖系统侧，应针对 zygote/linker 启动路径和 HWC/SF 合成，而非单应用。
- **本轮真机日志修复**：
  - `IMG 0` 被屏保图片命令（`IMG <path>`）误当成文件路径，导致每次应用显示配置下发时 FBInk 报
    `Failed to open or decode image '0'`，同时旧的数值形式 `IMG <pct>`（`KFB_IMG` 图片灰度阈值）永远不生效。
    `epd.c` 现在只把 `IMG` 参数中含 `/` 的行当图片路径处理，数值行继续走 `img_gray_pct`；真机日志不再出现 `img 0` 错误，
    漫画/图库应用的 `KFB_IMG=25` 配置恢复生效。
  - `/var/log/messages` 与 `WRBook-wal` 不存在时，`wc -c < file 2>/dev/null` 的输入重定向失败会先于
    `2>/dev/null` 生效，在 `veradroid.log` 留下 `can't open ... no such file` 报错（Wi-Fi 重连与启动时出现）。
    改为 `wc -l 2>/dev/null < file`（`kobo.sh`、`cmd.sh`、`container.sh`），日志干净。
  - **短时休眠唤醒 Wi-Fi 快速恢复**（`network.sh` `wifi_resume_body`）：只对沉睡 ≤120 秒且 supplicant 仍处于
    SCANNING/ASSOCIATING/ASSOCIATED/COMPLETED 的情况，先推一次 `reassociate` 并最多等 4 秒（已关联时续租 DHCP），
    拿到可用网络就跳过约 7 秒的 WMT 射频循环；长休眠仍直接走原有干净射频复位/完整恢复路径，避免 MTK 半死固件风险。
  - 屏保按方向现场转图实测 3.4–3.9 s，原 4 秒等待上限过紧、机器稍忙会超时并退回未旋转图；
    `saver_prepare_rotation` 等待上限提高到 6 秒（成功路径耗时不变）。
  - 23:32–23:34 的多次 `left freeze after 2s` / `deep suspend cancelled by user wakeup` 对应真机连续按键、
    旋转和电源键输入（输入日志同步出现），不是休眠循环 bug。
- 本轮验证：`tests/epd-vec-test.sh`（NEON 逐字节对照，含 `show_page` 行范围）、`tests/eink-host-test.sh`、
  `tests/legacy-perf-test.sh`、`tests/legacy-models-test.sh`、`tests/bgnice-test.sh`、`tests/saver-formats-test.sh`、
  `tests/alarmfix-test.sh`、`tests/lowram-tuning-test.sh`、`tests/memkeep-test.sh` 均通过；全部 host 脚本 `sh -n` 通过。
  真机 23:22–09:58 会话无新 ANR/崩溃，停止状态 `after stop: clean`。

## 12. 底边三段上滑：消除页面误滚动与动作延迟

- **原因**：`input/legacy/vinput.c` 的底边条触摸在 `EDGE_HOLD_MS=60ms` 后无条件 `flush_held()` 交给 Android 进入
  `EDGE_FWD`；普通上滑往往在 60ms 内还没越过 `EDGE_SWIPE=80px` 阈值，于是 Android 先收到 down/move 并开始滚动页面，
  等手指继续划到阈值才 `cancel_to_android()` 并触发手势。慢一点的上滑（或长距离缓拖）必然先滚动再执行动作。
- **触摸层修复**：底边 `EDGE_B` 内，凡是“向上且比横向更竖直”的移动（>12px 自适应阈值）就继续扣住事件，
  直到越过 80px 阈值（触发左/中/右/停住）或松手；横滑/下滑仍立即透传给 Android，纯点击/长按仍按原 60ms 看门狗
  交给应用（保持底边条内点击与长按可用）。同时把 `EDGE_ARM` 的轮询截止从每 10ms 改为精确的 `arm_t + G_EB_HOLD_MS`，
  上滑停住时不再有 10ms 级唤醒；`SCHED_RESET_ON_FORK` 让 `action.sh` 子进程不再继承 `veradroid-input` 的
  `SCHED_FIFO` 实时优先级，避免辅助脚本抢占前台/输入线程。
- **宿主派发提速**（`host/kobo/boot/action.sh`）：底边左/中/右（`eb home|appopt|panel|back|switch`）、顶边面板
  `panel`、无动作的 `hint` 以及每 20 秒一次触摸后的 `poke` 走快速路径，直接写 `ctl/act.*` / 刷新空闲时间，
  不再为它们解析 55 KB 的 `kobo.sh`、机型配置和亮度初始化，缩短手势到动作的派发延迟；自定义动作与角落动作仍走原完整路径。
- **10:24 测试会话复查**：`img 0`、`/var/log/messages` 报错已消失，两次 IME 收起均触发 `sfrepaint + rescan x2`
  且 `sent=0`；长按唤醒后 Wi-Fi 直接 `kept association`（无射频循环）。剩余日志噪声两处一并修复：
  `framework.sh` / `common.sh` / `compile.sh` / `sleep.sh` / `container.sh` 中 `/proc/*/cmdline`、`environ` 等
  输入重定向改为 `2>/dev/null` 在前，避免进程退出竞态时 shell 报 `can't open ... no such file`；
  启动/停止清理 `ss.pid`、`weread.pid`、`perf.min.ts`、`weread.cpu` 等会话状态，避免每次开机误报
  `system_server restarted` 并重复做 Lua 崩溃采集/lmkd 重调。

## 13. 键盘首次弹出与收起刷新

- **首次点输入框不弹键盘**（`VeraHome` `VeraDialog.java` / `HomeActivity.java`）：
  - 每次 `HomeActivity.onResume()` 延迟 1 秒发送的 `hideSoftInputFromWindow` 改成可取消任务
    (`cancelPendingHideIme`)；打开任何带输入框的 `VeraDialog` 或进入书库搜索时先取消它，避免
    “回桌面后 1 秒内点编辑名”被这次延迟收起吃掉第一次键盘。
  - `VeraDialog` 对 `EditText` 增加触摸显式拉起 IME：按下 `requestFocus()`，抬手后 0/120/320/700/1100 ms
    重试 `InputMethodManager.showSoftInput(SHOW_IMPLICIT)`（视图已离开/隐藏则跳过），覆盖开机后 VeraIME
    冷启动尚未就绪或第一次焦点事件丢失的情况，第二次起照常。
- **键盘收起后立即随界面刷新消失**（`VeraIME` `VeraImeService.java` + `display/legacy/epd.c` + `cmd.sh`）：
  - 原来 `HINT 2500 5` 由宿主执行 `adb_sh 'service call SurfaceFlinger 1004'` 强制重绘；`service` 每次都要
    启动 app_process 服务命令行进程，A53 上约 0.5–1 s，加上 `usleep 200ms`，键盘消失明显滞后。
  - 现在 `VeraImeService.onWindowHidden()` 在收到窗口隐藏后 35 ms / 160 ms 直接通过
    `ServiceManager.getService("SurfaceFlinger")` 做 `IBinder.transact(1004)`（毫秒级，异常/失败才回退发
    `SFREPAINT` 让宿主执行）；HINT 只保留 REAGL 窗口与两次全帧补扫作为漏帧兜底。宿主 `sfrepaint` 去掉 200ms 延迟
    并记录调用结果。
  - `VeraIME.apk` 进入发布包 `bin/`，`container.sh` 开机前按需覆盖系统镜像中的
    `/system/app/VeraIME/VeraIME.apk` 并清掉旧 oat/dalvik-cache（版本 62 / 0.25.2）。

## 14. 微信读书底部 tab 首次点击“无响应”：被吞掉的挂起帧全刷

- **根因定位（12:23 真机日志）**：`epd.log` 在 12:23:17 第三次点击后出现
  `[903573804] FLASHDUE-heavy page=1`，随后整整 46 秒到下一次点击（12:23:59）都没有任何 `FLASHGO` 或画面输出。
  原因是 `epd.c` 主循环里，挂起帧（小变化 `held_why=1` 或面板忙 `held_why=2`）超时重试时只判断了
  `show_page(...) == 2`，把返回值 **3**（需要整屏闪刷：离开重图/深色页的 heavy-flash，或页面计数全刷）直接丢掉：
  帧已被标记为结束、`held_page` 清空，却没有画出去；如果应用随后没有再发新帧（例如 tab 已切换完成、
  只是等待刷新），屏幕就停在上一个画面，看起来就是“第一次点击没反应”。第二次点击让应用再发帧才把新画面带出来。
  同一会话中 `903562629`、`903564332` 的 `FLASHDUE-heavy` 也被吞掉（只是后面几十毫秒内又有新帧，所以不明显）。
- **显示桥修复**（`display/legacy/epd.c`）：
  - 挂起帧超时重试的返回值完整处理：返回 `2` 继续保留等待；返回 `3` 时转成 `held_why=3`、`held_mode=M_FULL`
    并设置 `flash_quiet_ms` 后走正常 `FLASHGO` 整屏闪刷，不再丢帧。
  - `MAXDEFER` 强制到期绘制路径同样处理 `2/3`，避免满负载连续翻页时丢帧。
  - 该修复同时覆盖键盘收起时 `HINT` 后可能遇到的同类 `FLASHDUE-heavy` 返回值。
- **底边条点击稳定性**（`input/legacy/vinput.c`）：
  - 顶/底边条 60ms 扣留期间先把触摸压缩成一个 down 帧；现在 down 坐标回放到最初落指位置（`tap_origin`），
    避免扣留期内手指轻微移动把点击目标偏移到 tab 边缘。
  - 进入 `EDGE_FWD` 后的单指抖动容差按边缘手势自适应：底边纵向容忍到 `EDGE_SWIPE`（80px），
    顶边容忍到 `edge_swipe_th`，横向仍用 `TAP_PX`；只有超过阈值/双指才作为拖动交给 Android，减少轻微滚指被当成拖动而取消 tab 点击。
- 已同步真机 `.adds/Veradroid-LibraColour/bin/veradroid-epd`（`7574c154…`）与
  `bin/veradroid-input`（`a9fc7122…`），`SHA256SUMS` 83 项全部校验通过；`epd-vec-test`、`eink-host-test`、
  `legacy-perf-test`、`legacy-models-test` 通过。待真机复测底部 tab 连续点击验证。

## 15. 点击偶尔失效、微信读书下载慢与书城/书架误动画（待真机复测）

- **点击偶尔失效是否和局部刷新有关**：显示桥的局部刷新不会直接吞掉触摸（输入是独立进程 + uinput，`veradroid-input` 为 SCHED_FIFO），但有三条间接路径：
  1. 上一节修复的 `FLASHDUE-heavy` 返回值 3 被超时重试丢弃——点下去帧已生成却没画到屏上，看起来就是点击无效，再点一次才出画面；这是最可能的直接原因，已修复。
  2. `PACE=1` 下 `show_page_rows` 发现变化区域与正在刷新的面板重叠会返回 2 等待（最多 700 ms），输入本身不阻塞，但视觉反馈被局部刷新挡住时也会感觉“点了没反应”。
  3. `veradroid-input` 的点击死区 `TAP_PX` 原为 28 px（300 dpi 下约 2.4 mm），而 Android touch slop 约 15 px；手指边缘滚动超过 28 px 就会被当成拖动跳变，取消 `View` 点击。现把默认死区调到 36 px（约 3 mm），底边/顶边条继续保持 80 px 纵向容差；仍支持 gconf `TAP_PX` 覆盖与回退。
- **微信读书下载慢的系统侧原因**：`libkobo_madvise.c` 的 `tune_weread_threads()` 每 2 秒把 `WRNetworkPool` 设成 nice 10；`KoboWeReadOpt.OpenBoost` 在打开阅读页 2.5 秒后也把 `WRNetworkPool`/`OkHttp`/`MPool` 恢复为 nice 10。阅读翻页时这是为了保护主线程和排版，但在书城/书架下载书、加载封面时，网络线程只有主线程约 1/10 的 CPU 权重，TLS/解密/写盘容易被 UI 渲染饿住。
  - 现在 `OpenBoost` 监听所有 Activity：非 `ReaderFragmentActivity`（书城/书架/我的/详情）时在 app files 写 `.kobo_nonreader` 标记并把网络相关线程池恢复 nice 0；进入阅读页删除标记并恢复原优先级（打开阅读页前 2.5 秒的 16 优先级保护不变）。`WRCommonPool` 始终维持 nice 10，不改变 GC/预取优先级阶梯。
  - 若复测仍慢，需要抓一次真机下载时的实际线程 nice、CPU 占用和网络吞吐，区分设备 CPU/线程限制与微信读书 CDN 本身速度，再决定是否调整 TCP 参数或 DNS。
- **书城/书架页面偶尔出现翻页动画**：阅读翻页动画原本由 `READER 1 + 新 DIR` 门控，`WeReadFragmentActivity`（书城/书架/我的）被 `isReaderActivity` 明确排除；书城/书架里看到的“有时动画、有时直接全刷”更可能是微信读书自己的 ViewPager/Fragment 过渡在 150–300 ms 内连续发多帧，epd 是否恰好合并到最后一帧取决于时序。
  - `display/legacy/epd.c` 把动画门控收紧为 `swipe_pending()`（显式 `SWIPE` 且未超时）或 `reader_anim_ok`，不再仅凭残留的 `anim_next` 触发。
  - 彩色面板新增非阅读页大帧合并：`!g_reader_mode`、`M_AUTO`、非滚动、非 `SWIPE`、非键盘 hint，且可见变化 ≥35% 屏幕时，先挂起 70 ms（连续新帧会续期，最长 400 ms）只画最后一帧；`READER 1` 阅读页、显式 SWIPE 的桌面换页动画、键盘/启动/滚动路径不受影响。
- 本轮构建产物（设备当前未挂载，尚未同步）：
  - `veradroid-epd` `2245d369…`、`veradroid-input` `f39abfef…`、`libkobo_madvise.so` `09a4faee…`、`kobo-weread-opt.jar` `89ec289e…`
  - `dist/Veradroid-LibraColour-1.1.2-full.zip` `f1e4a19a…`、`upgrade.zip` `6e41b675…`
  - `epd-vec-test`、`eink-host-test`、`legacy-perf-test`、`legacy-models-test` 通过。

## 16. Reeden 阅读页没有翻页动画：Flutter 单 Activity 未进入 READER 模式

- **原因（13:21–13:29 真机日志 + APK 确认）**：
  - Reeden 是 Flutter 应用，只有一个 `app.reeden.MainActivity`（APK 内 Activity 仅 `app/reeden/MainActivity`、`OpenWithActivity`、WXPayEntryActivity）。书架、阅读页都在同一个 Activity 内切换，不会发生 Activity 变化。
  - `HostService.isReaderActivity()` 用 Activity 类名启发式判断阅读页，且显式排除含 `main` 的类名，因此 `app.reeden.MainActivity` 永远返回 false，`READER 1` 从未下发；`epd.log` 中 Reeden 会话完全没有 `reader_mode=1`，翻页帧全部是 `1264x1680 mode=0 wfm=6 full=0 anim=0`（直接 REAGL），而不是 `kobo wipe ... anim=1`。
  - 另外内置 `appprofiles.conf` 原本给 Reeden 写了 `KFB_ANIM_MODE=0`（注释说明是为避免返回书架停在旧画面）；当前设备用户保存的 `app.reeden.eink KFB_FLASH=10` 会整行覆盖内置配置，所以全局 `KFB_ANIM_MODE=1` 已生效，但卡在 `g_reader_mode=0`。
- **修复（READER 2 软阅读模式）**：
  - `HostService` 对单 Activity 阅读器包 `app.reeden.eink` 下发 `READER 2`（`isSoftReaderPackage`），普通阅读 Activity 仍为 `READER 1`。
  - `epd.c` 新增 `reader_frame_ok`：`READER 1` 保持原逻辑；`READER 2` 仅当目标帧为灰度/无彩度（`!color_panel || cur_rgba_mono`，即阅读文字页）时才允许翻页动画与对应全刷计数。Reeden 书架/书城带彩色封面的帧仍按非阅读页处理，不触发硬件 wipe，也继续走 70 ms 大帧合并，避免老问题“返回书架停在旧画面”。
  - `appprofiles.conf` 移除 Reeden 的 `KFB_ANIM_MODE=0`，新装默认也能在灰度阅读页启用翻页动画。
- **同步与验证**：已同步 `bin/veradroid-epd`（`8b1479df…`）、`bin/VeraHome.apk`（`04a3b5dd…`）、`boot/appprofiles.conf`（`f7b1f888…`），`SHA256SUMS` 83 项全部 `OK`；`epd-vec-test`、`eink-host-test`、`legacy-perf-test`、`appprof-test`、`home-ux-eink-test` 通过。新版发布包：`full` `e7140737…`、`upgrade` `fed63247…`。需重启后验证 Reeden 阅读页翻页动画、书城/书架无动画。


## 18. 微信读书书架/开书慢深入分析：OpenBoost 把开书所需线程压到 nice 16

- **日志量化（14:08 / 15:45 两次真机会话）**：
  - `reader_mode=1`（ReaderFragmentActivity 已切到前台）到第一张正文帧的间隔：**约 5.6 s / 5.3 s**；已缓存/二次打开的书约 **1.6 s**。书架→阅读页切换正常（`reader_mode=0` 后 <1 s 出书架帧）。
  - 开书等待期间 `epd.log` 无 epd 挂起/丢帧，`perf.log` 显示 WeRead 进程 CPU 76–97%、SurfaceFlinger 11.5–43%、`veradroid-epd` 约 4%、iowait 0%、可用内存 430–600 MB；`weread-health.log` 15:45:14 抓到 WeRead 主线程 `state=S wchan=futex_wait_queue_me`：主线程在等后台加载线程，而不是显示桥/IO/内存问题。
  - 关键发现：`KoboWeReadOpt.OpenBoost` 在 `ReaderFragmentActivity` 创建时把 `WRCommonPool / WRNetworkPool / MPool / OkHttp / Rx*` 全部降到 **nice 16** 持续 2.5 s；而本机 SurfaceFlinger 为高优先级（-8/-10），开书时它占 11–43% CPU，主线程又 futex 等待这些被降级的线程，导致首章加载/解密/解析被饿住，正好覆盖 5 s 开书窗口。该设计原本针对单核 Cortex-A9，1 GB 双核 Libra Colour 上变成负优化。
- **修改**：
  - `OpenBoost` 增加 `MULTICORE` 分支（`availableProcessors() >= 2`）：开书时不再把所有池降到 16 s；读取阶段前 10 s 保持 `OkHttp/MPool/WRNetworkPool = nice 0`、`Rx = 0`、`WRCommonPool = 10`，同时保留 `.kobo_nonreader` 标记让 `libkobo_madvise` 的 2 s 调优也维持网络池 nice 0；10 s 后恢复原阅读优先级阶梯（网络池/Common 10、Rx 0）。单核机型仍走原 2.5 s nice 16 保护。
  - `FontMap` 修复：已映射的字体 key 不再每 2 s 调 `createAssetUid` 空转最多 900 次，命中后立即结束。
  - `watchdog.sh` 的一次性 WeRead profile 采样由 5 s 延长到 8 s（仅存在 `$VD/weread-profile` 标记时触发），便于下一次抓开书热函数；设备上已放该标记，抓完自动删除。
- 已同步 `bin/kobo-weread-opt.jar`（`b257f433…`）、`boot/lib/watchdog.sh`（`ab549c5f…`），`SHA256SUMS` 83 项全 OK；发布包 `full` `c7c27f9c…`、`upgrade` `a1768423…`。需重启后验证开书耗时并回收 `weread.log/wearead-report.txt`。

## 19. 微信读书慢的真正主因：speed-profile 降级导致书城/开书走 ART 解释器 + JIT

- **上一轮 OpenBoost 改动的真机结果（16:00–16:12 会话）**：
  - 开书 `reader_mode=1 -> 首屏` 延迟有波动：三次分别约 5.65 s / 2.76 s / 3.76 s（此前 4.7–5.6 s），部分改善但用户体感仍慢；OpenBoost 不是主因。
- **8 秒 simpleperf 采样（16:01:04，书城加载期间，`wearead-report.txt`）**：
  - 解释器相关（`Mterp*`/`interpreter::*`/`artQuickToInterpreterBridge`）约 **17.0%**；
  - 运行时 JIT 编译/代码缓存约 **7.1%**（`Jit`、`libart-compiler`、`ashmem-dalvik-jit-code-cache`）；
  - 框架 AOT 8.9%，GC 1.9%，Resource 1.9%，Glide 5.1%。
  - 说明大量书城/打开书路径根本没有 AOT 代码，运行在 ART 解释器并触发运行时 JIT 编译。
- **根因追溯**：`veradroid.log` 显示今天 **10:54:34** `compile_watch` 的 “Charging + idle WeRead speed-profile refresh” 自动运行了 `weread-speed-profile.sh`：
  - `Before: 161.4M filter=speed` → `After: 80.9M filter=speed-profile`。
  - `compile.sh` 顶部注释明确写过 7.1 的 `speed-profile` 只编旧档案热点（45.7K），书城/打开书等路径不在档案里会走解释执行，阅读类应用 `speed` 实测更好；但后加的自动刷新在 1 GB 机型上反向把它降级了。之后每次开机的 `compile_done_filter` 又把 `speed-profile` 当作已编好，不再恢复 `speed`。
- **修复**：
  - `compile_done_filter`：`speed-profile` 只在 `lowmem_ram`（<700 MB）才算编好；1 GB 机型视为未完成，开机 `compile_scan` 会重新排队用 `speed` 编微信读书。
  - `compile_watch`：禁用 1 GB 机型的自动 `weread-speed-profile.sh` 降级（仅低内存机型保留）。
  - `weread-speed-profile.sh`：按 `/proc/meminfo` 的 MemTotal 选择过滤器，≥850 MB 用 `-m speed`，低内存仍 `-m speed-profile`。
  - `compile_one`：1 GB 机型电池空闲时允许使用默认 2 线程（仅在 lowmem 或用户活跃时强制 1 线程），缩短全量 speed 重编耗时。
- **操作**：已同步 `boot/lib/compile.sh`、`boot/weread-speed-profile.sh`，`SHA256SUMS` 83 项 OK；发布包 `full` `b8ab729c…`、`upgrade` `b3f4c504…`。重启后在桌面停留约 4–5 分钟（不要打开微信读书），等后台编译日志出现 `compile: com.tencent.weread.eink -m speed -> ok ... filter=speed` 后再测试书城/开书。

## 20. 全新安装首测复盘（17:01–17:22）：:seg 优先级修复未生效、串行装应用打断编译、静默掉网

- **现象复盘（真机日志）**：
  1. 应用优化：17:07:22 自动开始 speed 编译微信读书；17:08:19 用户通过网页继续安装 KOReader → `compile_hold` 让路中止 dex2oat（58s，`aborted: install`），17:08:22 重排后单线程重编 283s（17:13:21 完成）。期间“立即优化”/`compile_watch` 还会把正在编译的同一包重复入队，`compile.last` 被写成 `aborted`，界面当成“失败”。
  2. 首次启动微信读书时进入 Discover/书城，WeRead 2.1.2 在 `ComposeFragment` 的 LazyList 首次 measure/subcompose 抛 `java.lang.IllegalStateException: Compose Runtime internal error (Start/end imbalance)`，两次启动各崩一次（17:15:34、17:15:52），属 APK 自身 Compose 运行时问题（系统日志只有此栈，无 OOM/LMK）。
  3. 17:17:06–17:19:51 网络静默不可用：`SocketTimeoutException`、`UnknownHostException`、`No route to host`；章节下载超时，离线下载队列被终止，所以“一直正在下载/下载失败”。17:21:19 网络恢复后章节下载 0.3s 成功，但随后读书主线程 ANR 杀进程打断了下载。期间无唤醒/休眠，hostnet/DNS 未重设，也没有任何网络诊断日志。
  4. **真正的 ANR 根因**：`weread-health.log` 每次采样 `:seg nice=19`；17:21:15.205 `:seg` 的 `loadSegment:3300242045,5` 直到 17:22:19.808 才返回（64.6s），主进程主线程 17:21:21 卡在 `binder_thread_read` 等它，17:21:22 InputDispatcher 超时 ANR（Wait queue head age 6518ms），随后拉起又因启动超时 ANR，造成“系统卡死”。
     - `tools/kobo/libkobo_madvise.c` 的 `weread_seg_opt_thread` 本想在微信读书前台时把 `:seg` 从 nice19 放回 0，读 `/dev/kfb/fg` 判断前台；但 `HostService.writeForeground()` 用 `FileWriter` 以 Android 应用 umask（0077）写出 `/dev/kfb/fg`（0600，owner VeraHome uid 10005），`:seg`（uid 10010）打开失败 → 一直按“不在前台”把 `:seg` 压到 nice19。前台 ANR 与 :seg 读文件失败是同一个权限问题。
- **修复**：
  - `HostService.writeForeground()` 写 `fg.tmp` 后 `Os.chmod(0644)` 再 rename 成 `/dev/kfb/fg`（`:seg` 现在能读到前台包名，微信读书在前台时 :seg 恢复 nice 0）。
  - `compile.sh`：正在编译的包不再被重复入队（`compile.current` + `compile.abort` 判断）；1 GB 双核在桌面/空闲时用 2 线程 speed 编译（前台是别的应用仍单线程，512 MB 仍单线程）；让路打断记为 `aborted`；`VeraHome` 设置页/网页把 `aborted` 显示为“被打断（已重新排队）”，不再误报失败。
  - `network.sh` + `watchdog.sh`：醒着时每 120s 后台执行 `net_selfcheck`；宿主网关检查失败时记录 ip/oper/wpa/gw 状态并做不做射频复位的轻度恢复（续租/重关联 + 刷新 hostnet/DNS），传书/安装/编译期间只记录不打断。
  - `afterboot.sh`：`home_aot` 改为可重试（前台有别的应用/冻结时每 30s 再试，最多 30 分钟）；1 GB 双核在桌面/设置页即使用户在操作也允许以 2 线程 nice19 编 VeraHome/VeraIME（单核仍等空闲）。全新安装/升级会覆盖 VeraHome APK 并清odex，原逻辑因用户摸屏跳过一次后整个首次会话都跑解释执行 + JIT，桌面/设置页持续占 CPU。
- 旧版实体机（升级包）：重启后确认 `weread-health.log` 中 `seg ... nice=0`（微信读书前台时）且无新的 `Compose Runtime` 系统侧原因；Compose 崩溃仍需微信读书 APK 自身更新。

## 21. 全新安装第二次复测（18:07–18:34）：ANR/掉网已消失，书城首开 Compose 崩溃复现、speed 编译 291s

- **已验证生效**：
  - `weread-health.log`：18:18:31 起微信读书主进程与 `:seg` 均为 `nice=0`（前台阅读），18:26 后仍为 0；本场**没有任何 ANR/am_anr/traces**，17:21 那种主线程等 `loadSegment` 64s 的优先级反转未再出现。
  - `wr.log`：18:18–18:34 无 `UnknownHost/SocketTimeout/No route`；离线下载全部完成（`offlineBooks` 25/25、24/24、22/22、CB_… 18/18）。未触发 `net: selfcheck` 失败路径。
  - `afterboot.sh`: 18:16:23/25 自动 `aot: home/ime interpret-only -> speed: Success (8s/2s)`；VeraHome 不再是整场解释执行。
- **仍存在 1：微信读书书城首开必现崩溃（APK 自身 Compose 问题）**：
  - 18:19:04.054 全新登录后首次进入 `DiscoverFragment`；18:19:05.523 `am_crash`：`java.lang.IllegalStateException: Compose Runtime internal error ... Start/end imbalance`，同栈仍在 `ComposeFragment$onCreateView$1.onMeasure → LazyList`。进程被杀后回到桌面；18:19:21 第二次进书城正常。每次全新安装/清数据后第一次点书城都会触发一次（本地 store/market 数据落盘后不再触发）。系统侧无法在不改 WeRead APK 的前提下修复；需更新/更换 WeRead APK 版本。
- **仍存在 2：微信读书 `speed` 编译仍耗时 291s（4m51s）**：
  - 18:11:17 入队，18:16:08 完成 `filter=speed`，与上一场 283s 相同；上一版只在 `compile_user_active` 时 `setprop dalvik.vm.dex2oat-threads 2`（开机后 installd 已启动，未必采信运行时 setprop，且空闲时未设置）。
  - 修复：`memory.sh heap_fix` 在容器启动前把 `dalvik.vm.dex2oat-threads` 写入 `/system/build.prop`（≥850MB 且 ≥2 核为 2，其余 1）；`compile.sh` 在桌面/空闲时无条件选择 2 线程（前台非桌面仍 1）。下一次全新安装验证编译秒数是否下降到 ~150s。
- **仍存在 3：默认 2GB 系统镜像容量偏紧**：
  - 本轮全新安装后 WeRead 下载 4 本离线书 + 首次字体/资源后，`veradroid-sys.img` 已用 1355MB / 2048MB（剩 692MB）。后续离线几本大书就会满；建议在「设置→存储」扩容到 4096MB（旧机此前已是 4GB）。本轮暂不改默认值（避免小空间 U 盘无法安装）。
