# Miuix Squircle 源码与 SayIn 轮廓对标

## 源码基线

阅读 `refer/miuix` 的 `2ff508c5c4bd435fb2c41dae0a4c986136b192cf`。本地 Git 对比确认，`miuix-squircle` 模块在该提交、`v0.9.5-rc04` 和 `v0.9.5-rc05` 的内容一致。Android 仪器化使用 SayIn 实际依赖的 `0.9.5-rc04`。Miuix 组件技能以 `rc05` 为参考，这次对比直接使用匹配的模块源码及实际依赖。

## 1. 路径几何

Miuix 用四条直边和每角一个对称三次贝塞尔构成圆角矩形。每角可以使用独立半径，包括零半径的直角。设 $m=\min(W,H)/2$、请求圆角半径 $r$、扩展系数 $e$。角部在相邻两边的占用为

$$
T=\min(re,m),\qquad 1\le e\le 2,\qquad e_{\mathrm{default}}=1.1
$$

在右上角，以直边进入角部的点为原点，将坐标按 $T$ 归一化，四个控制点为

$$
(0,0),\quad(k,0),\quad(1,1-k),\quad(1,1)
$$

当 $T/m\le \pi/4$ 时，$k=0.643$。之后通过线性权重 $w$ 把 $k$ 向四分之一圆的三次近似系数 $0.5522848$ 插值。

$$
w=\operatorname{clamp}\left(\frac{T/m-\pi/4}{1-\pi/4},0,1\right),\qquad
k=(1-w)\cdot0.643+w\cdot0.5522848
$$

因此 `extension = 1f` 只改变角部占用，不会独立启动圆弧模式。以 `200 × 80 dp, r = 16 dp` 为例，此时 $T/m=0.4$，控制柄仍取 $0.643$。源码中的 $\pi/4$ 用作角块占比阈值，$w$ 的计算没有积分或求根。[路径源码](https://github.com/compose-miuix-ui/miuix/blob/02da384033196e9e26cf1e2c663634e848383c5a/miuix-squircle/src/commonMain/kotlin/top/yukonga/miuix/kmp/squircle/SquirclePath.kt)

### 切线和曲率

上式控制点保证三次曲线与水平、竖直边相切。由贝塞尔导数得到直边端的曲率。

$$
\kappa(0^+)=\frac{2(1-k)}{3k^2T}
$$

对于 $k=0.643$，直边从零曲率接到约 $0.57565/T$，角部中点约为 $1.31685/T$。端点有曲率阶跃，向角部中段平缓增加，再对称降低。这里的「平滑」指角部曲率分布与控件的视觉轮廓。有直边的低层路径在连接点满足 G1。对比同样角部占用 $T$ 的真四分之一圆，其接点阶跃是 $1/T$。满角块时，低层路径改用圆的三次近似，标称半径为 $T$，采样峰值约为 $1.0080/T$。常规表面裁剪在这个尺寸另有硬件胶囊分支。

| 轮廓尺寸 | 请求半径 | 默认角部占用 | 进圆过渡权重 | 低层路径左右直边 |
| --- | ---: | ---: | ---: | ---: |
| 200 × 80 dp 卡片 | 16 dp | 17.6 dp | 0 | 44.8 dp |
| 200 × 48 dp | 16 dp | 17.6 dp | 0 | 12.8 dp |
| 200 × 48 dp | 18 dp | 19.8 dp | 0.185 | 8.4 dp |
| 200 × 48 dp | 20 dp | 22 dp | 0.612 | 4 dp |
| 200 × 48 dp | 24 dp | 24 dp | 1 | 0 dp |

在 48 dp 高的水平轮廓上，默认扩展的混合区从请求半径约 17.14 dp 开始，到约 21.82 dp 达到满角块。对称使用 16 dp 的效果是保留两段可见的竖直边。`Card` 的默认圆角就是 16 dp，内部实际调用 `squircleSurface`。分组列表沿用 `Card` 时，圆角由整组底板负责。单独拼接分组时也可以只给首尾外角非零半径。[Card 源码](https://github.com/compose-miuix-ui/miuix/blob/02da384033196e9e26cf1e2c663634e848383c5a/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/Card.kt)

## 2. Android 渲染实现

| 入口 | 实际路径 |
| --- | --- |
| `squircleBackground` | 只绘制背景，角块由 SDF shader 抗锯齿。内容独立绘制 |
| `squircleSurface`、`squircleClip` | 常规尺寸用一个 offscreen 层及 `DstIn` 掩膜，只处理角部区域。四角满角块时使用 `CircleShape` 硬件裁剪。超过单边 4096 px 或面积 `4096 × 2160` 时用缓存路径裁剪 |
| `squircleBorder` | 用路径绘制居中描边，按尺寸、线宽、圆角等参数复用路径。路径的宽高减去描边宽度，半径减去半线宽，再平移半线宽 |
| `Path.addSquircleRect` | 直接输出四边和最多四条三次曲线。`squircleEnabled = false` 时输出普通圆角矩形 |

构建时预烘焙一个 `512 × 512` 的 8 位距离场。生成器用 64 段折线逼近单位圆角曲线，为每个像素计算离曲线的距离和内外符号，再把距离编码到纹理 Alpha。运行时只需按 $T$ 缩放采样，混合区计算 `mix(squircleSdf, circleSdf, w)`。这与 Path 直接插值 $k$ 是不同的计算，过渡区的边界和抗锯齿不保证逐像素相同。shader 和纹理资源有缓存，尺寸不变时复用角块混合权重。Android API 33 以下或关闭 `LocalSquircleEnabled` 时，modifier 使用原生圆角回退。[渲染源码](https://github.com/compose-miuix-ui/miuix/blob/02da384033196e9e26cf1e2c663634e848383c5a/miuix-squircle/src/commonMain/kotlin/top/yukonga/miuix/kmp/squircle/SquircleBackground.kt) · [SDF 生成任务](https://github.com/compose-miuix-ui/miuix/blob/02da384033196e9e26cf1e2c663634e848383c5a/miuix-squircle/build.gradle.kts) · [描边源码](https://github.com/compose-miuix-ui/miuix/blob/02da384033196e9e26cf1e2c663634e848383c5a/miuix-squircle/src/commonMain/kotlin/top/yukonga/miuix/kmp/squircle/SquircleBorder.kt)

描边的半线宽内缩和分段器的法向内缩有不同约束。令 $p$ 为半线宽，在普通未夹紧角块上，描边曲线的角部占用为 $(r-p)e$。将其放回外轮廓坐标后，切入直边的位置由 $re$ 移到 $re-(e-1)p$。当 $e>1$ 时，即使切线仍水平，肩的起点也已经平移。SayIn 的法向偏移在平行直边处只改变高度，保留肩起点的水平坐标，并推导整条内肩的曲率。不能把 Miuix 的描边对齐等同于分段器的等距约束。[Bloss 与法向偏移](101-android-smooth-capsule.md)

## 3. 真机对标

使用 Redmi K40、Android API 33、密度 2.75×，隔离 `imageTest` 包运行三项仪器化测试。实际渲染选择固定浅灰背景和白色填充，卡片为 `200 × 80 dp`，胶囊为 `200 × 48 dp`。带描边、阴影的三个胶囊使用同一组 `1 dp` 描边和 `2.5 dp` 阴影参数。另复测现有 2、3、4 项分段器的左右停靠行为。

| 比较对象 | K40 结果 |
| --- | --- |
| Miuix 16 dp 卡片与原生 16 dp 圆角卡片 | 550 × 220 px 裁图中，316 个像素的红通道值不同，最大通道差为 14/255 |
| Miuix 24 dp 表面与原生 `CircleShape` | 550 × 132 px 裁图中，红通道逐像素一致。该组为灰阶效果 |
| Miuix 16 dp 表面与原生 `CircleShape` | 同尺寸下 2,400 个像素的红通道值不同，主要差异来自保留的竖边和圆角范围 |
| 原生、Miuix 路径与 Bloss 的描边和阴影 | 同参数采集，Miuix 24 dp 路径与原生圆弧轮廓接近。Bloss 主要改变接肩处的弯曲范围 |
| 禁用 Miuix Squircle 后的 16 dp 卡片 | 与原生 16 dp 圆角卡片逐像素匹配。通过 `LocalSquircleEnabled` 在 API 33 设备验证回退分支 |

### 轮廓生成成本

直接调用 `Shape.createOutline` 并读取边界，记录调用所在测试线程的 CPU 时间。每种方案先预热 1,024 次，再测七批，每批 1,024 次，轮换运行顺序。固定尺寸也强制重建，以观测缓存未命中的开销。Miuix 一列使用其公开 `Path.addSquircleRect`，不包含 shader、Compose 渲染缓存或 GPU 合成。单位为 µs/次，表内为中位数。

| 48 dp 高的轮廓 | 原生 `CircleShape` | Miuix Path | Bloss Standard |
| --- | ---: | ---: | ---: |
| 固定为 200 dp 宽 | 1.56 | 5.37 | 28.10 |
| 64 种宽度，均可用满 30° | 1.19 | 5.25 | 24.36 |
| 64 种宽度，均触发缩角 | 0.72 | 4.35 | 83.83 |

两轮样本一致指向相同的量级。Bloss 在用满 30° 时约为 Miuix 路径的 5 倍，持续缩角时约为 19–20 倍。绝对差值约为 19–80 µs/次。缩角路径增量来自反复积分求可用肩角。Miuix 路径只需夹紧角块、算控制柄和发出路径。这个结果只覆盖主动重建轮廓的成本。实际分段器切换以位移为主，轮廓生成次数、帧时间、shader 和离屏层的开销需要进一步单独测量。截图同样不能给出用户盲测结论。

### Bloss 优化后复测

改用预计算的辛普森系数比较直边预算，并在每个形状实例上复用满角的单位肩和外肩控制点。相同 K40、相同测试和预热配置下，记录以下 CPU 中位数，单位为 µs/次。

| 48 dp 高的轮廓 | 原生 `CircleShape` | Miuix Path | Bloss 优化前 | Bloss 优化后 |
| --- | ---: | ---: | ---: | ---: |
| 固定为 200 dp 宽 | 1.78 | 5.84 | 28.10 | 14.50 |
| 64 种宽度，均可用满 30° | 1.22 | 4.91 | 24.36 | 10.37 |
| 64 种宽度，均触发缩角 | 0.74 | 4.09 | 83.83 | 26.98 |

五项 JVM 测试通过。其中新用例将 9,624 组尺寸、角度上限与内缩组合和原始逐点积分对照，肩角差在 `5 × 10⁻¹⁴ rad` 的断言容差内。三项 K40 仪器化测试复测通过，包含 2、3、4 项分段器的停靠。优化前后的 30° Bloss 描边及阴影截图（584 × 166 px）RGB 逐像素一致。日常 Debug 包已覆盖安装并启动成功。

### 合并积分、缩短求根与减段复测

基线是上节已做多项式和满角缓存优化的六段实现。新版用段首切线坐标同时积分位移与叉积，以带区间保护的 Newton 求肩角和控制柄。四段试验沿用同一算法和 48 个辛普森子步，将分界移到 `0 / 8 / 24 / 40 / 48`，每颗胶囊的三次路径从 24 段减到 16 段。[几何误差与分段搜索](103-bloss-capsule-algorithm-audit.md)

K40 API 33 按原有 1,024 次预热、七批计时的口径测量。分阶段测量使用 64 组夹紧宽度对应的角度，拟合单独复用外肩积分结果，内肩取 $q=0.16$。时间为测试线程 CPU 中位数，单位为 µs/次。各阶段在独立循环计时，阶段数值不能直接相加为 `createOutline` 的耗时。

| 操作 | 原六段 | 优化六段 | 优化四段 | 四段测试轮次的 Miuix Path |
| --- | ---: | ---: | ---: | ---: |
| 肩角求解 | 3.66 | 0.66 | 0.66 | — |
| 外肩积分 | 2.79 | 1.86 | 1.69 | — |
| 外肩 G2 拟合 | 6.32 | 3.65 | 2.71 | — |
| 内肩 G2 拟合 | 6.35 | 3.94 | 2.73 | — |
| 固定 200 × 48 dp | 12.21 | 13.23 | 12.48 | 6.25 |
| 64 种宽度，均为满 30° | 10.59 | 13.40 | 9.31 | 5.28 |
| 64 种宽度，均触发缩角 | 26.43 | 21.01 | 17.68 | 4.69 |

现采用四段。持续缩角相对本次复测的原六段基线下降约 33%，固定尺寸的结果落在基线批次波动内。Miuix 对照随轮次波动，满角变宽的 Miuix 中位数分别为 5.15、6.62、5.28 µs。四段与同一次安装跑出的 Miuix 相比，满角变宽耗时约为 1.76 倍，持续缩角为 3.77 倍。

基线与优化六段的 24 张描边、阴影和停靠截图逐像素 RGB 一致。截图覆盖同一 K40 上通过 `LocalDensity` 提供的 1×、2×、2.75×、3×、4×，以及实际 2.75× 密度的 2、3、4 项分段器。23 dp 高时与标准胶囊逐像素一致，24 dp 时切入 Bloss。指定 `minHeight = 0.dp` 后，23 dp 也能绘制平滑轮廓，适用于跨阈值的尺寸动画。在五档截图中观察到的是阈值对应的渲染差异，主观可见程度需要实际观察。

四段与六段有 17/24 张截图出现 RGB 差异。六张停靠截图各有 67–302 个像素变化，每张 72,996 像素，峰值通道差为 13/255。带 1 dp 描边及阴影的最大差异出现在 2×、48 dp 样本，653/31,680 个像素变化，峰值 31/255，平均像素最大通道差为 0.115/255。差异集中于端帽抗锯齿边缘。四段的 30° 无偏移最大曲率梯度台阶增约 12%，几何误差仍在现有 0.002 px 容差内。[误差口径与限制](103-bloss-capsule-algorithm-audit.md)

帧时间由普通 Activity 的显示帧时钟驱动，通过 Android `FrameMetrics.TOTAL_DURATION` 记录。同一三项分段器每 275 ms 反向滑到另一端，尺寸动画同时改变宽和高。各预热 800 ms，再采样约 2.5 秒。样本包含测量、绘制、阴影和 GPU 提交等窗口开销。

| K40 动画负载 | 原六段 p50 / p95 | 优化六段 p50 / p95 | 优化四段 p50 / p95 | 超时帧，原六段 / 优化六段 / 四段 |
| --- | ---: | ---: | ---: | ---: |
| 定宽滑动 | 3.88 / 4.33 ms | 3.91 / 4.57 ms | 3.85 / 4.32 ms | 0/225 · 0/225 · 0/225 |
| 滑动并改变尺寸 | 5.81 / 6.89 ms | 5.78 / 8.50 ms | 5.99 / 7.26 ms | 0/292 · 2/292 · 0/292 |

三轮均无丢失的帧报告。窗口帧时间仍有波动，本轮样本支持轮廓 CPU 改善，尚不足以确定动画帧时间改善。

源码中轨道、选中块背景和浅色阴影各自消费轮廓，轨道和选中块使用同一实际选中块尺寸算肩角。固定宽度时，尺寸与 `Shape` 对象保持稳定，滑动通过层的放置坐标更新。持续变宽时，轨道与选中块在缩角路径会重复角度求解和积分。上述数字记录窗口帧时间与独立几何耗时，实际请求轮廓的次数和 ART 堆分配字节数尚未采集。外肩积分改用两个 `Double` 累加坐标，从源码消除了每次六段积分中的七次临时点构造。

四段版通过 `:miuix-design:testDebugUnitTest` 的 8 项测试及 K40 的 5 项轮廓、光栅和动画仪器化测试。生产剪贴板／常用语面板另通过 `clipboardTabMemoryPersistsAcrossOpen` 和 `narrowAndLargeFontLayoutKeepsControlsReachable`。旧 `AssistPanelLayoutInstrumentedTest` 的独立 Activity 启动被 MIUI 从后台拦截，该次用例未进入页面断言。`:app:assembleDebug` 后覆盖安装日常 `seeyuer.sayin`，启动确认 `MainActivity` 正常运行。

### 预计算肩部积分与 Kotlin 路径复测

从四段拟合所需的位移与两个叉积出发，预计算固定辛普森采样的加权矩。运行时用 Horner 法求四个多项式，肩部积分阶段省去逐点三角函数调用。求柄经内联回调直接把两个原始 Double 交给控制点构造，路径使用正向和反向索引循环。JVM 字节码核对确认拟合内没有构造 Pair 或装箱 Double 的指令，路径构造没有 asReversed 调用。轮廓仍是四段肩、真圆弧和法向内缩。[公式与误差上界](101-android-smooth-capsule.md#积分与端点曲率约束)

Redmi K40 API 33，沿用同一 CPU 计时方法，单位为 µs/次。基线来自上节四段版本，本轮和 Miuix 数据取自同一次竖屏复测。

| 操作 | 四段基线 | 本轮四段 | Miuix Path |
| --- | ---: | ---: | ---: |
| 肩角求解 | 0.66 | 0.66 | — |
| 外肩积分 | 1.69 | 1.05 | — |
| 外肩 G2 拟合 | 2.71 | 1.78 | — |
| 内肩 G2 拟合 | 2.73 | 1.65 | — |
| 固定 200 × 48 dp | 12.48 | 9.19 | 5.93 |
| 64 种宽度，均为满 30° | 9.31 | 8.30 | 5.69 |
| 64 种宽度，均触发缩角 | 17.68 | 13.32 | 4.62 |

两轮横屏的三项轮廓中位数分别为 8.91 / 7.97 / 12.72 µs 与 8.92 / 7.96 / 12.53 µs。固定尺寸每轮均强制生成 Outline。满角外肩已经缓存，因此满角轮廓的变化来自路径生成这一侧。本轮竖屏缩角仍耗费满角约 1.60 倍，差值包括角度预算、外肩数据和控制柄计算。

九项 JVM 测试通过，新增的积分对照覆盖 451 个角度及每段的位移和叉积。K40 上五项轮廓专项通过，剪贴板／常用语切换和窄屏大字号回归在竖屏通过。相同竖屏条件下的 24 张对照截图 RGB 逐像素一致。横屏对比上一轮竖屏时，六张停靠截图各有 4–12 个像素变化，峰值通道差 1/255，另有一张带描边和阴影的样本峰值 2/255。日常 Debug 包覆盖安装成功，并确认 `MainActivity` 启动。

本轮动画的定宽滑动 p50 / p95 为 3.76 / 4.41 ms，尺寸变化为 5.71 / 6.60 ms，两组均无超时帧或丢失报告。另一轮分别为 4.06 / 5.44 ms 和 5.67 / 6.65 ms，定宽一帧超时。窗口样本没有给出稳定的动画加速结论。

### 分段器共享外肩几何实验

2026-12-08 在 K40 API 33、2.75×、竖屏浅色模式下，用同一个 `imageTest` APK 按基线、共享、共享、基线的顺序运行。每轮用三项 `SegmentSelector` 测定宽滑动和滑动加尺寸变化，预热 800 ms，各采样约 2.5 秒。实验按实测选中块尺寸、密度和整数像素内缩，在单个分段器内保留最近一次 `BlossShoulder`。缓存覆盖角度和外肩积分，轨道与选中块各自构造路径，选中块仍独立拟合内肩。计数在轨道和选中块 `Shape` 的入口采集，选中块的背景与阴影请求合计。

| 负载 | 模式 | 轨道调用 | 选中块调用 | 共享命中 | 实际缩角与外肩积分 | 窗口 p50 / p95（ms） | 超时帧 |
| --- | --- | ---: | ---: | ---: | ---: | --- | --- |
| 定宽滑动 | 基线，两轮范围 | 0 | 0 | 0 | 0 | 4.20–4.53 / 5.19–5.79 | 1/450 |
| 定宽滑动 | 共享，两轮范围 | 0 | 0 | 0 | 0 | 4.28–4.37 / 5.11–5.38 | 0/450 |
| 滑动加尺寸变化 | 基线，两轮范围 | 260 | 266–267 | 0 | 300–301 | 5.77–6.21 / 7.34–7.46 | 1/584 |
| 滑动加尺寸变化 | 共享，两轮范围 | 260 | 266 | 268 | 146 | 5.99–6.00 / 7.19–7.36 | 0/585 |

持续改尺寸时，约 51% 的请求复用了几何，真正触发缩角与外肩积分的次数减少约 51%。共享与基线的 `createOutline` 请求次数接近，收益发生在请求内部。定宽滑动两种模式均为零请求。窗口帧时间的两组范围有重叠，超时帧总量很少，本次样本不足以确认稳定的帧时间收益。四轮动画测量和两轮停靠测试均通过。2、3、4 项分段器的六张停靠截图 RGB 逐像素一致。

共享原型停留在隔离测试包，生产源码仍使用原实现，日常包继续运行。复跑时应用实验补丁，再按下节构建隔离包，分别用 `-e shareShoulder false` 与 `-e shareShoulder true` 运行帧时间和停靠测试。实验补丁、原始日志和截图在本地 `target/squircle-comparison/shared-shoulder/`。

### 复测

~~~powershell
./scripts/gradle.ps1 '-Psayin.instrumentationBuildType=imageTest' :app:assembleImageTest :app:assembleImageTestAndroidTest
adb -s SERIAL install -r -t android/app/build/outputs/apk/imageTest/app-imageTest.apk
adb -s SERIAL install -r -t android/app/build/outputs/apk/androidTest/imageTest/app-imageTest-androidTest.apk
adb -s SERIAL shell am instrument -w -e class seeyuer.sayin.ui.SmoothCapsuleInstrumentedTest,seeyuer.sayin.ui.SmoothCapsuleFrameInstrumentedTest seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner
adb -s SERIAL logcat -d -s SquircleComparison
adb -s SERIAL pull /sdcard/Android/data/seeyuer.sayin.imagetest/files/squircle-comparison/ target/squircle-comparison
~~~

`SERIAL` 为设备序列号。[轮廓与光栅测试](../android/app/src/androidTest/kotlin/seeyuer/sayin/ui/SmoothCapsuleInstrumentedTest.kt) · [阶段计时](../android/app/src/androidTest/java/seeyuer/sayin/ui/BlossGeometryBenchmark.java) · [窗口帧时间测试](../android/app/src/androidTest/kotlin/seeyuer/sayin/ui/SmoothCapsuleFrameInstrumentedTest.kt)

## 4. 对组件选型的影响

普通卡片和设置列表已有 Miuix `Card` 的连续角造型、四角配置和旧版 Android 回退。对这类表面，采用上游既有轮廓能保持与其余 Miuix 组件一致。组件若需要的是满半径胶囊及原生路径效率，Miuix 正好已有该分支。

SayIn 的剪贴板／常用语分段器需要在满半径端帽上继续柔化接肩，并让选中块沿停靠侧等距。Bloss 提供这些几何约束，优化后持续缩角的轮廓重建成本约为原来的三分之一。视觉验证还需真人盲测或跨版本真机观察，本轮覆盖 API 33。
