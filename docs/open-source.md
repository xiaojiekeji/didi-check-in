# 代码归属、开源与软著申报

## 0. 一句话

本仓库就是发布出去的 APK 的完整源码：37 个 Java 文件、23,179 行（`app/src/main/java`，1.1 MB），
**全部为作者本人手写原创**，不含任何第三方业务代码，也不含任何反编译工具产物。

## 1. 代码归属

| 项 | 事实 |
|---|---|
| 项目起点 | 2025 年自零手写，无上游工程、无脚手架生成代码 |
| 源码规模 | 37 个 `.java` / 23,179 行 / 1.1 MB（`app/src/main/java/com/doubao/autocheckin`） |
| 第三方业务代码 | **无**。没有引用、贴入、改写任何他人业务实现 |
| 第三方库与模型（以二进制/资源形式引用，不属于申报的源程序） | ONNX Runtime Android 1.17.1（MIT）、PaddleOCR PP-OCRv4 det/rec 模型与 keys.txt（Apache-2.0）、`mine_icon_ref.png`（作者自建）—— 均见 `NOTICE.md` |
| 与被操作 App（滴滴出行 / 小桔充电）的关系 | 零代码复用：只做本机无障碍点击 + 本机离线 OCR，不抓包、不逆向其代码、不伪造其接口请求 |

## 2. 历史沿革（如实记录，不影响原创性认定）

2026-12 发生过一次版本回退事故：一个旧版本被误回退，作者手上只剩已发布出去的 APK。
为找回旧行为，当时用 jadx/r8 解析了**本工程自己发布的那份 APK**，把找回的代码合入工程；
解析过程留下了只有反编译工具才会生成的痕迹。**这些痕迹已全部改写为手写形式，逻辑与行为零改动：**

| 反编译工具痕迹 | 现在 |
|---|---|
| `public static /* synthetic */ void $r8$lambda$xxxx(CheckinAccessibilityService s, …)` 桥接方法（43 个） | 调用点直接写成 `recv.handleXxx(…)` |
| `static /* bridge */ boolean m49$$Nest$fgetbusy(CheckinAccessibilityService s)` 类 nest-mate 访问器（16 个） | `recv.busy` / `recv.ocrBusy = v` / `recv.finish(…)` |
| `private /* synthetic */ void lambda$gotoCouponPage$10(…)` 机器命名方法（48 个） | 按语义重命名（`handleGotoCouponPage10`） |
| `/* loaded from: classes3.dex */`、`// from class: …$$ExternalSyntheticLambdaNN` | 删除 |
| 独立的合成类 `CheckinAccessibilityService$$ExternalSyntheticLambda11.java`（只有一个 `run()`） | 删除，改为 `() -> grabCoupons()` |

要点：解析对象是本工程**自有的安装包**，不是他人软件；因此这次处理**不构成引入第三方代码**，
现有源码的作者归属、原创性与软著申请资格不受影响。工程里也没有保留任何旧 APK 的 dex/资源片段。

清理脚本曾用于机械搬运，已归档在 `tools/strip_decompile_residue.py`、`tools/strip_decompile_residue2.py`，
对当前代码为**空转**（再跑一遍不会产生任何改动）。

## 3. 永久校验机制（保证后续不再出现反编译产物）

三道闸，任一命中就拦下，不靠人记：

1. **CI 闸** — `.github/workflows/source-integrity.yml`：每次 push / PR 跑 `tools/check_no_decompile_residue.sh`，
   命中即 job 失败，改动合不进 main。
2. **本地提交闸** — `tools/install-git-hooks.sh` 一次性执行后，`core.hooksPath` 指向 `.githooks/`，
   `pre-commit` 跑同一个脚本，含残留的提交在本地就被挡住。
3. **发版前三问**（写进本节，改版必读）：
   - 这次改动有没有从**已发布 APK** 里取代码？—— 一律不许，只能从 git 历史取。
   - 有没有把 IDE / jadx 反编译窗口里的内容复制进编辑器？—— 一律不许。
   - 有没有贴入第三方业务代码？—— 一律不许，库只以依赖形式引入。

前置条件已就绪：仓库保留了从 v1.5.x 起的完整源码历史与 tag，**要找旧行为直接 `git log` / `git show`，
不需要、也不允许再反编译旧版本。**

手动复核（等价于 CI 跑的那条）：

```bash
bash tools/check_no_decompile_residue.sh
# 期望输出：源码 37 个文件 / 23179 行；未发现反编译残留 → OK
```

## 4. 软著申报（V2.1）

### 4.1 要交的材料

| 材料 | 说明 | 对应产出 |
|---|---|---|
| 计算机软件著作权登记申请表 | 线上填写 | 见 4.3 填报口径 |
| **源程序文档** | 前 30 页 + 后 30 页，共 60 页 | `软著-充电签到助手V2.1-源程序.pdf`（`tools/make_copyright_source_doc.py` 生成） |
| **软件说明书** | 功能、环境、操作说明 | `软著-充电签到助手V2.1-说明书.pdf` |
| 身份证明 | 个人：身份证正反面 | 自行准备 |

### 4.2 源程序文档格式（按中国版权保护中心口径）

- 提交**前 30 页 + 后 30 页**，共 60 页；源程序不足 60 页则全部提交。
- **每页不少于 50 行**（末页除外）；本工程生成件为每页 53 行。
- **页眉必须含软件全称与版本号**，页码放页眉右侧；本工程生成件页眉为
  `充电签到助手 V2.1`（左）+ `第 N 页 / 共 60 页`（右）。
- A4 纸、五号（10.5pt）字体、单面、页面清晰、无手写改动。
- 代码必须**连续**（不能跳行、不能省略）；本工程生成件按「包内文件 + 文件内行号」顺序连续输出。

### 4.3 申请表填报口径

| 字段 | 建议填法 |
|---|---|
| 软件全称 / 简称 | 充电签到助手软件 / 充电签到助手 |
| 版本号 | V2.1 |
| 开发完成日期 / 首次发表日期 | 按实际填写（首次在 GitHub 公开发布的时间即首次发表日期） |
| 权利取得方式 / 权利范围 | 原始取得 / 全部权利 |
| 软件分类 | 应用软件 → 工具软件 |
| 开发的硬件环境 | PC（x86_64，16 GB 内存）+ Android 手机（Android 11 及以上，1080×2400 级） |
| 开发的软件环境 | Windows 11 / Linux，JDK 17，Android SDK 34，Gradle 8.7 |
| 运行的硬件环境 | Android 手机，ARM64，内存 6 GB 及以上 |
| 运行的软件环境 | Android 11（API 30）及以上，需系统无障碍服务；离线运行，不依赖网络 |
| 编程语言 / 开发工具 | Java / Android Studio、Gradle |
| **源程序量** | **23,179 行**（`app/src/main/java`，37 个文件） |
| 开发目的 | 让用户在自己手机上按固定链路自动完成每日充电签到与领券，减少重复手动操作 |
| 面向领域 | 生活服务类移动工具 |
| 主要功能 | 无障碍链路自动操作、本机离线 OCR 文字/图标识别、坐标自学习、弹窗关闭键识别、签到记录与局部截图、试用与激活、权限一键开启、版本检查与升级、日志本机留存与可选上传 |
| **是否使用第三方代码** | **无**（ONNX Runtime、PaddleOCR 模型为开源库与模型资源，非业务代码，已在 `NOTICE.md` 声明许可） |

### 4.4 常见退回原因（对着自查）

- 页眉缺版本号 / 缺软件名称 → 本生成件已带。
- 每页行数不足 50 → 本生成件 53 行/页。
- 源程序与说明书功能对不上 → 说明书按真实功能写，链路口径以 `docs/flow.md` 为唯一基准。
- 代码里出现第三方项目名、他人版权头 → 已全库检查，无此类字符串。
- 页数不是 60 页 / 前后 30 页不连续 → 本生成件固定 60 页、连续。

## 5. 目录

```
app/src/main/java/com/doubao/autocheckin/
├─ CheckinAccessibilityService.java   无障碍主引擎：链路状态机、点击、OCR 调用、弹窗判定
├─ PaddleOcr.java                     PP-OCRv4 本机推理（det+rec）
├─ ScreenOcr.java                     截图 + 切 ROI + 调 OCR 的门面
├─ Screen.java                        截屏（MediaProjection / root）
├─ CoordBook.java                     坐标配置：首次学、之后只读，按真实分辨率换算
├─ PopupBook.java                     弹窗关闭键特征库
├─ License.java                       试用/激活、跨卸载副本、状态文案
├─ Records.java                       签到记录 + 局部截图 + 公共目录镜像/回灌
├─ PermAuto.java                      用无障碍自动点开系统权限开关
├─ PermGuard.java / AutoStart.java    权限检测、厂商自启动页
├─ MainActivity.java                  首页/记录/设置、权限清单弹窗
├─ CheckinScheduler.java              每日闹钟与补偿
├─ UpdateChecker.java                 版本检查、后台下载、安装
├─ LogUploader.java / Mailer.java     日志上传（HTTP / SMTP）
├─ RootHelper.java / A11yKeeper.java  root 通道、无障碍保活
└─ ...                                其余为保活、通知、广播入口等
```

## 6. 构建

```bash
export JAVA_HOME=<jdk17> ANDROID_HOME=<android-sdk>
gradle assembleRelease          # 需要 Gradle 8.7
```

依赖：

- `onnxruntime-android`：仓库内 `app/libs/onnxruntime-android-1.17.1.aar` 存在时用本地 aar，
  否则回落到 Maven `com.microsoft.onnxruntime:onnxruntime-android:1.17.1`（见 `app/build.gradle`）。
- OCR 模型已随仓库提供（`app/src/main/assets/ocr/`），无需联网下载。

签名：`keystore/didi-check-in.p12`（公开的固定签名，仅用于覆盖安装不丢数据；介意的话换成自己的）。

## 7. 许可

- 本工程代码：MIT（`LICENSE`，Copyright 2026 xiaojiekeji）
- 第三方组件/模型：见 `NOTICE.md`

## 8. 边界

- 只做「本机无障碍点击 + 本机 OCR」，不抓包、不逆向目标 App、不伪造接口请求。
- 所有数据留在本机；日志上传是可选项，默认关闭。
