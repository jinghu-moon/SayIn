# Android Bloss 平滑胶囊与圆角矩形

[Miuix Squircle 源码与真机对标](102-miuix-squircle-benchmark.md)

[Bloss 胶囊算法审计](103-bloss-capsule-algorithm-audit.md)

## 目标与实现

胶囊和圆角矩形共用一条 Bloss 过渡肩。标准圆角的直线与圆弧相切，接点曲率从 $0$ 跳到 $1/R_0$。Bloss 在直边与圆弧之间逐渐提高曲率，同时保留这两种几何。顶层形状决定转角、半径基准和尺寸预算。嵌套组件决定如何生成内轮廓。

| 形状 | 基础几何 | 半径基准 | 实现状态 |
| --- | --- | --- | --- |
| 平滑胶囊 | 每个端帽转过 180°，共四条肩 | 名义半径 $R_0=H/2$ | 已接入 SayIn |
| 平滑圆角矩形 | 每个圆角转过 90°，最多八条肩 | 每角给定名义半径 $R_0$ | 已实现，可由组件选用 |

每个端帽依次经过转角为 $\alpha$ 的肩、圆心角为 $\pi-2\alpha$ 的圆弧，以及一个镜像肩。以 30° 为例，每端保留 120° 圆弧。分段器还要求选中块停靠在任一端时，朝外的端帽及上下直边与轨道保持等距。选中块始终左右对称，滑动只改变位置。

~~~mermaid
flowchart LR
    A["上直边"] --> B["右上肩 · 30°"] --> C["右侧圆弧 · 120°"] --> D["右下肩 · 30°"] --> E["下直边"]
~~~

胶囊已封装为 Compose 的 `SmoothCapsuleShape` 和三个 `CapsuleShapes` 角色档位。剪贴板／常用语分段器使用 `Standard`，底部语音条使用 `Long`，连接徽标使用 `Compact`。选中块的填充和阴影使用相同的几何。`SmoothRoundedCornerShape` 可用于自定义卡片和分组列表，其四角沿布局方向映射。普通卡片和列表沿用 Miuix。[胶囊实现](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/SmoothCapsuleShape.kt) · [圆角矩形实现](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/SmoothRoundedCornerShape.kt) · [分段器实现](../android/miuix-design/src/main/kotlin/seeyuer/miuix/component/SegmentedControl.kt)

## 1. 曲率连续性

用弧长 $s$ 描述平面曲线，设单位切线为 $\mathbf T(s)=(\cos\theta,\sin\theta)$，则有符号曲率为 $\kappa=d\theta/ds$。

| 连续性 | 接点匹配的量 | 对直边、肩和圆弧的含义 |
| --- | --- | --- |
| G1 | 共点，且切线方向相同 | 标准胶囊和圆角矩形的直线与圆弧接点满足此条件，曲率仍有阶跃 |
| G2 | 再匹配曲率 $\kappa$ | 肩起点匹配直边的 $0$，终点匹配圆弧的 $1/R_a$ |
| G3 | 再匹配弧长曲率导数 $d\kappa/ds$ | 直边和圆弧的曲率均恒定，肩的两端也以零曲率梯度接入 |
| G4 | 再匹配 $d^2\kappa/ds^2$ | 五次曲率爬升可满足，给定肩长时中段的峰值曲率梯度会更高 |

理论 Bloss 轮廓满足 G3。生产路径使用三次贝塞尔拟合，在双精度几何模型中按 G2 约束各接点，提交绘制时转为浮点坐标。

## 2. 共用肩部与平滑胶囊

以下使用屏幕坐标，$x$ 向右、$y$ 向下，以右上肩起点为局部原点。令 $R_a$ 为端帽圆弧半径，$L$ 为一条肩的弧长，$t=s/L$ 为归一化弧长。公式中的角度均使用弧度。

### 曲率、肩长与切线角

Bloss 的曲率按三次平滑阶跃增长。

$$
f(t)=3t^2-2t^3,\qquad \kappa(t)=\frac{f(t)}{R_a},\qquad 0\le t\le1
$$

$f(0)=0$、$f(1)=1$，且 $f'(t)=6t(1-t)$。因此肩内理论曲率严格递增，两端的弧长曲率导数均为零。积分总转角得到肩长与切线角。

$$
\alpha=\frac{L}{R_a}\int_0^1 f(t)\,dt=\frac{L}{2R_a},
\qquad L=2\alpha R_a,\qquad \theta(t)=\alpha(2t^3-t^4)
$$

### 肩坐标与胶囊端帽占用

先令 $R_a=1$。用 $X(t),Y(t)$ 表示以圆弧半径为单位的肩坐标，记 $X_e=X(1)$、$Y_e=Y(1)$。

$$
X(t)=2\alpha\int_0^t\cos\theta(v)\,dv,\qquad
Y(t)=2\alpha\int_0^t\sin\theta(v)\,dv
$$

圆心在胶囊的水平中线上，肩末点到圆心的垂直距离是 $R_a\cos\alpha$。圆弧从肩末点到最右端的水平距离是 $R_a(1-\sin\alpha)$。由此得到半径和单个端帽的水平占用 $D$ 。

$$
\begin{aligned}
H/2 &= R_a(Y_e+\cos\alpha) \\
R_a &= \frac{H/2}{Y_e+\cos\alpha} \\
D &= R_a(X_e+1-\sin\alpha) \\
E(\alpha) &= \frac{D}{H/2}=\frac{X_e+1-\sin\alpha}{Y_e+\cos\alpha}
\end{aligned}
$$

$\alpha$ 趋近零时，肩尺寸趋近零，$R_a$ 趋近 $H/2$，$E$ 趋近 1，轮廓收敛到标准胶囊。一个「直边 → 肩 → 圆弧」接点也可写成 $\kappa(s)=f(\operatorname{clamp}(s/L,0,1))/R_a$。截断使直线和圆弧区间分别维持恒定曲率。若对整个接点使用单一实解析曲率函数，它在一个开区间上恒定就会在整个连通区间上恒定，无法同时容纳真直边和真圆弧。

### 75% 直边预算

标准胶囊每条直边长度为 $W-H$，平滑胶囊为 $W-2D$。限制新增端帽占用 $2D-H$ 最多使用原直边的 75%，即可至少保留四分之一的原平直段。

$$
W-2D\ge0.25(W-H)
\quad\Longleftrightarrow\quad
E(\alpha)\le1+0.75\left(\frac WH-1\right)
$$

实现优先使用角色上限。预算不足时，在零与上限之间求满足约束的最大肩角。求解使用区间内的 Newton 步，候选步越界时改用二分。三档共用曲率模型和预算公式，角色只决定肩角上限。

令 $b(t)=t^3(2-t)$，则 $\theta=\alpha b(t)$。对 48 个辛普森子步上的采样点预计算 $b(t)^n$ 的加权和，可以将 $\sin(\alpha b)$ 和 $\cos(\alpha b)$ 的展开项合并成两条关于 $\alpha^2$ 的多项式。把圆弧贡献一起合并，令 $D/(H/2)=[1+\alpha F(\alpha^2)]/[1+\alpha^2 G(\alpha^2)]$。Horner 法计算多项式及导数，求根过程沿用原采样和直边预算。42° 以内展开的截断误差小于单位端帽尺度的双精度舍入量。

角度确定后，用第 3 节预计算的辛普森多项式求肩部位移和 G2 方程所需的两个叉积。每个 Shape 复用满角的单位肩节点和无内缩控制点。满角无内缩的尺寸变化只需重新缩放、定位和构造路径。缩角与内缩分别按实际角度和内缩比例计算。[Miuix Squircle 性能对标](102-miuix-squircle-benchmark.md#轮廓生成成本)

| 档位 | 最大肩角 | 用满肩角所需的最小 $W/H$ | 当前用途 |
| --- | ---: | ---: | --- |
| `Compact` | 26° | 1.564 | 连接徽标 |
| `Standard` | 30° | 1.641 | 剪贴板／常用语分段器 |
| `Long` | 38° | 1.786 | 底部语音条 |

表中的宽高比由 $1+(E(\alpha)-1)/0.75$ 得出。低于这个比例时，实际肩角小于角色上限。

公共肩角范围为 `0f..42f`。宽度等于高度时得到正圆，宽度小于高度时使用标准竖向圆角胶囊。高度低于 `24.dp` 默认使用 `Outline.Rounded`，恰好等于 `24.dp` 时仍可计算过渡。跨阈值的高度动画可显式传入 `minHeight = 0.dp`。宽度收窄时按预算持续缩角，在约 $10^{-5}$ rad 的数值零点使用标准圆角。[尺寸策略与绘制入口](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/SmoothCapsuleShape.kt)

两个 Shape 对非正或非有限尺寸返回空轮廓。胶囊还在提交路径前检查外肩的纵向深度 $R_{a,\mathrm{out}}Y_e$。该深度不超过外层高度的一个 `Float` ULP 时，转为原生圆角，避免下肩落在同一像素坐标精度内。分段器的两层均以外层高度和外肩参数计算该判据。

## 3. 两种形状共用的三次贝塞尔拟合

### 积分与端点曲率约束

每条肩沿归一化弧长分为四段，节点为 `0 / 8 / 24 / 40 / 48`，单位为 $1/48$。复合辛普森积分共用 48 个子步。较短的首尾段约束直线和圆弧接点附近的曲率，两个中间段覆盖坡度变化更均匀的部分。设本段起终点为 $A,B$，端点单位切线为 $\mathbf T_0,\mathbf T_1$，端点曲率为 $\kappa_0,\kappa_1$。控制点沿切线构造，未知量是两个正控制柄 $h_0,h_1$。

$$
P_0=A,\qquad P_1=A+h_0\mathbf T_0,\qquad
P_2=B-h_1\mathbf T_1,\qquad P_3=B
$$

令 $\mathbf d=B-A$、$c=\sin(\theta_1-\theta_0)$、$d_0=\mathbf T_0\times\mathbf d$、$d_1=\mathbf d\times\mathbf T_1$。将端点一、二阶导代入 $\kappa=(\mathbf C'\times\mathbf C'')/\lVert\mathbf C'\rVert^3$，得到两条约束。

$$
\frac32\kappa_0h_0^2+c h_1=d_0,\qquad
\frac32\kappa_1h_1^2+c h_0=d_1
$$

拟合每段只需要位移 $\Delta x,\Delta y$ 和两个叉积 $d_0,d_1$。四者分别是 $\cos\theta$、$\sin\theta$、$\sin(\theta-\theta_0)$、$\sin(\theta_1-\theta)$ 的积分。令 $r=b(t)$、$b(t)-b(t_0)$ 或 $b(t_1)-b(t)$。每段的采样位置和权重固定，初始化时可计算 $M_n=\sum_i w_i r_i^n/(3\cdot48)$。运行时以 $\alpha^2$ 代入奇偶多项式。

$$
I_{\cos}(r)=2\alpha\sum_{j=0}^{8}\frac{(-1)^jM_{2j}}{(2j)!}(\alpha^2)^j,
\qquad I_{\sin}(r)=2\alpha^2\sum_{j=0}^{8}\frac{(-1)^jM_{2j+1}}{(2j+1)!}(\alpha^2)^j
$$

两个叉积直接求值，接近零角时仍保留共同的 $\alpha^2$ 因子。在 45° 诊断上限内，$|\alpha r|\le\pi/4$，被省略的下一项分别小于 $2.1\times10^{-18}$ 和 $9\times10^{-20}$。这是采样点上的三角级数截断上界。分段积分仍沿用既定辛普森子步，保留原积分离散误差。相邻段共用节点的切线和曲率。首段 $\kappa_0=0$，从第一式直接得到 $h_1=d_0/c$，再由第二式求 $h_0$。首段前三个控制点位于同一条水平线上。

### 无量纲求解与多根分支

设 $\ell$ 为本段弧长，令 $u=h_0/\ell$、$v=h_1/\ell$、$D_i=d_i/(c\ell)$、$p_i=3\kappa_i\ell/(2c)$。消去 $v$ 得一元四次方程。

$$
v=D_0-p_0u^2,\qquad
g(u)=D_1-p_1(D_0-p_0u^2)^2-u=0,\qquad
0\le u\le\sqrt{D_0/p_0}
$$

导数为 $g'(u)=4p_0p_1u(D_0-p_0u^2)-1$。用 $u(D_0-p_0u^2)$ 的最大值判断导数是否变号。若导数始终非正，使用整个区间。若出现极值，先二分定位第一个驻点，截取左侧递减区间。确定区间后，以 Newton 加二分保护求根。

无偏移六段基线的末段在约 44.1° 到 44.2° 附近出现新增根。早期拟合在三根共存时改选中根，导致控制柄跳变。当前求解沿小角度下的左侧递减根连续延伸，测试覆盖这段角度，公共上限为 42°。求解无法得到有效的正控制柄时，拟合明确返回失败，形状使用原生圆角回退。

### 理论 G3 与绘制精度

非退化三次曲线以零曲率接入直边时，$P_0,P_1,P_2$ 共线。若还要求起点的弧长曲率导数为零，三阶导数也必须没有法向分量，$P_3$ 随之落在同一直线上，整段成为直线。绘制路径按 G2 拟合理论 Bloss。胶囊由 **16 段三次贝塞尔、两段圆弧和两条直线**闭合而成，四个肩来自同一组坐标的镜像与反向绘制。四角均开启的圆角矩形使用 32 段三次贝塞尔和四段圆弧，整个外轮廓共享同一组单位肩控制点。积分和求解使用 `Double`，提交路径时转换为 `Float`。[积分与控制柄求解](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/BlossShoulder.kt)

对四段未内缩肩的双精度控制点求导，得到各接点的弧长曲率导数台阶绝对值。单位为 $R_a^{-2}$。

| 接点 | 30° | 42° |
| --- | ---: | ---: |
| 直边接入肩 | 0.08329 | 0.05949 |
| 第一内部接点 | 0.26020 | 0.18773 |
| 第二内部接点 | 0.05604 | 0.07048 |
| 第三内部接点 | 0.00438 | 0.02516 |
| 肩接入圆弧 | 0.00535 | 0.00262 |

第一内部接点的台阶约为理论 Bloss 峰值梯度 $0.75/(\alpha R_a^2)$ 的 18.2% 与 18.3%。相同肩角与圆弧半径下，理论 Clothoid 的两端台阶为 $1/(2\alpha R_a^2)$，在 30° 和 42° 时分别约为 $0.955R_a^{-2}$ 和 $0.682R_a^{-2}$。

## 4. 平滑圆角矩形

### 90° 圆角的半径与占用

设右上角从上直边转向右直边。$R_0$ 是中央圆弧的圆心到任一相邻直边的距离，也是该角退化为标准圆角时的半径。$R_a$ 是平滑轮廓中实际绘制的圆弧半径。$P$ 是从矩形的虚拟直角顶点沿任一边量到肩起点的距离。一个角依次走过 $\alpha$ 的肩、$\pi/2-2\alpha$ 的圆弧和 $\alpha$ 的镜像肩。

$$
\begin{aligned}
B(\alpha)&=Y_e+\cos\alpha,\qquad A(\alpha)=X_e-\sin\alpha \\
R_a&=\frac{R_0}{B(\alpha)} \\
P&=R_0+R_a A(\alpha) \\
E_{\mathrm{corner}}(\alpha)&=\frac{P}{R_0}
=1+\frac{A(\alpha)}{B(\alpha)}
=1+\frac{\alpha F(\alpha^2)}{1+\alpha^2G(\alpha^2)}
\end{aligned}
$$

两个形状共用 $A$、$B$ 和已有多项式系数。胶囊的 $E_{\mathrm{cap}}=(1+A)/B$ 用于 180° 端帽，圆角矩形用 $E_{\mathrm{corner}}=1+A/B$。两式在零角时均为 1，初始斜率均为 1。使用弧度计算。圆角的角度上限取 42° 时仍保留 6° 圆弧。18°、20°、24° 对应的角部延伸比分别约为 1.311、1.344、1.411，可用于初始样式对照。

### 四角独立半径与直边预算

输入为四个非负的名义半径，允许单角为零。分组列表可以只圆首项的上角、末项的下角。每条边长度为 $S_e$，相邻两个角的名义半径和为 $M_e$。初始半径过大时，对四角使用同一个系数
$\lambda=\min(1,\min_{e:M_e>0}S_e/M_e)$，
再按归一化后的半径重新计算 $M_e$，以保留各角的相对比例。

同一轮廓共用一个肩角时，该边剩下 $S_e-E_{\mathrm{corner}}M_e$ 的直边。若沿用胶囊的 75% 预算，可用圆角占取的新增长度最多为原直边 $S_e-M_e$ 的 75%。

$$
S_e-E_{\mathrm{corner}}M_e\ge \tfrac14(S_e-M_e)
\quad\Longleftrightarrow\quad
E_{\mathrm{corner}}(\alpha)\le 1+\tfrac34\frac{S_e-M_e}{M_e}
$$

$M_e=0$ 的边直接保留直线。对其余边取最紧的上限 $1+\delta$。先检查角色最大肩角，再在 $[0,\alpha_{\max}]$ 用受区间保护的 Newton 解 $\alpha F(\alpha^2)-\delta[1+\alpha^2G(\alpha^2)]=0$。该式在当前角域对应单调递增的 $E_{\mathrm{corner}}$，越界步改用二分。半径已经用满任一条边时，该边给出 $\delta=0$，轮廓退化为标准圆角。

### 拼装闭合路径

以右上肩起点为局部原点，右上角终点为 $(P,P)$，圆心为 $(P-R_0,R_0)$。先将共用的单位肩控制点乘以 $R_a$，沿 +x 方向绘制第一条肩。中央圆弧上的点为 $(P-R_0,R_0)+R_a(\sin\theta,-\cos\theta)$，其中 $\theta$ 从 $\alpha$ 到 $\pi/2-\alpha$。另一条肩将第一条肩的物理坐标 $(x,y)$ 映射为 $(P-y,P-x)$，按反向控制点顺序绘制。圆弧与镜像肩在同一点、同一切线和同一曲率接合。其余圆角采用对应的旋转和平移，相邻圆角用直线连接。

全零半径走矩形。零角度、数值零点或拟合失败时，使用归一化半径绘制普通圆角矩形。如启用小半径快路径，仅在 `max(normalizedRadii) < minRadius` 时整框使用普通圆角。等于阈值时仍可使用 Bloss。零半径角保持直角，其余角共用一个肩角。按名义半径缩放的嵌套对使用外层完成联合归一化后的最大半径判定，两层共用结果。只要该结果允许 Bloss 且预算解出正肩角，仍为正半径的内角就按自身 $R_a$ 缩放单位肩。胶囊的 24 dp 高度阈值独立处理。

`SmoothRoundedCornerShape(16.dp)` 为统一半径。分组列表可以显式传入 `topStart = 16.dp, topEnd = 16.dp, bottomStart = 0.dp, bottomEnd = 0.dp`，四个值随 `LayoutDirection` 映射。默认最大肩角为 24°，显式设置允许 0°–42°。`minRadius` 默认 `0.dp`。[圆角矩形公开接口](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/SmoothRoundedCornerShape.kt)

## 5. 嵌套几何

### 同形与等距的数学关系

比较切线角相同的位置，设曲率半径为 $\rho(\theta)$。 正则法向内缩要求 $\rho_{\mathrm{in}}=\rho_{\mathrm{out}}-p$，等比缩放要求 $\rho_{\mathrm{in}}=\lambda\rho_{\mathrm{out}}$。当 $p>0$、$0<\lambda<1$ 且曲率非零时，同时满足两式需要 $\rho_{\mathrm{out}}=p/(1-\lambda)$ 恒定。因此普通圆弧可以同时做到同心、同形和等距，Bloss 过渡肩的曲率半径随切线角变化，必须确定优先保持的量。

### 嵌套卡片按名义半径缩放

设内层四边相对外层内缩相同的 $p$，对应角共用 $\alpha$。两层的半径分别为
$R_{0,\mathrm{out}}$ 和 $R_{0,\mathrm{in}}=\max(0,R_{0,\mathrm{out}}-p)$。
当 $R_{0,\mathrm{in}}>0$ 时，内外圆弧中心在同一位置，两层圆角使用同一条单位 Bloss 曲线，仅各自乘以 $R_a=R_0/B$。内层圆角占用是 $P_{\mathrm{in}}=P_{\mathrm{out}}-E_{\mathrm{corner}}p$。肩起点因而向角顶点平移 $(E_{\mathrm{corner}}-1)p$，中央圆弧的间隙为 $p/B$，直边间隙为 $p$。$R_{0,\mathrm{out}}\le p$ 时，内角半径为零。

对共用圆心的一对正半径圆角，可用支持线说明间隙范围。设 $h(\theta)$ 为圆心到外角切线的距离，切线方向从直边的 $0$ 转到圆弧起点的 $\alpha$。外肩曲率半径 $\rho(\theta)\ge R_a$，而 $h''+h=\rho$，以 $h(\alpha)=R_a$、$h'(\alpha)=0$ 为边界条件可得
$h(\theta)=R_a+\int_\theta^\alpha\sin(u-\theta)[\rho(u)-R_a]\,du$。
因此 $h$ 从 $R_0$ 单调降到 $R_a$。内角以圆心 $C$ 为中心等比缩放。把对应的圆角沿两侧直边延长为局部凸集，设 $Q$ 是两条直边外法向之间的单位向量集合。局部外、内轮廓在这些方向的支持函数满足 $h_{\mathrm{out}}(n)-h_{\mathrm{in}}(n)=p\,h(n)/R_0\in[p/B,p]$，镜像肩也满足相同界限。

对外角上的点 $X$，沿该点的外法向 $n_X$ 取支持线，可得最近距离的下界 $h_{\mathrm{out}}(n_X)-h_{\mathrm{in}}(n_X)\ge p/B$。上界使用局部内凸集 $K^\angle_{\mathrm{in}}$ 的支持函数。最近点的外法向属于 $Q$，因此

$$
\operatorname{dist}(X,K^\angle_{\mathrm{in}})
=\max_{n\in Q}\big[(X-C)\cdot n-h_{\mathrm{in}}(n)\big]
\le\max_{n\in Q}\big[h_{\mathrm{out}}(n)-h_{\mathrm{in}}(n)\big]=p.
$$

当局部最近点仍在实际内圆角或相邻直边上时，$[p/B,p]$ 适用于实际轮廓。一个充分条件是外角两个肩起点向相应内层直边的正交投影都落在实际直边上。极窄尺寸下邻角可能截短这些直边。若对应内角归零且对角线上的最近点是内角顶点，45° 处距离为 $R_{a,\mathrm{out}}+\sqrt2(p-R_{0,\mathrm{out}})$，相对 $p$ 的大小取决于半径和边距。

内外层各自的边预算都应满足。若一条边的两个内角半径均为正，内边长度和名义半径总和都比外层少 $2p$，原直边余量相同，外层角度预算更紧。若某角归零，内层原直边余量可能更小。例如一条 80 dp 的外边仅一端有 60 dp 圆角，内缩 6 dp 后内边为 68 dp，半径为 54 dp。两层的延伸比上限分别是 1.250 和 1.194，应共享更小的肩角。

极窄卡片还需要让零角度的内层基准圆角放得下。对尚未归一化的外部邻角半径 $r_a,r_b$，可直接选择一个共同的外层缩放系数 $\lambda$，使每条边同时满足
$\lambda(r_a+r_b)\le S_e$、
$\lambda r_a\le S_e-p$ 和 $\lambda r_b\le S_e-p$。
当内边长度 $S_e-2p>0$ 时，这些约束等价于
$\max(0,\lambda r_a-p)+\max(0,\lambda r_b-p)\le S_e-2p$。
据此先确定外半径，再减去 $p$ 得到内半径，最后合并两层的肩角预算，仍可让对应的正半径圆弧同心。内层宽或高不大于零时，内轮廓为空。

内层的归一化与直边预算使用 `Double` 尺寸，绘制时才转为 `Float`。普通圆角回退会检查舍入后的半径和实际绘制边长，必要时按同一比例重新约束半径并向下舍入。对正内缩，设收敛距离 $d=\min(p,1\ \mathrm{px})$。内层最短边小于 $d$ 时，共享肩角额外受 $\alpha_{\max}\min(W_i,H_i)/d$ 约束。内层坍缩后，联合归一化使用坍缩点对应的内边距，外层以该处的半径绘制普通圆角。零内缩使用独立轮廓的几何。

自绘嵌套轮廓使用 `createNestedOutlines(outerSize, insetPx, layoutDirection, density)`，例如在 `drawWithCache` 中使用布局实测的外框与物理像素内边距。返回的内轮廓坐标以自身左上角为原点，绘制时将它平移 $(p,p)$。一次解算共用角度和单位肩控制点。[嵌套轮廓入口](../android/miuix-design/src/main/kotlin/seeyuer/miuix/foundation/shape/SmoothRoundedCornerShape.kt)

### 分段器的停靠等距

#### 同角缩放的偏差

轨道和选中块各自按自身高度生成相同角度的胶囊，对应点的切线方向一致。当选中块高度比轨道少 $2p$、外侧边缘内缩 $p$ 时，肩起点仍有 $p(E(\alpha)-1)$ 的水平错位。以 **48 dp 轨道、4 dp 内边距、30° 肩角**为例，位移约为 1.92 dp。中心线间隔相同的情况下，肩起点仍在不同的位置开始转弯。

#### 法向偏移

设外肩向内的单位法向为 $\mathbf N=(-\sin\theta,\cos\theta)$。将外肩上的点沿法向平移 $p$，可得到理论内肩。对弧长求导，得到速度比例、曲率及曲率梯度。

$$
\begin{aligned}
\mathbf C_{\mathrm{in}}&=\mathbf C_{\mathrm{out}}+p\mathbf N \\
ds_{\mathrm{in}}&=(1-p\kappa_{\mathrm{out}})\,ds_{\mathrm{out}} \\
\kappa_{\mathrm{in}}&=\frac{\kappa_{\mathrm{out}}}{1-p\kappa_{\mathrm{out}}} \\
\frac{d\kappa_{\mathrm{in}}}{ds_{\mathrm{in}}}
&=\frac{1}{(1-p\kappa_{\mathrm{out}})^3}
\frac{d\kappa_{\mathrm{out}}}{ds_{\mathrm{out}}}
\end{aligned}
$$

当 $p<R_{a,\mathrm{out}}$ 时，偏移后的理论曲率仍单调，两端梯度仍为零。直边平移 $p$，内外圆弧同心，内弧半径为 $R_{a,\mathrm{out}}-p$，肩起点的 $x$ 坐标保留。

#### 一次外肩积分推导内肩

以 $R_{a,\mathrm{out}}$ 为单位，设 $q=p/R_{a,\mathrm{out}}$。内肩以自身顶边为局部原点，节点、叉积和弧长均由外肩推导。

$$
\begin{aligned}
X_{\mathrm{in}}(t)&=X_{\mathrm{out}}(t)-q\sin\theta(t)\\
Y_{\mathrm{in}}(t)&=Y_{\mathrm{out}}(t)-2q\sin^2(\theta(t)/2)\\
d_{i,\mathrm{in}}&=d_{i,\mathrm{out}}-2q\sin^2((\theta_1-\theta_0)/2),\quad i=0,1\\
\ell_{\mathrm{in}}&=\ell_{\mathrm{out}}-q(\theta_1-\theta_0)
\end{aligned}
$$

半角平方形式避免计算 $1-\cos\theta$ 一类的近等量相减。拟合复用同一套 G2 方程，输入内肩的弧长、叉积及端点曲率。理论偏移精确等距，绘制时使用独立的内肩三次拟合，间距误差由几何测试记录。生产支持范围将内缩限制在外弧半径的一半以内。

#### 内外共享肩角

设选中块实测宽高为 $W_i,H_i$，轨道高度 $H_o=H_i+2p$。若外端帽水平占用为 $D_o$，内端帽占用为 $D_o-p$。代入选中块的直边预算，得到内外共同使用的肩角约束。

$$
2(D_o-p)-H_i\le0.75(W_i-H_i)
\quad\Longleftrightarrow\quad
E(\alpha)\le1+0.75\frac{W_i-H_i}{H_o}
$$

分段器把 4 dp 内边距取整到物理像素，轨道用与布局一致的测量规则推导选中块宽度，再由选中块宽高为内外两层解出同一肩角。选中块低于高度阈值或宽高比不大于 1 时，两层一并使用标准圆角。等距约束覆盖停靠侧端帽及上下直边，朝向相邻标签的一侧保留镜像端帽造型。[选中块布局与轮廓](../android/miuix-design/src/main/kotlin/seeyuer/miuix/component/SegmentedControl.kt)

## 6. 方案对比与选择

对按归一化弧长指定曲率的缓和曲线，取 $\kappa(t)=f(t)/R_a$。下表中的四种缓和曲线均满足 $f(t)+f(1-t)=1$，在相同 $\alpha,R_a$ 下有相同的 $L=2\alpha R_a$。此时峰值曲率梯度相对 Clothoid 的倍数为 $\max f'(t)$。单段贝塞尔使用多项式参数，需换算到弧长后才能比较同一指标。

| 方案 | 曲率或构造 | 接点与形状取舍 |
| --- | --- | --- |
| 标准胶囊（`CircleShape`） | 直边 $0$，半圆 $1/R_0$ | G1，保留完整半圆和最长直边。适合近圆、微型和竖向轮廓 |
| 标准圆角矩形（`RoundedCornerShape`，等横纵半径） | 直边与四分之一圆弧 | G1。用 $R_{0,\mathrm{in}}=R_{0,\mathrm{out}}-p$ 可同时保持圆弧同形、同心和等距 |
| 超椭圆 / Squircle | 典型式为 $\lvert x/a\rvert^n+\lvert y/b\rvert^n=1$ | 适合整体柔化圆角矩形。直接拉长超椭圆会失去真直边，典型 $n>2$ 时主轴端点曲率为零，端帽会显得更平 |
| Miuix Squircle Path | 直边与每角一段三次贝塞尔 | 角部空间充足时按固定控制柄比例缩放，接近胶囊时向圆过渡。每个矩形最多四个 `cubicTo`，轮廓构建成本低 |
| 常见单段 G2 三次贝塞尔肩 | 采用 $c=R_a\tan(\alpha/2)$、$a=2b$ | 每肩一个 `cubicTo`，保留圆弧。30° 样例曲率先升至约 $1.186/R_a$，再回落至 $1/R_a$ |
| 单调三次贝塞尔肩 | 采用 $c=mR_a\tan\alpha$、$a=(9m-4)b$，项目试用 $m=0.58$ | 每肩一个 `cubicTo`，直边端 G2、圆弧端 G3。中等肩角成本低，肩角增大时所需直边空间增长较快 |
| Clothoid（回旋曲线） | $f(t)=t$ | G2，峰值梯度 $1.00\times$。同角度下较紧凑，肩两端仍有曲率梯度阶跃 |
| **Bloss** | $f(t)=3t^2-2t^3$ | 理论 G3，峰值梯度 $1.50\times$。四段 G2 三次拟合保留圆弧端帽 |
| 余弦缓和曲线 | $f(t)=(1-\cos(\pi t))/2$ | 理论 G3，峰值梯度 $\pi/2\approx1.57\times$。尺寸结果与 Bloss 很接近 |
| 五次 Smootherstep | $f(t)=6t^5-15t^4+10t^3$ | 理论 G4，峰值梯度 $1.875\times$。接点更高阶，转弯更集中于肩的中段 |
| 五次贝塞尔肩 | 用六个控制点约束端点几何量 | 可设计出 G3 的肩，曲率单调性取决于控制点。落到当前绘制管线仍需拟合或拆段 |

单段三次方案的控制点为 $(0,0),(a,0),(a+b,0),(a+b+c\cos\alpha,c\sin\alpha)$。两种方案均取 $b=3c^2/(2R_a\sin\alpha)$ 以匹配末端曲率。令 $a=b(9c/(R_a\tan\alpha)-4)$ 可使末端曲率导数为零。整段曲率是否单调，还需结合控制柄和角度范围判断。

### 同尺寸下的定量比较

下表固定外高 $H$ 和 75% 直边预算，比较端帽圆弧半径及用满肩角所需的最小 $W/H$。缓和曲线按各自的曲率公式积分，单调三次按 $m=0.58$ 的控制点计算，圆弧半径以 $R_0=H/2$ 为基准。

| 方案 | 30° $R_a/R_0$ | 30° 最小 $W/H$ | 38° $R_a/R_0$ | 38° 最小 $W/H$ |
| --- | ---: | ---: | ---: | ---: |
| 单调三次（$m=0.58$） | 0.968 | 1.649 | 0.937 | 1.981 |
| Clothoid | 0.957 | 1.604 | 0.933 | 1.723 |
| **Bloss** | **0.973** | **1.641** | **0.958** | **1.786** |
| 余弦 | 0.975 | 1.644 | 0.960 | 1.791 |
| 五次 Smootherstep | 0.981 | 1.657 | 0.970 | 1.814 |

30° 单段三次和 Bloss 的尺寸指标相近，符合项目早期在同一分段器上肉眼难以区分的观察。使用 38° 时，Bloss 所需的宽高比约为 `1.786`，圆弧半径仍为约 $0.958R_0$。Clothoid 在更窄的空间可用满角度，但同角度的圆弧半径更小，曲率梯度在两端有阶跃。余弦与 Bloss 的尺寸很接近，Bloss 的峰值梯度略低，曲率与切线角均可用低阶多项式表达。五次方案可进一步提高接点连续性，同时让相同肩长下的曲率增长更集中。

Bloss 可以直接约束转弯时的曲率，并在同一模型下生成圆弧、直边和两种嵌套轮廓。其解析切线角和曲率让内肩能从外肩积分直接推导。按名义半径缩放可复用控制点。四角全开时，三段和四段圆角原型分别发射 24 和 32 个 `cubicTo`。K40 上 Miuix Path 的轮廓生成成本更低，普通卡片和列表继续采用 Miuix。主观视觉收益尚未做盲测。[胶囊轮廓生成基准](102-miuix-squircle-benchmark.md) · [卡片及分段器内缩对照](#k40-卡片与分段器内缩对照)

### 嵌套策略对照

对照采用同一张 240 × 144 dp 卡片，相同外角占用 17.6 dp、24° 肩角和 6 dp 内边距。由圆角公式得到外层 $R_0\approx12.4775$ dp、$R_a\approx12.2632$ dp。下表间隙是沿外角轮廓采样到内轮廓及相邻直边的最近距离。

| 内角算法 | 内角占用 | 内弧半径 | 角部关系 | 间隙范围 |
| --- | ---: | ---: | --- | ---: |
| $P_{\mathrm{in}}=P_{\mathrm{out}}-p$，保持肩角 | 11.60 dp | 8.08 dp | 同形，肩起点对齐 | 6.00–6.65 dp |
| **$R_{0,\mathrm{in}}=R_{0,\mathrm{out}}-p$，保持肩角** | **9.14 dp** | **6.37 dp** | **同形，中央圆弧同心** | **5.90–6.00 dp** |
| 按 45° 间隙反求名义半径，保持肩角 | 9.47 dp | 6.60 dp | 同形，圆心相距约 0.34 dp | 5.95–6.00 dp |
| 法向内缩 $p$ | 11.60 dp | 6.26 dp | 中央圆弧同心，肩起点对齐，曲率剖面改变 | 约 6.00 dp |

按 45° 间隙反求时，设 $r_a=R_a/R_0=1/B$。由虚拟直角顶点到圆弧中点的对角距离为 $(\sqrt2-r_a)R_0$，而内外虚拟顶点沿对角线相距 $\sqrt2 p$。所以使对角间隙等于 $p$ 的名义半径差为
$R_{0,\mathrm{out}}-R_{0,\mathrm{in}}=p(\sqrt2-1)/(\sqrt2-r_a)$。
该做法适用于优先匹配对角间隙的比较样本。

Bloss 嵌套圆角矩形的首版规格采用名义半径缩放。生产分段器继续在停靠侧使用法向偏移。名义半径缩放在局部间隙界成立时的相对间隙差为 $1-1/B$，24° 时约 1.72%，42° 时约 5.04%。

圆角矩形的法向等距内框属于后续方案。沿用现有拟合验收范围时，每个外层正半径角都要在最终肩角下满足 $q=p/R_{a,\mathrm{out}}\le1/2$。外层本来为零半径的角由两条内移直边相交得到。正半径外角的偏移超出该范围时，需要另行定义并验证退化几何。

对仍在正则偏移范围内的一条边，设 $M_e$ 为外层两个端点的**名义半径**之和，$m_e$ 为其中正半径角的数量。每个正半径角在内层的名义半径和边上占用各减 $p$。当 $M_e>0$ 时，内边长度为 $S_e-2p$，内边原直边余量为 $S_e-M_e-(2-m_e)p$。用同样的 75% 预算得到

$$
E_{\mathrm{corner}}(\alpha)\le 1+\tfrac34\frac{S_e-M_e-(2-m_e)p}{M_e}.
$$

两端均为正半径时，内外预算相同。只有一端为正半径时，内层预算比外层多扣除一次 $p$。全零半径边直接使用直线。

## 7. 验证记录

### 已实现的胶囊

当前七项轮廓 JVM 测试覆盖密度、高度阈值、正圆、直边预算、控制柄分支、接点曲率和停靠间距。多项式与直接辛普森积分在从数值零点附近到 45° 的 451 个角度逐段对照，位置和叉积均通过 $2\times10^{-14}$ 相对容差。控制柄以约 0.1° 步长扫角，偏移比取 `0`、`0.1`、`0.2`、`0.35`、`0.5`，无偏移额外扫到 45°。扫描点均求得正控制柄，相邻归一化控制柄的改变量均小于 `0.005`。曲率测试在选定角度与偏移上每段采样 200 个区间，采样结果没有超过容差的回落或过冲。[JVM 测试](../android/miuix-design/src/test/kotlin/seeyuer/miuix/foundation/shape/SmoothCapsuleShapeTest.kt)

位置误差以高分辨率 Bloss 参考折线为基准，对 `Double` 控制点及转换后的 `Float` 控制点分别采样。停靠误差是样点到外肩参考线的距离与目标内边距之差。下表取两种表示下所测得的最大几何误差，单位为 px。

| 外轮廓高度 | 测试内边距 | 30° 肩部位置误差 | 30° 停靠间距误差 | 42° 肩部位置误差 | 42° 停靠间距误差 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 48 dp @ 2.75×（132 px） | 11 px | 0.000280 | 0.000247 | 0.000607 | 0.000524 |
| 48 dp @ 3×（144 px） | 12 px | 0.000305 | 0.000269 | 0.000658 | 0.000572 |
| 56 dp @ 4×（224 px） | 16 px | 0.000474 | 0.000427 | 0.001024 | 0.000904 |

Redmi K40 在 `201 × 48 dp` 下渲染 2、3、4 项分段器并切换至两端，校验选中状态、停靠侧与上下边距，以及选中块宽度。实际剪贴板／常用语页面在该机 440 dpi（2.75×）下，截图中心线两侧内缩均为 11 px。上表记录的是几何坐标误差。五档密度的描边、阴影与窗口帧时间见专项真机复测，主观感知未做盲测。[光栅与动画数据](102-miuix-squircle-benchmark.md#合并积分缩短求根与减段复测) · [当前算法真机复测](102-miuix-squircle-benchmark.md#预计算肩部积分与-kotlin-路径复测)

从仓库根目录重跑定向验证。仪器化测试使用独立的 `imageTest` 包，命令中的 `SERIAL` 替换为设备序列号。

~~~powershell
./scripts/gradle.ps1 :miuix-design:testDebugUnitTest :app:assembleDebug
./scripts/gradle.ps1 '-Psayin.instrumentationBuildType=imageTest' :app:assembleImageTest :app:assembleImageTestAndroidTest
adb -s SERIAL install -r -t android/app/build/outputs/apk/imageTest/app-imageTest.apk
adb -s SERIAL install -r -t android/app/build/outputs/apk/androidTest/imageTest/app-imageTest-androidTest.apk
adb -s SERIAL shell am instrument -w -e class seeyuer.sayin.ui.SmoothCapsuleInstrumentedTest,seeyuer.sayin.ui.SmoothCapsuleFrameInstrumentedTest seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner
~~~

### 圆角矩形的验证范围

嵌套卡片的几何数据来自四段 Bloss 肩与圆弧的离线复算。复算按 0.01° 扫描 0°–42°，检查延伸比单调性及圆弧两端接点，并用 10,000 组边长、半径和内边距检查内外层基准半径约束。

实现新增 7 项 JVM 测试。0°–42° 以 0.1° 步长对照直接辛普森积分与 Newton 求解，2,000 组随机嵌套尺寸检查两层直边预算和正半径角的公共圆心。定向样本覆盖 RTL、分组列表零半径角、整体阈值、薄内框、内角归零、极窄内边限制和非正尺寸。[圆角矩形 JVM 测试](../android/miuix-design/src/test/kotlin/seeyuer/miuix/foundation/shape/SmoothRoundedCornerShapeTest.kt)

Redmi K40（API 33，2.75×）验证了原生路径命令、RTL 裁剪、非对称普通圆角回退，以及内外描边和外层阴影。所测轮廓各只有一个闭合子路径，每个正半径角包含一段圆弧和八段三次曲线。Skia 的严格凸性标志在部分样本会因理论共线的控制柄转为 `Float` 后出现微小反向而返回 `false`。真机检查用外框最大坐标的 4 ULP 约束控制多边形反向分量，并单独验证实际裁剪和绘制。[嵌套卡片真机截图](../target/squircle-comparison/rounded-implementation/k40/nested-rounded-card.png) · [真机记录](../target/squircle-comparison/rounded-implementation/k40.txt)

本轮 `:miuix-design:testDebugUnitTest` 共 16 项通过，隔离 `imageTest` 上的两项圆角专项和五项既有胶囊专项均通过。胶囊定宽滑动为 `0/225` 超时帧，边滑动边改尺寸为 `2/292`。`:app:assembleDebug` 构建通过，在 K40 覆盖安装 `seeyuer.sayin` 后确认 `MainActivity` 在前台。圆角测试夹具和设备执行日志位于 `target/squircle-comparison/rounded-implementation/`。

下节的 K40 性能数据采用等半径的测试原型，用于评估三段和四段的取舍。

### K40 卡片与分段器内缩对照

2026-12-08，Redmi K40、API 33、2.75× 密度、竖屏，在隔离 `imageTest` 包运行。既有 `:miuix-design:testDebugUnitTest` 共 9 项通过，K40 共 5 项通过，包含嵌套卡片截图、分段器内缩截图、轮廓 CPU、卡片窗口帧时间和生产 `SegmentSelector` 两侧停靠回归。

**卡片**使用 240 × 144 dp 外框和 6 dp 内边距，Miuix Path、三段和四段 Bloss 使用相同外角部占用 17.6 dp、内角部占用约 9.14 dp，以及相同描边、填充和阴影。Bloss 取 24°，控制点在计时前准备。三段节点为 `0 / 10 / 28 / 48`。离线在 0.001°、0.05° 和 0.1°–24° 的 0.1° 网格检查曲率驻点。三段的 Float 位置误差约 0.000134 px，四段约 0.000090 px。本轮 42° 诊断样本的三段过冲约为 $6.8\times10^{-5}/R_a$，三段候选的适用角度为本轮验证的 24° 以内。

| 卡片测量 | Miuix Path | Bloss 三段 | Bloss 四段 |
| --- | ---: | ---: | ---: |
| 固定尺寸轮廓 CPU 中位数（µs/次） | 4.93 | 10.59 | 12.36 |
| 64 种尺寸轮廓 CPU 中位数（µs/次） | 4.11 | 9.77 | 11.48 |
| 定尺寸滚动，两轮帧时间 p95（ms） | 3.88–8.12 | 3.26–3.87 | 3.24–3.47 |
| 定尺寸滚动，超时帧 | 0/560 | 0/560 | 0/560 |
| 滚动中持续调整宽度，两轮 p95（ms） | 16.30–22.04 | 20.93–23.48 | 22.74–23.42 |
| 滚动中持续调整宽度，超时帧 | 51/519 | 94/511 | 107/501 |

每组帧测试使用 16 张等高、带描边和阴影的卡片，按 Miuix、三段、四段、四段、三段、Miuix 的顺序运行，每轮预热约 0.7 秒后采样约 2.4 秒。持续变宽是压力样本。三段比四段节省约 14%–15% 的轮廓 CPU，两个轮廓的截图在 309,760 个像素中有 576 个产生差异，峰值为 17/255，2 个超过 16/255。Miuix 与四段有 5,989 个像素产生差异，峰值 85/255。三段可以作为 24° 以内的 Bloss 卡片候选，普通卡片及列表继续使用 Miuix。[卡片截图](../target/squircle-comparison/shape-decision/card-comparison-k40.png)

**分段器**对照保持轨道、肩角预算、整数物理像素内缩、选中块尺寸及浅色阴影相同，仅切换选中块的轮廓算法。覆盖 201 / 300 dp 轨道宽度、2–4 项以及左端、中间和右端，共 27 组。轮廓夹具调用生产胶囊路径，生产组件的布局和停靠另由现有测试验证。通道差峰值为 26/255，差异集中在选中块边缘。两次运行的 57 张对照截图逐像素一致。该测量未进行感知盲测。

| 选中块轮廓 CPU 中位数（µs/次） | 法向内缩 | 同角名义半径缩放 |
| --- | ---: | ---: |
| 满角重建 | 9.47 | 6.51 |
| 宽度预算缩角 | 10.39 | 11.14 |

同角缩放在满角可复用单位控制点。缩角时两种方案都要重算肩与控制柄，本轮两次 CPU 计时均未观察到缩放优势。既有定宽滑动实测为零次轮廓重建，因此保留生产分段器的法向内缩。[分段器截图](../target/squircle-comparison/shape-decision/segment-comparison-k40.png) · [定宽滑动的重建次数](102-miuix-squircle-benchmark.md#分段器共享外肩几何实验)

本机复测材料收在 `target/squircle-comparison/shape-decision/`。从仓库根目录运行 `python target/squircle-comparison/shape-decision/check_card.py` 可复算离线拟合及驻点。设备已有 `imageTest` 主包时，执行 `./target/squircle-comparison/shape-decision/run_device.ps1 -DeviceSerial SERIAL` 编译临时夹具并安装测试 APK。`k40.txt` 记录像素差、CPU 与每轮帧指标，`instrumentation.txt` 记录本次测试结果。

### 数值边界回归与 LazyColumn 滚动

同一条 K40 原生凸性断言检查高度 48、100、132、224 px，以及五种接近正圆的宽高比。旧包的 20 个样本均返回 `isConvex = false`。加入纵向深度判据后，20 个样本均走原生圆角并通过断言。该结果覆盖这组近零肩角样本。其余胶囊仍用既有光栅、描边和阴影用例验证。JVM 测试由 16 项增至 20 项，新增非法输入、极小预算、嵌套坍缩和 Float 满边半径回归。隔离包在 K40 通过 9 项专项。[旧包原生凸性记录](../target/squircle-comparison/bloss-audit-update/old-near-zero-log.txt) · [新包设备日志](../target/squircle-comparison/bloss-audit-update/device-log.txt)

另使用固定 88 dp 高的四角卡片滚动 `LazyColumn`，匹配角部占用，使用相同裁剪内容及 1 dp 描边。每轮预热 0.8 秒，采样约 2.4 秒，顺序为 Miuix、Bloss、Bloss、Miuix。

| Shape | 两轮 p95 范围 | 超时帧 |
| --- | ---: | ---: |
| Miuix Path | 5.66–7.11 ms | 1/581 |
| 四段 Bloss | 5.77–6.86 ms | 0/582 |

这是 K40 上定尺寸裁剪滚动的数据。两组范围有重叠，现有数据不足以支持增加 Shape 缓存或修改路径发射。变尺寸压力结果见上一节。本地专项夹具、构建日志与设备原始记录位于 `target/squircle-comparison/bloss-audit-update/`。
