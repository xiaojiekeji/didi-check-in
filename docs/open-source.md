# 工程结构与开源说明

## 1. 这份源码是什么状态

这个 App 从 0 开始手写，中途有一版为了找回旧行为，用 jadx/r8 把旧 APK 反编译后覆盖进了工程，
于是 `CheckinAccessibilityService.java` 里残留了一批只有反编译器才会生成的痕迹：

- `public static /* synthetic */ void $r8$lambda$xxxx(CheckinAccessibilityService s, ...)` 桥接方法
- `static /* bridge */ boolean m49$$Nest$fgetabortRequested(CheckinAccessibilityService s)` 类 nest-mate 访问器
- `private /* synthetic */ void lambda$gotoCouponPage$10(...)` 这种机器命名的方法
- `/* loaded from: classes3.dex */`、`// from class: ...$$ExternalSyntheticLambdaNN` 注释
- 一个单独的 `CheckinAccessibilityService$$ExternalSyntheticLambda11.java`（只有一个 `run()` 的合成类）

**现在这些已经完全清掉了**，做法是机械还原、不改任何行为：

| 反编译残留 | 还原成 |
|---|---|
| `$r8$lambda$Xxx(recv, a, b)` | `recv.handleXxx(a, b)`（原名 `lambda$<外层方法>$n` 按语义重命名） |
| `m49$$Nest$fgetbusy(recv)` | `recv.busy`（内部类本来就能直接访问外部类私有成员） |
| `m57$$Nest$fputocrBusy(recv, v)` | `recv.ocrBusy = v` |
| `m61$$Nest$mfinish(recv, i, s)` | `recv.finish(i, s)` |
| `new CheckinAccessibilityService$$ExternalSyntheticLambda11(this)` | `() -> this.grabCoupons()` |
| 各类 `/* loaded from */`、`// from class:` 注释 | 删除 |

清理脚本保留在 `tools/strip_decompile_residue.py` 与 `tools/strip_decompile_residue2.py`，
可复核当时是怎么搬的（对当前代码已经是空转）。

复核命令：

```bash
grep -rn 'ExternalSynthetic\|\$r8\$\|\$\$Nest\$\|loaded from:\|// from class:' app/src --include=*.java
# 应该没有任何输出
```

## 2. 目录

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

## 3. 构建

```bash
export JAVA_HOME=<jdk17> ANDROID_HOME=<android-sdk>
gradle assembleRelease          # 需要 Gradle 8.7
```

依赖：

- `onnxruntime-android`：仓库内 `app/libs/onnxruntime-android-1.17.1.aar` 存在时用本地 aar，
  否则回落到 Maven `com.microsoft.onnxruntime:onnxruntime-android:1.17.1`（见 `app/build.gradle`）。
- OCR 模型已随仓库提供（`app/src/main/assets/ocr/`），无需联网下载。

签名：`keystore/didi-check-in.p12`（公开的固定签名，仅用于覆盖安装不丢数据；介意的话换成自己的）。

## 4. 许可

- 本工程代码：MIT（`LICENSE`）
- 第三方组件/模型：见 `NOTICE.md`

## 5. 边界

- 只做「本机无障碍点击 + 本机 OCR」，不抓包、不逆向目标 App、不伪造接口请求。
- 所有数据留在本机；日志上传是可选项，默认关闭。
