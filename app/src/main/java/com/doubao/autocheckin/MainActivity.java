package com.doubao.autocheckin;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.content.ContentUris;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityManager;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    public static final String EXTRA_FROM_REMIND = "from_remind";

    private static final int COLOR_OK = Color.parseColor("#0F766E");
    private static final int COLOR_SKIP = Color.parseColor("#1D4ED8");
    private static final int COLOR_WARN = Color.parseColor("#B45309");
    private static final int COLOR_FAIL = Color.parseColor("#B91C1C");
    private static final int COLOR_MUTED = Color.parseColor("#6B7280");
    /** iOS 风格状态卡里的深蓝字。 */
    private static final int COLOR_STATE_BLUE = Color.parseColor("#2F54A8");

    private TextView statusAccessibility;
    private TextView statusBattery;
    private TextView tvNextRun;
    private TextView tvLog;
    private TextView tvTodayStatus;
    private TextView tvTodayDetail;
    private TextView tvStreak;
    private TextView tvCoupon;
    private TextView tvExpiring;
    private TextView tvExpiringDate;
    private TextView tvCurVer;
    private TextView tvUpdateStatus;
    private LinearLayout llRecords;
    private TimePicker timePicker;
    private TimePicker remindPicker;
    private EditText etPackage;
    private EditText etPin;
    private CheckBox cbShowPin;
    private TextView tvPinHint;
    private CheckBox cbEnabled;
    private CheckBox cbRemind;
    private CheckBox cbHideRecents;
    private TextView tvA11yTip;

    /** 记录页最多画多少行（同一天多轮时不至于一次建上百张卡片） */
    private static final int MAX_RECORD_ROWS = 30;

    private static final int TAB_HOME = 0;
    private static final int TAB_RECORDS = 1;
    private static final int TAB_SETTINGS = 2;
    private int currentTab = TAB_HOME;

    private ScrollView pageHome;
    private ScrollView pageRecords;
    private ScrollView pageSettings;
    private BlurBackdropView blurBackdrop;
    private ImageView ivTabHome;
    private ImageView ivTabRecords;
    private ImageView ivTabSettings;
    private TextView tvTabHome;
    private TextView tvTabRecords;
    private TextView tvTabSettings;
    private TextView tvRunState;
    private TextView tvRunDesc;
    private TextView tvPermList;
    private TextView tvRunVer;
    /** 2.1.430：记录页顶部「授权副本：Documents 已于 HH:mm 备份」。 */
    private TextView tvLicCopy;
    private TextView tvPermAcc;
    private TextView tvPermBatt;
    private TextView tvPermNotify;
    private TextView tvPermStore;
    /** 2.1.154：存储权限自动申请节流（同一次运行最多自动弹一次，用户拒绝后不再骚扰） */
    private static long storeAskAt = 0L;
    private LinearLayout cardRun;
    private volatile long accWriteAt = 0L;
    private LinearLayout badgeState;
    private TextView tvBadgeMark;
    private LinearLayout tabHomeBox;
    private LinearLayout tabRecordsBox;
    private LinearLayout tabSettingsBox;

    private boolean receiverRegistered;
    private boolean dialogShowing;
    /** 2.1.409：上次看到的两项权限状态，用于回前台时判断「刚开完权限」并立刻校准。 */
    private String permSnapshot = "";
    /** 2.1.414：首页常驻的权限清单弹窗（缺项期间一直留着，全齐才关）。 */
    private AlertDialog permDialog;
    /** 2.1.81：停在付费墙时，App 只渲染这一页，后面的加载/排程/弹窗一律不跑。 */
    private boolean lockScreen;

    private final Handler handler = new Handler(Looper.getMainLooper());
    // 2.1.222：后台小线程池，专跑「读日志/读记录」这类磁盘活，别占主线程
    private final java.util.concurrent.ExecutorService bgIo =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ui-bg");
                t.setDaemon(true);
                return t;
            });
    /** 记录文件/日志文件的「大小+修改时间」指纹：没变就不重建界面 */
    private long recFp = -1L;
    private long logFp = -1L;

    private final Runnable autoRefresh = new Runnable() {
        @Override
        public void run() {
            // 2.1.222：每 5 秒只做轻量的状态刷新；记录页/日志页各自可见时、
            // 且文件确实变了才重建，避免「整页删了重建 + 整本日志重新解析」把界面拖卡。
            refreshStatus();
            refreshToday();
            if (currentTab == TAB_RECORDS) {
                loadRecordsIfChanged();
            } else if (currentTab == TAB_SETTINGS) {
                loadLogIfChanged();
            }
            handler.postDelayed(this, 5000);
        }
    };

    private final BroadcastReceiver resultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !CheckinAccessibilityService.ACTION_RESULT.equals(intent.getAction())) {
                return;
            }
            if (intent.getBooleanExtra("refresh_coupons", false)) {
                // 抓完券：首页「即将过期」的 N 立刻跟上
                renderCoupons();
            }
            int status = intent.getIntExtra(CheckinAccessibilityService.EXTRA_STATUS, 0);
            String msg = intent.getStringExtra(CheckinAccessibilityService.EXTRA_MSG);
            refreshToday();
            loadRecords();
            loadLog();
            if (status == CheckinAccessibilityService.R_STOP) {
                // 手动停止：只静默刷新界面，不弹窗、不提示
                return;
            }
            if (status == 1 || status == 2) {
                toast(status == 1 ? "打卡成功：" + msg : "今天已签到：" + msg);
            } else {
                showFailDialog(msg);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 2.1.350（开屏预加载）：开 App 就把 OCR 引擎预热好，开跑第一帧不再等模型加载。
        try {
            ScreenOcr.warmup(this);
        } catch (Throwable ignored) {
        }
        // 2.1.172：首次启动软件时静默关掉系统的「口袋防误触」页（nubia：zgesture_touch_disable_mode）。
        // 否则锁屏/息屏自动签到被该页挡住时，整屏触摸都被系统拦掉，点哪都没反应。
        try {
            PocketGuard.apply(this);
        } catch (Throwable ignored) {
        }
        // 2.1.136：后台拉起滴滴会被系统拦，先由无障碍服务起这个中转页（前台），
        // 再由它把滴滴拉到前台，然后自己立刻退出 —— 用户看不到这一下。
        final String hopPkg = getIntent() == null ? null : getIntent().getStringExtra("launch_target_pkg");
        if (hopPkg != null && !hopPkg.isEmpty()) {
            try {
                android.content.Intent t = getPackageManager().getLaunchIntentForPackage(hopPkg);
                if (t != null) {
                    t.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    startActivity(t);
                }
            } catch (Throwable ignored) {
            }
            finish();
            return;
        }
        // 打开 App 时不要出现系统灰色预览/快照帧：窗口底色直接刷成页面底色
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(0xFFEFF3FB));
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                setRecentsScreenshotEnabled(false);
            } catch (Throwable ignored) {
            }
        }
        setContentView(R.layout.activity_main);
        // 2.1.154（用户口径）：手机存储权限默认就绪 —— 坐标配置存档、购买激活记录都落在手机存储，
        // 所以付费墙阶段也要先把它拿到手。
        ensureStorageOnLaunch();
        // 2.1.409（用户口径）：卸载重装后内部记录没了，先把公共目录里的记录/截图回灌回来再刷新界面
        try {
            Records.restoreFromPublic(this);
        } catch (Throwable ignored) {
        }
        // 2.1.409（用户口径）：启动就强制引导「所有文件访问」+「修改系统设置」，
        // 这两项不齐，试用天数与签到记录就保不住
        ensureCorePermissions();
        // 2.1.388：机器码优先取 IMEI，先把读电话状态的权限要到手（系统不给也只会退回硬件锚点，不影响用）
        requestImeiPermissionOnce();
        // 2.1.81（用户口径）：没点过试用 / 试用用完 / 到期 → 只留付费墙，
        // 不刷记录、不弹「今天还没打卡」、不起保活、不查升级、不排程。
        License.State gate = License.state(this);
        if (!gate.canRun()) {
            lockScreen = true;
            showActivationPage(gate, false);
            // 2.1.86：重装后授权记录可能还没读到，先隔几秒重读一次授权记录；
            // 读到有效记录就直接解锁进主页，不会把已购买的用户卡在付费墙上。
            startLicenseRecheck();
            // 付费墙也不能把升级堵死：后台照常查一次新版本（有新版会静默下载）
            try {
                UpdateChecker.silentCheck(this, null);
            } catch (Throwable ignored) {
            }
            return;
        }
        ShotArchive.pruneIfDue(this);
        // 启动后偶发一层灰（ROM 后台模糊/首帧合成没跟上）：主动重绘两次把它刷掉
        final android.view.View deco = getWindow().getDecorView();
        deco.postDelayed(deco::invalidate, 120);
        deco.postDelayed(deco::invalidate, 420);
        Notifier.init(this);

        statusAccessibility = findViewById(R.id.statusAccessibility);
        statusBattery = findViewById(R.id.statusBattery);
        tvNextRun = findViewById(R.id.tvNextRun);
        tvLog = findViewById(R.id.tvLog);
        tvTodayStatus = findViewById(R.id.tvTodayStatus);
        tvTodayDetail = findViewById(R.id.tvTodayDetail);
        tvStreak = findViewById(R.id.tvStreak);
        tvCoupon = findViewById(R.id.tvCoupon);
        tvExpiring = findViewById(R.id.tvExpiring);
        tvExpiringDate = findViewById(R.id.tvExpiringDate);
        // 点「即将过期」卡：按完整签到流程跑一遍（唤醒/解锁/冷启动/签到/截图），
        // 流程结束时自动返回「我的」→ 点「优惠券」→ 取列表最上面一行的到期日刷新 N
        findViewById(R.id.cardExpiring).setOnClickListener(v -> {
            CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
            if (svc != null && svc.isBusy()) {
                toast("签到流程正在跑，等这轮结束会自动刷新优惠券");
                return;
            }
            toast("开始跑完整签到流程，结束后自动刷新优惠券");
            runNow("刷新优惠券");
        });
        tvCurVer = findViewById(R.id.tvCurVer);
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus);
        if (tvUpdateStatus != null) {
            tvUpdateStatus.setText("打开 App 会自动检查：有新版本就后台静默下载，装完记录和配置都保留");
        }
        if (tvCurVer != null) {
            tvCurVer.setText("当前版本 " + verName());
        }
        llRecords = findViewById(R.id.llRecords);
        timePicker = findViewById(R.id.timePicker);
        remindPicker = findViewById(R.id.remindPicker);
        etPackage = findViewById(R.id.etPackage);
        etPin = findViewById(R.id.etPin);
        cbShowPin = findViewById(R.id.cbShowPin);
        tvPinHint = findViewById(R.id.tvPinHint);
        cbEnabled = findViewById(R.id.cbEnabled);
        cbRemind = findViewById(R.id.cbRemind);
        cbHideRecents = findViewById(R.id.cbHideRecents);

        timePicker.setIs24HourView(true);
        remindPicker.setIs24HourView(true);
        setPicker(timePicker, Config.hour(this), Config.minute(this));
        setPicker(remindPicker, Config.remindHour(this), Config.remindMinute(this));

        etPackage.setText(Config.targetPackage(this));
        initPinField();
        cbEnabled.setChecked(Config.isEnabled(this));
        cbRemind.setChecked(Config.isRemindEnabled(this));
        tvA11yTip = findViewById(R.id.tvA11yTip);
        if (tvA11yTip != null) {
            tvA11yTip.setText("无障碍保活：进程被杀、或十几天没打开 App，也会自动把无障碍拉回开启。\n"
                    + "想让它自己恢复，用电脑 adb 授权一次即可（只需一次）：\n"
                    + A11yKeeper.adbGrantHint(this)
                    + (A11yKeeper.hasWriteSecure(this) ? "\n（已授权，可自愈）" : "\n（当前未授权，只能靠系统自愈）"));
        }
        cbHideRecents.setChecked(Config.hideFromRecents(this));
        cbHideRecents.setOnCheckedChangeListener((btn, checked) -> {
            Config.setHideFromRecents(this, checked);
            applyRecentsVisibility(checked);
        });
        applyRecentsVisibility(Config.hideFromRecents(this));

        // 三个页面 + 底部导航
        pageHome = findViewById(R.id.pageHome);
        pageRecords = findViewById(R.id.pageRecords);
        pageSettings = findViewById(R.id.pageSettings);
        ivTabHome = findViewById(R.id.ivTabHome);
        ivTabRecords = findViewById(R.id.ivTabRecords);
        ivTabSettings = findViewById(R.id.ivTabSettings);
        tvTabHome = findViewById(R.id.tvTabHome);
        tvTabRecords = findViewById(R.id.tvTabRecords);
        tvTabSettings = findViewById(R.id.tvTabSettings);
        tvRunState = findViewById(R.id.tvRunState);
        tvRunDesc = findViewById(R.id.tvRunDesc);
        tvPermList = findViewById(R.id.tvPermList);
        tvRunVer = findViewById(R.id.tvRunVer);
        tvLicCopy = findViewById(R.id.tvLicCopy);
        tvPermAcc = findViewById(R.id.tvPermAcc);
        tvPermBatt = findViewById(R.id.tvPermBatt);
        tvPermNotify = findViewById(R.id.tvPermNotify);
        // 2.1.154（用户口径）：手机存储权限要默认拿到 —— 坐标配置存档 + 激活记录都靠它
        tvPermStore = findViewById(R.id.tvPermStore);
        // 2.1.97（用户口径）：状态卡这三格点下去，跳转跟设置页三个按钮完全一致 ——
        // 无障碍去系统无障碍列表、电池优化去系统白名单确认框、通知去通知授权。
        if (tvPermAcc != null) {
            tvPermAcc.setOnClickListener(v ->
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        }
        if (tvPermBatt != null) {
            tvPermBatt.setOnClickListener(v -> requestIgnoreBattery());
        }
        if (tvPermNotify != null) {
            tvPermNotify.setOnClickListener(v -> requestNotifications());
        }
        if (tvPermStore != null) {
            // 跳转逻辑与「通知」一致：点一下直接去系统授权页
            tvPermStore.setOnClickListener(v -> toast(Pub.where(this)));
        }
        // 2.1.96：cardRun 的点击绑定原来写在这里，但 cardRun 是下面才 findViewById 的，
        // 那时还是 null，监听器等于从来没挂上（点卡片空白处毫无反应）。挪到赋值之后绑。
        cardRun = findViewById(R.id.cardRun);
        if (cardRun != null) {
            // 2.1.95（用户口径）：整张状态卡（含空白处）点开就是付费墙，
            // 「试用中 / 月卡会员」随时能买能续，不再被「无障碍没开」拦在前面。
            cardRun.setOnClickListener(v -> openPaywall());
        }
        badgeState = findViewById(R.id.badgeState);
        tvBadgeMark = findViewById(R.id.tvBadgeMark);
        tabHomeBox = findViewById(R.id.tabHome);
        tabRecordsBox = findViewById(R.id.tabRecords);
        tabSettingsBox = findViewById(R.id.tabSettings);
        // 底栏磨砂玻璃：34dp 圆角交给 clipToOutline 在合成阶段裁一刀，
        // GPU 模糊只会在胶囊轮廓内溢出，四个圆角外面不会多出白色的直角
        FrameLayout barHost = findViewById(R.id.bottomBarHost);
        final float barRadius = 34f * getResources().getDisplayMetrics().density;
        barHost.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), barRadius);
            }
        });
        barHost.setClipToOutline(true);
        blurBackdrop = findViewById(R.id.blurBackdrop);
        // 滚一帧糊一帧：直接把滚动视口的内容画进来，跟着手指实时更新
        View.OnScrollChangeListener refreshBlur = (v, x, y, oldX, oldY) -> blurBackdrop.refresh();
        pageHome.setOnScrollChangeListener(refreshBlur);
        pageRecords.setOnScrollChangeListener(refreshBlur);
        pageSettings.setOnScrollChangeListener(refreshBlur);

        findViewById(R.id.tabHome).setOnClickListener(v -> switchTab(TAB_HOME));
        findViewById(R.id.tabRecords).setOnClickListener(v -> switchTab(TAB_RECORDS));
        findViewById(R.id.tabSettings).setOnClickListener(v -> switchTab(TAB_SETTINGS));
        switchTab(TAB_HOME);

        // 保活：常驻前台服务 + 15 分钟心跳，防止后台被杀导致闹钟不执行
        KeepAliveService.start(this);
        KeepAliveJobService.schedule(this);
        // 2.1.417（用户口径）：软件全程不使用 root。冷启动先做「无障碍保活」自愈：
        // ① 已在开启列表 → 不动；② 有 WRITE_SECURE_SETTINGS（adb 一次性授权）→ 直接写回；③ 都没有 → 不动。
        A11yKeeper.scheduleGuard(this);
        new Thread(() -> {
            final String accRes = A11yKeeper.ensure(this);
            runOnUiThread(() -> {
                refreshStatus();
                // 2.1.300（用户口径：那个「无障碍…」的提示一直挂在屏上关不掉）：
                // 自愈成功只在日志里留痕，不再弹任何 Toast —— Toast 关不掉、还会被截图识别当成页面文字。
                if (accRes.startsWith("acc=fixed") || accRes.startsWith("acc=rebind")) {
                    // 已写日志，界面不提示
                } else if (accRes.equals("acc=no-perm") && !isAccessibilityOn() && !isFinishing()
                        && A11yKeeper.shouldToastNoPerm(this)) {
                    toast("无障碍未开启：点首页「无障碍」格去系统里手动开启");
                }
            });
        }, "a11y-keeper").start();

        findViewById(R.id.btnAccessibility).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.btnBattery).setOnClickListener(v -> requestIgnoreBattery());
        findViewById(R.id.btnNotify).setOnClickListener(v -> requestNotifications());
        findViewById(R.id.btnSave).setOnClickListener(v -> saveConfig());
        android.widget.Button btnNow = findViewById(R.id.btnCheckinNow);
        btnNow.setText("手动执行签到");
        btnNow.setOnClickListener(v -> onRunButton());
        // 2.1.77：今天已被后台判定签到成功时，长按可以强制再跑一轮（清掉当日标记）
        btnNow.setOnLongClickListener(v -> {
            SignGuard.clearToday(this);
            toast("已清空今天的签到成功标记，立即重跑一轮");
            onRunButton();
            return true;
        });
        // 升级：有新版本后台静默下载，按钮随状态变化（检查更新 → 下载中 → 安装更新 / 已是最新）
        findViewById(R.id.btnUpdate).setOnClickListener(v -> {
            if (UpdateChecker.hasPending(this)) {
                UpdateChecker.installPending(this);
            } else {
                UpdateChecker.silentCheck(this, updateCb());
            }
        });
        // 上次点的「安装更新」如果已经装成功，这里会先把缓存包删掉并把按钮改成「已是最新」
        String justInstalled = UpdateChecker.consumeInstalled(this);
        if (justInstalled != null) {
            setUpdateButton("已是最新版本", false);
            if (tvUpdateStatus != null) {
                tvUpdateStatus.setTextColor(COLOR_OK);
                tvUpdateStatus.setText("已是最新版本（" + verName() + "）：" + justInstalled
                        + " 已安装完成，安装包已自动删除");
            }
        } else if (UpdateChecker.hasPending(this)) {
            setUpdateButton("安装更新", true);
            if (tvUpdateStatus != null) {
                tvUpdateStatus.setText("新版本 " + UpdateChecker.pendingVersion(this)
                        + " 已下载完成，点「安装更新」");
            }
        }
        handler.postDelayed(() -> {
            long last = getSharedPreferences("update_cfg", MODE_PRIVATE).getLong("checked", 0);
            if (System.currentTimeMillis() - last < 30L * 60 * 1000) {
                return; // 半小时内查过，别反复请求
            }
            UpdateChecker.silentCheck(MainActivity.this, updateCb());
        }, 4000);

        findViewById(R.id.btnRefreshRecords).setOnClickListener(v -> loadRecords());

        findViewById(R.id.btnClearRecords).setOnClickListener(v -> confirmClearRecords());
        findViewById(R.id.btnRefreshLog).setOnClickListener(v -> loadLog());
        findViewById(R.id.btnClearLog).setOnClickListener(v -> {
            Logger.clear(this);
            loadLog();
            toast("日志已清空");
        });
        // 2.1.307（用户口径）：日志可上传到远程，方便远程取回查看
        final android.widget.Button btnUploadAuto = findViewById(R.id.btnUploadAuto);
        if (btnUploadAuto != null) {
            btnUploadAuto.setText(LogUploader.autoEnabled(this) ? "自动上传：开" : "自动上传：关");
            btnUploadAuto.setOnClickListener(v -> {
                boolean on = !LogUploader.autoEnabled(this);
                LogUploader.setAutoEnabled(this, on);
                btnUploadAuto.setText(on ? "自动上传：开" : "自动上传：关");
                toast(on ? "每轮结束后自动上传日志（3 小时最多一次）" : "已关闭自动上传，仍可手动上传");
            });
        }
        findViewById(R.id.btnUploadLog).setOnClickListener(v -> {
            toast("正在打包并上传日志…");
            LogUploader.uploadAsync(this, "手动上传", false, (ok, detail) -> runOnUiThread(() -> {
                toast((ok ? "已上传：" : "上传未成功：") + detail);
                loadLog();
            }));
        });
        findViewById(R.id.btnShot).setOnClickListener(v -> showLastShot());

        // 2.1.223：首屏只做「状态卡 + 今日状态 + 授权门禁」，
        // 记录列表/日志/邮件初始化/photos 清理都挪到首帧之后或后台线程，
        // 点图标打开不再先卡一下白屏。
        refreshStatus();
        refreshToday();
        applyLicenseGate();
        handler.post(() -> {
            loadRecords();
            loadLog();
        });
        bgIo.execute(() -> {
            Mailer.bootstrapFromFile(this);
            License.logAnchors(this);   // 2.1.233：身份锚点自检，写进日志备查
            // 2.1.375：先把历史记录丢掉的「签到领券」局部图补齐，再清理，
            // 否则清理会把没被引用的图当孤儿删掉，缩略图永远回不来
            Records.repairMissingCards(this);
            Records.pruneNow(this);
            // 2.1.223：打开 App 就在后台把 OCR 引擎热起来，第一次点「手动执行签到」不用再等模型加载
            try {
                PaddleOcr.ensureInit(this);
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 2.1.226：老版本把截图写进相册目录（Pictures/didi），Android 11+ 没有“所有文件访问”
     * 权限时应用删不掉这些旧图。这里检测到还没清掉的老图，就引导用户去开一次权限
     * （每个安装只引导一次，用户不开也不再反复弹）。
     */
    @Override
    protected void onResume() {
        super.onResume();
        // 2.1.306：读手机真实分辨率并写入本地配置（App 内不内置分辨率）
        try {
            CoordBook.syncProfile(this);
        } catch (Throwable ignored) {
        }
        // 2.1.411：无障碍自动点完权限会发广播，这里注册上（回前台也能立刻校准）
        try {
            registerReceiver(permDoneReceiver, new IntentFilter(PermAuto.ACTION_PERM_DONE),
                    Context.RECEIVER_NOT_EXPORTED);
        } catch (Throwable ignored) {
        }
        // 2.1.409：刚从系统页回来 → 权限变全了就把授权与记录一并校准，并重建界面
        reconcilePermissions();
        if (lockScreen) {
            // 付费墙模式：不刷新、不注册结果广播、不弹打卡提醒
            // 2.1.157：配置在 data 目录，回来时顺手同步一次
            Pub.cleanLegacy(this);
            CoordBook.restoreFromPub(this);
            CoordBook.mirror(this);
            // 2.1.390：刚刚去开了「所有文件访问」/「修改系统设置」的话，这里立刻重读一次记录：
            // 读到跨卸载的试用/激活记录就按真实剩余天数解锁，不用用户再手点「试用」
            if (!License.locked(this)) {
                Logger.log(this, "授权：回到前台重读记录成功，按真实剩余天数解锁");
                lockScreen = false;
                License.State now = License.state(this);
                toast(now.desc());
                removeLicenseMask();
                recreate();
            }
            return;
        }
        renderCoupons();
        registerResultReceiver();
        refreshStatus();
        refreshToday();
        // 2.1.223：切回来时不再在主线程同步读坐标/记录/日志，避免每次回前台都顿一下
        bgIo.execute(() -> {
            Pub.cleanLegacy(MainActivity.this);
            CoordBook.restoreFromPub(MainActivity.this);
            // 2.1.226：回前台顺手清一次超期记录/截图（含相册遗留旧图），无超期文件时是空转
            Records.pruneNow(MainActivity.this);
        });
        handler.post(() -> {
            loadRecordsIfChanged();
            loadLogIfChanged();
        });
        handler.removeCallbacks(autoRefresh);
        handler.postDelayed(autoRefresh, 3000);
        handler.postDelayed(this::maybePromptCheckin, 800);
        applyLicenseGate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(autoRefresh);
        // 2.1.414：离开首页（去系统页开权限 / 重建界面）先把清单收起，回来时按最新缺项重新弹
        closePermSheet();
        try {
            unregisterReceiver(permDoneReceiver);
        } catch (Throwable ignored) {
        }
        if (receiverRegistered) {
            try {
                unregisterReceiver(resultReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
    }

    private void registerResultReceiver() {
        if (receiverRegistered) {
            return;
        }
        IntentFilter f = new IntentFilter(CheckinAccessibilityService.ACTION_RESULT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(resultReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(resultReceiver, f);
            }
            receiverRegistered = true;
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 时间控件

    private void setPicker(TimePicker picker, int hour, int minute) {
        if (Build.VERSION.SDK_INT >= 23) {
            picker.setHour(hour);
            picker.setMinute(minute);
        } else {
            picker.setCurrentHour(hour);
            picker.setCurrentMinute(minute);
        }
    }

    private int pickerHour(TimePicker picker) {
        return Build.VERSION.SDK_INT >= 23 ? picker.getHour() : picker.getCurrentHour();
    }

    private int pickerMinute(TimePicker picker) {
        return Build.VERSION.SDK_INT >= 23 ? picker.getMinute() : picker.getCurrentMinute();
    }

    // ---------------------------------------------------------------- 今日状态

    private void refreshToday() {
        Records.Item today = Records.today(this);
        int streak = Records.streak(this);
        // v1.9.6：首页「连续打卡 N 天」同样以滴滴签到页面为准（OCR 到的「已连续签到 N 天」）
        String todayStr = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        int ocrStreak = ocrStreakAt(todayStr);
        if (ocrStreak > 0) {
            streak = ocrStreak;
        }
        int cyc = cycleDayNow();
        tvStreak.setText(cyc > 0
                ? "连续打卡 " + streak + " 天 · 本期第 " + cyc + " 天"
                : "连续打卡 " + streak + " 天");
        if (tvCoupon != null) {
            if (cyc >= 5) {
                tvCoupon.setText("本期 5 天已签满，可领 3 元优惠券");
                tvCoupon.setTextColor(COLOR_OK);
            } else {
                tvCoupon.setText("还需签到 " + (5 - cyc) + " 天，获得 3 元优惠券");
                tvCoupon.setTextColor(cyc > 0 ? COLOR_OK : COLOR_WARN);
            }
        }

        if (today == null) {
            tvTodayStatus.setText("今天还没打卡");
            tvTodayStatus.setTextColor(COLOR_WARN);
            tvTodayDetail.setText("等待自动执行，也可以现在手动打卡");
        } else if (today.status == Records.SUCCESS) {
            tvTodayStatus.setText("今天已打卡成功");
            tvTodayStatus.setTextColor(COLOR_OK);
            tvTodayDetail.setText(today.timeText() + " · " + today.msg
                    + (TextUtils.isEmpty(today.source) ? "" : "（" + today.source + "）")
                    + (TextUtils.isEmpty(today.durText()) ? "" : " · " + today.durText()));
        } else if (today.status == Records.STOP) {
            tvTodayStatus.setText("今天已手动停止");
            tvTodayStatus.setTextColor(COLOR_WARN);
            tvTodayDetail.setText(today.timeText() + " · " + today.msg + "，可点下方按钮重新执行");
        } else if (today.status == Records.SKIP) {
            tvTodayStatus.setText("今日已完成签到");
            tvTodayStatus.setTextColor(COLOR_SKIP);
            tvTodayDetail.setText(today.timeText() + " · " + today.msg);
        } else {
            tvTodayStatus.setText("今天打卡失败");
            tvTodayStatus.setTextColor(COLOR_FAIL);
            tvTodayDetail.setText(today.timeText() + " · " + today.msg + "，可点下方按钮重试");
        }

        CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
        boolean busy = svc != null && svc.isBusy();
        // 2.1.392（用户口径）：屏幕上不再显示任何文字提示，执行中/已暂停/当前阶段全部在这里说
        if (busy) {
            String prefix = tvTodayDetail.getText() == null ? "" : tvTodayDetail.getText().toString();
            String live = svc.isPausedState()
                    ? "已暂停（点屏幕顶部「继续」按钮恢复）"
                    : "执行中 · 当前 " + svc.liveStageName();
            tvTodayDetail.setText((prefix.isEmpty() ? "" : prefix + "\n") + live);
            if ("今天还没打卡".equals(String.valueOf(tvTodayStatus.getText()))) {
                tvTodayStatus.setText("正在执行签到");
            }
        }
        TextView btn = findViewById(R.id.btnCheckinNow);
        btn.setEnabled(true);
        btn.setText(busy ? "停止" : "手动执行签到");
    }

    private void loadRecords() {
        recFp = fpOf(recordsFile());
        llRecords.removeAllViews();
        // 2.1.223：只留最近 5 天，但同一天可能有很多轮（测试期一天几十条），
        // 最多画 30 行，避免列表一次建出上百张卡片拖慢界面
        List<Records.Item> items = Records.recent(this, Records.KEEP_DAYS);
        if (items.size() > MAX_RECORD_ROWS) {
            items = new java.util.ArrayList<>(items.subList(0, MAX_RECORD_ROWS));
        }
        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有打卡记录。完成一次打卡后会出现在这里。");
            empty.setTextSize(12);
            empty.setTextColor(COLOR_MUTED);
            llRecords.addView(empty);
            return;
        }
        SimpleDateFormat dayFmt = new SimpleDateFormat("MM-dd", Locale.CHINA);
        for (Records.Item it : items) {
            llRecords.addView(buildRecordRow(dayFmt.format(new Date(it.at)), it));
        }
    }

    private View buildRecordRow(String dayText, Records.Item it) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int padH = dp(18);
        int padV = dp(16);
        row.setPadding(padH, padV, padH, padV);
        row.setBackgroundResource(R.drawable.bg_card);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(10);
        row.setLayoutParams(rowLp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        // v1.9.5：连续天数一律以「滴滴签到页面」显示的天数为准（用户明确要求）。
        // 之前这里是按本地成功记录累加，滴滴那边已经是第 3 天时这里还写着第 2 天。
        int streakAtRow = ocrStreakAt(it.day);
        if (streakAtRow <= 0) {
            streakAtRow = Records.streakAt(this, it.day);
        }
        int cycleAtRow = cycleDayOfRecord(it.day, streakAtRow);

        TextView left = new TextView(this);
        left.setText(dayText + "  " + it.timeText());
        left.setTextSize(13);
        left.setTextColor(Color.parseColor("#374151"));
        LinearLayout.LayoutParams lpLeft =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(left, lpLeft);

        TextView right = new TextView(this);
        right.setText(it.statusText());
        right.setTextSize(13);
        right.setGravity(Gravity.CENTER);
        right.setTextColor(it.status == Records.SUCCESS ? COLOR_OK
                : (it.status == Records.SKIP ? COLOR_SKIP : COLOR_FAIL));
        right.setBackgroundResource(it.status == Records.SUCCESS
                ? R.drawable.bg_chip_ok : R.drawable.bg_chip_fail);
        right.setPadding(dp(10), dp(3), dp(10), dp(3));
        LinearLayout.LayoutParams lpRight = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpRight.setMarginEnd(dp(8));
        head.addView(right, lpRight);

        // 签到天数徽标：与滴滴签到页的 5 天周期对齐（第1天…第5天）
        if (cycleAtRow > 0) {
            TextView chip = new TextView(this);
            chip.setText("第" + cycleAtRow + "天");
            chip.setTextSize(11);
            chip.setTextColor(Color.parseColor("#047857"));
            chip.setBackgroundResource(R.drawable.bg_chip);
            chip.setPadding(dp(7), dp(2), dp(7), dp(2));
            LinearLayout.LayoutParams lpChip = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lpChip.setMarginEnd(dp(8));
            head.addView(chip, lpChip);
        }

        row.addView(head);

        TextView sub = new TextView(this);
        sub.setText((streakAtRow > 0
                ? "连续第 " + streakAtRow + " 天"
                : "本期未计入（未签到成功）")
                + (TextUtils.isEmpty(it.source) ? "" : "  ·  " + it.source)
                + (TextUtils.isEmpty(it.durText()) ? "" : "  ·  " + it.durText()));
        sub.setTextSize(12);
        sub.setPadding(0, dp(6), 0, 0);
        sub.setTextColor(streakAtRow > 0 ? COLOR_STATE_BLUE : COLOR_MUTED);
        row.addView(sub);

        // 2.1.303（用户口径）：签到记录里用文字列出每一步的执行方式，
        // 例：加油/充电（文字识别） → 充电（坐标） → 我的（坐标） → 会员中心（坐标） → 优惠券（坐标）
        if (!TextUtils.isEmpty(it.steps)) {
            TextView steps = new TextView(this);
            steps.setText(it.steps);
            steps.setTextSize(12);
            steps.setPadding(0, dp(6), 0, 0);
            steps.setTextColor(Color.parseColor("#374151"));
            row.addView(steps);
        }
        TextView msg = new TextView(this);
        msg.setText(it.msg);
        msg.setTextSize(11);
        msg.setTextColor(COLOR_MUTED);
        row.addView(msg);

        addThumbIfAny(row, it);

        return row;
    }


    /** 记录里的签到截图：缩略图直出，点一下看大图。 */
    private void addThumbIfAny(LinearLayout row, Records.Item it) {
        if (TextUtils.isEmpty(it.shotPath)) {
            return;
        }
        File f = new File(it.shotPath);
        if (!f.exists()) {
            return;
        }
        // 缩略图只显示「签到进度卡片」那一段：优先用记录时精确裁好的 -card.png
        String cardPath = it.shotPath.endsWith(".png")
                ? it.shotPath.substring(0, it.shotPath.length() - 4) + "-card.png"
                : it.shotPath + "-card.png";
        android.graphics.Bitmap thumb = null;
        if (new File(cardPath).exists()) {
            thumb = decodeSampled(cardPath, 260);
        } else {
            // 2.1.375：兼容升级前存成 HHmmss-signcard.png 的局部图，
            // 老记录照样能显示出「签到领券」那张图，不用等下一轮重拍。
            String legacy = legacyCardPath(it.shotPath);
            if (!legacy.isEmpty() && new File(legacy).exists()) {
                thumb = decodeSampled(legacy, 260);
            }
        }
        if (thumb == null) {
            // v2.1.32 起存档图本身就是「第1天~第5天 + 已签到」的卡片裁剪图，直接用它；
            // 只有旧版留下的整屏截图（高宽比接近手机全屏）才跳过，避免露出对不上的区域。
            thumb = decodeSampled(it.shotPath, 260);
            if (thumb != null && thumb.getHeight() > thumb.getWidth() * 0.75f) {
                thumb.recycle();
                thumb = null;
            }
        }
        if (thumb == null) {
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lpBox = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpBox.topMargin = 6;

        ImageView iv = new ImageView(this);
        iv.setImageBitmap(thumb);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(Color.parseColor("#E5E7EB"));
        iv.setPadding(2, 2, 2, 2);
        iv.setOnClickListener(v -> showShotDialog(it.shotPath, "签到截图 · " + it.timeText()));
        LinearLayout.LayoutParams lpImg = new LinearLayout.LayoutParams(dp(248),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        box.addView(iv, lpImg);
        row.addView(box, lpBox);
    }

    /** 20270101-074132-sign.png → 同目录 074132-signcard.png（2.1.374 及更早版本用的局部图名）。 */
    private String legacyCardPath(String shotPath) {
        if (TextUtils.isEmpty(shotPath) || !shotPath.endsWith(".png")) {
            return "";
        }
        String name = new File(shotPath).getName();
        int dash = name.indexOf('-');
        if (dash < 0 || name.length() - dash < 7) {
            return "";
        }
        String hm = name.substring(dash + 1, dash + 7);
        File dir = new File(shotPath).getParentFile();
        return dir == null ? "" : new File(dir, hm + "-signcard.png").getAbsolutePath();
    }

    /**
     * 只裁出「连续签到最高可得 18 元优惠券 / 第N天 / 已签到」这张进度卡的区域，
     * 记录列表里不再显示整屏截图。裁剪比例基于 1116×2480 真机实测（卡片在 0.19H~0.42H）。
     */
    private android.graphics.Bitmap cropSignCard(String path, int reqW) {
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(path, o);
            int w = o.outWidth;
            int h = o.outHeight;
            if (w <= 0 || h <= 0) {
                return null;
            }
            int top = Math.max(0, Math.round(h * 0.19f));
            int bottom = Math.min(h, Math.round(h * 0.42f));
            if (bottom - top < 60) {
                return null;
            }
            android.graphics.BitmapRegionDecoder dec =
                    android.graphics.BitmapRegionDecoder.newInstance(path, false);
            android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
            int sample = 1;
            while (w / sample > reqW * 2) {
                sample *= 2;
            }
            op.inSampleSize = sample;
            android.graphics.Bitmap bm = dec.decodeRegion(
                    new android.graphics.Rect(0, top, w, bottom), op);
            dec.recycle();
            return bm;
        } catch (Throwable t) {
            return null;
        }
    }

    private android.graphics.Bitmap decodeSampled(String path, int reqHeight) {
        try {
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(path, opts);
            int h = opts.outHeight;
            int sample = 1;
            while (h / sample > reqHeight * 2) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeFile(path, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private void showShotDialog(String path, String title) {
        File f = new File(path);
        if (!f.exists()) {
            toast("截图文件不存在：" + path);
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(decodeSampled(path, 900));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(iv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void confirmClearRecords() {
        new AlertDialog.Builder(this)
                .setTitle("清空打卡记录")
                .setMessage("只会删掉本机的记录文件，不影响已经完成的历史打卡本身。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    Records.clear(this);
                    loadRecords();
                    refreshToday();
                    toast("打卡记录已清空");
                })
                .show();
    }

    // ---------------------------------------------------------------- 未打卡提醒

    private void maybePromptCheckin() {
        if (lockScreen || isFinishing() || dialogShowing) {
            return;
        }
        if (Records.todayDone(this)) {
            return;
        }
        Intent it = getIntent();
        boolean fromRemind = it != null
                && it.getBooleanExtra(EXTRA_FROM_REMIND, false);
        if (fromRemind && it != null) {
            it.removeExtra(EXTRA_FROM_REMIND);
        }

        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
        boolean alreadyPrompted = today.equals(Config.lastPromptDay(this));
        if (!fromRemind && alreadyPrompted) {
            return;
        }
        if (!fromRemind && !pastScheduledTime()) {
            return;
        }
        Config.setLastPromptDay(this, today);
        showCheckinPrompt();
    }

    /** 当前时间是否已经过了配置的每日执行时刻。 */
    private boolean pastScheduledTime() {
        Date now = new Date();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTime(now);
        int nowMinutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
        return nowMinutes >= Config.hour(this) * 60 + Config.minute(this);
    }

    private void showCheckinPrompt() {
        Records.Item today = Records.today(this);
        String message;
        if (today == null) {
            message = "今天还没有打卡记录。现在手动执行一次？";
        } else {
            message = "今天最后一次执行失败：" + today.msg + "\n现在重试一次？";
        }
        dialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("今天还没打卡")
                .setMessage(message)
                .setPositiveButton("立即打卡", (d, w) -> {
                    dialogShowing = false;
                    runNow("提醒后手动");
                })
                .setNeutralButton("30 分钟后提醒", (d, w) -> {
                    dialogShowing = false;
                    CheckinScheduler.scheduleReminderAt(this,
                            System.currentTimeMillis() + 30L * 60_000L);
                    toast("已安排 30 分钟后提醒");
                })
                .setNegativeButton("今天不再提醒", (d, w) -> {
                    dialogShowing = false;
                    toast("已跳过今天的弹窗提醒（通知仍会按设置发送）");
                })
                .setOnDismissListener(d -> dialogShowing = false)
                .show();
    }

    private void showFailDialog(String msg) {
        if (isFinishing()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("打卡失败")
                .setMessage(TextUtils.isEmpty(msg) ? "本次执行失败，请查看日志" : msg)
                .setPositiveButton("再试一次", (d, w) -> runNow("失败后重试"))
                .setNegativeButton("查看日志", (d, w) -> loadLog())
                .show();
    }

    // ---------------------------------------------------------------- 状态

    /**
     * 无障碍是否「真的」在跑。
     * 只看 settings 字符串会被骗：值还留着、服务已经被系统解绑，照样显示已开，
     * 于是点签到就弹「无障碍未开启」而界面上又像没反应。这里同时校验：
     * settings 含本服务 + 总开关 = 1 + （服务实例存在 / 系统 enabled 列表含本服务 / 刚写 settings 5 秒内）。
     */
    private boolean isAccessibilityOn() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) {
            return false;
        }
        ComponentName cn = new ComponentName(this, CheckinAccessibilityService.class);
        boolean inSettings = enabled.contains(cn.flattenToString())
                || enabled.contains(cn.flattenToShortString());
        if (!inSettings) {
            return false;
        }
        if (CheckinAccessibilityService.getInstance() != null) {
            return true;
        }
        int flag = 0;
        try {
            flag = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED);
        } catch (Throwable ignored) {
        }
        if (flag != 1) {
            return false;
        }
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            if (am != null && am.isEnabled()) {
                java.util.List<AccessibilityServiceInfo> list =
                        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                if (list != null) {
                    for (AccessibilityServiceInfo info : list) {
                        android.content.pm.ServiceInfo si =
                                info.getResolveInfo() == null ? null : info.getResolveInfo().serviceInfo;
                        if (si != null && getPackageName().equals(si.packageName)
                                && CheckinAccessibilityService.class.getName().equals(si.name)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return System.currentTimeMillis() - accWriteAt < 5000L || A11yKeeper.aliveByBeat(this);
    }

    /** 后台静默开启无障碍；失败时保持「缺少所需权限 / 未授权」，可反复点重试 */
    /** 升级卡片的回调：文案与按钮跟着后台下载状态走 */
    private UpdateChecker.Result updateCb() {
        return new UpdateChecker.Result() {
            @Override
            public void onStatus(String text) {
                if (tvUpdateStatus != null) {
                    tvUpdateStatus.setText(text);
                }
            }

            @Override
            public void onLatest(String ver) {
                if (tvUpdateStatus != null) {
                    tvUpdateStatus.setTextColor(COLOR_OK);
                    tvUpdateStatus.setText("已是最新版本（" + ver + "）");
                }
                setUpdateButton("已是最新版本", false);
            }

            @Override
            public void onNew(String ver) {
                if (tvUpdateStatus != null) {
                    tvUpdateStatus.setTextColor(COLOR_WARN);
                    tvUpdateStatus.setText("发现新版本 " + ver + "，正在后台下载…");
                }
                setUpdateButton("下载中…", false);
            }

            @Override
            public void onReady(String ver) {
                if (tvUpdateStatus != null) {
                    tvUpdateStatus.setTextColor(COLOR_FAIL);
                    tvUpdateStatus.setText("新版本 " + ver + " 已下载完成，点「安装更新」");
                }
                setUpdateButton("安装更新", true);
            }

            @Override
            public void onFail(String why) {
                if (tvUpdateStatus != null) {
                    tvUpdateStatus.setTextColor(COLOR_WARN);
                    tvUpdateStatus.setText("检查失败：" + why);
                }
                setUpdateButton("检查更新", true);
            }
        };
    }

    private void setUpdateButton(String text, boolean enabled) {
        android.widget.Button b = findViewById(R.id.btnUpdate);
        if (b == null) {
            return;
        }
        b.setText(text);
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.85f);
    }

    private void retryEnableAccessibility() {
        if (isAccessibilityOn()) {
            toast("无障碍服务已开启，无需重复操作");
            refreshStatus();
            return;
        }
        // 2.1.417：只在「已经有自愈能力」时静默开启（拿到 WRITE_SECURE_SETTINGS）；
        // 没有自愈能力就直接把用户送到系统无障碍列表，全程不使用 root、不弹任何授权框。
        new Thread(() -> {
            final String r = A11yKeeper.ensure(this);
            runOnUiThread(() -> {
                refreshStatus();
                if (isAccessibilityOn()) {
                    toast("无障碍服务已开启，自动签到可以正常跑了");
                } else {
                    toast("请在本机「设置 → 无障碍」里开启「充电签到助手」");
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Throwable ignored) {
                    }
                }
            });
        }, "acc-retry").start();
    }

    private boolean accRecheckQueued;

    private void refreshStatus() {
        boolean on = isAccessibilityOn();
        // 2.1.242：刚被系统重绑的那一两秒里会读到「未授权」，1.5 秒后自己再核一次，
        // 不把这一瞬间的抖动显示成「未授权」骗用户去设置页。
        if (!on && !accRecheckQueued) {
            accRecheckQueued = true;
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                accRecheckQueued = false;
                if (!isFinishing() && isAccessibilityOn()) {
                    refreshStatus();
                }
            }, 1500L);
        }
        statusAccessibility.setText(on ? "无障碍服务：已开启（可自动执行）" : "无障碍服务：未开启");

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        statusBattery.setText(ignoring ? "电池优化：已加入白名单" : "电池优化：未加入白名单（可能被杀后台）");

        long next = Config.nextTrigger(this);
        long nextRemind = Config.nextRemind(this);
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        sb.append(next <= 0 ? "下次执行：未排程（保存配置后会排程）"
                : "下次执行：" + fmt.format(new Date(next)));
        if (Config.isRemindEnabled(this) && nextRemind > 0) {
            sb.append("     未打卡提醒：").append(fmt.format(new Date(nextRemind)));
        }
        sb.append("\n保活：前台服务常驻 + 15 分钟心跳 + 最近任务")
                .append(Config.hideFromRecents(this) ? "已隐藏（不会被一键清理划掉）" : "显示中");
        tvNextRun.setText(sb.toString());

        License.State licRun = License.state(this);
        if (tvRunVer != null) {
            // 2.1.79（用户口径）：这一行不再显示版本号，改成剩余试用/会员时间
            License.State ls = licRun;
            String left;
            if (ls.mode == License.ST_ACTIVE) {
                left = ls.planLabel() + "剩余 " + ls.daysLeft + " 天";
            } else if (ls.mode == License.ST_TRIAL) {
                left = "剩余试用 " + ls.daysLeft + " 天";
            } else if (ls.mode == License.ST_NEW) {
                left = "可试用 " + License.TRIAL_DAYS + " 天（点「试用」开始）";
            } else {
                left = "试用已结束，剩余 0 天";
            }
            tvRunVer.setText(left);
        }
        License.State licForRun = licRun;
        // ---- 主页「运行中」卡片：状态 + 已授予的权限 ----
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        boolean notifyOk = nm != null && nm.areNotificationsEnabled();
        boolean alarmOk;
        if (Build.VERSION.SDK_INT >= 31) {
            android.app.AlarmManager am2 = getSystemService(android.app.AlarmManager.class);
            alarmOk = am2 != null && am2.canScheduleExactAlarms();
        } else {
            alarmOk = true;
        }
        StringBuilder pl = new StringBuilder();
        pl.append(on ? "✓ " : "✗ ").append("无障碍服务（自动点击）\n");
        pl.append(ignoring ? "✓ " : "✗ ").append("电池优化白名单（防后台被杀）\n");
        pl.append(notifyOk ? "✓ " : "✗ ").append("通知（结果提示）\n");
        boolean storeOk = true;
        // 2.1.129：这个权限用于把滴滴从后台拉到前台
        boolean overlayOk = android.provider.Settings.canDrawOverlays(this);
        pl.append(overlayOk ? "✓ " : "○ ")
                .append("显示在其他应用上层（建议开启，用于后台拉起滴滴）\n");
        pl.append("✓ ").append("配置存储（").append(Pub.status(this)).append("）");
        // 2.1.430（用户口径）：所有文件访问从「可选」升为硬闸——没开不许开始签到，
        // 因为这是无 root 版本唯一还能写的跨卸载副本（Settings.System 本机写不进、Settings.Secure 需系统签名）。
        boolean allOk = Build.VERSION.SDK_INT < 30 || License.canPublic();
        pl.append("\n").append(allOk ? "✓ " : "✗ ").append("所有文件访问（必需，跨卸载备份授权记录）");
        if (tvPermList != null) {
            tvPermList.setText(pl.toString());
        }
        // ---- iOS 风格状态卡的 4 格权限 + 圆形徽章 ----
        if (tvPermAcc != null) {
            tvPermAcc.setText(on ? "已授权" : "未授权");
            tvPermAcc.setTextColor(on ? COLOR_STATE_BLUE : COLOR_FAIL);
        }
        if (tvPermBatt != null) {
            tvPermBatt.setText(ignoring ? "已忽略" : "未忽略");
            tvPermBatt.setTextColor(ignoring ? COLOR_STATE_BLUE : COLOR_FAIL);
        }
        if (tvPermNotify != null) {
            tvPermNotify.setText(notifyOk ? "已允许" : "未允许");
            tvPermNotify.setTextColor(notifyOk ? COLOR_STATE_BLUE : COLOR_FAIL);
            tvPermNotify.setOnClickListener(v -> requestNotifications());
        }
        if (tvPermStore != null) {
            // 2.1.157：坐标/激活配置都进 data 目录，普通用户其它应用改不了
            tvPermStore.setText(Pub.status(this));
            tvPermStore.setTextColor(COLOR_STATE_BLUE);
            tvPermStore.setOnClickListener(v -> toast(Pub.where(this)));
        }
        refreshLicCopy();
        // 2.1.88：无障碍、电池优化必需；2.1.430 起「所有文件访问」也算必需项
        int need = (on ? 0 : 1) + (ignoring ? 0 : 1) + (allOk ? 0 : 1);
        if (tvRunState != null) {
            tvRunState.setOnClickListener(v -> openPaywall());
            // 2.1.95（用户口径）：这一行永远显示授权状态词（试用中 / 月卡会员 / 年卡会员 / 未激活），
            // 点它直接开付费墙；权限缺口挪到下面的副标题，点副标题去设置页补齐。
            String licWord = licForRun.mode == License.ST_ACTIVE ? licForRun.planLabel()
                    : (licForRun.mode == License.ST_TRIAL ? "试用中" : "未激活");
            tvRunState.setText(licWord + "  ›");
            tvRunState.setTextColor(licForRun.mode == License.ST_NEW
                    || licForRun.mode == License.ST_EXPIRED ? COLOR_FAIL : COLOR_STATE_BLUE);
            if (tvRunDesc != null) {
                if (need == 0) {
                    tvRunDesc.setText(licForRun.mode == License.ST_ACTIVE
                            ? "点这里续费，时长叠在当前到期时间上" : "点这里购买并激活");
                    tvRunDesc.setTextColor(COLOR_MUTED);
                    tvRunDesc.setOnClickListener(v -> openPaywall());
                    tvRunDesc.setVisibility(TextView.VISIBLE);
                } else {
                    tvRunDesc.setText("还有 " + need + " 项必要权限未授予，点这里去设置页补齐");
                    tvRunDesc.setTextColor(COLOR_WARN);
                    if (!allOk) {
                        // 2.1.430：所有文件访问 是硬闸，点一下直接进系统的「所有文件访问」页
                        tvRunDesc.setOnClickListener(v -> License.askAllFilesAccess(MainActivity.this));
                    } else {
                        tvRunDesc.setOnClickListener(v -> switchTab(TAB_SETTINGS));
                    }
                    tvRunDesc.setVisibility(TextView.VISIBLE);
                }
            }
            if (cardRun != null) {
                cardRun.setBackgroundResource(need == 0
                        ? R.drawable.bg_card_state : R.drawable.bg_card_state_bad);
            }
            if (badgeState != null) {
                badgeState.setBackgroundResource(need == 0
                        ? R.drawable.bg_badge_ok : R.drawable.bg_badge_bad);
            }
            if (tvBadgeMark != null) {
                tvBadgeMark.setText(need == 0 ? "✓" : "!");
            }
        }
    }

    /** 当前周期已签到天数：优先用签到页 OCR 识别结果，读不到才退回本地记录推算。 */
    private int cycleDayNow() {
        int ocr = SignCycle.day(this);
        if (ocr >= 1) {
            return ocr;
        }
        return cycleDay(Records.streak(this));
    }

    /**
     * 按滴滴签到页面（OCR 结果）回推某条记录当天的连续天数：
     * 最近一次读到「已连续签到 N 天」是在 ocrDate，则 ocrDate 当天 = N，
     * 往前每早一天就减 1。读不到返回 0，由调用方退回本地记录推算。
     */
    /**
     * 首页「连续打卡 N 天」：v2.1.31 起优先用滴滴会员中心页的「已连续签到 N 天」原值，
     * 只有该值缺失时，才用「本期第 N 天」按自然日差回推。
     */
    private int ocrStreakAt(String day) {
        long at = SignCycle.at(this);
        int streakRaw = SignCycle.streak(this);
        if (streakRaw >= 1 && at > 0) {
            try {
                java.util.Calendar cOcr = java.util.Calendar.getInstance();
                cOcr.setTimeInMillis(at);
                java.util.Calendar cRow = java.util.Calendar.getInstance();
                cRow.setTime(new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).parse(day));
                long diff0 = (midnightMs(cOcr) - midnightMs(cRow)) / (24L * 60 * 60 * 1000);
                int s = streakRaw - (int) diff0;
                if (s >= 1) {
                    return s;
                }
            } catch (Throwable ignored) {
            }
        }
        int ocr = SignCycle.day(this);
        if (ocr < 1 || at <= 0) {
            return 0;
        }
        try {
            java.util.Calendar cOcr = java.util.Calendar.getInstance();
            cOcr.setTimeInMillis(at);
            java.util.Calendar cRow = java.util.Calendar.getInstance();
            cRow.setTime(new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).parse(day));
            long diff = (midnightMs(cOcr) - midnightMs(cRow)) / (24L * 60 * 60 * 1000);
            int streak = ocr - (int) diff;
            return streak >= 1 ? streak : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long midnightMs(java.util.Calendar c) {
        java.util.Calendar m = (java.util.Calendar) c.clone();
        m.set(java.util.Calendar.HOUR_OF_DAY, 0);
        m.set(java.util.Calendar.MINUTE, 0);
        m.set(java.util.Calendar.SECOND, 0);
        m.set(java.util.Calendar.MILLISECOND, 0);
        return m.getTimeInMillis();
    }

    /** 某条记录属于周期第几天：今天这条优先用 OCR 结果，历史记录按连续天数推算。 */
    private int cycleDayOfRecord(String day, int streakAt) {
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
        if (day != null && day.equals(today)) {
            int ocr = SignCycle.day(this);
            if (ocr >= 1) {
                return ocr;
            }
        }
        return cycleDay(streakAt);
    }

    /** 连续第 streak 天落在「5 天领 3 元券」周期的第几天；0 表示还没开始。 */
    private static int cycleDay(int streak) {
        if (streak <= 0) {
            return 0;
        }
        return ((streak - 1) % 5) + 1;
    }

    private String verName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    // ---------------------------------------------------------------- 权限

    /**
     * 切换本应用在「最近任务」里的可见性。
     * 隐藏后系统的一键清理/左滑划掉都碰不到这张卡片，等于不会被误杀。
     */
    private void applyRecentsVisibility(boolean hide) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            for (ActivityManager.AppTask task : am.getAppTasks()) {
                try {
                    java.lang.reflect.Method m = task.getClass()
                            .getMethod("setExcludeFromRecents", boolean.class);
                    m.invoke(task, hide);
                } catch (Throwable ignored) {
                    // 该机型不支持运行时切换，退回 manifest 默认（隐藏）
                }
            }
            Logger.log(this, "最近任务可见性：" + (hide ? "隐藏" : "显示"));
        } catch (Throwable t) {
            Logger.log(this, "切换最近任务可见性失败：" + t);
        }
    }

    private void requestIgnoreBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    /** 2.1.92：跳到「所有文件访问」授权页（记录跨卸载保留的方式）。 */
    private void requestAllFiles() {
        if (Build.VERSION.SDK_INT < 30) {
            toast("当前系统不需要此权限");
            return;
        }
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
            toast("请打开「允许管理所有文件」，回来点「已购买过？重新读取授权」");
        } catch (Throwable t) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                toast("请找到本 App 打开「允许管理所有文件」");
            } catch (Throwable t2) {
                toast("请到系统设置 → 应用 → 本 App → 所有文件访问 手动打开");
            }
        }
    }

    /**
     * 2.1.157（用户口径）：配置一律放进 data 系统目录，普通用户其它应用读不到也改不了。
     *
     * <p>落点：/data/data/&lt;包名&gt;/files/config（应用私有，其它应用读不到也改不了）。
     * 启动时把已学的坐标读回来，
     * 并把用户可见目录里 2.1.156 的旧副本删掉（留着等于给用户留了一条改坐标的路）。</p>
     */
    // ------------------------------------------------- 2.1.411 权限自检与一键开启

    /** 权限状态快照：无障碍|所有文件访问|修改系统设置|无限制后台（自启动没有查询接口，不参与）。 */
    private String permStateNow() {
        return (isAccessibilityOn() ? "1" : "0")
                + "|" + (License.canAllFiles(this) ? "1" : "0")
                + "|" + (License.canWriteSystemSettings(this) ? "1" : "0")
                + "|" + (PermAuto.batteryOk(this) ? "1" : "0");
    }


    /** 2.1.414（用户口径）：还缺哪些权限，一项一句；返回空列表表示全齐了。 */
    private java.util.List<String> missingPerms() {
        java.util.List<String> miss = new java.util.ArrayList<>();
        try {
            if (!isAccessibilityOn()) {
                miss.add("无障碍服务");
            }
            if (!License.canAllFiles(this)) {
                miss.add("所有文件访问");
            }
            if (!License.canWriteSystemSettings(this)) {
                miss.add("修改系统设置");
            }
            if (!PermAuto.batteryOk(this)) {
                miss.add("无限制后台运行");
            }
            if (!AutoStart.seen(this)) {
                miss.add("开机自启");
            }
        } catch (Throwable ignored) {
        }
        return miss;
    }

    private boolean allPermsOk() {
        return missingPerms().isEmpty();
    }

    /** 启动时自检：无障碍或任一必要权限缺失，就自动弹「一键开启权限」清单。 */
    private void ensureCorePermissions() {
        permSnapshot = permStateNow();
        Logger.log(this, "权限自检：无障碍=" + isAccessibilityOn() + "；" + License.copyStatus(this)
                + "，无限制后台=" + PermAuto.batteryOk(this) + "，开机自启=" + AutoStart.seen(this));
        syncPermSheet();
    }

    /**
     * 2.1.414（用户口径）：权限清单在首页常驻 —— 缺项就弹；还缺就一直在（关掉会被重新拉出来），
     * 全齐才自动消失，不会出现「弹一次就不再管」的情况。
     */
    private void syncPermSheet() {
        if (lockScreen) {
            return;
        }
        if (allPermsOk()) {
            if (permDialog != null) {
                Logger.log(this, "权限已全部开启，关闭首页权限弹窗");
            }
            closePermSheet();
            return;
        }
        showPermSheet();
    }

    private void closePermSheet() {
        try {
            if (permDialog != null && permDialog.isShowing()) {
                permDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        permDialog = null;
    }

    /**
     * 权限清单弹窗：只列「还没开的」那一项一项，每项一个开启按钮；
     * 无障碍已开时再多一个「一键强制开启」——由无障碍服务自己把剩下的开关点开。
     */
    private void showPermSheet() {
        try {
            final boolean acc = isAccessibilityOn();
            final boolean all = License.canAllFiles(this);
            final boolean sys = License.canWriteSystemSettings(this);
            final boolean bat = PermAuto.batteryOk(this);
            final boolean auto = AutoStart.seen(this);
            // 2.1.436（用户口径・真机复核 P2）：通知与悬浮窗原来只在首页状态格里显示，永远进不了这份清单，
            // 于是「通知 未允许」天天红着也不会被「一键强制开启」覆盖，签到成功/失败通知一直发不出去；
            // 悬浮窗被系统拒了也没有任何引导（真机 appops 里 SYSTEM_ALERT_WINDOW 直接被 reject）。
            NotificationManager nmS = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            final boolean notifyOk = nmS != null && nmS.areNotificationsEnabled()
                    && (Build.VERSION.SDK_INT < 33
                    || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED);
            final boolean overlayOk = android.provider.Settings.canDrawOverlays(this);
            if (acc && all && sys && bat && auto && notifyOk && overlayOk) {
                closePermSheet();
                return;
            }
            closePermSheet();
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (getResources().getDisplayMetrics().density * 18);
            box.setPadding(pad, pad, pad, pad);

            android.widget.TextView head = new android.widget.TextView(this);
            head.setText("下面这些权限还没开。少开一项，卸载重装后试用天数就会变回 7 天、签到记录也会跟着卸载被删掉。");
            head.setTextSize(13f);
            head.setTextColor(0xFF5B6478);
            box.addView(head);


            // ① 无障碍
            if (!acc) {
                addPermRow(box, "无障碍服务", false,
                        "不先把它打开，App 就没法自己去开下面几项，也没法自动签到",
                        v -> {
                            closePermSheet();
                            openAccessibilitySettings();
                        });
            }

            // ② 一键（只有无障碍开着才有意义；只覆盖能自动点的那四项，通知/悬浮窗走各自的行内按钮）
            if (acc && (!all || !sys || !bat || !auto)) {
                Button oneKey = new Button(this);
                oneKey.setText("一键强制开启剩余权限");
                oneKey.setOnClickListener(v -> {
                    closePermSheet();
                    boolean started = PermAuto.start(MainActivity.this);
                    if (started) {
                        toast("正在自动开启：系统页面会自己跳出来并被点一下，别手动去点，等它跳完");
                    } else {
                        toast("无障碍还没生效，请先用下面的按钮手动开");
                    }
                });
                box.addView(oneKey);
            }

            // ③ 所有文件访问
            if (!all) {
                addPermRow(box, "所有文件访问", false,
                        "记录、截图、试用副本写到 Documents/didi，卸载重装后能读回来",
                        v -> {
                            closePermSheet();
                            try {
                                License.askAllFilesAccess(this);
                            } catch (Throwable t) {
                                toast("打不开授权页，请到 设置 → 应用 → 特殊权限 手动开启");
                            }
                        });
            }

            // ④ 修改系统设置
            if (!sys) {
                addPermRow(box, "修改系统设置", false,
                        "试用/激活起点写进系统设置，卸载重装不重新计时",
                        v -> {
                            closePermSheet();
                            try {
                                License.askSystemSettingsPermission(this);
                            } catch (Throwable t) {
                                toast("打不开授权页，请到 设置 → 应用 → 特殊权限 手动开启");
                            }
                        });
            }

            // ⑤ 无限制后台运行
            if (!bat) {
                addPermRow(box, "无限制后台运行", false,
                        "不加白名单，锁屏后会被系统掐掉，自动签到跑不完",
                        v -> {
                            closePermSheet();
                            requestIgnoreBattery();
                        });
            }

            // ⑥ 开机自启（查不到状态，只记「已引导」，引导过就不再列）
            if (!auto) {
                addPermRow(box, "开机自启", false,
                        "开机后自动恢复签到任务（这一项各机型只能手动允许一次）",
                        v -> {
                            closePermSheet();
                            AutoStart.openPage(this);
                            AutoStart.markSeen(this);
                        });
            }

            // ⑦ 通知（2.1.436 用户口径）：签到成功/失败的提示全靠它，缺了就在手机上一句话都看不到
            if (!notifyOk) {
                addPermRow(box, "通知", false,
                        "签到成功/失败的系统提示要发到通知栏，没这项手机上什么都看不到",
                        v -> {
                            closePermSheet();
                            requestNotifications();
                        });
            }

            // ⑧ 显示在其他应用上层（2.1.436 用户口径）：悬浮条（暂停/继续）和后台拉起滴滴要用
            if (!overlayOk) {
                addPermRow(box, "显示在其他应用上层", false,
                        "没有它，屏幕上不会出现「暂停/继续」的悬浮条，后台也拉不起滴滴",
                        v -> {
                            closePermSheet();
                            try {
                                android.content.Intent oi = new android.content.Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:" + getPackageName()));
                                oi.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(oi);
                            } catch (Throwable t) {
                                toast("打不开悬浮窗授权页，请到 设置 → 应用 → 特殊权限 手动开启");
                            }
                        });
            }

            android.widget.TextView tip = new android.widget.TextView(this);
            tip.setText("开完任意一项返回 App 会自动重算试用天数并回灌记录；只要还有没开的，这份清单会一直留在首页，关不掉。");
            tip.setTextSize(12f);
            tip.setTextColor(0xFF8A93A6);
            tip.setPadding(0, pad / 2, 0, 0);
            box.addView(tip);

            // 2.1.414（用户口径）：缺项期间不给「关闭」，返回键/点空白也关不掉 —— 首页一直显示。
            permDialog = new AlertDialog.Builder(this)
                    .setTitle("一键开启权限")
                    .setView(box)
                    .setCancelable(false)
                    .create();
            permDialog.setCanceledOnTouchOutside(false);
            permDialog.show();
            Logger.log(this, "权限清单弹窗：无障碍=" + acc + "，所有文件访问=" + all
                    + "，修改系统设置=" + sys + "，无限制后台=" + bat + "，开机自启=" + auto
                    + "，通知=" + notifyOk + "，悬浮窗=" + overlayOk);
        } catch (Throwable t) {
            Logger.log(this, "权限清单弹窗失败：" + t);
        }
    }

    private void addPermRow(LinearLayout box, String name, boolean ok, String why, View.OnClickListener onGo) {
        android.widget.TextView t = new android.widget.TextView(this);
        t.setText((ok ? "✔ " : "✘ ") + name + (ok ? "（已开启）" : "（未开启）"));
        t.setTextSize(15f);
        t.setTextColor(ok ? 0xFF1B8A45 : 0xFFC0392B);
        t.setPadding(0, (int) (getResources().getDisplayMetrics().density * 10), 0, 0);
        box.addView(t);
        android.widget.TextView w = new android.widget.TextView(this);
        w.setText(why);
        w.setTextSize(12f);
        w.setTextColor(0xFF8A93A6);
        box.addView(w);
        if (!ok) {
            Button b = new Button(this);
            b.setText("开启「" + name + "」");
            b.setOnClickListener(onGo);
            box.addView(b);
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast("在列表里找到「充电签到助手」把它打开");
        } catch (Throwable t) {
            toast("打不开无障碍页，请到 设置 → 无障碍 手动开启");
        }
    }

    /** 无障碍自动点完权限后，服务会发这个广播：这里重算授权 + 回灌记录，然后回到首页按缺项刷新清单。 */
    private final BroadcastReceiver permDoneReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Logger.log(MainActivity.this, "收到「权限自动开启结束」广播，开始重算授权与记录");
            permSnapshot = "";
            closePermSheet();
            try {
                License.reload(MainActivity.this);
                Records.restoreFromPublic(MainActivity.this);
                Records.mirror(MainActivity.this);
            } catch (Throwable t) {
                Logger.log(MainActivity.this, "权限自动开启后重算失败：" + t);
            }
            if (!isFinishing()) {
                recreate();
            }
        }
    };

    /** 回前台时：权限状态变了就立刻重算授权 + 回灌记录；清单每次按当前缺项刷新。 */
    private void reconcilePermissions() {
        try {
            String now = permStateNow();
            boolean changed = !now.equals(permSnapshot);
            boolean gained = false;
            if (changed && !permSnapshot.isEmpty() && permSnapshot.length() == now.length()) {
                for (int i = 0; i < now.length(); i++) {
                    if (permSnapshot.charAt(i) == '0' && now.charAt(i) == '1') {
                        gained = true;
                    }
                }
            }
            permSnapshot = now;
            if (changed) {
                Logger.log(this, "权限自检（回前台）：无障碍=" + isAccessibilityOn() + "；" + License.copyStatus(this)
                        + "，无限制后台=" + PermAuto.batteryOk(this));
            }
            if (gained) {
                License.reload(this);
                Records.restoreFromPublic(this);
                Records.mirror(this);
                License.State st = License.state(this);
                toast("权限已开启，已按真实剩余天数校准（" + st.desc() + "）");
                if (lockScreen && st.canRun()) {
                    lockScreen = false;
                }
                closePermSheet();
                recreate();
                return;
            }
        } catch (Throwable t) {
            Logger.log(this, "权限校准失败：" + t);
        }
        // 2.1.414（用户口径）：回前台一律按当前缺项刷新清单 —— 缺就一直显示，齐了才关
        syncPermSheet();
    }

    private void ensureStorageOnLaunch() {
        Pub.cleanLegacy(this);
        // 2.1.291（用户口径）：启动先把链路外锚点（更多服务/未使用筛选/底栏首页/车主服务等）清掉，
        // 再读回坐标；之后 put() 也会拒收这些锚点，保证它们不会再被写回来。
        CoordBook.pruneOffChain(this);
        int n = CoordBook.restoreFromPub(this);
        CoordBook.mirror(this);
        Logger.log(this, "配置存储：" + Pub.where(this) + "（读回 " + n + " 个锚点）");
        Logger.log(this, PopupBook.status(this) + "（弹窗关闭键自动学习，文件：" + PopupBook.FILE + "）");
    }

    /** 付费墙阶段主页控件还没绑定，刷新状态要防 NPE。 */
    private void refreshStatusSafe() {
        try {
            if (statusAccessibility != null) {
                refreshStatus();
            }
        } catch (Throwable ignored) {
        }
    }

    private void requestExactAlarm() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                toast("请手动在系统设置中允许「闹钟与提醒」");
            }
        } else {
            toast("当前系统无需此权限");
        }
    }

    /** 2.1.388：只为机器码取 IMEI 要一次「电话/设备信息」权限；被拒不影响任何功能。 */
    private static boolean imeiAsked;

    private void requestImeiPermissionOnce() {
        try {
            if (Build.VERSION.SDK_INT < 23 || imeiAsked) {
                return;
            }
            imeiAsked = true;
            if (checkSelfPermission("android.permission.READ_PHONE_STATE")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            Logger.log(this, "授权：申请「电话状态」权限（机器码取 IMEI 用）");
            requestPermissions(new String[]{"android.permission.READ_PHONE_STATE"}, 1002);
        } catch (Throwable ignored) {
        }
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.areNotificationsEnabled()) {
                toast("通知已开启");
            } else {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(i);
            }
        }
    }

    // ---------------------------------------------------------------- 操作

    /** v2.1.46：锁屏解锁密码输入框（只收数字；默认值沿用 Config 里的存量配置）。 */
    private void initPinField() {
        if (etPin == null) {
            return;
        }
        etPin.setText(Config.pin(this));
        etPin.setSelection(etPin.getText().length());
        etPin.setHint("必填：手机锁屏密码（纯数字）");
        applyPinVisibility(cbShowPin != null && cbShowPin.isChecked());
        if (cbShowPin != null) {
            cbShowPin.setOnCheckedChangeListener((btn, checked) -> applyPinVisibility(checked));
        }
        refreshPinHint();
    }

    private void applyPinVisibility(boolean show) {
        if (etPin == null) {
            return;
        }
        etPin.setTransformationMethod(show
                ? null
                : android.text.method.PasswordTransformationMethod.getInstance());
        if (etPin.getText() != null) {
            etPin.setSelection(etPin.getText().length());
        }
    }

    private void refreshPinHint() {
        if (tvPinHint == null) {
            return;
        }
        String pin = Config.pin(this);
        tvPinHint.setText(pin.isEmpty()
                ? "未填写：自动打卡遇到锁屏时无法解锁，请先填手机锁屏密码"
                : "当前生效：" + maskPinText(pin) + "（只存本机；自动打卡遇到锁屏时用它解锁）");
        tvPinHint.setTextColor(pin.isEmpty() ? COLOR_FAIL : COLOR_MUTED);
    }

    private String maskPinText(String pin) {
        if (pin == null || pin.isEmpty()) {
            return "未设置";
        }
        if (pin.length() <= 2) {
            return pin.substring(0, 1) + "***";
        }
        return pin.charAt(0) + "****" + pin.charAt(pin.length() - 1);
    }

    private void saveConfig() {
        int hour = pickerHour(timePicker);
        int minute = pickerMinute(timePicker);
        int rHour = pickerHour(remindPicker);
        int rMinute = pickerMinute(remindPicker);
        String pkgText = etPackage.getText().toString().trim();
        if (TextUtils.isEmpty(pkgText)) {
            pkgText = Config.DEF_PACKAGE;
            etPackage.setText(pkgText);
        }
        // v2.1.48：解锁密码没有默认值，必须在这里填过才能保存，否则自动打卡锁屏时解不开
        String pinText = etPin == null ? "" : etPin.getText().toString().replaceAll("[^0-9]", "");
        if (pinText.length() < 4) {
            toast("请先填写手机锁屏密码（至少 4 位数字）");
            if (etPin != null) {
                etPin.requestFocus();
            }
            return;
        }
        if (etPin != null && !pinText.equals(etPin.getText().toString())) {
            etPin.setText(pinText);
            etPin.setSelection(pinText.length());
        }
        Config.setPin(this, pinText);
        refreshPinHint();

        Config.setTime(this, hour, minute);
        Config.setTargetPackage(this, pkgText);
        Config.setEnabled(this, cbEnabled.isChecked());
        Config.setRemindTime(this, rHour, rMinute);
        Config.setRemindEnabled(this, cbRemind.isChecked());

        if (cbEnabled.isChecked()) {
            CheckinScheduler.scheduleDaily(this);
        } else {
            CheckinScheduler.cancel(this);
            Config.setNextTrigger(this, 0L);
        }
        CheckinScheduler.scheduleReminderDaily(this);

        // 通知副标题跟着新设置走，保存后立刻刷新，不再出现「设置 00:32、通知写 7:00」
        KeepAliveService.updateNotification(this);

        Logger.log(this, String.format(Locale.CHINA,
                "配置已保存：每天 %02d:%02d 准点执行，包名 %s，自动签到 %s，未打卡提醒 %02d:%02d（%s），锁屏密码 %s",
                hour, minute, pkgText, cbEnabled.isChecked() ? "开" : "关",
                rHour, rMinute, cbRemind.isChecked() ? "开" : "关", maskPinText(pinText)));
        toast("已保存并重新排程");
        refreshStatus();
    }

    /**
     * 点「手动执行签到」时如果权限没齐：先用无障碍把能补的权限补齐，
     * 不再弹窗让用户自己去设置里开；补齐并等到服务连上后自动开跑。
     */
    private void autoFixPermissionsThen(String source) {
        new Thread(() -> {
            accWriteAt = System.currentTimeMillis();
            if (!isAccessibilityOn()) {
                A11yKeeper.ensure(this);
                accWriteAt = System.currentTimeMillis();
            }
            boolean ready = false;
            for (int i = 0; i < 10; i++) {
                if (isAccessibilityOn()) {
                    ready = true;
                    break;
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                    // ignore
                }
            }
            final boolean ok = ready;
            runOnUiThread(() -> {
                refreshStatus();
                refreshToday();
                if (ok) {
                    runNow(source, true);
                } else {
                    toast("请先在系统里开启无障碍服务，再点「手动执行签到」");
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Throwable ignored) {
                    }
                }
            });
        }, "auto-perm").start();
    }

    /** 主页主按钮：空闲时开始签到，执行中则变成「停止」，点了立刻中止本次流程。 */
    private void onRunButton() {
        CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
        if (svc != null && svc.isBusy()) {
            svc.abortByUser();
            refreshToday();
            return;
        }
        runNow("手动执行签到");
    }

    private void runNow(String source) {
        runNow(source, false);
    }

    private void runNow(String source, boolean healed) {
        // 2.1.430（用户口径）：所有文件访问是硬闸——没开就不许开始签到，
        // 否则本轮写不进 Documents 副本，卸载重装等于白跑。
        if (Build.VERSION.SDK_INT >= 30 && !License.canPublic()) {
            Logger.log(this, "所有文件访问没开，硬闸拦住本次「" + source + "」，先去开权限");
            toast("请先开启「所有文件访问」：跨卸载备份授权记录只靠它，没开不能开始签到");
            License.askAllFilesAccess(this);
            refreshStatus();
            return;
        }
        CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
        if (svc == null || !isAccessibilityOn()) {
            if (!healed) {
                autoFixPermissionsThen(source);
            } else {
                toast("无障碍还没连上，请再点一次「手动执行签到」");
            }
            return;
        }
        if (svc.isBusy()) {
            toast("上一次还在执行，稍等一下");
            return;
        }
        // 2.1.119：今天已签到还点「手动执行签到」时，明确告诉用户是在复核，而不是静默什么都不发生
        if (SignGuard.okToday(this)) {
            toast("正在复核本轮签到状态，稍等");
        } else {
            toast("已开始执行，结果会自动记录并通知");
        }
        svc.startTask(source);
        refreshToday();
        handler.postDelayed(() -> {
            refreshToday();
            loadRecords();
            loadLog();
        }, 2500);
    }

    private void loadLog() {
        // 2.1.222：读日志挪到后台线程（当天日志上万行，主线程读会明显卡顿）
        logFp = fpOf(newestLogFile());
        bgIo.execute(() -> {
            final String text = Logger.tail(MainActivity.this, 200);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || tvLog == null) {
                    return;
                }
                tvLog.setText(text);
            });
        });
    }

    private static long fpOf(File f) {
        if (f == null || !f.exists()) {
            return 0L;
        }
        return (f.length() << 20) ^ f.lastModified();
    }

    private File recordsFile() {
        return new File(getFilesDir(), "records.tsv");
    }

    private File newestLogFile() {
        File dir = new File(getFilesDir(), "logs");
        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) {
            return null;
        }
        File best = fs[0];
        for (File f : fs) {
            if (f.lastModified() > best.lastModified()) {
                best = f;
            }
        }
        return best;
    }

    /** 记录没变化就什么都不做（滚动/切页时不再反复 removeAllViews + 重建 30 行）。 */
    private void loadRecordsIfChanged() {
        long fp = fpOf(recordsFile());
        if (fp == recFp) {
            return;
        }
        recFp = fp;
        loadRecords();
    }

    private void loadLogIfChanged() {
        long fp = fpOf(newestLogFile());
        if (fp == logFp) {
            return;
        }
        logFp = fp;
        loadLog();
    }

    private void showLastShot() {
        String path = Config.lastShot(this);
        if (TextUtils.isEmpty(path)) {
            toast("还没有截图");
            return;
        }
        File f = new File(path);
        if (!f.exists()) {
            toast("截图文件不存在：" + path);
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(BitmapFactory.decodeFile(path));
        new AlertDialog.Builder(this)
                .setTitle("最近一次执行截图")
                .setView(iv)
                .setPositiveButton("关闭", null)
                .show();
    }

    // ---------------------------------------------------------------- 页面切换

    private void switchTab(int tab) {
        currentTab = tab;
        if (pageHome == null) {
            return;
        }
        if (blurBackdrop != null) {
            blurBackdrop.setSource(tab == TAB_HOME ? pageHome
                    : (tab == TAB_RECORDS ? pageRecords : pageSettings));
        }
        pageHome.setVisibility(tab == TAB_HOME ? View.VISIBLE : View.GONE);
        pageRecords.setVisibility(tab == TAB_RECORDS ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(tab == TAB_SETTINGS ? View.VISIBLE : View.GONE);
        tintTab(ivTabHome, tvTabHome, tab == TAB_HOME);
        tintTab(ivTabRecords, tvTabRecords, tab == TAB_RECORDS);
        tintTab(ivTabSettings, tvTabSettings, tab == TAB_SETTINGS);
        if (tab == TAB_RECORDS) {
            // 2.1.223：内容没变就复用已有列表，切页瞬开（之前每次切页都重建 30 行 + 解码缩略图）
            loadRecordsIfChanged();
            // 2.1.430：进来先刷一次授权副本落盘时间
            refreshLicCopy();
        } else if (tab == TAB_SETTINGS) {
            loadLogIfChanged();
        } else {
            refreshStatus();
            refreshToday();
        }
    }

    /** 2.1.430：记录页顶部那行「授权副本：Documents 已于 HH:mm 备份」。 */
    private void refreshLicCopy() {
        if (tvLicCopy == null) {
            return;
        }
        String desc = License.publicCopyDesc(this);
        tvLicCopy.setText(desc);
        boolean ok = Build.VERSION.SDK_INT < 30 || License.canPublic();
        tvLicCopy.setTextColor(ok && License.publicCopyTime() > 0 ? COLOR_MUTED : COLOR_WARN);
    }

    private void tintTab(ImageView iv, TextView tv, boolean on) {
        int c = Color.parseColor(on ? "#2563EB" : "#8E99AB");
        if (iv != null) {
            iv.setColorFilter(c);
        }
        if (tv != null) {
            tv.setTextColor(c);
            tv.setTypeface(null, on ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
        // iOS 风：选中项是白色圆角胶囊，未选中透明
        LinearLayout box = iv == null ? null
                : (iv.getId() == R.id.ivTabHome ? tabHomeBox
                : (iv.getId() == R.id.ivTabRecords ? tabRecordsBox : tabSettingsBox));
        if (box != null) {
            box.setBackgroundResource(on ? R.drawable.bg_tab_selected : 0);
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            // 从后台/最近任务回到前台时，同样强制重绘一次，去掉整页灰蒙层
            final android.view.View deco = getWindow().getDecorView();
            deco.invalidate();
            deco.postDelayed(deco::invalidate, 150);
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1001 && grantResults.length > 0
                && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            toast("未授予通知权限，结果通知与未打卡提醒将不可见");
        }
        if (requestCode == 1002) {
            // 2.1.388：电话状态权限回调——重探 IMEI，机器码口径可能从硬件锚点切成 IMEI
            License.resetImeiCache();
            boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            String imei = License.imeiOf(this);
            Logger.log(this, "授权：电话状态权限" + (ok ? "已给" : "被拒") + "，机器码口径="
                    + (imei.isEmpty() ? "硬件锚点（" + License.imeiReason() + "）" : "IMEI " + imei));
            recreate();
        }
    }

    /** 首页「即将过期」卡片：券列表最上面那张（最早到期）的到期日 - 今天 */
    private void renderCoupons() {
        if (tvExpiring == null) {
            return;
        }
        String expire = Coupons.topExpire(this);
        int left = daysLeft(expire);
        if (expire.isEmpty() || left == Integer.MAX_VALUE) {
            tvExpiring.setText("优惠券还剩 — 天到期");
            tvExpiring.setTextColor(0xFF9CA3AF);
            setExpiringDate("到期时间 —");
        } else if (left < 0) {
            tvExpiring.setText("优惠券已过期");
            tvExpiring.setTextColor(0xFF9CA3AF);
            setExpiringDate("到期时间 " + mdOf(expire));
        } else {
            tvExpiring.setText("优惠券还剩 " + left + " 天到期");
            tvExpiring.setTextColor(0xFFEC4899);
            setExpiringDate("到期时间 " + mdOf(expire));
        }
    }

    private void setExpiringDate(String text) {
        if (tvExpiringDate == null) {
            return;
        }
        tvExpiringDate.setText(text);
        tvExpiringDate.setTextColor(0xFF4B5563);
    }

    /** 2026-11-21 → 11月21日 23:59（月/日取券列表第一行的数值，不补零） */
    private String mdOf(String yyyyMmDd) {
        if (yyyyMmDd == null || yyyyMmDd.length() < 10) {
            return "—";
        }
        try {
            int month = Integer.parseInt(yyyyMmDd.substring(5, 7));
            int day = Integer.parseInt(yyyyMmDd.substring(8, 10));
            return month + "月" + day + "日 23:59";
        } catch (Throwable t) {
            return "—";
        }
    }

    private int daysLeft(String yyyyMmDd) {
        if (yyyyMmDd == null || yyyyMmDd.length() < 10) {
            return Integer.MAX_VALUE;
        }
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA);
            f.setLenient(false);
            java.util.Date d = f.parse(yyyyMmDd.substring(0, 10));
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(java.util.Calendar.HOUR_OF_DAY, 0);
            c.set(java.util.Calendar.MINUTE, 0);
            c.set(java.util.Calendar.SECOND, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            long diff = d.getTime() - c.getTimeInMillis();
            return (int) (diff / (24L * 3600 * 1000));
        } catch (Throwable t) {
            return Integer.MAX_VALUE;
        }
    }


    // ---------------------------------------------------------------- 授权闸门（2.1.65）

    private View licenseMask;

    /**
     * 试用到期且未激活时，整个界面只留激活页（盖在所有内容之上，底下的标签/按钮点不到）。
     * 已激活或试用期内则只提示剩余天数，不打扰使用。
     */
    private void applyLicenseGate() {
        License.State st = License.state(this);
        if (st.mode == License.ST_ACTIVE) {
            if (licenseMask != null) {
                removeLicenseMask();
            }
            return;
        }
        if (st.mode == License.ST_TRIAL) {
            if (licenseMask != null) {
                removeLicenseMask();
            }
            if (st.daysLeft <= 2) {
                toast("试用期还剩 " + st.daysLeft + " 天，到期后需要激活才能继续使用");
            }
            return;
        }
        // 2.1.79：没点过试用（ST_NEW）或试用已到期（ST_EXPIRED）→ 一律停在付费墙，必须购买并激活
        if (licenseMask != null) {
            return;
        }
        showActivationPage(st, false);
    }

    /**
     * 2.1.86：锁定态下的「重读授权」。用户卸载重装后，授权记录还在媒体目录 / Settings 里，
     * 但刚启动那一刻可能还没读到 → 会误判首次运行。这里按 1.5s / 4s / 9s / 18s / 30s 多次重读，读到就自动解锁。
     */
    private void startLicenseRecheck() {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final long[] delays = {1500, 4000, 9000, 18000, 30000};
        for (long delay : delays) {
            h.postDelayed(() -> {
                if (!lockScreen || isFinishing()) {
                    return;
                }
                new Thread(() -> {
                    boolean unlocked = !License.locked(this);
                    if (unlocked) {
                        runOnUiThread(() -> {
                            if (!lockScreen) {
                                return;
                            }
                            Logger.log(this, "授权：重读系统目录记录成功，自动解锁进入主页");
                            lockScreen = false;
                            removeLicenseMask();
                            recreate();
                        });
                    }
                }, "license-recheck").start();
            }, delay);
        }
    }

    /** 付费墙底部「重新读取授权」：立刻重读一次，读到有效记录就进主页。 */
    private void reloadLicenseNow() {
        toast("正在重读授权记录…");
        new Thread(() -> {
            boolean unlocked = !License.locked(this);
            runOnUiThread(() -> {
                if (unlocked) {
                    Logger.log(this, "授权：点「重新读取授权」成功，进入主页");
                    lockScreen = false;
                    removeLicenseMask();
                    recreate();
                } else {
                    toast("没读到有效授权：请确认激活码还没激活，或重装后多等几秒再点一次");
                }
            });
        }, "license-reload").start();
    }

    private void removeLicenseMask() {
        try {
            android.view.ViewGroup root = findViewById(android.R.id.content);
            root.removeView(licenseMask);
        } catch (Throwable ignored) {
        }
        licenseMask = null;
    }

    /**
     * 2.1.68（用户口径）：这一页**只做激活**，不生成任何激活码。
     * 机器码 / 识别号由 App 读 ANDROID_ID + 品牌/厂商/机型/设备/主板/硬件 自动算出并落到系统目录；
     * 用户把机器码发给卖家购买，卖家按机器码下发对应时长的激活码，用户粘进来点激活即可。
     * 激活成功立刻把「机器码 + 套餐 + 订单号 + 支付/激活时间」发一封存档邮件。
     */
    /** 主页点「试用中 / 月卡会员」时打开的付费墙：带「返回」按钮，可退出继续用。 */
    private void openPaywall() {
        if (licenseMask != null) {
            return;
        }
        showActivationPage(License.state(this), true);
    }

    private void showActivationPage(License.State st, boolean closable) {
        float d = getResources().getDisplayMetrics().density;

        FrameLayout mask = new FrameLayout(this);
        mask.setBackgroundColor(Color.parseColor("#F6F7FB"));
        mask.setClickable(true);

        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (36 * d), (int) (20 * d), (int) (28 * d));

        if (closable) {
            android.widget.Button btnClose = new android.widget.Button(this);
            btnClose.setText("← 返回，继续使用");
            btnClose.setAllCaps(false);
            btnClose.setTextSize(14);
            btnClose.setTextColor(COLOR_MUTED);
            btnClose.setBackgroundColor(Color.TRANSPARENT);
            btnClose.setPadding(0, (int) (6 * d), 0, (int) (6 * d));
            btnClose.setOnClickListener(v -> removeLicenseMask());
            box.addView(btnClose);
        }

        TextView title = new TextView(this);
        title.setText(st.mode == License.ST_ACTIVE ? "续费会员（在当前到期时间上叠加）" : "购买并激活");
        title.setTextSize(24);
        title.setTextColor(Color.parseColor("#111827"));
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("本机机器码就是唯一身份，已由 App 自动识别（不用你填）。\n"
                + "复制机器码发给卖家 → 付款购买 → 把卖家发来的激活码粘到下面，点「激活」即可进入主页。");
        sub.setTextSize(13);
        sub.setTextColor(COLOR_MUTED);
        sub.setLineSpacing(0, 1.5f);
        sub.setPadding(0, (int) (10 * d), 0, (int) (14 * d));
        box.addView(sub);

        // ---- 2.1.79 试用区：没点过试用 → 「试用 7 天」按钮；试用已用完 → 无试用天数、没有按钮 ----
        LinearLayout trialCard = new LinearLayout(this);
        trialCard.setOrientation(LinearLayout.VERTICAL);
        trialCard.setPadding((int) (16 * d), (int) (14 * d), (int) (16 * d), (int) (14 * d));
        trialCard.setBackgroundColor(Color.parseColor("#F1F5F9"));

        TextView tvTrial = new TextView(this);
        if (st.mode == License.ST_NEW) {
            tvTrial.setText("试用 7 天　从点下面按钮这天开始算，到期后需购买激活");
            tvTrial.setTextColor(Color.parseColor("#111827"));
        } else if (st.mode == License.ST_TRIAL) {
            tvTrial.setText("试用中：剩余 " + st.daysLeft + " 天\n试用到期后必须购买并激活才能继续使用");
            tvTrial.setTextColor(Color.parseColor("#1D4ED8"));
        } else if (st.mode == License.ST_ACTIVE) {
            // 2.1.89：已激活用户点开付费墙时，原来错走「试用天数：无」分支，看着像试用已废
            tvTrial.setText(st.planLabel() + "：剩余 " + st.daysLeft + " 天（到期 "
                    + License.fmt(st.activeUntil) + "）\n续费：付款后把新激活码粘到下面点「激活」，时长会叠在当前到期时间上");
            tvTrial.setTextColor(Color.parseColor("#047857"));
        } else {
            tvTrial.setText("试用天数：无（7 天试用已用完）\n需要点下面「购买并激活」，否则无法使用");
            tvTrial.setTextColor(COLOR_FAIL);
        }
        tvTrial.setTextSize(13);
        tvTrial.setLineSpacing(0, 1.4f);
        trialCard.addView(tvTrial);

        if (st.mode == License.ST_NEW) {
            android.widget.Button btnTrial = new android.widget.Button(this);
            btnTrial.setText("试用 7 天");
            btnTrial.setAllCaps(false);
            btnTrial.setTextColor(Color.WHITE);
            btnTrial.setBackgroundColor(COLOR_STATE_BLUE);
            btnTrial.setOnClickListener(v -> {
                if (!License.startTrial(this)) {
                    toast("这台机器的试用已经开过了，请购买并激活");
                    return;
                }
                License.State t = License.state(this);
                Logger.log(this, "授权：点「试用 7 天」，剩余 " + t.daysLeft + " 天，机器码 " + t.machine);
                toast("试用已开始：剩余 " + t.daysLeft + " 天");
                lockScreen = false;
                removeLicenseMask();
                recreate();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = (int) (10 * d);
            trialCard.addView(btnTrial, tlp);
        }

        // 2.1.390：真正能活过卸载重装的副本在 /sdcard/Documents/didi，读写它要「所有文件访问」；
        // 卸载重装后权限会清掉，所以每次装完都要点一次，点完回来会自动按真实剩余天数解锁。
        if (!License.canAllFiles(this)) {
            TextView tvAf = new TextView(this);
            tvAf.setText("⚠ 还没给「所有文件访问」：这份试用/激活记录是本机唯一能活过卸载重装的位置。"
                    + "点下面按钮开一下；卸载重装后再点一次，App 会按真实剩余天数继续，不会重置成 7 天。");
            tvAf.setTextSize(12);
            tvAf.setTextColor(COLOR_FAIL);
            tvAf.setLineSpacing(0, 1.4f);
            LinearLayout.LayoutParams afp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            afp.topMargin = (int) (10 * d);
            trialCard.addView(tvAf, afp);

            android.widget.Button btnAf = new android.widget.Button(this);
            btnAf.setText("开启「所有文件访问」");
            btnAf.setAllCaps(false);
            btnAf.setTextSize(13);
            btnAf.setOnClickListener(v -> {
                Logger.log(this, "授权：用户去开「所有文件访问」");
                License.askAllFilesAccess(this);
            });
            LinearLayout.LayoutParams abp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            abp.topMargin = (int) (8 * d);
            trialCard.addView(btnAf, abp);
        }

        // 2.1.388：卸载重装不重置试用的前提——把记录写进系统设置，需要一次性给「修改系统设置」
        if (!License.canWriteSystemSettings(this)) {
            TextView tvSys = new TextView(this);
            tvSys.setText("⚠ 还没给「修改系统设置」：试用/激活记录只能写在 App 内部，卸载重装会从头算。"
                    + "点下面按钮开一下，之后卸载重装也按真实剩余天数算。");
            tvSys.setTextSize(12);
            tvSys.setTextColor(COLOR_FAIL);
            tvSys.setLineSpacing(0, 1.4f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = (int) (10 * d);
            trialCard.addView(tvSys, slp);

            android.widget.Button btnSys = new android.widget.Button(this);
            btnSys.setText("开启「修改系统设置」");
            btnSys.setAllCaps(false);
            btnSys.setTextSize(13);
            btnSys.setOnClickListener(v -> {
                Logger.log(this, "授权：用户去开「修改系统设置」");
                License.askSystemSettingsPermission(this);
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = (int) (8 * d);
            trialCard.addView(btnSys, blp);
        }

        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tclp.bottomMargin = (int) (16 * d);
        box.addView(trialCard, tclp);

        // 机器码（唯一身份）
        TextView lbMachine = new TextView(this);
        lbMachine.setText(License.imeiOf(this).isEmpty()
                ? "机器码（硬件锚点：本机 IMEI 不可读，Android 10+ 限制）"
                : "机器码（IMEI）");
        lbMachine.setTextSize(13);
        lbMachine.setTextColor(COLOR_MUTED);
        box.addView(lbMachine);

        TextView tvMachine = new TextView(this);
        tvMachine.setText(st.machine);
        tvMachine.setTextSize(22);
        tvMachine.setTextColor(COLOR_STATE_BLUE);
        tvMachine.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        tvMachine.setTextIsSelectable(true);
        tvMachine.setPadding(0, (int) (6 * d), 0, (int) (6 * d));
        box.addView(tvMachine);

        android.widget.Button btnCopy = new android.widget.Button(this);
        btnCopy.setText("复制机器码");
        btnCopy.setAllCaps(false);
        btnCopy.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("机器码", st.machine));
            }
            toast("机器码已复制，发给卖家购买");
        });
        box.addView(btnCopy);

        // 识别号（仅存档/对账用，激活不需要它）
        TextView tvId = new TextView(this);
        tvId.setText("识别号 " + st.idCode + "（仅存档用，激活不需要）");
        tvId.setTextSize(12);
        tvId.setTextColor(COLOR_MUTED);
        tvId.setTextIsSelectable(true);
        tvId.setPadding(0, (int) (10 * d), 0, (int) (4 * d));
        box.addView(tvId);

        // 价格
        TextView price = new TextView(this);
        price.setText("价格：一个月 1 元　|　一年 10 元（付款时备注机器码）");
        price.setTextSize(13);
        price.setTextColor(Color.parseColor("#111827"));
        price.setPadding(0, (int) (16 * d), 0, (int) (10 * d));
        box.addView(price);

        // 收款码
        android.graphics.Bitmap qrBmp = loadQrBitmap();
        int qrId = getResources().getIdentifier("alipay_qr", "drawable", getPackageName());
        if (qrBmp != null || qrId != 0) {
            ImageView qr = new ImageView(this);
            if (qrBmp != null) {
                qr.setImageBitmap(qrBmp);
            } else {
                qr.setImageResource(qrId);
            }
            qr.setAdjustViewBounds(true);
            int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.50f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, w);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            box.addView(qr, lp);
        } else {
            TextView noQr = new TextView(this);
            noQr.setText("付款：联系卖家获取支付宝收款码，付款时备注机器码。");
            noQr.setTextSize(13);
            noQr.setTextColor(COLOR_WARN);
            noQr.setPadding(0, (int) (6 * d), 0, 0);
            box.addView(noQr);
        }

        // 2.1.95（用户口径）：付费墙上必须有一个真正能点的「购买并激活」按钮，
        // 点开是付款指引（机器码 + 收款码 + 怎么拿激活码），不是只写一行价格文字。
        android.widget.Button btnBuy = new android.widget.Button(this);
        btnBuy.setText(st.mode == License.ST_ACTIVE ? "续费会员　1 元/月　·　10 元/年"
                : "购买并激活　1 元/月　·　10 元/年");
        btnBuy.setAllCaps(false);
        btnBuy.setTextColor(Color.WHITE);
        btnBuy.setTextSize(16);
        btnBuy.setBackgroundColor(COLOR_STATE_BLUE);
        LinearLayout.LayoutParams buyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        buyLp.topMargin = (int) (12 * d);
        box.addView(btnBuy, buyLp);

        // 激活码
        TextView lbCode = new TextView(this);
        lbCode.setText("激活码（卖家按机器码发给你）");
        lbCode.setTextSize(13);
        lbCode.setTextColor(COLOR_MUTED);
        lbCode.setPadding(0, (int) (18 * d), 0, (int) (4 * d));
        box.addView(lbCode);

        EditText etCode = new EditText(this);
        etCode.setHint("粘贴激活码，如 M-20261228-XXXX-XXXX-XXXX-XXXX");
        etCode.setTextSize(15);
        etCode.setSingleLine(true);
        box.addView(etCode);

        android.widget.Button btnAct = new android.widget.Button(this);
        btnAct.setText("激活");
        btnAct.setAllCaps(false);
        btnAct.setTextColor(Color.WHITE);
        btnAct.setBackgroundColor(COLOR_OK);
        btnAct.setPadding(0, (int) (10 * d), 0, (int) (10 * d));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = (int) (18 * d);
        btnAct.setOnClickListener(v -> {
            String in = etCode.getText().toString().trim();
            String orderNo = "";
            if (in.isEmpty()) {
                toast("请先粘贴激活码");
                return;
            }
            if (!License.activate(this, in)) {
                toast("激活码无效：不是本机机器码对应的码，或已过期");
                return;
            }
            License.State now = License.state(this);
            long at = System.currentTimeMillis();
            Logger.log(this, "授权：激活成功，机器码 " + now.machine + "，订单号 "
                    + (orderNo.isEmpty() ? "未填" : orderNo) + "，到期 " + now.activeUntil
                    + "，剩余 " + now.daysLeft + " 天");

            // 本地存档 + 自动发存档邮件（机器码 / 套餐 / 订单号 / 支付激活时间）
            String archive = License.buildActivationArchive(this, in, orderNo, at);
            License.appendActivationLog(this, archive);
            Mailer.sendArchiveAsync(this, "[滴滴自动签到] 激活存档 " + now.machine, archive,
                    (ok, detail) -> runOnUiThread(() -> {
                        toast(ok ? "激活成功，存档邮件已发送"
                                : "激活成功；存档邮件未发出（已本地存档 activations.txt）");
                    }));

            // 激活成功：整页重建，付费墙随之撤掉，进入主页
            lockScreen = false;
            removeLicenseMask();
            recreate();
        });
        box.addView(btnAct, blp);

        final EditText codeBox = etCode;
        btnBuy.setOnClickListener(v -> showBuyDialog(st, codeBox));

        TextView tip = new TextView(this);
        tip.setText("说明：\n"
                + "· 机器码由 App 自动识别本机硬件，卸载重装也不会变，一机一码；\n"
                + "· 换手机 / 恢复出厂 / 刷机后机器码会变，按新机器码重新购买；旧机器码一律不再使用；\n"
                + "· 同一台机器再买一次，到期时间会自动往后顺延；\n"
                + "· 存档邮件发到卖家邮箱，内容含机器码、套餐、订单号、支付/激活时间。");
        // 2.1.86：卸载重装老用户自助入口（手动重读授权记录）
        android.widget.Button btnReload = new android.widget.Button(this);
        btnReload.setText("已购买过？重新读取授权");
        btnReload.setAllCaps(false);
        btnReload.setTextSize(13);
        btnReload.setOnClickListener(v -> reloadLicenseNow());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = (int) (14 * d);
        box.addView(btnReload, rlp);

        // 2.1.92：想让试用/激活记录活过卸载重装，必须给「所有文件访问」。
        if (Build.VERSION.SDK_INT >= 30 && !License.canPublic()) {
            android.widget.Button btnAll = new android.widget.Button(this);
            btnAll.setText("授权「所有文件访问」（防卸载重装后试用被重置）");
            btnAll.setAllCaps(false);
            btnAll.setTextSize(13);
            btnAll.setOnClickListener(v -> requestAllFiles());
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            alp.topMargin = (int) (14 * d);
            box.addView(btnAll, alp);
        }

        // 付费墙上的「检查更新」：锁在旧版本会很难受，这里留一个口子（有包就装）
        android.widget.Button btnUpd = new android.widget.Button(this);
        btnUpd.setText("检查更新");
        btnUpd.setAllCaps(false);
        btnUpd.setTextSize(13);
        btnUpd.setOnClickListener(v -> {
            if (UpdateChecker.hasPending(this)) {
                toast("正在安装已下载的新版本…");
                UpdateChecker.installPending(this);
                return;
            }
            toast("正在检查更新…");
            UpdateChecker.silentCheck(this, null);
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = (int) (14 * d);
        box.addView(btnUpd, ulp);

        tip.setTextSize(12);
        tip.setTextColor(COLOR_MUTED);
        tip.setLineSpacing(0, 1.5f);
        tip.setPadding(0, (int) (20 * d), 0, 0);
        box.addView(tip);

        sc.addView(box);
        mask.addView(sc, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        android.view.ViewGroup root = findViewById(android.R.id.content);
        root.addView(mask, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        licenseMask = mask;
        Logger.log(this, "授权：停在激活页（机器码 " + st.machine + "，识别号 " + st.idCode
                + "，邮件配置 " + Mailer.summary(this) + "）");
    }

    /** 付款指引：机器码 + 收款码 + 怎么拿激活码，点「去粘贴激活码」直接跳到输入框。 */
    private void showBuyDialog(License.State st, EditText codeBox) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (18 * d), (int) (20 * d), (int) (8 * d));

        TextView s1 = new TextView(this);
        s1.setText("第 1 步：复制机器码（这台机器的唯一身份，付款备注用）");
        s1.setTextSize(13);
        s1.setTextColor(COLOR_MUTED);
        box.addView(s1);

        TextView mv = new TextView(this);
        mv.setText(st.machine);
        mv.setTextSize(22);
        mv.setTextColor(COLOR_STATE_BLUE);
        mv.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        mv.setTextIsSelectable(true);
        mv.setPadding(0, (int) (6 * d), 0, (int) (6 * d));
        box.addView(mv);

        android.widget.Button cp = new android.widget.Button(this);
        cp.setText("复制机器码");
        cp.setAllCaps(false);
        cp.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("机器码", st.machine));
            }
            toast("机器码已复制");
        });
        box.addView(cp);

        TextView s2 = new TextView(this);
        s2.setText("第 2 步：支付宝扫码付款　一个月 1 元 / 一年 10 元（备注机器码）");
        s2.setTextSize(13);
        s2.setTextColor(COLOR_MUTED);
        s2.setPadding(0, (int) (14 * d), 0, (int) (6 * d));
        box.addView(s2);

        android.graphics.Bitmap qb = loadQrBitmap();
        int qrId = getResources().getIdentifier("alipay_qr", "drawable", getPackageName());
        if (qb != null || qrId != 0) {
            ImageView qr = new ImageView(this);
            if (qb != null) {
                qr.setImageBitmap(qb);
            } else {
                qr.setImageResource(qrId);
            }
            qr.setAdjustViewBounds(true);
            int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.55f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, w);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            box.addView(qr, lp);
        } else {
            TextView noQr = new TextView(this);
            noQr.setText("找卖家要支付宝收款码（付款时一定备注机器码，方便对账发码）");
            noQr.setTextSize(13);
            noQr.setTextColor(COLOR_WARN);
            box.addView(noQr);
        }

        TextView s3 = new TextView(this);
        s3.setText("第 3 步：卖家按机器码发激活码给你，粘到激活框里点「激活」即可用");
        s3.setTextSize(13);
        s3.setTextColor(COLOR_MUTED);
        s3.setPadding(0, (int) (14 * d), 0, (int) (4 * d));
        box.addView(s3);

        ScrollView scc = new ScrollView(this);
        scc.addView(box);
        new android.app.AlertDialog.Builder(this)
                .setTitle(st.mode == License.ST_ACTIVE ? "续费会员" : "购买并激活")
                .setView(scc)
                .setPositiveButton("去粘贴激活码", (dlg, w) -> {
                    if (codeBox != null) {
                        codeBox.requestFocus();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 从手机里找收款码图片（找不到返回 null）。 */
    private android.graphics.Bitmap loadQrBitmap() {
        String[] paths = {
                "/storage/emulated/0/Pictures/didi/alipay_qr.png",
                "/storage/emulated/0/Pictures/didi/alipay_qr.jpg",
                "/storage/emulated/0/Download/alipay_qr.png",
                "/storage/emulated/0/Download/alipay_qr.jpg"
        };
        for (String p : paths) {
            try {
                java.io.File f = new java.io.File(p);
                if (!f.exists()) {
                    continue;
                }
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 2;
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeFile(p, o);
                if (b != null) {
                    return b;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

}
