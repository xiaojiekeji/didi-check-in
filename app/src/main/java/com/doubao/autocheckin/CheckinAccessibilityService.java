package com.doubao.autocheckin;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.doubao.autocheckin.Coupons;
import com.doubao.autocheckin.License;
import com.doubao.autocheckin.Records;
import com.doubao.autocheckin.ScreenOcr;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CheckinAccessibilityService extends AccessibilityService {
    public static final String ACTION_RESULT = "com.doubao.autocheckin.ACTION_RESULT";
    private static final String A_CARD_BOTTOM = "sign_card_bottom";
    private static final String A_CARD_TOP = "sign_card_top";
    private static final String A_CHARGE_MINE = "charge_mine";
    private static final String A_COUPON_ENTRY = "coupon_entry";
    private static final String A_ENERGY_CHARGE = "energy_charge";
    private static final String A_HOME_FUEL = "home_fuel";
    private static final String A_MINE_MEMBER = "mine_member";
    /** 2.1.211：这四个入口「学一次坐标、以后只读坐标不识别」：
     *  加油/充电 → 充电就是快(能源卡) → 我的(充电首页底部) → 会员中心(我的页)。 */
    /** 2.1.259：加油/充电、充电就是快、我的、会员中心 这四步一律"本帧文字识别出坐标再点"，
     *  既不再按存档坐标盲点，也不再往配置里写新坐标（用户底线：不乱点未识别坐标）。 */
    /** 2.1.300（用户口径）：这三步一律「只读配置坐标、不做识别、不加等待延时」——
     *  「选择能源类型」页的「充电就是快」卡片（首次 OCR 学坐标）、充电首页底部的「我的」（首次 OCR 学坐标）、
     *  「我的」页的「会员中心」（2.1.377 起：首次在本机页面认到「会员中心」取中心点写配置，之后只读坐标）。
     *  「加油/充电」仍按链路保持每帧文字识别。 */
    private static final java.util.Set<String> COORD_ONLY_KEYS = new java.util.HashSet<>(java.util.Arrays.asList(
            A_HOME_FUEL, A_ENERGY_CHARGE, A_CHARGE_MINE, A_MINE_MEMBER));
    // 2.1.377（用户口径）：「会员中心」不再按任何百分比/固定像素算坐标。改成和其它入口同一套取点算法
    // ——首次安装在本机真实页面里认到「会员中心」（控件树节点优先，控件树没有就 OCR 文字）取其中心点
    // 写入本机坐标配置 mine_member；之后每轮只读这份配置点，不识别、不算比例。换机型、换分辨率都由
    // 该机自己的真实坐标决定，代码里不再写死任何坐标或比例。
    private static final java.util.Set<String> STRICT_TEXT_KEYS = new java.util.HashSet<>(java.util.Arrays.asList(
            A_MINE_MEMBER));
    /** 2.1.213：会员中心这一页最容易被顶部活动 banner 吞点，保持「点前必须认出文字」，
     *  认出后用存档坐标（识别位置与存档差 >240px 时按识别位置点，存档不动）。 */
    private static final String A_SIGN_CELL = "sign_cell_d";
    private static final String A_SIGN_DAY = "sign_d";
    private static final int EXP_CHARGE_HOME = 3;
    private static final int EXP_ENERGY = 2;
    private static final int EXP_MEMBER = 5;
    private static final int EXP_MINE = 4;
    private static final int EXP_NONE = 0;
    public static final String EXTRA_MSG = "msg";
    public static final String EXTRA_STATUS = "status";
    private static final long LAUNCH_GAP_MS = 450;
    private static final int MAX_CLOSE = 3;
    private static final int MAX_SCROLL_CHARGE = 2;
    private static final int MAX_SCROLL_MEMBER = 2;
    private static final int MAX_SCROLL_SIGN = 3;
    private static final int MAX_SIGN_TAP = 2;
    private static final long MIN_SHOT_INTERVAL_MS = 480;
    private static final String NEW_SIGN_TITLE = "签到领券";
    private static final long RETRY_MS = 480;
    private static final int R_FAIL = 3;
    private static final int R_SKIP = 2;
    public static final int R_STOP = 9;
    private static final int R_SUCCESS = 1;
    private static final long SETTLE_MAX_MS = 460;
    private static final long SETTLE_MIN_MS = 150;
    private static final long STAGE_TIMEOUT_MS = 15000;
    /** 2.1.328（用户口径）：超时兜底从 60 秒收紧到 15 秒 —— 页面停留超过 15 秒就结束滴滴进程重新开始签到流程。
     *  仍然是唯一一条超时口径，不再有 4~5 秒级的收工。 */
    private static final long PAGE_STAY_TIMEOUT_MS = 15000;
    private static final int ST_CHARGE = 3;
    private static final int ST_MEMBER = 5;
    private static final int ST_MINE = 4;
    private static final int ST_OPEN = 1;
    private static final int ST_OWNER = 2;
    private static final int ST_SIGN = 6;
    private static final int ST_VERIFY = 7;
    private static final long TASK_TIMEOUT_MS = 180000;
    private static final long UNLOCK_BUDGET_MS = 45000;
    private static CheckinAccessibilityService sInstance;
    /** 2.1.300：进程内「有没有活的无障碍实例」。保活只在这个为 false（真掉线）时才允许强写设置，
     *  否则非破坏式补齐，避免把自己正在跑的服务踢下线（老版本每 10 分钟掉一次的根因）。 */
    private static volatile boolean sConnected = false;
    private static volatile long sConnectedAt = 0L;
    private final android.os.Handler beatHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable beatTick = new Runnable() {
        @Override
        public void run() {
            try {
                if (sConnected && sInstance != null) {
                    A11yKeeper.beat(CheckinAccessibilityService.this);
                    beatHandler.postDelayed(this, 10 * 1000L);
                }
            } catch (Throwable ignored) {
            }
        }
    };

    /** 有没有活的无障碍服务实例（同进程静态，保活/心跳共用）。 */
    public static boolean isConnected() {
        return sConnected && sInstance != null;
    }

    public static long connectedAt() {
        return sConnectedAt;
    }
    private int[] a11yConfirmPt;
    private boolean a11yKeyOcrBusy;
    private int a11yKeyOcrTries;
    private int a11yTypeFailCount;
    private boolean actedThisPass;
    private int activityBackCount;
    private int adOverlayTaps;
    private int backOffCount;
    private int blackFrameRetry;
    private volatile boolean busy;
    private int chargeIdleWait;
    private int closeCount;
    private boolean finishedOnce;
    private boolean forcedNoRootLogged;
    private Handler handler;
    private int homeTapCount;
    private boolean keyguardBypassTried;
    private boolean keyguardTemporarilyDisabled;
    private String[] kwCharge;
    private String[] kwCheckin;
    private String[] kwClose;
    private String[] kwConfirm;
    private String[] kwLaunchAlways;
    private String[] kwLaunchOnce;
    private String[] kwLaunchPopup;
    private String[] kwMember;
    private String[] kwOwner;
    private String[] kwOwnerService;
    private String[] kwPopup;
    private String[] kwSelfPage;
    private String[] kwSignCard;
    private String[] kwSigned;
    private String[] kwSuccess;
    private Bitmap lastFrame;
    private long lastMemberTapAt;
    /** 2.1.293：最近一次点底部「我的」的时间（点完充电卡片立即点一次后，防止同一页再重复点）。 */
    private long lastMineTapAt;
    /** 本轮「会员中心」按坐标直点的次数（用于坐标没点开时的兜底）。 */
    private long lastMoreTapAt;
    private long lastNavRecoverAt;
    private long lastRelaunchAt;
    private long lastRotGuardAt;
    private long lastShotAt;
    private long lastFrameHash;
    private int lastFrameRoi;
    private boolean lastFrameCacheOk;
    private int stablePendFrames;
    private java.util.List<ScreenOcr.Word> lastFrameWords = new java.util.ArrayList<>();
    private long tapFrameHash;
    private long tapFrameHashAt;
    private boolean tapFrameHashOk;
    private boolean lastSignPageSeen;
    private long lastStartAt;
    private long lastTapAt;
    private long lastUnlockTryAt;
    private long lockFirstSeenAt;
    /** 2.1.182：刚解开锁屏后的宽限，期间不再用「帧内容」判锁屏。
     *  769J 桌面有大号时钟+日期小组件，会被 looksLikeKeyguardFrame 误判成锁屏，
     *  导致「解开→下一帧又判锁屏→再解」空转，整轮卡在解锁里。 */
    private long frameLockIgnoreUntil;
    /** 2.1.182b：单轮里「判锁屏→解锁」触发的次数，用于兜底防止再出现空转。 */
    private int lockEnterCount;
    
    private long navCoolUntil;
    private int mineMemberCoordTaps;
    private int[] memberNodePt;
    private int navNotSignCount;
    private int navRecoverCount;
    private volatile boolean ocrBusy;
    private int offTrackBackCount;
    private long overlayCoolUntil;
    private long popupFalseAt;
    /** 2.1.400（用户口径）：关掉一次弹窗后的宽限时刻 —— 宽限内不判页面卡住、不判超时重启，等页面自己稳下来。 */
    private long postCloseGraceUntil;
    /** 2.1.400：关窗后宽限期的日志节流时刻。 */
    private long graceLogAt;
    /** 2.1.400：「没识别到弹窗」这条日志的节流时刻（弹窗盘点已改为每帧都问）。 */
    private long popupNoneLogAt;
    /** 2.1.364（用户口径）：「加油/充电」点完直接点「充电」配置坐标的时间点（0 = 没有待办）。 */
    private long pendingChargeAt;
    private boolean ownerServiceClicked;
    /** 2.1.158：开跑时滴滴停在上次的深层页（优惠券列表/会员中心）→ 先按返回退回，避免反复拉起却没回到首页。 */
    private int didiDeepBacks;
    private long pauseBeganAt;
    private boolean paused;
    private long pausedAccum;
    private String pendAnchor;
    private long pendAt;
    private int pendFromStage;
    private int pinSubmitCount;
    private String pkg;
    private boolean popupCloseTried;
    private boolean recordBackTried;
    private View runBar;
    private TextView runBarBtn;
    private TextView runBarText;
    private WindowManager runBarWm;
    private String sameTapRetryName;
    private int scrollChargeCount;
    private int scrollMemberCount;
    private int scrollSignCount;
    private long settleUntil;
    private int shotBackCount;
    private boolean shotPending;
    // 2.1.254：每轮一个递增编号，截图的 22 秒兜底收尾必须校验编号，避免上一轮的兜底把新一轮提前收掉
    private int runId;
    private int misBacks;
    private final java.util.concurrent.atomic.AtomicInteger runIdRef = new java.util.concurrent.atomic.AtomicInteger(0);
    private Runnable shotFallback;
    /**
     * 2.1.303（用户口径）：记录这一轮每一步到底是怎么执行的，签到记录页按文字显示：
     * 例「加油/充电（文字识别） → 充电（坐标） → 我的（坐标） → 会员中心（坐标） → 优惠券（坐标）」
     */
    private final java.util.LinkedHashMap<String, String> chainModes = new java.util.LinkedHashMap<>();
    private boolean signByCoord;
    private boolean signCoordRetry;
    private int signCycleDay;
    private int signIdleWait;
    private long signPageEnterAt;
    private int signTapCount;
    private int signUpExtra;
    private boolean silentRootLogged;
    private boolean skipOnceLogged;
    private int stage;
    private long stageStart;
    /** 2.1.322：真正进入本阶段的时刻（enter/forceStage 时写），用来判「页面停留超过 15 秒」。 */
    private long stageEnterAt;
    private int stageTimeoutRestarts;
    private int timeoutRestarts;
    private int stallCloseTaps;
    private int stallTicks;
    private int stationDetailBackCount;
    private long taskStart;
    private long unknownPageSince;
    private int unlockTryCount;
    /** 2.1.169：连续几帧看到系统「口袋防误触」页。 */
    private int pocketSeen;
    private PowerManager.WakeLock wakeLock;
    private static final String[] CHARGE_STRICT = {"滴滴充电", "小桔充电"};
    private static final String[] NOT_SIGN_PAGE = {"开会员预计", "开会员预直", "超值场站推荐", "新站特惠"};
    private static final String[] KW_OFF_TRACK = {"全部订单", "订单详情", "订单号", "开发票", "开票信息", "发票抬头", "消息中心", "系统消息", "账户与安全", "个人资料", "常见问题", "联系客服", "搜索机票", "经济舱", "订酒店", "入住日期", "房型", "活动规则", "抽奖次数", "活动奖品", "搜索附近的加油站", "满200必省", "滴滴加油"};
    private static final String[] DANGER_PAGES = {"添加爱车", "添加愛车", "车牌号码", "请输入验证码", "验证码已发送", "解锁车主权益"};
    private static final String[] BOTTOM_TABS = {"首页", "我的", "消息", "订单", "充电", "发现", "车主"};
    private static final String[] NAV_PKGS = {"com.autonavi.minimap", "com.baidu.BaiduMap", "com.tencent.map", "com.google.android.apps.maps", "com.sdu.didi.gsui", "cld.navi.c3239.mainframe"};
    private static final String[] kwAdOverlay = {"参与阶梯冲单", "赢层层好礼", "复仇者", "MARVEL", "漫威", "阶梯冲单", "立即赢取", "双旦", "快充多福利多", "领取福利", "免费赢", "立即领取", "充电券包", "充电度数", "度电"};
    private static final String[] kwActivity = {"活动规则", "活动时间", "活动说明", "活动详情", "抽奖次数", "邀请好友", "立即参与", "参与活动", "分享给好友", "恭喜获得", "已获得奖励"};
    private static final String[] kwAdOverlayCta = {"立即赢取", "领取福利", "立即领取", "立即参与", "立即抢", "去参与", "领福利", "立即抽"};
    private static final String[] kwOverlay = {"领取后7天内有效", "充电好礼", "100元礼包", "认证得100元"};
    private static final String[] SU_CANDIDATES = {"/system/bin/su", "/system/xbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/sbin/su", "/su/bin/su"};
    private volatile boolean abortRequested = false;
    private long nextDelay = 480;
    private String lastPageSig = "";
    private int pendExpect = 0;
    private long pendWaitMs = 2400;
    private int pendExtends = 0;
    private int pendRetries = 0;
    private int signTapX = -1;
    private int signTapY = -1;
    private int signSignedBefore = -1;
    private int couponTapTry = 0;
    /** 2.1.395：本轮抓券已经按配置坐标点过几次「优惠券」入口（用于防止在一屏里反复点同一个坐标）。 */
    private int couponGrabTaps = 0;
    private int lastTapX = -1;
    private int lastTapY = -1;
    private String lastStartSource = "";
    private int rootProbe = -1;
    private String suPath = "";
    private String sourceLabel = "";
    private String lastShotPath = "";
    private String ocrError = "";
    private final Runnable timeoutTask = new Runnable() {
        @Override // java.lang.Runnable
        public void run() {
            if ((CheckinAccessibilityService.this).busy) {
                if ((CheckinAccessibilityService.this).paused) {
                    (CheckinAccessibilityService.this).handler.postDelayed(this, 5000L);
                } else {
                    (CheckinAccessibilityService.this).finish(3, "整体执行超时（180 秒），请查看截图与日志");
                }
            }
        }
    };
    private final Runnable tick = new Runnable() {
        @Override // java.lang.Runnable
        public void run() {
            if ((CheckinAccessibilityService.this).busy) {
                if ((CheckinAccessibilityService.this).abortRequested) {
                    Logger.log(CheckinAccessibilityService.this, "收到停止指令，立刻结束本次签到");
                    (CheckinAccessibilityService.this).finish(9, "已手动停止");
                    return;
                }
                long currentTimeMillis = System.currentTimeMillis();
                if ((CheckinAccessibilityService.this).paused) {
                    (CheckinAccessibilityService.this).handler.postDelayed(this, 500L);
                    return;
                }
                if (currentTimeMillis < (CheckinAccessibilityService.this).settleUntil) {
                    (CheckinAccessibilityService.this).handler.postDelayed(this, (CheckinAccessibilityService.this).settleUntil - currentTimeMillis);
                    return;
                }
                // 2.1.364（用户口径）：「加油/充电」点完直接点「充电」坐标 —— 这一步不跑整屏 OCR，
                // 只用无障碍节点树（几毫秒）确认「选择能源类型」这一屏出来了，然后读配置坐标点一次，最多等 2.6 秒。
                if (CheckinAccessibilityService.this.stage == 3 && CheckinAccessibilityService.this.pendingChargeAt > 0) {
                    long nowC = System.currentTimeMillis();
                    boolean ready = CheckinAccessibilityService.this.energyPageByTree();
                    long waited = nowC - CheckinAccessibilityService.this.pendingChargeAt;
                    if (ready || waited >= 2600L) {
                        CheckinAccessibilityService.this.pendingChargeAt = 0L;
                        int[] rsC = CheckinAccessibilityService.this.realScreen();
                        int[] pxC = CoordBook.getPx(CheckinAccessibilityService.this, A_ENERGY_CHARGE, rsC[0], rsC[1]);
                        if (pxC != null) {
                            Logger.log(CheckinAccessibilityService.this, "「加油/充电」点完直接点「充电」配置坐标 @"
                                    + pxC[0] + "," + pxC[1] + "（不做文字识别、不管渲染，节点树认页=" + ready + "，等了 " + waited + "ms）");
                            CheckinAccessibilityService.this.tapPoint(pxC[0], pxC[1], "能源选择页「充电」");
                            CheckinAccessibilityService.this.markChainMode("充电", "坐标");
                            CheckinAccessibilityService.this.enter(4, nowC);
                            (CheckinAccessibilityService.this).handler
                                    .postDelayed(CheckinAccessibilityService.this.tick, 40L);
                            return;
                        }
                        (CheckinAccessibilityService.this).handler
                                .postDelayed(CheckinAccessibilityService.this.tick, 40L);
                        return;
                    }
                    (CheckinAccessibilityService.this).handler
                            .postDelayed(CheckinAccessibilityService.this.tick, 150L);
                    return;
                }
                // 2.1.358（提速，只动等待、不动链路）：点过「我的」之后这一段只是在等「我的」坐标那一小块变色，
                // 不需要整屏 OCR。原来要等一整帧识别（约 2.3 秒）才采一次色，所以「变色」实测要 2075ms；
                // 现在只截一张图（不做识别）当帧就采色，变橙立刻进「找会员中心」，这段省 1~2 秒。
                if (CheckinAccessibilityService.this.stage == 4 && CheckinAccessibilityService.this.mineTapDone != 0) {
                    CheckinAccessibilityService.this.captureScreen(new ShotCallback() {
                        @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
                        public void onShot(Bitmap bitmap, String str) {
                            CheckinAccessibilityService svc = CheckinAccessibilityService.this;
                            if (bitmap != null) {
                                svc.lastFrame = bitmap;
                            }
                            svc.doMine(null, System.currentTimeMillis());
                            if (svc.busy) {
                                long w = svc.nextDelay > 0 ? svc.nextDelay : 80L;
                                (svc).handler.postDelayed(CheckinAccessibilityService.this.tick, Math.max(60L, w));
                            }
                        }
                    });
                    return;
                }
                // 2.1.358（提速）：判收工后正在截图收尾（对齐+截图+裁剪+存图），这期间不再起新的整屏 OCR，
                // 免得白烧 1~2 帧（每帧约 2.3 秒）。
                if (CheckinAccessibilityService.this.shotPending) {
                    (CheckinAccessibilityService.this).handler.postDelayed(this, 80L);
                    return;
                }
                if ((CheckinAccessibilityService.this).ocrBusy) {
                    (CheckinAccessibilityService.this).handler.postDelayed(this, 100L);
                } else {
                    if (CheckinAccessibilityService.this.fastChainRunning) {
                        // 坐标直通链自己驱动，tick 这一拍让路，避免两边同时点
                        return;
                    }
                    if ((CheckinAccessibilityService.this).nodeFirstPass()) {
                        return;
                    }
                    CheckinAccessibilityService.this.ocrBusy = true;
                    (CheckinAccessibilityService.this).observe();
                }
            }
        }
    };
    // 2.1.249：坐标直通通道（固定节拍，不再等截图）。
    // 首跑学到的入口坐标，之后每轮按坐标直点，全程不跑 OCR；每跳只做一次「尽力而为」的像素校验：
    // 拿到截图且页面确实没动 → 立刻中止直通、交回识别流程；拿不到截图（错误码 3）就按节拍继续，绝不再重复点。
    // 2.1.291（用户口径）：这条「首跳更多服务」的直点通道已整块删除，链路里没有「更多服务」。
    private int fastHop;
    private int fastRetry;
    private boolean fastChainRunning;
    private boolean fastWaitingShot;
    private boolean fastUsed;
    private long fastHashBefore;
    private long fastTapAt;
    private int fastVerifyHop;
    private long fastVerifyBefore;
    private int fastShotTries;
    private long lastStableHash;
    private int stableWait;
    private static final long FAST_HOP_GAP_MS = 380L;

    /** 2.1.300：本轮点「我的」的次数（上限 2：点完充电卡片立即点 1 次 + 最多补点 1 次，防止连点成串）。 */
    private int immediateMineTaps = 0;
    /** 2.1.332（用户口径）：本轮「我的」是否已经点过 1 次（链路里只点 1 次）；点过之后只等图标变橙。 */
    private int mineTapDone = 0;
    /** 2.1.333：进「找我的」后记录第一帧的页面签名，签名连续两帧一致才发那一下点击。 */
    private String mineStableSig = null;
    /** 2.1.337：点「我的」那一刻的底部标签条指纹 —— 下一帧指纹变了，说明页面确实切走了，才点会员中心。 */
    private String mineTapStripSig = null;
    /** 2.1.342（用户口径）：「我的」坐标处点击前那一小块的平均颜色，用来判「点完图标有没有变色」。 */
    private int[] mineRgbBefore = null;
    private boolean mineAlreadyOrange = false;
    private int mineTapX = 0;
    private int mineTapY = 0;
    private long mineColorLogAt = 0L;
    /** 2.1.343（用户口径）：判收工/判签到成功那一帧的文字，截图裁剪优先用它定位「签到领券」卡片。 */
    private java.util.List<ScreenOcr.Word> signShotWords = null;
    private long signIdleLogAt = 0L;
    /** 2.1.300：本轮点「会员中心」的次数（上限 2：按分辨率坐标点 1 次 + 最多补点 1 次）。 */
    private int memberTapCount = 0;
    private long memberWaitLogAt;
    /** 2.1.324：整屏只有自家悬浮条（滴滴纯白页）的日志节流时刻。 */
    private long ownOverlayLogAt;
    private int popupCheckedKey = Integer.MIN_VALUE;
    private int misTapRestarts = 0;
    private int activityBackTries = 0;
    /** 2.1.189：本帧识别到的全部文字，用于“点之前先在当前帧确认按钮存在”。 */
    private final List<ScreenOcr.Word> frameWords = new ArrayList();
    private final List<String> misTapSites = new ArrayList();
    private int settledStageHint = -1;
    private int settledStageFrames = 0;
    private final Map<Character, int[]> a11yKeyPts = new HashMap();
    private boolean energyOcrBusy = false;
    private int energyOcrTries = 0;
    private Bitmap glyphCacheFrame;
    private int[] glyphCacheResult;
    private boolean glyphCacheValid;
    private long glyphCacheAt;

    private static final class DayInfo {
        int day;
        String src;
        int streak;

        private DayInfo() {
            this.src = "";
        }

    }

    public interface ShotCallback {
        void onShot(Bitmap bitmap, String str);
    }

    private void acquireWake() {
        try {
            PowerManager powerManager = (PowerManager) getSystemService("power");
            if (powerManager != null) {
                PowerManager.WakeLock newWakeLock = powerManager.newWakeLock(268435466, "didicheckin:task");
                this.wakeLock = newWakeLock;
                newWakeLock.acquire(TASK_TIMEOUT_MS);
            }
            if (!hasRoot()) {
                showWakeScreen();
            }
            KeyguardManager keyguardManager = (KeyguardManager) getSystemService("keyguard");
            if (keyguardManager == null || !keyguardManager.isKeyguardLocked()) {
                return;
            }
            Logger.log(this, "屏幕处于锁屏状态，开始尝试自动解锁（密码 " + maskPin(Config.pin(this)) + "）");
        } catch (Exception e) {
            Logger.log(this, "唤醒屏幕失败：" + e);
        }
    }

    private boolean anchorExpectOk(int i, List<ScreenOcr.Word> list) {
        switch (i) {
            case 1:
                return anyOf(list, new String[]{"车主服务", "日常出行", "全部服务", "青桔骑行", "代驾", "顺风车", "特价拼车"});
            case 2:
                return (findExactWord(list, "加油充电", 0.0f, 0.16f) == null && findExactWord(list, "选择能源类型", 0.1f, 0.36f) == null && findExactWord(list, "切换加油", 0.0f, 0.26f) == null && findExactWord(list, "搜索附近的场站", 0.0f, 0.32f) == null) ? false : true;
            case 3:
                return (findBest(list, new String[]{"常用", "附近"}, 0.0f, 0.2f) == null && findExactWord(list, "收藏", 0.04f, 0.3f) == null) ? false : true;
            case 4:
                return anyOf(list, new String[]{"充电余额", "充电订单", "优惠券"});
            case 5:
                return isMemberCenterPage(list) || isSignPageLike(list) || onSignCardPage(list) || anyOf(list, new String[]{"会员中心", "立即续费", NEW_SIGN_TITLE, "本月会员权益"});
            default:
                return true;
        }
    }

    /** 2.1.191：按本帧识别到的文字判定“现在是总流程的第几步”。
     *  1=首页（有「加油/充电」文字）  2=分类/加油充电入口页  3=充电首页  4=我的页  5=会员中心/签到/优惠券页  0=认不出 */
    private int flowStepOf(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            String t = list.get(i).text;
            if (t != null) {
                all.append(t.replace("/", "").replace(" ", "")).append('|');
            }
        }
        String s = all.toString();
        if (s.contains("会员中心") || s.contains("已签到") || s.contains("未使用") || s.contains("开卡优惠券")) {
            return 5;
        }
        if (s.contains("选择能源类型") || s.contains("充电就是快") || s.contains("日常出行")) {
            return 2;
        }
        if (s.contains("搜索附近的场站") || s.contains("切换加油")) {
            return 3;
        }
        // 2.1.320（用户口径）：第 1 步（首页）的判定唯一路径 = 本帧识别到「加油/充电」文字。
        // 「更多服务」这个页面标记已永久删除，页面识别里再也不许出现。
        if (s.contains("加油充电")) {
            return 1;
        }
        return 0;
    }

    /** 2.1.317（用户口径）：这个方法原来把「更多服务」当成第 1 步的合法按钮来放行，
     *  是链路外步骤的最后一点残留许可。它现在没有任何调用点（死代码），整块删掉，
     *  以后也不允许在 App 里留下任何「更多服务」可点击的口径。 */
    private void removedStepAllowsButtonSeeJavadoc() {
    }

    /** 2.1.189：从按钮描述里取关键词（「」里的文字），确认本帧真的识别到了该按钮，
     *  没有识别到就不许点任何旧坐标——避免“页面还没到位就按旧坐标乱点”。 */
    /** 2.1.193：把标签映射到本帧里真正识别到的那个词（找不到返回 null）。 */
    /** 2.1.259：按文字取"要点的那个"位置。同一帧里同名文字有多处时（如「会员中心」顶部卡标题 + 下面入口行），
     *  取 y 最靠下的那一处；再按窗口比例下限过滤掉顶部标题栏。识别不到就返回 null（调用方必须放弃点击）。 */
    private ScreenOcr.Word frameWordForLowest(String label, float minYRatio) {
        String key;
        int a = label.indexOf('「');
        int b = label.indexOf('」');
        if (a >= 0 && b > a) {
            key = label.substring(a + 1, b);
        } else {
            key = label.replace("（本机坐标）", "").replace("入口", "").trim();
        }
        if (key == null || key.isEmpty()) {
            return null;
        }
        String k = key.replace("/", "").replace(" ", "");
        int h = realScreen()[1];
        int wpx = realScreen()[0];
        ScreenOcr.Word bestExactIn = null;
        ScreenOcr.Word bestAnyIn = null;
        ScreenOcr.Word bestExactOut = null;
        ScreenOcr.Word bestAnyOut = null;
        for (int i = 0; i < this.frameWords.size(); i++) {
            ScreenOcr.Word w = this.frameWords.get(i);
            String t = w.text == null ? "" : w.text;
            t = t.replace("/", "").replace(" ", "");
            if (t.isEmpty()) {
                continue;
            }
            if (!t.equals(k) && !t.contains(k) && !k.contains(t)) {
                continue;
            }
            if (w.centerY() < ((int) (minYRatio * h))) {
                continue;
            }
            // 2.1.261：框整个落在屏外的候选一律不当点击目标（809 上曾识别出「我的」@1227,2435，
            // 而屏宽只有 1216，点出去等于没点，白等一轮再重试）
            if (w.box.left >= wpx || w.box.right <= 0 || w.box.top >= h || w.box.bottom <= 0) {
                continue;
            }
            // 2.1.262：框被屏边裁掉（左右超出）的候选降级——半截框的中心往往落在空白处，
            // 收进屏内再点也是空点（809 上「我的」@1224 就是这样白点一次）。
            boolean inside = w.box.left >= 2 && w.box.right <= wpx - 2 && w.box.top >= 2 && w.box.bottom <= h - 2;
            boolean exact = t.equals(k);
            if (exact) {
                if (inside) {
                    if (bestExactIn == null || w.centerY() > bestExactIn.centerY()) {
                        bestExactIn = w;
                    }
                } else if (bestExactOut == null || w.centerY() > bestExactOut.centerY()) {
                    bestExactOut = w;
                }
            }
            if (inside) {
                if (bestAnyIn == null || w.centerY() > bestAnyIn.centerY()) {
                    bestAnyIn = w;
                }
            } else if (bestAnyOut == null || w.centerY() > bestAnyOut.centerY()) {
                bestAnyOut = w;
            }
        }
        if (bestExactIn != null) {
            return bestExactIn;
        }
        if (bestAnyIn != null) {
            return bestAnyIn;
        }
        return bestExactOut != null ? bestExactOut : bestAnyOut;
    }

    private static float strictMinY(String key) {
        if (A_CHARGE_MINE.equals(key)) {
            return 0.80f;
        }
        if (A_MINE_MEMBER.equals(key)) {
            return 0.25f;
        }
        if (A_HOME_FUEL.equals(key)) {
            // 首页「加油/充电」在「更多好服务」宫格那一排（屏高 74% 左右）；顶部同名标题（能源页 6.8%）不算
            return 0.55f;
        }
        return 0.50f;
    }

    private ScreenOcr.Word frameWordFor(String label) {
        String key;
        int a = label.indexOf('「');
        int b = label.indexOf('」');
        if (a >= 0 && b > a) {
            key = label.substring(a + 1, b);
        } else {
            key = label.replace("（本机坐标）", "").replace("入口", "").trim();
        }
        if (key == null || key.isEmpty()) {
            return null;
        }
        String k = key.replace("/", "").replace(" ", "");
        ScreenOcr.Word best = null;
        for (int i = 0; i < this.frameWords.size(); i++) {
            ScreenOcr.Word w = this.frameWords.get(i);
            String t = w.text == null ? "" : w.text;
            t = t.replace("/", "").replace(" ", "");
            if (t.isEmpty()) {
                continue;
            }
            if (t.equals(k)) {
                return w;
            }
            if (t.contains(k) || k.contains(t)) {
                if (best == null || t.length() < best.text.length()) {
                    best = w;
                }
            }
        }
        return best;
    }

    private boolean frameShowsButton(String label) {
        String key = null;
        int a = label.indexOf('「');
        int b = label.indexOf('」');
        if (a >= 0 && b > a) {
            key = label.substring(a + 1, b);
        } else {
            key = label.replace("（本机坐标）", "").replace("入口", "").trim();
        }
        if (key == null || key.isEmpty()) {
            return true;
        }
        String k = key.replace("/", "").replace(" ", "");
        for (int i = 0; i < this.frameWords.size(); i++) {
            String t = this.frameWords.get(i).text == null ? "" : this.frameWords.get(i).text;
            t = t.replace("/", "").replace(" ", "");
            if (t.isEmpty()) {
                continue;
            }
            if (t.contains(k) || k.contains(t)) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.207：跳转等待按 Config.jumpScale 缩放（压测专用，缺省 1.0 = 不动）。 */
    private long jumpDelay(long base) {
        float s = Config.jumpScale(this);
        if (s >= 0.999f) {
            return base;
        }
        long v = (long) (base * s);
        return v < 120L ? 120L : v;
    }

    /** 2.1.211：本帧是分类网格页——看那排分类上的字（≥2 个）。 */
    /** 2.1.258：兜底回退。坐标直通只读坐标、不认字，所以必须有"走错页就退回来"的护栏：
     *  当前帧是活动/门票这类非主线页时，按一次返回退到上一级，把阶段退回上一阶段继续走，
     *  连退 3 次还在错误页就重新拉起滴滴回首页，从第 1 步重走入口。 */
    private boolean misPageGuard(List<ScreenOcr.Word> list, long j) {
        if (list == null || list.isEmpty() || this.stage < 1 || this.stage > 7) {
            return false;
        }
        if (!looksLikePromoPage(list)) {
            return false;
        }
        // 2.1.402（用户口径・全机型适配）：半渲染帧不判「误入活动页」。
        // 实测红魔 NX809J：点完「我的」后第一帧只渲染出「里程/更多成就/消息」三四行字，
        // 活动词对不上、主线词也还没出来，于是被判成活动页直接杀进程（白丢 1.7 秒）。
        // 词数太少就说明这一帧还没画完，等下一帧再判。
        if (list.size() < 8) {
            return false;
        }
        // 主线页自带活动卡片/横幅（我的页「免费领260度电」、会员中心券区）不算误入
        if (isTravelHomePage(list) || isMoreServicePage(list) || isChargeHomePage(list) || isFuelHomePage(list)
                || isRealMinePage(list) || isVariantMinePage(list) || isMemberPage(list) || isMemberCenterPage(list)
                || onSignCardPage(list) || isSignPageLike(list) || isSignCardPageStrong(list)) {
            return false;
        }
        if (this.misBacks >= 3) {
            Logger.log(this, "误入其他页面已连退 3 次，重新拉起滴滴回首页重走入口");
            this.misBacks = 0;
            launchTarget();
            forceStage(1, j);
            this.nextDelay = 900L;
            return true;
        }
        this.misBacks++;
        Logger.log(this, "兜底：当前是活动/门票页，不是第 " + this.stage + " 步（" + stageNameOf(this.stage) + "）该在的页面；按用户口径不按返回，直接结束滴滴进程从头重跑（第 " + this.misBacks + "/3 次）");
        restartByMisTap("活动/门票页：" + ocrTitleHint(list), j);
        return true;
    }

    /** 2.1.257：活动/门票这类营销页（809 实测点分类入口会落在「上滴滴 订门票」页上），
     *  不算分类页，也不允许在上面直点「加油/充电」，否则整轮会被带出主线。 */
    /** 2.1.272：把本帧前 n 个词拼成一行，用于把「误判成活动页」的那一帧原样打进日志，事后能对账。 */
    private String headWords(List<ScreenOcr.Word> list, int n) {
        if (list == null || list.isEmpty()) {
            return "（空帧）";
        }
        StringBuilder sb = new StringBuilder();
        int c = 0;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null || w.text.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(w.text.trim()).append('@').append(w.centerX()).append(',').append(w.centerY());
            if (++c >= n) {
                break;
            }
        }
        return sb.toString();
    }

    private boolean looksLikePromoPage(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            if (t.contains("景点门票") || t.contains("订门票") || t.contains("券包") || t.contains("免费领") || t.contains("活动规则")) {
                return true;
            }
        }
        return false;
    }

    private boolean isMoreServicePage(List<ScreenOcr.Word> list) {
        if (looksLikePromoPage(list)) {
            return false;
        }
        int n = 0;
        String[] marks = {"日常出行", "打车", "青桔骑行", "代驾", "顺风车", "特价拼车", "公交地铁", "出租车", "站点巴士", "城际拼车"};
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            for (String m : marks) {
                if (t.equals(m)) {
                    n++;
                    break;
                }
            }
        }
        return n >= 2;
    }

    /** 2.1.214：这一屏是不是滴滴首页（首页也有打车/顺风车/代驾/站点巴士这些字，
     *  单靠 isMoreServicePage 会把首页误当分类页，所以用「输入目的地/AI叫车/上车」反证）。 */
    private boolean looksLikeDidiHome(List<ScreenOcr.Word> list) {
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            if (t.contains("输入目的地") || t.equals("AI叫车") || t.contains("上车") || t.contains("目的地")) {
                return true;
            }
        }
        return false;
    }

    private boolean anchorTap(String str, String str2) {
        return anchorTap(str, str2, null);
    }

    private boolean anchorTap(String str, String str2, ScreenOcr.Word word) {
        return anchorTap(str, str2, word, 0, this.stage);
    }

    private boolean anchorTap(String str, String str2, ScreenOcr.Word word, int i, int i2) {
        if (STRICT_TEXT_KEYS.contains(str)) {
            ScreenOcr.Word hitStrict = frameWordForLowest(str2, strictMinY(str));
            if (hitStrict == null) {
                Logger.log(this, "本帧没识别到「" + str2 + "」，按底线不点任何坐标，等下一帧");
                return false;
            }
            int[] scrS = realScreen();
            boolean clipped = hitStrict.box.left < 2 || hitStrict.box.top < 2
                    || hitStrict.box.right > scrS[0] - 2 || hitStrict.box.bottom > scrS[1] - 2;
            if (clipped) {
                Logger.log(this, "「" + str2 + "」本帧只认出被屏边裁掉的半截框（@" + hitStrict.box + "），不当点击目标，等下一帧");
                return false;
            }
            Logger.log(this, "文字识别取坐标：「" + str2 + "」@" + hitStrict.centerX() + "," + hitStrict.centerY() + "（本机 " + realScreen()[0] + "×" + realScreen()[1] + "），按识别位置点");
            tapPoint(hitStrict.centerX(), hitStrict.centerY(), str2);
            return true;
        }
        int[] realScreen = realScreen();
        int[] px = CoordBook.getPx(this, str, realScreen[0], realScreen[1]);
        if (px != null) {
            // 2.1.323（用户口径）：去掉所有坐标校验 —— 配置里有坐标就直接按配置点，
            // 不再要求本帧识别到文案、不再拿本帧识别位置去顶存档坐标、点完也不复核页面。
            Logger.log(this, "按本机配置坐标点「" + str2 + "」@" + px[0] + "," + px[1] + "（不识别、不复核）");
            tapPoint(px[0], px[1], str2);
            return true;
        }
        if (word == null) {
            return false;
        }
        CoordBook.putPx(this, str, word.centerX(), word.centerY(), realScreen[0], realScreen[1], word.text);
        Logger.log(this, "首次识别「" + str2 + "」@" + word.centerX() + "," + word.centerY() + "（" + realScreen[0] + "×" + realScreen[1] + "），已记住，下次直接点");
        tapWord(word, str2);
        return true;
    }

    /**
     * 2.1.319（用户口径）：重构「加油/充电」入口 —— 它不再有任何独立锚点，
     * 唯一取坐标方式就是 OCR：本帧识别到「加油/充电」文字，就用这个真实坐标写进配置 home_fuel，
     * 再按识别位置点击。写进配置的是「本帧真实坐标」，不是内置像素；本帧漏认就不点。
     */
    private boolean tapFuelEntryByOcr(ScreenOcr.Word w) {
        if (w == null) {
            return false;
        }
        int[] rs = realScreen();
        CoordBook.putPx(this, A_HOME_FUEL, w.centerX(), w.centerY(), rs[0], rs[1], w.text);
        Logger.log(this, "「加油/充电」入口：OCR 取真实坐标「" + w.text + "」@" + w.centerX() + "," + w.centerY()
                + "（本机真实分辨率 " + rs[0] + "×" + rs[1] + "），已写入配置 home_fuel，按识别位置点");
        markChainMode("加油/充电", "文字识别");
        tapWord(w, "首页「加油/充电」");
        return true;
    }

    /**
     * 2.1.276（用户口径）：首页「加油/充电」按存档坐标点之前的就绪闸门。
     * 判据只用这一屏已经识别出来的字：顶部同时有「出行/送货/旅行/车主」这类入口，
     * 且主区有「输入目的地 / AI叫车 / 上车 / 目的地」这类打车首页固定文案。
     * 两道都满足才算首页画完了；否则只是等下一帧，不点、不按返回、不重跑。
     */
    private boolean anyOf(List<ScreenOcr.Word> list, String[] strArr) {
        return findBest(list, strArr, 0.0f, 1.0f) != null;
    }

    private void beginAnchorCheck(String str, int i, int i2) {
        // 2.1.323（用户口径）：去掉所有坐标校验 —— 这里不再登记「点完要复核目标页面」的任何状态，
        // 点完就往下走，既不判「页面没动」，也不会作废坐标/杀进程重跑。
        this.pendAnchor = null;
    }

    private void broadcastResult(int i, String str) {
        try {
            Intent intent = new Intent(ACTION_RESULT);
            intent.setPackage(getPackageName());
            intent.putExtra("status", i);
            intent.putExtra("msg", str);
            sendBroadcast(intent);
        } catch (Exception e) {
        }
    }

    private void captureScreen(final ShotCallback shotCallback) {
        if (Build.VERSION.SDK_INT < 30) {
            shotCallback.onShot(null, "系统低于 Android 11，无截图权限，改用控件文字");
            return;
        }
        long currentTimeMillis = 600 - (System.currentTimeMillis() - this.lastShotAt);
        if (currentTimeMillis > 0) {
            this.handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleCaptureScreen40(shotCallback);
                }
            }, currentTimeMillis);
        } else {
            startShot(shotCallback);
        }
    }

    private void captureScreenForCoupon(final ShotCallback shotCallback) {
        if (Build.VERSION.SDK_INT < 30) {
            shotCallback.onShot(null, "系统低于 Android 11，无截图权限");
            return;
        }
        long currentTimeMillis = 600 - (System.currentTimeMillis() - this.lastShotAt);
        if (currentTimeMillis > 0) {
            this.handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleCaptureScreenForCoupon41(shotCallback);
                }
            }, currentTimeMillis);
        } else {
            startShot(shotCallback);
        }
    }

    private int cardTitleTop(List<ScreenOcr.Word> list) {
        if (list == null) {
            return -1;
        }
        for (ScreenOcr.Word word : list) {
            String replace = word.text.replace(" ", "").replace("\u3000", "");
            if (replace.contains("连续签到") && (replace.contains("优惠券") || replace.contains("最高可得"))) {
                return word.box.top;
            }
        }
        return -1;
    }

    private boolean checkPendingAnchor(List<ScreenOcr.Word> list, long j) {
        // 2.1.323（用户口径）：坐标校验整套删除。原实现（点完复核目标页 → 页面没动就补点 →
        // 两次没动就 CoordBook.clear 作废坐标 → 仍不动就杀进程重跑）整段移除，
        // 现在点完就往下走，不再判页面、不作废坐标、不因此重跑。
        this.pendAnchor = null;
        return false;
    }

    private boolean circleFilled(Bitmap bitmap, int i, int i2) {
        try {
            int round = Math.round(bitmap.getHeight() * 0.029f);
            int max = Math.max(8, Math.round(bitmap.getHeight() * 0.013f));
            int max2 = Math.max(0, i - max);
            int min = Math.min(bitmap.getWidth() - 1, i + max);
            int max3 = Math.max(0, (i2 - round) - max);
            int min2 = Math.min(bitmap.getHeight() - 1, (i2 - round) + max);
            if (min > max2 && min2 > max3) {
                int i3 = 0;
                int i4 = 0;
                for (int i5 = max3; i5 <= min2; i5 += 2) {
                    int i6 = max2;
                    while (i6 <= min) {
                        try {
                            int pixel = bitmap.getPixel(i6, i5);
                            int i7 = round;
                            if ((((((pixel >> 16) & 255) * 299) + (((pixel >> 8) & 255) * 587)) + ((pixel & 255) * 114)) / 1000 < 195) {
                                i3++;
                            }
                            i4++;
                            i6 += 2;
                            round = i7;
                        } catch (Throwable th) {
                            return false;
                        }
                    }
                }
                return i4 > 0 && i3 * 2 >= i4;
            }
            return false;
        } catch (Throwable th2) {
            return false;
        }
    }

    /**
     * 2.1.160：点锁屏上的「上滑解锁 / 解锁」节点。
     * 旧代码是从反编译伪码抄来的：if 里条件成立却什么都不做，循环体之后无条件点第一个节点——
     * 等于在锁屏上乱点（还会点到密码键盘上）。这里按原意重写：匹配到才点，点不到就返回 false。
     */
    private boolean clickKeyguardUnlockNode() {
        java.util.List<AccessibilityNodeInfo> roots = new java.util.ArrayList<>();
        try {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) {
                roots.add(active);
            }
        } catch (Throwable ignored) {
        }
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                    if (w == null) {
                        continue;
                    }
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && !roots.contains(r)) {
                        roots.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (AccessibilityNodeInfo root : roots) {
            ArrayList arrayList = new ArrayList();
            collectNodes(root, arrayList, 0);
            for (Object __o1 : arrayList) {
                AccessibilityNodeInfo node = (AccessibilityNodeInfo) __o1;
                String t1 = normalizeKeyText(node.getText());
                String t2 = normalizeKeyText(node.getContentDescription());
                boolean hit = t1.contains("上滑") || t2.contains("上滑")
                        || t1.equals("解锁") || t2.equals("解锁")
                        || t1.contains("滑动解锁") || t2.contains("滑动解锁")
                        || t1.contains("Unlock") || t2.contains("Unlock");
                if (!hit) {
                    continue;
                }
                Logger.log(this, "点锁屏「上滑解锁」节点");
                performClick(node);
                return true;
            }
        }
        Logger.log(this, "锁屏控件树里没有「上滑解锁」节点");
        return false;
    }

    private void clickUnlockConfirm() {
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        AccessibilityNodeInfo findUnlockConfirm = rootInActiveWindow == null ? null : findUnlockConfirm(rootInActiveWindow);
        if (findUnlockConfirm == null) {
            return;
        }
        Logger.log(this, "点解锁确认键");
        performClick(findUnlockConfirm);
        sleepQuietly(250L);
    }

    private boolean closeSignPopup(List<ScreenOcr.Word> list) {
        ScreenOcr.Word findBest;
        if (list == null || list.isEmpty() || (findBest = findBest(list, new String[]{"我知道了", "知道了", "我知道啦"}, 0.15f, 0.92f)) == null) {
            return false;
        }
        tapWord(findBest, "签到成功弹窗「" + findBest.text + "」");
        return true;
    }

    private int cnDay(String str) {
        char c;
        switch (str.hashCode()) {
            case 19968:
                if (str.equals("一")) {
                    c = 0;
                    break;
                }
                c = 65535;
                break;
            case 19977:
                if (str.equals("三")) {
                    c = 2;
                    break;
                }
                c = 65535;
                break;
            case 20108:
                if (str.equals("二")) {
                    c = 1;
                    break;
                }
                c = 65535;
                break;
            case 20116:
                if (str.equals("五")) {
                    c = 4;
                    break;
                }
                c = 65535;
                break;
            case 22235:
                if (str.equals("四")) {
                    c = 3;
                    break;
                }
                c = 65535;
                break;
            default:
                c = 65535;
                break;
        }
        switch (c) {
            case 0:
                return 1;
            case 1:
                return 2;
            case 2:
                return 3;
            case 3:
                return 4;
            case 4:
                return 5;
            default:
                try {
                    return Integer.parseInt(str);
                } catch (Throwable th) {
                    return 0;
                }
        }
    }

    private void collect(AccessibilityNodeInfo accessibilityNodeInfo, List<ScreenOcr.Word> list, int i) {
        if (accessibilityNodeInfo == null || i > 40 || list.size() >= 120) {
            return;
        }
        CharSequence text = accessibilityNodeInfo.getText();
        if (text == null || text.length() == 0) {
            text = accessibilityNodeInfo.getContentDescription();
        }
        if (text != null && text.length() > 0) {
            Rect rect = new Rect();
            accessibilityNodeInfo.getBoundsInScreen(rect);
            if (rect.width() > 4 && rect.height() > 4) {
                list.add(new ScreenOcr.Word(text.toString(), rect));
            }
        }
        int childCount = accessibilityNodeInfo.getChildCount();
        for (int i2 = 0; i2 < childCount; i2++) {
            collect(accessibilityNodeInfo.getChild(i2), list, i + 1);
        }
    }

    private void collectNodes(AccessibilityNodeInfo accessibilityNodeInfo, List<AccessibilityNodeInfo> list, int i) {
        if (accessibilityNodeInfo == null || i > 24 || list.size() > 600) {
            return;
        }
        list.add(accessibilityNodeInfo);
        for (int i2 = 0; i2 < accessibilityNodeInfo.getChildCount(); i2++) {
            collectNodes(accessibilityNodeInfo.getChild(i2), list, i + 1);
        }
    }

    private int[] computeCardRect(List<ScreenOcr.Word> list, int i, int i2) {
        return computeCardRect(list, i, i2, false);
    }

    private int[] computeCardRect(List<ScreenOcr.Word> list, int i, int i2, boolean z) {
        int max;
        int min;
        int i3;
        if (list == null || list.isEmpty() || i2 <= 0) {
            return null;
        }
        int i4 = -1;
        int i5 = -1;
        int i6 = 0;
        int i7 = -1;
        int i8 = -1;
        int i9 = -1;
        int i10 = -1;
        int i11 = -1;
        int i12 = -1;
        int i13 = -1;
        int i14 = -1;
        Iterator<ScreenOcr.Word> it = list.iterator();
        while (it.hasNext()) {
            ScreenOcr.Word next = it.next();
            int i15 = i8;
            Iterator<ScreenOcr.Word> it2 = it;
            String replace = next.text.replace("|", "").replace(" ", "").replace("\u3000", "").replace(" ", "");
            if (replace.matches("第[1-5一二三四五]天")) {
                i6++;
                int i16 = next.box.top;
                if (i4 >= 0) {
                    i16 = Math.min(i4, i16);
                }
                i4 = i16;
                i5 = Math.max(i5, next.box.bottom);
            }
            if (replace.contains("连续签到") && ((replace.contains("优惠券") || replace.contains("最高可得")) && (i11 < 0 || next.box.top < i11))) {
                i11 = next.box.top;
                i12 = next.box.bottom;
            }
            if (!replace.contains(NEW_SIGN_TITLE) || (i7 >= 0 && next.box.top >= i7)) {
                i3 = i15;
            } else {
                i7 = next.box.top;
                i3 = next.box.bottom;
            }
            int i17 = i4;
            if (replace.matches("第[1-5一二三四五]天") || replace.equals("已签到")) {
                if (i9 < 0 || next.box.top < i9) {
                    i9 = next.box.top;
                }
                i10 = Math.max(i10, next.box.bottom);
            }
            if ((replace.equals("已签到") || replace.equals("立即签到")) && (i14 < 0 || next.box.bottom > i14)) {
                i13 = next.box.top;
                i14 = next.box.bottom;
            }
            i8 = i3;
            it = it2;
            i4 = i17;
        }
        if (i7 > 0 && i10 > i7 && i10 - i7 <= ((int) (i2 * 0.22f))) {
            max = Math.max(0, i7 - ((int) (i2 * 0.012f)));
            min = Math.min(i2, ((int) (i2 * 0.014f)) + i10);
        } else if (i6 >= 3 && i4 > 0) {
            max = (i11 <= 0 || i12 >= i4 || i4 - i12 > ((int) (((float) i2) * 0.25f))) ? Math.max(0, i4 - ((int) (i2 * 0.085f))) : Math.max(0, i11 - ((int) (i2 * 0.012f)));
            int i18 = (i4 + i5) / 2;
            min = (i14 <= 0 || i13 <= i18 || i13 - i18 > ((int) (((float) i2) * 0.2f))) ? Math.min(i2, ((int) (i2 * 0.1f)) + i5) : Math.min(i2, ((int) (i2 * 0.012f)) + i14);
        } else {
            if (i11 <= 0 || i14 <= i11 || i14 - i11 > ((int) (i2 * 0.26f))) {
                if (z) {
                    return null;
                }
                Logger.log(this, "签到卡片定位失败：格子 " + i6 + " 个，标题 y=" + i11 + "，按钮 y=" + i14);
                return null;
            }
            max = Math.max(0, i11 - ((int) (i2 * 0.012f)));
            min = Math.min(i2, ((int) (i2 * 0.012f)) + i14);
        }
        if (max > ((int) (i2 * 0.62f))) {
            if (z) {
                return null;
            }
            Logger.log(this, "签到卡片定位失败：区域 " + max + "~" + min + " 落在底部「立即续费」浮层里，不算签到卡");
            return null;
        }
        int i19 = min - max;
        if (i19 >= ((int) (i2 * 0.09f)) && i19 <= ((int) (i2 * 0.32f))) {
            CoordBook.put(this, A_CARD_TOP, Math.max(0.001f, max / i2), Math.min(0.998f, Math.max(0.002f, (max / i2) + 0.01f)), "签到卡上", i2);
            CoordBook.put(this, A_CARD_BOTTOM, Math.max(0.001f, min / i2), Math.min(0.998f, Math.max(0.002f, (min / i2) - 0.01f)), "签到卡下", i2);
            return new int[]{max, min};
        }
        if (z) {
            return null;
        }
        Logger.log(this, "签到卡片定位失败：区域高度异常 " + i19 + "px（" + max + "~" + min + "）");
        return null;
    }

    private int[] computeCardRectByImage(int i, int i2) {
        int findSignRowY;
        Bitmap bitmap = this.lastFrame;
        if (bitmap == null || (findSignRowY = findSignRowY(bitmap, i, i2)) < 0) {
            return null;
        }
        int max = Math.max(0, findSignRowY - ((int) (i2 * 0.175f)));
        int min = Math.min(i2 - 1, ((int) (i2 * 0.095f)) + findSignRowY);
        if (min - max < ((int) (i2 * 0.12f))) {
            return null;
        }
        return new int[]{max, min};
    }

    private int countSignedLabels(List<ScreenOcr.Word> list) {
        if (list == null) {
            return 0;
        }
        int width = realScreen()[0];
        int height = realScreen()[1];
        ArrayList<int[]> hits = new ArrayList<>();
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null || word.text.isEmpty()) {
                continue;
            }
            if (!word.parts.isEmpty()) {
                for (ScreenOcr.Word part : word.parts) {
                    if (part != null && ScreenOcr.norm(part.text).equals("已签到")) {
                        hits.add(new int[]{part.centerX(), part.centerY()});
                    }
                }
                continue;
            }
            String trim = word.text.replace("|", "").replace(" ", "").replace("\u3000", "").trim();
            int i2 = 0;
            while (true) {
                int indexOf = trim.indexOf("已签到", i2);
                if (indexOf < 0) {
                    break;
                }
                hits.add(new int[]{word.centerX(), word.centerY()});
                i2 = indexOf + 3;
            }
        }
        // 按坐标聚类：同一格子被 OCR 读成两行/重复行时只算一次
        int clusterDx = Math.max(12, (int) (width * 0.05f));
        int clusterDy = Math.max(12, (int) (height * 0.02f));
        ArrayList<int[]> centers = new ArrayList<>();
        for (int[] hit : hits) {
            boolean merged = false;
            for (int[] c : centers) {
                if (Math.abs(c[0] - hit[0]) <= clusterDx && Math.abs(c[1] - hit[1]) <= clusterDy) {
                    merged = true;
                    break;
                }
            }
            if (!merged) {
                centers.add(hit);
            }
        }
        return centers.size();
    }

    private String currentShotCardPath() {
        String str = this.lastShotPath;
        if (str == null || str.isEmpty()) {
            return "";
        }
        if (!this.lastShotPath.endsWith(".png")) {
            return this.lastShotPath + "-card.png";
        }
        return new StringBuilder().append(this.lastShotPath.substring(0, this.lastShotPath.length() - 4)).append("-card.png").toString();
    }

    private int dayNumberOf(String str) {
        if (str == null) {
            return 0;
        }
        Matcher matcher = Pattern.compile("第([1-5一二三四五])天").matcher(str.replace("|", "").replace(" ", "").replace("\u3000", "").trim());
        if (!matcher.find()) {
            return 0;
        }
        String group = matcher.group(1);
        return group.matches("[1-5]") ? Integer.parseInt(group) : cnDay(group);
    }

    private void detectCycleDay(final Bitmap bitmap) {
        try {
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str) {
                    (CheckinAccessibilityService.this).handleDetectCycleDay8(bitmap, list, str);
                }
            });
        } catch (Throwable th) {
            Logger.log(this, "签到天数识别异常：" + th);
        }
    }

    // 2.1.305（用户口径）：原来这里有一段「临时关闭系统锁屏」的实现，会执行
    // locksettings set-disabled true（效果等于把手机的「锁定屏幕」自动关掉）。
    // 已整段删除：App 任何路径都不再关闭手机锁屏，也不再修改与锁屏相关的系统设置。

    /**
     * 2.1.364（用户口径）：「加油/充电」点完立刻点「充电」配置坐标前，用无障碍节点树（几毫秒，不做截图/OCR）
     * 看一眼「选择能源类型」这一屏出来没有；认不到就按时间上限兜底，绝不无限等。
     */
    private boolean energyPageByTree() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return false;
            }
            ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
            collectNodes(root, nodes, 0);
            for (AccessibilityNodeInfo n : nodes) {
                if (n == null) {
                    continue;
                }
                CharSequence t = n.getText();
                if (t == null) {
                    continue;
                }
                String str = t.toString().replace(" ", "").replace("\u3000", "").trim();
                if (str.contains("选择能源类型") || str.contains("充电就是快") || str.contains("加油真便宜")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 2.1.380（用户口径）：能源选择页是 H5，控件树里常常一个文字节点都没有，只按节点判会把「充电就是快」卡死。
     * 这里用本帧弹窗识别那一趟已经跑出来的 OCR 结果当「到没到这一页」的放行判据 —— 不额外识别、
     * 不参与取坐标（取坐标仍然只读配置里的 mine/charge 坐标），只是挡掉"页面还没切完就点"的吞点击。
     */
    private boolean energyPageByWords(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.contains("选择能源类型") || t.contains("充电就是快") || t.contains("加油真便宜")) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.364（用户口径）：本机已有「充电」坐标时，点完「加油/充电」就挂牌「直接点充电」，由 tick 去执行。 */
    private void armImmediateChargeTap(long j) {
        if (CoordBook.has(this, A_ENERGY_CHARGE)) {
            this.pendingChargeAt = j;
            Logger.log(this, "已挂牌：点完「加油/充电」直接点「充电」配置坐标（这一步不跑 OCR，只读坐标）");
        } else {
            this.pendingChargeAt = 0L;
        }
    }

    private void doCharge(List<ScreenOcr.Word> list, long j) {
        // 2.1.367（用户口径）：「充电就是快」这一步删掉节点文字流程，改为首次安装用 OCR 文本识别取坐标写配置。
        flowOcrStep(A_ENERGY_CHARGE, "充电就是快", TX_CHARGE, ST_MINE, list, j);
    }

    private void doMember(List<ScreenOcr.Word> list, long j) {
        // 2.1.377（用户口径）：「会员中心」与其它入口同一套算法 —— 首次在本机页面取真实中心点写配置，
        // 之后只读配置坐标点；不再按百分比/固定像素算，也不再让「全量复核」用比例值覆盖它。
        flowMemberStep(ST_SIGN, j, list);
    }

    private void doMine(List<ScreenOcr.Word> list, long j) {
        // 2.1.399：0 延迟连点「充电就是快」时，若那一帧页面还在动画、点击被吞（页面仍停在能源选择页），
        // 这里按同一配置坐标补点一次（只补一次、不点别处），避免老版本那种卡满 15 秒超时重跑。
        flowNodeStep(A_CHARGE_MINE, "我的", TX_MINE, ST_MEMBER, j);
    }

    /** 2.1.343：这一帧到底有没有渲染出签到卡（签到领券标题 / 第N天 / 已签到 / 立即签到）。 */
    private boolean signCardVisible(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace("|", "").replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.contains(NEW_SIGN_TITLE) || t.contains("本月会员权益") || t.equals("已签到")
                    || t.contains("立即签到") || t.matches("第[1-5一二三四五]天")) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.342：这一帧「我的」坐标处那一小块（避开纯白底）的平均 RGB；取不到返回 null。 */
    private int[] mineRgbAt(int[] pt) {
        Bitmap b = this.lastFrame;
        if (b == null || pt == null || pt[0] <= 0 || pt[1] <= 0) {
            return null;
        }
        int[] rs = realScreen();
        int fx = Math.round(pt[0] * b.getWidth() / (float) Math.max(1, rs[0]));
        int fy = Math.round(pt[1] * b.getHeight() / (float) Math.max(1, rs[1]));
        int r = Math.max(8, b.getWidth() / 30);
        int x0 = Math.max(0, fx - r);
        int y0 = Math.max(0, fy - r);
        int x1 = Math.min(b.getWidth() - 1, fx + r);
        int y1 = Math.min(b.getHeight() - 1, fy + r);
        int w = x1 - x0 + 1;
        int h = y1 - y0 + 1;
        if (w < 4 || h < 4) {
            return null;
        }
        int[] px = new int[w * h];
        try {
            b.getPixels(px, 0, w, x0, y0, w, h);
        } catch (Throwable t) {
            return null;
        }
        long sr = 0;
        long sg = 0;
        long sb = 0;
        int n = 0;
        for (int p : px) {
            int rr = (p >> 16) & 0xFF;
            int gg = (p >> 8) & 0xFF;
            int bb = p & 0xFF;
            if (rr > 240 && gg > 240 && bb > 240) {
                continue;
            }
            sr += rr;
            sg += gg;
            sb += bb;
            n++;
        }
        if (n < 8) {
            return null;
        }
        return new int[]{(int) (sr / n), (int) (sg / n), (int) (sb / n)};
    }

    /** 2.1.342：是不是滴滴的橙色（选中态图标）—— 红明显高于绿和蓝。 */
    private static boolean looksOrange(int[] c) {
        if (c == null) {
            return false;
        }
        return c[0] >= 140 && c[0] - c[1] >= 22 && c[0] - c[2] >= 55;
    }

    private static int rgbDist(int[] a, int[] b) {
        if (a == null || b == null) {
            return 0;
        }
        int dr = a[0] - b[0];
        int dg = a[1] - b[1];
        int db = a[2] - b[2];
        return (int) Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static String rgbText(int[] c) {
        return c == null ? "(采不到)" : ("rgb(" + c[0] + "," + c[1] + "," + c[2] + ")");
    }

    /** 2.1.333：底部标签条（屏高 90%~100%）的像素指纹，用来判「页面切换动画是否已经结束」。 */
    private long mineStripHash() {
        Bitmap b = this.lastFrame;
        if (b == null) {
            return 0L;
        }
        int w = b.getWidth();
        int h = b.getHeight();
        int y0 = (int) (h * 0.90f);
        if (w < 40 || h - y0 < 8) {
            return 0L;
        }
        long hash = 1125899906842597L;
        int[] row = new int[w];
        for (int y = y0; y < h; y += Math.max(4, (h - y0) / 12)) {
            try {
                b.getPixels(row, 0, w, 0, y, w, 1);
            } catch (Throwable t) {
                return 0L;
            }
            for (int x = 0; x < w; x += Math.max(4, w / 60)) {
                hash = hash * 31 + row[x];
            }
        }
        return hash;
    }

    /**
     * 2.1.336（用户口径）：「我的」图标识别改成「参考图对照」。
     * 参考图 = assets/mine_icon_ref.png（真机截取的真实「我的」图标），先归一化成 32×32 墨迹掩码；
     * 识别时在屏高 90%~100% 的底部标签条里找出所有尺寸像图标的墨迹块，逐块把它的墨迹掩码跟参考图比形状（IoU），
     * 比对通过（≥0.90）才算命中真实「我的」图标，取这个块的中心点当屏幕坐标。
     * 命中返回屏幕像素中心 {x,y}，认不到返回 null。
     */
    private static final String MINE_REF_ASSET = "mine_icon_ref.png";
    private static final int MINE_MASK_N = 32;
    // 2.1.364（用户口径）：「我的」灰色图标轮廓与参考图对照，相似度（IoU）≥80% 即认定为真实「我的」图标。
    private static final float MINE_REF_IOU_MIN = 0.70f;
    private static boolean[] sMineRefMask = null;
    private static int sMineRefInk = 0;
    // 2.1.365：参考图上「墨迹原始像素数」，滑窗阶段用它先掐墨迹量（和归一化点数是两套口径）
    private static int sMineRefRawInk = 0;

    private boolean[] mineRefMask() {
        if (sMineRefMask != null) {
            return sMineRefMask;
        }
        InputStream is = null;
        try {
            is = getAssets().open(MINE_REF_ASSET);
            Bitmap rb = BitmapFactory.decodeStream(is);
            if (rb == null) {
                Logger.log(this, "载入「我的」图标参考图失败：assets/" + MINE_REF_ASSET + " 解不出来");
                return null;
            }
            int[] ink = new int[1];
            boolean[] m = maskOf(rb, 0, 0, rb.getWidth() - 1, rb.getHeight() - 1, 200, ink);
            if (m == null) {
                Logger.log(this, "载入「我的」图标参考图失败：参考图上没有墨迹");
                return null;
            }
            sMineRefInk = ink[0];
            sMineRefRawInk = rawInkOf(rb);
            sMineRefMask = m;
            Logger.log(this, "已载入「我的」图标参考图 assets/" + MINE_REF_ASSET + "（" + rb.getWidth() + "×" + rb.getHeight()
                    + "，归一化 " + MINE_MASK_N + "×" + MINE_MASK_N + "，墨迹 " + sMineRefInk + " 点，原始墨迹像素 "
                    + sMineRefRawInk + "）");
            return m;
        } catch (Throwable t) {
            Logger.log(this, "载入「我的」图标参考图失败：" + t);
            return null;
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 2.1.365：参考图上 lum<200 的原始像素个数（滑窗墨迹闸门用）。 */
    private int rawInkOf(Bitmap rb) {
        if (rb == null) {
            return 0;
        }
        int w = rb.getWidth();
        int h = rb.getHeight();
        int n = 0;
        int[] px = new int[w];
        for (int y = 0; y < h; y++) {
            rb.getPixels(px, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int c = px[x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int bl = c & 0xff;
                if ((r * 299 + g * 587 + bl * 114) / 1000 < 200) {
                    n++;
                }
            }
        }
        return n;
    }

    /** 把位图里一块矩形区域二值化，并按墨迹外框归一化成 N×N 掩码（多数表决）；没墨迹返回 null；inkOut[0] 返回归一化后的墨迹点数。 */
    private boolean[] maskOf(Bitmap b, int x0, int y0, int x1, int y1, int th, int[] inkOut) {
        int w = b.getWidth();
        int h = b.getHeight();
        int rx0 = Math.max(0, x0);
        int ry0 = Math.max(0, y0);
        int rx1 = Math.min(w - 1, x1);
        int ry1 = Math.min(h - 1, y1);
        int rw = rx1 - rx0 + 1;
        int rh = ry1 - ry0 + 1;
        if (rw < 8 || rh < 8) {
            return null;
        }
        int[] px = new int[rw * rh];
        try {
            b.getPixels(px, 0, rw, rx0, ry0, rw, rh);
        } catch (Throwable t) {
            return null;
        }
        int[] lum = new int[rw * rh];
        int ax = rw;
        int bx = -1;
        int ay = rh;
        int by = -1;
        for (int yy = 0; yy < rh; yy++) {
            for (int xx = 0; xx < rw; xx++) {
                int c = px[yy * rw + xx];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int bl = c & 0xff;
                int l = (r * 299 + g * 587 + bl * 114) / 1000;
                lum[yy * rw + xx] = l;
                if (l < th) {
                    if (xx < ax) ax = xx;
                    if (xx > bx) bx = xx;
                    if (yy < ay) ay = yy;
                    if (yy > by) by = yy;
                }
            }
        }
        if (bx < ax || by < ay) {
            return null;
        }
        int bw = bx - ax + 1;
        int bh = by - ay + 1;
        boolean[] mask = new boolean[MINE_MASK_N * MINE_MASK_N];
        int ink = 0;
        for (int ty = 0; ty < MINE_MASK_N; ty++) {
            int sy0 = ay + (int) (ty * (long) bh / MINE_MASK_N);
            int sy1 = ay + (int) ((ty + 1) * (long) bh / MINE_MASK_N);
            if (sy1 <= sy0) sy1 = sy0 + 1;
            for (int tx = 0; tx < MINE_MASK_N; tx++) {
                int sx0 = ax + (int) (tx * (long) bw / MINE_MASK_N);
                int sx1 = ax + (int) ((tx + 1) * (long) bw / MINE_MASK_N);
                if (sx1 <= sx0) sx1 = sx0 + 1;
                int total = 0;
                int on = 0;
                for (int sy = sy0; sy < sy1 && sy < rh; sy++) {
                    for (int sx = sx0; sx < sx1 && sx < rw; sx++) {
                        total++;
                        if (lum[sy * rw + sx] < th) on++;
                    }
                }
                if (total > 0 && on * 2 > total) {
                    mask[ty * MINE_MASK_N + tx] = true;
                    ink++;
                }
            }
        }
        if (inkOut != null) inkOut[0] = ink;
        return mask;
    }

    private float maskIoU(boolean[] a, boolean[] b) {
        int inter = 0;
        int union = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] || b[i]) {
                union++;
                if (a[i] && b[i]) inter++;
            }
        }
        return union == 0 ? 0f : inter / (float) union;
    }

    /**
     * 2.1.365（用户口径）：OCR 图标对照算法重写 —— 相似度门槛 0.70，只区分「灰色实心色块」与「橙色实心色块」。
     * 做法：底部条带（34%→屏高，覆盖两种导航形态）上做滑窗，积分图先掐墨迹量、再逐窗二值化与参考图算 IoU，
     * 不再用 4px 采样连通块（细描边会被采碎/被下面的文字粘连挤掉，实测一个候选都出不来）。
     */
    private int[] findMineIconByImage() {
        boolean[] ref = mineRefMask();
        Bitmap b = this.lastFrame;
        if (ref == null || b == null) {
            return null;
        }
        int w = b.getWidth();
        int h = b.getHeight();
        int y0 = (int) (h * 0.84f);
        int bh = h - y0;
        if (w < 60 || bh < 40 || sMineRefRawInk <= 0) {
            return null;
        }
        int[] integ = new int[(w + 1) * (bh + 1)];
        int[] rowPx = new int[w];
        for (int y = 0; y < bh; y++) {
            try {
                b.getPixels(rowPx, 0, w, 0, y0 + y, w, 1);
            } catch (Throwable t) {
                return null;
            }
            int acc = 0;
            int base = (y + 1) * (w + 1);
            int up = y * (w + 1);
            for (int x = 0; x < w; x++) {
                int c = rowPx[x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int bl = c & 0xff;
                if ((r * 299 + g * 587 + bl * 114) / 1000 < 200) {
                    acc++;
                }
                integ[base + x + 1] = integ[up + x + 1] + acc;
            }
        }
        int[] sides = new int[]{(int) (w * 0.050f), (int) (w * 0.062f), (int) (w * 0.078f)};
        int[] bestPt = null;
        float bestIou = 0f;
        String bestInfo = null;
        String bestColor = null;
        int coarse = 0;
        int probes = 0;
        for (int si = 0; si < sides.length; si++) {
            int s = sides[si];
            if (s < 20) {
                continue;
            }
            int step = Math.max(4, s / 8);
            for (int y = 0; y + s <= bh; y += step) {
                for (int x = 0; x + s <= w; x += step) {
                    coarse++;
                    int cnt = integ[(y + s) * (w + 1) + (x + s)] - integ[y * (w + 1) + (x + s)]
                            - integ[(y + s) * (w + 1) + x] + integ[y * (w + 1) + x];
                    if (cnt < sMineRefRawInk * 0.55f || cnt > sMineRefRawInk * 1.75f) {
                        continue;
                    }
                    probes++;
                    int[] ink = new int[1];
                    boolean[] cand = maskOf(b, x, y0 + y, x + s - 1, y0 + y + s - 1, 200, ink);
                    if (cand == null) {
                        continue;
                    }
                    float iou = maskIoU(ref, cand);
                    if (iou > bestIou) {
                        bestIou = iou;
                        bestPt = new int[]{x + s / 2, y0 + y + s / 2};
                        bestInfo = s + "px";
                        bestColor = mineBlockColor(b, x, y0 + y, x + s - 1, y0 + y + s - 1);
                    }
                }
            }
        }
        if (bestPt != null) {
            int s = Integer.parseInt(bestInfo.replace("px", ""));
            int step2 = 2;
            for (int dy = -s / 2; dy <= s / 2; dy += step2) {
                for (int dx = -s / 2; dx <= s / 2; dx += step2) {
                    int x = bestPt[0] - s / 2 + dx;
                    int y = bestPt[1] - s / 2 + dy;
                    if (x < 0 || y < y0 || x + s > w || y + s > h) {
                        continue;
                    }
                    int[] ink = new int[1];
                    boolean[] cand = maskOf(b, x, y, x + s - 1, y + s - 1, 200, ink);
                    if (cand == null) {
                        continue;
                    }
                    float iou = maskIoU(ref, cand);
                    if (iou > bestIou) {
                        bestIou = iou;
                        bestPt = new int[]{x + s / 2, y + s / 2};
                        bestColor = mineBlockColor(b, x, y, x + s - 1, y + s - 1);
                    }
                }
            }
        }
        if (bestPt == null || bestIou < MINE_REF_IOU_MIN) {
            Logger.log(this, "参考图对照没通过（最高 IoU " + String.format(Locale.US, "%.2f", bestIou)
                    + " < " + MINE_REF_IOU_MIN + "；滑窗 " + coarse + " 个、过墨迹闸门 " + probes + " 个），这一帧不点");
            return null;
        }
        Logger.log(this, "参考图对照命中「我的」图标：" + bestInfo + " 中心 @" + bestPt[0] + "," + bestPt[1]
                + "（IoU " + String.format(Locale.US, "%.2f", bestIou) + "，" + bestColor + "；滑窗 " + coarse
                + " 个、过墨迹闸门 " + probes + " 个）");
        return bestPt;
    }

    /** 2.1.365（用户口径）：判定这块是「灰色」还是「橙色」实心色块。 */
    private String mineBlockColor(Bitmap b, int x0, int y0, int x1, int y1) {
        long sr = 0;
        long sg = 0;
        long sb = 0;
        int n = 0;
        int[] px = new int[b.getWidth()];
        for (int y = Math.max(0, y0); y <= Math.min(b.getHeight() - 1, y1); y++) {
            try {
                b.getPixels(px, 0, b.getWidth(), 0, y, b.getWidth(), 1);
            } catch (Throwable t) {
                continue;
            }
            for (int x = Math.max(0, x0); x <= Math.min(b.getWidth() - 1, x1); x++) {
                int c = px[x];
                int r = (c >> 16) & 0xff;
                int g = (c >> 8) & 0xff;
                int bl = c & 0xff;
                if ((r * 299 + g * 587 + bl * 114) / 1000 < 200) {
                    sr += r;
                    sg += g;
                    sb += bl;
                    n++;
                }
            }
        }
        if (n == 0) {
            return "无墨迹";
        }
        int ar = (int) (sr / n);
        int ag = (int) (sg / n);
        int ab = (int) (sb / n);
        int mx = Math.max(ar, Math.max(ag, ab));
        int mn = Math.min(ar, Math.min(ag, ab));
        String txt = "rgb(" + ar + "," + ag + "," + ab + ")";
        if (ar >= 150 && ar - ab >= 60) {
            return "橙色实心色块 " + txt;
        }
        if (mx - mn <= 45) {
            return "灰色实心色块 " + txt;
        }
        return "其他色块 " + txt;
    }

    /** 2.1.332（用户口径）：首轮识别到图标后，把真实图标从这一帧裁出来存进 App（files/mine_icon.png），后续作识图参考。 */
    private void saveMineIconSample(int[] pt) {
        Bitmap b = this.lastFrame;
        if (b == null || pt == null) {
            return;
        }
        try {
            int w = b.getWidth();
            int h = b.getHeight();
            int side = Math.max(24, (int) (w * 0.07f));
            int x0 = Math.max(0, Math.min(w - side, pt[0] - side / 2));
            int y0 = Math.max(0, Math.min(h - side, pt[1] - side / 2));
            Bitmap crop = Bitmap.createBitmap(b, x0, y0, side, side);
            FileOutputStream fos = new FileOutputStream(new File(getFilesDir(), "mine_icon.png"));
            crop.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            Logger.log(this, "已把真实「我的」图标截取存入 files/mine_icon.png（" + side + "×" + side + "），作后续识图参考");
        } catch (Throwable t) {
            Logger.log(this, "截存「我的」图标失败：" + t);
        }
    }

    private void doOwner(List<ScreenOcr.Word> list, long j) {
        // 2.1.369（用户口径·方案A）：\(	ext{加油/充电}\) 在「打车首页 / 充电首页」两种页面上位置不同
        //（783,1780 vs 838,1991），学到的固定坐标重启后必点空，这一步改为每帧按节点中心直接点，不读也不写配置。
        flowNodeTapLive("加油/充电", TX_FUEL, ST_CHARGE, j);
    }

    /** 每帧按控件树节点取中心直接点；节点不在就不点（页面没到），不读配置、不写配置。 */
    /** 2.1.372：上一帧拿到的节点中心，用来确认坐标「定格」了才点（首页刚渲染时节点位置会漂）。 */
    private int liveNodeX = 0;
    private int liveNodeY = 0;
    /** 2.1.399：本轮「充电就是快」0 延迟那一下被吞后的补点是否已用过（每轮最多一次）。 */
    private boolean energyRetapDone = false;

    private void flowNodeTapLive(String label, String[] names, int next, long now) {
        // 2.1.406（用户口径·实测）：文字节点自己不可点，要点它最近的可点容器；
        // 只取本帧控件树，不读配置、不写配置，节点不在就不点（等下一帧）。
        int[] c = nodeTapCenterPreferClickable(names);
        if (c == null) {
            this.liveNodeX = 0;
            this.liveNodeY = 0;
            Logger.log(this, "控件树里还没有「" + label + "」节点（本页没到），这一帧不点，等下一帧");
            this.nextDelay = 200L;
            return;
        }
        // 2.1.399（用户口径）：不再等「两帧一致定格」——本帧读到节点中心就直接点（0 延迟）。
        this.liveNodeX = 0;
        this.liveNodeY = 0;
        markChainMode(label, c[2] == 1 ? "节点文字（可点容器）" : "节点文字");
        Logger.log(this, "「" + label + "」本帧取点 @" + c[0] + "," + c[1]
                + (c[2] == 1 ? "（文字节点最近的可点容器中心）" : "（文字节点中心，没有可点容器）")
                + " 直接点（本帧就点，不等两帧定格、不读配置坐标）");
        long tapAt = System.currentTimeMillis();
        tapPoint(c[0], c[1], "「" + label + "」（节点文字，本帧取点）");
        // 2.1.399（用户口径）：新能源选择页没有弹窗，这一步不跑弹窗 OCR、不做到达判定 ——
        // 点完「加油/充电」立刻按配置坐标点「充电就是快」（0 延迟，同一次调用里就把第二下发出去）。
        if (next == ST_CHARGE && chainEnergyChargeNow(tapAt)) {
            return;
        }
        enter(next, now);
    }

    /**
     * 2.1.406（用户口径·真机实测）：链路里「按节点文字取点」的入口，文字节点本身常常 clickable=false
     * （首页「加油/充电」是 TextView id=entrance_name，bounds [755,2195][921,2246]），
     * 真正承接点击的是它的可点祖先（实测 address_wrapper [723,2060][953,2246]，点它中心 838,2153 一秒内进「选择能源类型」页）。
     * 所以这里沿父链找最近的可点容器取 bounds 中心；没有可点容器、或容器框大到整屏（会点到别处）时退回文字节点中心。
     * 返回 {x, y, 1=用的是可点容器 / 0=用的是文字节点自己}，找不到节点返回 null。全程只读本帧控件树。
     */
    private int[] nodeTapCenterPreferClickable(String[] names) {
        int[] scr = realScreen();
        int[] best = null;
        int bestY = -1;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return null;
            }
            java.util.ArrayDeque<AccessibilityNodeInfo> stack = new java.util.ArrayDeque<AccessibilityNodeInfo>();
            stack.push(root);
            while (!stack.isEmpty()) {
                AccessibilityNodeInfo n = stack.pop();
                if (n == null) {
                    continue;
                }
                String t = normalizeKeyText(n.getText());
                boolean hit = false;
                if (!t.isEmpty()) {
                    for (String s : names) {
                        if (s != null && t.equals(s)) {
                            hit = true;
                            break;
                        }
                    }
                }
                // 2.1.407：控件树里"有"不等于"这一帧看得见" —— 首页「加油/充电」宫格常被底部卡片盖住/滚出屏，
                // 这时节点照样在树里，点了页面不动（实测 15 秒卡死）。只认本帧真正可见的节点。
                if (hit && !n.isVisibleToUser()) {
                    Logger.log(this, "控件树里有「" + t + "」但这一帧不可见（被盖住/滚出屏），不点，等下一帧");
                    hit = false;
                }
                if (hit) {
                    Rect r = new Rect();
                    n.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0
                            && r.width() <= scr[0] * 0.92f && r.height() <= scr[1] * 0.22f) {
                        int cx = r.centerX();
                        int cy = r.centerY();
                        int ux = cx;
                        int uy = cy;
                        int used = 0;
                        AccessibilityNodeInfo p = n;
                        for (int up = 0; up < 6 && p != null; up++) {
                            if (p.isClickable()) {
                                Rect pr = new Rect();
                                p.getBoundsInScreen(pr);
                                if (pr.width() > 0 && pr.height() > 0
                                        && pr.width() <= scr[0] * 0.85f && pr.height() <= scr[1] * 0.45f
                                        && pr.contains(cx, cy) && p.isVisibleToUser()) {
                                    ux = pr.centerX();
                                    uy = pr.centerY();
                                    used = 1;
                                }
                                break;
                            }
                            p = p.getParent();
                        }
                        if (cy > bestY) {
                            bestY = cy;
                            best = new int[]{ux, uy, used};
                        }
                    }
                }
                for (int i = n.getChildCount() - 1; i >= 0; i--) {
                    AccessibilityNodeInfo ch = n.getChild(i);
                    if (ch != null) {
                        stack.push(ch);
                    }
                }
            }
        } catch (Throwable th) {
            Logger.log(this, "取「可点容器」中心失败：" + th);
        }
        return best;
    }

    /**
     * 2.1.399（用户口径）：新能源选择页没有弹窗 —— 点完「加油/充电」不再起整屏 OCR、不做弹窗识别与判定、
     * 也不做到达判定，直接读配置坐标点「充电就是快」，下发间隔就是 0（不做任何页面判定、不加等待）。
     */
    private boolean chainEnergyChargeNow(long tapAt) {
        int[] scr = realScreen();
        int[] px = CoordBook.getPx(this, A_ENERGY_CHARGE, scr[0], scr[1]);
        if (px == null) {
            Logger.log(this, "首次安装：本机还没有「充电就是快」坐标，这一轮先用 OCR 学一次坐标（之后一律只读配置）");
            return false;
        }
        markChainMode("充电就是快", "坐标");
        Logger.log(this, "「充电就是快」紧接上一下直接点配置坐标 @" + px[0] + "," + px[1]
                + "（能源选择页不看弹窗、不做到达判定，0 延迟：下发间隔 "
                + (System.currentTimeMillis() - tapAt) + "ms）");
        tapPoint(px[0], px[1], "「充电就是快」（配置坐标，0 延迟）");
        enter(ST_MINE, System.currentTimeMillis());
        // 2.1.399：0 延迟那一下常被页面动画吞（实测 47~59ms 时控件树还没跟上，点击落空）。
        // 这里挂两次复检（1200ms / 2400ms），只看控件树里有没有底栏「我的」节点（几毫秒，不做 OCR、不做页面判定），
        // 没有就按同一配置坐标补点 —— 把这 2~3 秒的整帧等待省掉，不点别处、坐标不变。
        scheduleEnergyRetry(px[0], px[1], 1200L, 1);
        return true;
    }

    /** 同一坐标 1.5 秒内去重会把这种"早补点"整条吃掉，所以补点单独走这里：坐标不变，只跳过去重。 */
    private void tapRetrySameSpot(int x, int y, String label) {
        long now = System.currentTimeMillis();
        this.lastTapX = -1;
        this.lastTapY = 0;
        this.lastTapAt = now;
        this.lastFrameCacheOk = false;
        this.stablePendFrames = 0;
        this.actedThisPass = true;
        Logger.log(this, "点击" + label + " @" + x + "," + y + "（早补点，跳过同坐标去重）");
        tap(x, y);
        this.nextDelay = 200L;
        this.settleUntil = now + 200L;
    }

    /** 「充电就是快」0 延迟那一下被吞后的快速复检：只看底栏「我的」节点在不在，最多补 2 次。 */
    /** 2.1.400：本帧是不是还停在「选择能源类型」那一页（看本帧 OCR 里的能源页常驻词）。 */
    private boolean energyPageWordsOnFrame() {
        List<ScreenOcr.Word> lw = this.lastWords;
        if (lw == null || lw.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word w : lw) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.contains("选择能源类型") || t.contains("充电就是快") || t.contains("加油真便宜")) {
                return true;
            }
        }
        return false;
    }

    private void scheduleEnergyRetry(final int fx, final int fy, final long delayMs, final int round) {
        this.handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!busy || paused || stage != ST_MINE) {
                    return;
                }
                // 2.1.400（用户口径·防链路外点击）：刚关过弹窗（宽限期内）且这一帧已经不是能源选择页，
                // 说明页面已经换过了，之前为能源选择页排的补点再去点 763,1593 就是往站列表/我的页上乱点一下。
                // 注意：如果这一帧仍是能源选择页（弹窗浮层压在能源页上、关掉后还在这一页），补点必须照发，
                // 否则页面点不动只能等 15 秒超时重跑（2.1.400 第一版就是这样把 00:49:53 那几轮卡住的）。
                if (System.currentTimeMillis() < postCloseGraceUntil && !energyPageWordsOnFrame()) {
                    Logger.log(CheckinAccessibilityService.this, "「充电就是快」第 " + round
                            + " 次早补点：刚关过弹窗、本帧已经不是能源选择页，跳过这次补点（不做链路外点击）");
                    return;
                }
                if (nodeExact(TX_MINE) != null) {
                    return;
                }
                Logger.log(CheckinAccessibilityService.this, "「充电就是快」第 " + round
                        + " 次早补点（" + delayMs + "ms 后底栏「我的」还没出现）@" + fx + "," + fy);
                tapRetrySameSpot(fx, fy, "能源选择页「充电」（早补点" + round + "）");
                if (round < 2) {
                    scheduleEnergyRetry(fx, fy, 1200L, round + 1);
                }
            }
        }, delayMs);
    }

    private void doSign(List<ScreenOcr.Word> list, long j) {
        // 2.1.370（用户口径）：会员中心 → 点签到（节点文字取真实坐标）→ 截图放记录 → 判签到天数 → 返回 → 优惠券。
        // 2.1.402（用户口径・全机型适配）：签到这一步的到达判据一律以本帧文字为准 ——
        // 必须认到会员中心这一屏的字（签到领券/本月会员权益/持有会员/签到记录…），认不到就是「我的」页还没切过去。
        // 各机型的「我的」页上本来就带「签到 / 已签到」字样（红魔实测就是），旧代码只要见到「已签到」就当已签完，
        // 于是截了一张「我的」页的图、直接把阶段推到下一步，会员中心根本没进。这里先把这道门补上。
        if (!this.flowSignTapped && !signPageArrived(list)) {
            Logger.log(this, "签到步：本帧还没到会员中心（认不到签到领券/本月会员权益这类文字），"
                    + "这一帧不判已签到、不截图，等下一帧");
            this.nextDelay = 180L;
            return;
        }
        rememberSignCardRect(list);
        if (this.flowSignTapped) {
            if (!this.flowSignShotOk) {
                if (!this.shotPending) {
                    shotSignCard();
                }
                this.nextDelay = 150L;
                return;
            }
            if (this.signDay <= 0) {
                this.signDay = signDaysSeen(this.lastWords);
                Logger.log(this, "判断签到天数（节点文字）：本页「已签到」" + this.signDay + " 格 → 第 " + this.signDay + " 天");
            }
            this.enter(ST_VERIFY, j);
            return;
        }
        int[] scr = realScreen();
        int[] px = CoordBook.getPx(this, A_SIGN_BTN, scr[0], scr[1]);
        ScreenOcr.Word w = nodeExact(TX_SIGN);
        if (w == null) {
            // 2.1.370：这一页没有可点「签到」节点时，先判今天是不是已经签过（已签到 / 本轮已完成）；
            // 命中就按已签到处理：记天数、截图放记录页、直接进下一步，不再干等 15 秒超时。
            if (alreadySigned(list)) {
                this.signDay = signDaysSeen(list);
                Logger.log(this, "签到步：本页没有可点「签到」节点，但节点文字已显示「已签到 / 本轮已完成」（第 "
                        + this.signDay + " 天），按已签到处理");
                this.flowSignTapped = true;
                this.flowSignShotOk = false;
                shotSignCard();
                this.nextDelay = 150L;
                return;
            }
            Logger.log(this, "签到按钮还没进控件树（配置里也还没有 sign_btn），这一帧不点，等下一帧");
            this.nextDelay = 200L;
            return;
        }
        if (px == null) {
            CoordBook.putPx(this, A_SIGN_BTN, w.centerX(), w.centerY(), scr[0], scr[1], "签到");
            Logger.log(this, "首次安装：签到按钮取节点 bounds 中心 @" + w.centerX() + "," + w.centerY()
                    + "（" + scr[0] + "×" + scr[1] + "），已写入配置 sign_btn");
            markChainMode("签到", "节点文字");
            tapPoint(w.centerX(), w.centerY(), "「签到」（节点文字，已写配置）");
        } else {
            markChainMode("签到", "坐标");
            Logger.log(this, "「签到」读配置坐标 @" + px[0] + "," + px[1] + " 直接点（只读配置）");
            tapPoint(px[0], px[1], "「签到」（配置坐标）");
        }
        this.signTapCount++;
        this.flowSignTapped = true;
        this.flowSignShotOk = false;
        this.nextDelay = 220L;
    }

    /** 2.1.402（用户口径・全机型适配）：本帧是不是「会员中心」这一屏 —— 只认文字，不认版式/坐标。
     *  控件树节点优先，节点读不到就用这一帧的 OCR 文字。 */
    private boolean signPageArrived(List<ScreenOcr.Word> list) {
        String[] keys = {"签到领券", "本月会员权益", "持有会员", "累计已省", "立即续费",
                "签到记录", "权益说明", "充电会员", "会员中心"};
        if (list != null) {
            for (ScreenOcr.Word w : list) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").replace("\u3000", "").trim();
                for (String k : keys) {
                    if (t.contains(k)) {
                        return true;
                    }
                }
            }
        }
        try {
            for (ScreenOcr.Word w : nodeWords()) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").replace("\u3000", "").trim();
                for (String k : keys) {
                    if (t.contains(k)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 本帧控件树 + OCR 里「已签到」的格数（也是今天已签到的第几天）。 */
    private int signDaysSeen(List<ScreenOcr.Word> list) {
        // 2.1.374（用户口径）：节点文字里出现 5 个「已签到」就是第 5 天，节点优先；
        // 只有控件树一个「已签到」都读不到时才退到 OCR，并按位置去重（OCR 常把同一格读成两段，会数成 10）。
        int nodes = 0;
        try {
            for (ScreenOcr.Word w : nodeWords()) {
                if (w == null || w.text == null) {
                    continue;
                }
                if (w.text.replace(" ", "").replace("\u3000", "").trim().equals("已签到")) {
                    nodes++;
                }
            }
        } catch (Throwable ignored) {
        }
        if (nodes > 0) {
            Logger.log(this, "签到天数：控件树里有 " + nodes + " 个「已签到」节点 → 第 " + nodes + " 天");
            return nodes;
        }
        java.util.List<int[]> hits = new java.util.ArrayList<>();
        if (list != null) {
            for (ScreenOcr.Word w : list) {
                if (w == null || w.text == null) {
                    continue;
                }
                if (!w.text.replace(" ", "").trim().contains("已签到")) {
                    continue;
                }
                int cx = w.centerX();
                int cy = w.centerY();
                boolean dup = false;
                for (int[] h : hits) {
                    if (Math.abs(h[1] - cy) < 40 && Math.abs(h[0] - cx) < 160) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    hits.add(new int[]{cx, cy});
                }
            }
        }
        if (!hits.isEmpty()) {
            Logger.log(this, "签到天数：控件树读不到，OCR 去重后认出 " + hits.size() + " 格「已签到」→ 第 " + hits.size() + " 天");
        }
        return hits.size();
    }

    /** 节点文字/OCR 里出现「已签到」或「本轮已完成」→ 今天这一轮已经签完，不需要（也不能）再点签到。 */
    private boolean alreadySigned(List<ScreenOcr.Word> list) {
        try {
            for (ScreenOcr.Word w : nodeWords()) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").replace("\u3000", "").trim();
                if (t.equals("已签到") || t.contains("本轮已完成")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        if (list != null) {
            for (ScreenOcr.Word w : list) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").trim();
                if (t.equals("已签到") || t.contains("本轮已完成")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void doVerify(List<ScreenOcr.Word> list, long j) {
        // 2.1.366：会员中心 → 返回（全流程唯一一次返回动作）→ 优惠券 → 截图识别有效期 → 结束。
        if (!this.flowBackDone) {
            if (!this.flowSignShotOk) {
                // 签到那一帧的截图还没落盘，先把截图补上再返回，避免记录页没有图
                if (!this.shotPending) {
                    shotSignCard();
                }
                this.nextDelay = 200L;
                return;
            }
            // 2.1.370：必须走唯一合法入口，直接 pressBack() 会被返回键守卫拦下（页面上根本不会退）。
            backFromMemberCenterToMine();
            this.flowBackDone = true;
            Logger.log(this, "按底层逻辑执行唯一一次返回动作：会员中心 → 我的");
            this.nextDelay = 420L;
            return;
        }
        if (!this.flowCouponTapped) {
            if (tryClosePopup(list)) {
                Logger.log(this, "优惠券前这一帧有弹窗，已按关闭图标关掉");
                return;
            }
            int[] scr = realScreen();
            int[] px = CoordBook.getPx(this, A_COUPON_ENTRY, scr[0], scr[1]);
            // 2.1.395：首次学坐标时，优先取本帧 OCR 里「优惠券」这几个字的框中心，再退到控件节点中心。
            // 理由：真机上「我的」页是「充电余额 / 优惠券」两张并排卡，节点 content-desc=优惠券 的 bounds 中心
            // 落在整行最左侧 @88,895（左卡里），一旦这页多出「您有1项信息待完善」横幅、卡片位置变了，
            // 同坐标就点进「充电余额」钱包页（23:49:52 那轮实测），券永远抓不到。
            // 文字框中心稳定落在「优惠券」卡内，用它学坐标不改链路、不改坐标来源规则（仍然只学一次、之后只读配置）。
            ScreenOcr.Word wText = null;
            // 2.1.396：只在「这一页确实是渲染好的我的页」上取/点「优惠券」。
            // 实测（23:52:43）刚按返回那一帧是半渲染帧，里面有个「优惠券」字样落在整行最左侧 @88,895，
            // 学下来的坐标下一轮就点进「充电余额」钱包页。这里只加「页面到位」这一道闸门：
            // 本帧认到「充电订单/充电余额/收藏」+ 底栏「我的」才学、才点；没有就等下一帧，不猜、不点别处。
            boolean myPageReady = looksLikeMyPage(list);
            if (px == null && !myPageReady) {
                Logger.log(this, "「我的」页这一帧还没渲染好（认不到充电订单/充电余额/底栏我的），"
                        + "先不学也不点「优惠券」坐标，等下一帧");
                this.nextDelay = 200L;
                return;
            }
            if (myPageReady) {
                // 在本帧文字里挑「优惠券」三个字，取位于页面中部（x>20% 屏宽、y>30% 屏高）的那一个框中心，
                // 避开状态栏/半渲染帧里落到最左边缘的杂字。
                for (ScreenOcr.Word c : list) {
                    if (c == null || c.text == null) {
                        continue;
                    }
                    String ct = c.text.replace(" ", "").replace("\u3000", "").trim();
                    boolean hit = false;
                    for (String n : TX_COUPON) {
                        if (ct.equals(n)) {
                            hit = true;
                            break;
                        }
                    }
                    if (!hit && ct.contains("优惠券") && ct.length() <= 6) {
                        hit = true;
                    }
                    if (!hit) {
                        continue;
                    }
                    if (c.centerX() < scr[0] * 0.2f || c.centerY() < scr[1] * 0.3f) {
                        continue;
                    }
                    if (wText == null || c.centerY() > wText.centerY()) {
                        wText = c;
                    }
                }
            }
            // 2.1.397（用户口径·只学一次、之后只读坐标）：首次学「优惠券」坐标一律用本帧 OCR 文字
            // 里「优惠券」三个字的框中心，不再退回控件节点 bounds 中心 —— 实测该节点 bounds 中心是 @88,895
            // （落在左边的「充电余额」卡里），用它学坐标下一轮就点进钱包页。本帧没有这三个字就等下一帧。
            ScreenOcr.Word w = wText;
            if (px == null && wText == null) {
                Logger.log(this, "本帧文字里还没认出「优惠券」三个字，先不学坐标，等下一帧（只学一次，与安装时一致）");
                this.nextDelay = 200L;
                return;
            }
            if (px != null && w == null) {
                w = nodeExact(TX_COUPON);
            }
            if (w == null && px == null) {
                // 2.1.370：节点文字优先；控件树里没有（被整块容器吞掉描述）时，用本帧 OCR 文字取中心，同样写进配置。
                for (String n : TX_COUPON) {
                    w = findExactWord(list, n, 0.0f, 1.0f);
                    if (w != null) {
                        Logger.log(this, "控件树里没有「" + n + "」节点，改用本帧 OCR 文字取中心");
                        break;
                    }
                }
            }
            if (w == null && px == null) {
                Logger.log(this, "还没进到「我的」页/没有「优惠券」节点（配置里也没有），这一帧不点");
                this.nextDelay = 220L;
                return;
            }
            if (px == null) {
                CoordBook.putPx(this, A_COUPON_ENTRY, w.centerX(), w.centerY(), scr[0], scr[1], "优惠券");
                Logger.log(this, "首次安装：「优惠券」取" + (wText != null ? "本帧 OCR 文字的框中心" : "节点 bounds 中心")
                        + " @" + w.centerX() + "," + w.centerY()
                        + "，已写入配置 coupon_entry");
                markChainMode("优惠券", "节点文字");
                tapPoint(w.centerX(), w.centerY(), "「优惠券」（节点文字，已写配置）");
            } else {
                markChainMode("优惠券", "坐标");
                Logger.log(this, "「优惠券」读配置坐标 @" + px[0] + "," + px[1] + " 直接点（只读配置）");
                tapPoint(px[0], px[1], "「优惠券」（配置坐标）");
            }
            this.flowCouponTapped = true;
            this.flowCouponFrames = 0;
            this.nextDelay = 260L;
            return;
        }
        this.flowCouponFrames++;
        String expire = Coupons.parseTopExpire(list);
        if (expire != null && !expire.isEmpty()) {
            Coupons.save(this, 0, Coupons.parse(list), expire);
            Logger.log(this, "优惠券有效期识别：最近到期 " + expire + "，已写入本地");
            finish(1, "签到完成（第 " + this.signDay + " 天）；优惠券最近到期 " + expire);
            return;
        }
        if (this.flowCouponFrames >= 6) {
            finish(1, "签到完成（第 " + this.signDay + " 天）；优惠券页没读出到期日（已截图留档）");
            return;
        }
        this.nextDelay = 220L;
    }

    private int dp(int i) {
        return Math.round(getResources().getDisplayMetrics().density * i);
    }

    private void endTargetAndHome() {
        if (hasRoot()) {
            String execRoot = execRoot("am force-stop " + this.pkg);
            Logger.log(this, "抓券完成，已结束滴滴进程" + ((execRoot == null || execRoot.trim().isEmpty()) ? "" : "：" + execRoot.trim()) + "，回到桌面");
        } else {
            sendHome();
            try {
                Object systemService = getSystemService("activity");
                if (systemService instanceof ActivityManager) {
                    ((ActivityManager) systemService).killBackgroundProcesses(this.pkg);
                }
            } catch (Throwable th) {
                Logger.log(this, "结束滴滴后台进程失败（" + th.getClass().getSimpleName() + "），已回桌面，滴滴只在后台暂停");
            }
            Logger.log(this, "抓券完成，无 root：已把滴滴压到后台并清掉后台进程，回到桌面");
        }
        hideRunBar();
    }

    /** 2.1.168：息屏后解锁期间把屏幕按住不灭（15 秒超时会把刚要截的那一帧变黑）。 */
    private android.os.PowerManager.WakeLock unlockWakeLock;

    /** 最近一帧整屏平均亮度（0~255）；<0 表示还没测过。 */
    private float lastFrameLuma = -1f;
    /** 最近一帧识别到的文字，供锁屏/解锁判断用（不参与流程跳转）。 */
    private java.util.List<ScreenOcr.Word> lastWords = new java.util.ArrayList<>();

    /** 整帧平均亮度：screencap 在息屏时会返回纯黑帧，等于 0，比「识别条数少」可靠得多。 */
    private float frameLuma(Bitmap bmp) {
        try {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int step = Math.max(1, Math.min(w, h) / 64);
            long sum = 0;
            int n = 0;
            for (int y = 0; y < h; y += step) {
                for (int x = 0; x < w; x += step) {
                    int c = bmp.getPixel(x, y);
                    int r = (c >> 16) & 255;
                    int g = (c >> 8) & 255;
                    int b = c & 255;
                    sum += (r * 299 + g * 587 + b * 114) / 1000;
                    n++;
                }
            }
            return n == 0 ? -1f : sum / (float) n;
        } catch (Throwable t) {
            return -1f;
        }
    }

    /**
     * 2.1.170：按「帧内容」判锁屏。只看锁屏专有提示语（输入您的密码/密码错误/紧急呼叫/此设备归…），
     * 命中后再看有没有 3×3 以上的数字键盘布局；滴滴自己的页面里不会同时出现这些。
     */
    private boolean looksLikeKeyguardFrame(java.util.List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean hint = false;
        boolean clock = false;
        boolean date = false;
        // 2.1.182b：桌面主屏也有「大号时钟+日期」小组件，光靠时钟+日期会把它当锁屏。
        // 桌面一定会带图标名字（相机/图库/常用/豆包/支付宝…），锁屏不会，用这些词排除桌面。
        boolean homeLook = false;
        HashMap<Character, int[]> keys = new HashMap<>();
        int h = realScreen()[1];
        int w = realScreen()[0];
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null) {
                continue;
            }
            String t = normalizeKeyText(word.text);
            if (t.contains("输入您的密码") || t.contains("请输入密码") || t.contains("输入密码")
                    || t.contains("密码错误") || t.contains("尝试次数") || t.contains("紧急呼叫")
                    || t.contains("图案密码") || t.contains("上滑解锁") || t.contains("此设备归")) {
                hint = true;
            }
            // 锁屏的另一个稳定特征：上半屏的大号时钟 + 日期行（滴滴任何页面都不会有）。
            if (word.centerY() < h * 0.45f && t.matches("\\d{1,2}:\\d{2}(:\\d{2})?")) {
                clock = true;
            }
            if (t.matches("\\d{1,2}月\\d{1,2}日") || t.contains("星期")) {
                date = true;
            }
            if (t.equals("相机") || t.equals("图库") || t.equals("常用") || t.equals("豆包")
                    || t.equals("支付宝") || t.equals("哈啰") || t.equals("顺风车")
                    || t.contains("执行中")) {
                homeLook = true;
            }
            char d = digitOfKeyText(word.text);
            if (d != 0 && word.centerY() > h * 0.42f && word.height() < h * 0.1f) {
                if (!keys.containsKey(Character.valueOf(d))) {
                    keys.put(Character.valueOf(d), new int[]{word.centerX(), word.centerY()});
                }
            }
        }
        // 2.1.182b：锁屏（指纹/图案那种没数字键盘的）只有时钟+日期+电量，桌面也有时钟+日期，
        // 用 homeLook 把桌面排除掉；排除后时钟+日期就足以判锁屏。
        if (clock && date && !homeLook) {
            hint = true;
        }
        if (!hint) {
            return false;
        }
        // 提示语本身就是锁屏专有的；键盘读得不好的帧也要认（不能因为读不准就当它不是锁屏，
        // 那样会把锁屏当成滴滴页面去点坐标）。只要读到的数字不是明显挤在一小团就采信。
        return keys.isEmpty() || keys.size() >= 3;
    }

    /** 单个 OCR 字符 → 数字键。锁屏键盘上最常见的误读：1↔l/I/|、0↔O、2↔Z、5↔S、8↔B。 */
    private char digitOfKeyText(String text) {
        String t = normalizeKeyText(text);
        if (t.length() != 1) {
            return 0;
        }
        char c = t.charAt(0);
        if (c >= '0' && c <= '9') {
            return c;
        }
        switch (c) {
            case 'l':
            case 'I':
            case '|':
            case '!':
            case 'i':
            case 'L':
                return '1';
            case 'O':
            case 'o':
            case 'Q':
            case 'D':
                return '0';
            case 'Z':
            case 'z':
                return '2';
            case 'S':
            case 's':
                return '5';
            case 'B':
                return '8';
            case 'g':
            case 'G':
                return '9';
            case 'T':
                return '7';
            default:
                return 0;
        }
    }

    /** 数字键是不是真的排成了键盘（≥3 行、≥3 列、横跨半屏以上）。 */
    private boolean keypadLooksReal(java.util.Map<Character, int[]> map, int w, int h) {
        if (map == null || map.size() < 4) {
            return false;
        }
        java.util.TreeSet<Integer> ys = new java.util.TreeSet<>();
        java.util.TreeSet<Integer> xs = new java.util.TreeSet<>();
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE;
        for (int[] p : map.values()) {
            ys.add(Integer.valueOf(p[1]));
            xs.add(Integer.valueOf(p[0]));
            minX = Math.min(minX, p[0]);
            maxX = Math.max(maxX, p[0]);
            minY = Math.min(minY, p[1]);
        }
        // 2.1.177：原来卡「跨度≥0.5w、最高键在 0.4h 以下」，809 的密码键盘起跳更高、左右留白更多，
        // 判太严会把真键盘当成正文数字而拒绝输入。放宽到 0.42w / 0.32h，仍要求≥4 键且 3 行 3 列。
        if (maxX - minX < w * 0.42f || minY < h * 0.32f) {
            return false;
        }
        return clusterCount(ys, Math.max(24, (int) (h * 0.02f))) >= 3
                && clusterCount(xs, Math.max(24, (int) (w * 0.06f))) >= 3;
    }

    private static int clusterCount(java.util.TreeSet<Integer> values, int tol) {
        int count = 0;
        int last = Integer.MIN_VALUE;
        for (Integer v : values) {
            if (last == Integer.MIN_VALUE || v.intValue() - last > tol) {
                count++;
            }
            last = v.intValue();
        }
        return count;
    }

    private void acquireUnlockWakeLock() {
        try {
            if (this.unlockWakeLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) {
                    return;
                }
                this.unlockWakeLock = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                        | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
                        | android.os.PowerManager.ON_AFTER_RELEASE, "checkin:unlock");
                this.unlockWakeLock.setReferenceCounted(false);
            }
            if (!this.unlockWakeLock.isHeld()) {
                this.unlockWakeLock.acquire(90000L);
                Logger.log(this, "解锁期间已按住屏幕常亮（防止 15 秒息屏把截图变黑）");
            }
        } catch (Throwable t) {
            Logger.log(this, "按住屏幕常亮失败（不影响流程）：" + t);
        }
    }

    private void releaseUnlockWakeLock() {
        try {
            if (this.unlockWakeLock != null && this.unlockWakeLock.isHeld()) {
                this.unlockWakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    /** PIN 需要的数字是否都已在学到的键盘坐标里。 */
    private boolean hasAllPinDigits(String str) {
        for (char c : str.toCharArray()) {
            if (!this.a11yKeyPts.containsKey(Character.valueOf(c))) {
                return false;
            }
        }
        return true;
    }

    /** 2.1.169：把「这一帧 OCR 读到的数字键」单独抽出来，不碰历史坐标。 */
    private HashMap<Character, int[]> frameKeyPoints(java.util.List<ScreenOcr.Word> list, int[][] confirmOut) {
        HashMap<Character, int[]> map = new HashMap<>();
        if (list == null) {
            return map;
        }
        int i = realScreen()[1];
        int w = realScreen()[0];
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null) {
                continue;
            }
            char digit = digitOfKeyText(word.text);
            if (digit != 0) {
                if (word.centerY() > i * 0.42f && word.height() < i * 0.1f && word.box.width() < w * 0.3f) {
                    if (!map.containsKey(Character.valueOf(digit))) {
                        map.put(Character.valueOf(digit), new int[]{word.centerX(), word.centerY()});
                    }
                }
            } else if (confirmOut != null && confirmOut[0] == null && word.centerY() > i * 0.5f) {
                String t = normalizeKeyText(word.text);
                if (t.contains("确定") || t.contains("确认") || t.contains("解锁")
                        || t.equals("完成") || t.equalsIgnoreCase("ok")) {
                    confirmOut[0] = new int[]{word.centerX(), word.centerY()};
                }
            }
        }
        // 2.1.170：只有真的排成键盘才采信，正文明细里的单个数字不会被当成键盘，
        // 从而彻底避免「对着空白/正文点 6 下再点确认键」这类乱点。
        if (!keypadLooksReal(map, w, i)) {
            return new HashMap<>();
        }
        return map;
    }

    /**
     * 2.1.168（只改识别，不改流程/坐标）：用「当前这一帧 OCR 已经读到的数字键」输入锁屏密码。
     * 锁屏键盘控件树里没有数字节点，节点输入必失败；OCR 能读到数字就直接按读到的心点。
     *
     * <p>2.1.169 修正：只能采信「这一帧」的坐标。原来这里是先合并进 a11yKeyPts 再用
     * hasAllPinDigits 判断，锁屏被系统「口袋防误触」页挡住时这一帧一个数字都没有，但历史坐标还在，
     * 于是误判成「已读全 PIN 需要的按键」，对着空白处点 6 下再点一个不存在的确认键
     * （日志里的「点解锁确认键 @611,2238」就是这样来的）。</p>
     */
    private boolean unlockPinByCurrentFrame(java.util.List<ScreenOcr.Word> list) {
        String pin = Config.pin(this);
        if (pin == null || pin.isEmpty() || list == null || list.isEmpty()) {
            return false;
        }
        if (this.a11yKeyOcrBusy) {
            return false;
        }
        int[][] holder = new int[1][];
        HashMap<Character, int[]> keys = frameKeyPoints(list, holder);
        for (char c : pin.toCharArray()) {
            if (!keys.containsKey(Character.valueOf(c))) {
                if (!keys.isEmpty()) {
                    Logger.log(this, "锁屏键盘：这一帧只读到 " + keys.size() + " 个数字键，还差「" + c + "」，继续看下一帧");
                }
                return false;
            }
        }
        Logger.log(this, "锁屏键盘：这一帧读全了 PIN 需要的 " + keys.size() + " 个数字键，直接按本帧坐标输入");
        for (char c : pin.toCharArray()) {
            int[] iArr = keys.get(Character.valueOf(c));
            tap(iArr[0], iArr[1]);
            sleepQuietly(110L);
        }
        if (holder[0] != null) {
            Logger.log(this, "点解锁确认键 @" + holder[0][0] + "," + holder[0][1] + "（本帧读到）");
            tap(holder[0][0], holder[0][1]);
        } else {
            submitKeyguard();
        }
        if (waitKeyguardGone(5)) {
            this.a11yTypeFailCount = 0;
            this.a11yKeyPts.clear();
            this.a11yConfirmPt = null;
            this.lockFirstSeenAt = 0L;
            this.unlockTryCount = 0;
            releaseUnlockWakeLock();
            Logger.log(this, "按本帧识别到的键盘坐标输入密码解锁成功");
            wakeToHome();
            return true;
        }
        Logger.log(this, "按本帧键盘坐标输入后仍锁着，继续下一帧");
        return false;
    }

    private void ensureKeypadVisible() {
        if (hasDigitKeys()) {
            return;
        }
        if (clickKeyguardUnlockNode()) {
            sleepQuietly(250L);
            if (hasDigitKeys()) {
                return;
            }
        }
        swipeOnKeyguard();
        waitForDigitKeys(800L);
    }

    private void enter(int i, long j) {
        int i2 = this.stage;
        if (i != 3) {
            this.pendingChargeAt = 0L;
        }
        this.stage = i;
        this.stageStart = j;
        this.stageEnterAt = j;
        this.closeCount = 0;
        this.nextDelay = 360L;
        this.settledStageHint = -1;
        this.settledStageFrames = 0;
        this.popupCheckedKey = Integer.MIN_VALUE;
        if (i == 6 && i2 == 5) {
            this.navNotSignCount = 0;
        }
        if (i == 6) {
            this.signIdleWait = 0;
        }
        if (i == 3) {
            this.chargeIdleWait = 0;
        }
        if (i == 3 || i == 2) {
            this.scrollChargeCount = 0;
        }
    }

    /**
     * 2.1.305（用户口径）：禁止 App 给手机开「不锁定屏幕」。
     * 这里是最后一道闸：任何要执行的 root 命令里只要出现关闭锁屏的写法，一律拒绝执行并留日志。
     */
    private boolean isForbiddenShell(String cmd) {
        if (cmd == null) {
            return false;
        }
        String t = cmd.toLowerCase(java.util.Locale.US).replace(" ", "");
        return t.contains("locksettingsset-disabledtrue")
                || t.contains("locksettingsset-disabled1")
                || t.contains("lock_settingsset-disabledtrue");
    }

    private String execRoot(String str) {
        if (isForbiddenShell(str)) {
            Logger.log(this, "已拦截：禁止执行会关闭手机锁屏的命令「" + str + "」（用户口径：不允许自动开启不锁定屏幕）");
            return null;
        }
        if (!hasRoot()) {
            return null;
        }
        try {
            java.lang.Process start = new ProcessBuilder(this.suPath, "-c", str).redirectErrorStream(true).start();
            BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(start.getInputStream()));
            StringBuilder sb = new StringBuilder();
            while (true) {
                String readLine = bufferedReader.readLine();
                if (readLine == null) {
                    break;
                }
                sb.append(readLine).append('\n');
            }
            int waitFor = start.waitFor();
            Logger.log(this, "root 执行「" + str + "」退出码 " + waitFor + " 输出 " + sb.toString().trim());
            if (waitFor == 0) {
                return sb.toString();
            }
            return null;
        } catch (Throwable th) {
            Logger.log(this, "root 执行「" + str + "」失败：" + th);
            return null;
        }
    }

    private String execRootQuiet(String str) {
        if (isForbiddenShell(str)) {
            Logger.log(this, "已拦截：禁止执行会关闭手机锁屏的命令「" + str + "」（用户口径：不允许自动开启不锁定屏幕）");
            return null;
        }
        if (!hasRoot()) {
            return null;
        }
        try {
            java.lang.Process start = new ProcessBuilder(this.suPath, "-c", str).redirectErrorStream(true).start();
            BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(start.getInputStream()));
            StringBuilder sb = new StringBuilder();
            while (true) {
                String readLine = bufferedReader.readLine();
                if (readLine == null) {
                    start.waitFor();
                    return sb.toString();
                }
                sb.append(readLine).append('\n');
            }
        } catch (Throwable th) {
            return null;
        }
    }

    private AccessibilityNodeInfo findAdCloseIconNode(List<ScreenOcr.Word> list) {
        AccessibilityNodeInfo accessibilityNodeInfo;
        ArrayList arrayList;
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        if (rootInActiveWindow == null) {
            return null;
        }
        ArrayList arrayList2 = new ArrayList();
        collectNodes(rootInActiveWindow, arrayList2, 0);
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        ScreenOcr.Word findBest = findBest(list, kwAdOverlayCta, 0.3f, 0.92f);
        int i3 = findBest != null ? findBest.box.bottom : -1;
        Rect rect = new Rect();
        AccessibilityNodeInfo accessibilityNodeInfo2 = null;
        int i4 = -1;
        for (Object __o2 : arrayList2) {
            AccessibilityNodeInfo accessibilityNodeInfo3 = (AccessibilityNodeInfo) __o2;
            if (accessibilityNodeInfo3 == null) {
                accessibilityNodeInfo = rootInActiveWindow;
                arrayList = arrayList2;
            } else if (accessibilityNodeInfo3.isClickable()) {
                CharSequence text = accessibilityNodeInfo3.getText();
                CharSequence contentDescription = accessibilityNodeInfo3.getContentDescription();
                if (text != null && text.length() > 0) {
                    accessibilityNodeInfo = rootInActiveWindow;
                    arrayList = arrayList2;
                } else if (contentDescription == null || contentDescription.length() <= 0) {
                    accessibilityNodeInfo3.getBoundsInScreen(rect);
                    if (rect.isEmpty()) {
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                    } else if (rect.width() > i * 0.16f) {
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                    } else if (rect.height() > i2 * 0.09f) {
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                    } else if (rect.width() < i * 0.015f) {
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                    } else if (rect.height() < i2 * 0.008f) {
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                    } else {
                        int centerX = rect.centerX();
                        int centerY = rect.centerY();
                        accessibilityNodeInfo = rootInActiveWindow;
                        arrayList = arrayList2;
                        if (centerX >= i * 0.32f) {
                            if (centerX <= i * 0.7f) {
                                if (centerY >= i2 * 0.35f) {
                                    if (centerY <= i2 * 0.88f) {
                                        if (i3 > 0 && rect.top < i3 - (i2 * 0.01f)) {
                                        }
                                        if (centerY > i4) {
                                            i4 = centerY;
                                            accessibilityNodeInfo2 = accessibilityNodeInfo3;
                                        }
                                        rootInActiveWindow = accessibilityNodeInfo;
                                        arrayList2 = arrayList;
                                    }
                                }
                            }
                        }
                    }
                } else {
                    accessibilityNodeInfo = rootInActiveWindow;
                    arrayList = arrayList2;
                }
            } else {
                accessibilityNodeInfo = rootInActiveWindow;
                arrayList = arrayList2;
            }
            rootInActiveWindow = accessibilityNodeInfo;
            arrayList2 = arrayList;
        }
        return accessibilityNodeInfo2;
    }

    private ScreenOcr.Word findBest(List<ScreenOcr.Word> list, String[] strArr, float f, float f2) {
        if (list == null || strArr == null) {
            return null;
        }
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        ScreenOcr.Word word = null;
        int c = -1;
        for (ScreenOcr.Word word2 : list) {
            if (word2 != null && !word2.text.isEmpty()) {
                int centerY = word2.centerY();
                int centerX = word2.centerX();
                if (i2 <= 0 || (centerY >= i2 * f && centerY <= i2 * f2)) {
                    if (i <= 0 || (centerX >= i * 0.03f && centerX <= i * 0.97f)) {
                        for (String str : strArr) {
                            if (str != null && !str.isEmpty()) {
                                int c2 = -1;
                                if (str.length() == 1) {
                                    if (word2.text.equalsIgnoreCase(str)) {
                                        c2 = 3;
                                    }
                                } else if (word2.text.equals(str)) {
                                    c2 = 3;
                                } else if (word2.text.startsWith(str)) {
                                    c2 = 2;
                                } else if (word2.text.contains(str)) {
                                    c2 = 1;
                                }
                                if (c2 > c) {
                                    c = c2;
                                    word = word2;
                                }
                            }
                        }
                    }
                }
            }
        }
        return word;
    }

    private ScreenOcr.Word findChargeCardLabel(List<ScreenOcr.Word> list) {
        char c;
        if (list == null || list.isEmpty()) {
            return null;
        }
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        int[] realScreen = realScreen();
        Logger.log(this, "充电卡片定位：metrics=" + i + "x" + i2 + "，realScreen=" + realScreen[0] + "x" + realScreen[1] + "，本帧 " + list.size() + " 条");
        ScreenOcr.Word word = null;
        Iterator<ScreenOcr.Word> it = list.iterator();
        while (true) {
            c = 39322;
            if (!it.hasNext()) {
                break;
            }
            ScreenOcr.Word next = it.next();
            if (next != null && next.text != null && !next.text.isEmpty()) {
                String trim = next.text.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9]", "").trim();
                // 2.1.362（用户口径）：能源选择页首学一律认「充电」这两个字，取它的中心点写配置；
                // 「充电就是快」这种副标题不再作为定位目标。
                if (trim.equals("充电") && next.centerY() >= i2 * 0.3f && next.centerY() <= i2 * 0.85f
                        && next.centerX() >= i * 0.45f && next.height() <= i2 * 0.055f) {
                    Logger.log(this, "  首次识别到「充电」文字 @" + next.centerX() + "," + next.centerY()
                            + "，取中心点写入配置（后续只读坐标）");
                    return next;
                }
                if (trim.length() >= 2 && trim.length() <= 4 && trim.startsWith("充电")) {
                    Logger.log(this, "  候选「" + trim + "」@" + next.centerX() + "," + next.centerY() + " h=" + next.height() + " 阈值高=" + ((int) (i2 * 0.055f)) + " 30%=" + ((int) (i2 * 0.3f)) + " 85%=" + ((int) (i2 * 0.85f)) + " 45%宽=" + ((int) (i * 0.45f)));
                    if (!trim.contains("就") && !trim.contains("切换") && !trim.contains("站") && !trim.contains("卡") && !trim.contains("券")) {
                        int centerY = next.centerY();
                        if (centerY >= i2 * 0.3f && centerY <= i2 * 0.85f && next.centerX() >= i * 0.45f && next.height() <= i2 * 0.055f && (word == null || next.height() < word.height())) {
                            word = next;
                        }
                    }
                }
            }
        }
        if (word == null) {
            for (ScreenOcr.Word word2 : list) {
                if (word2 != null && word2.text != null) {
                    if (word2.text.isEmpty()) {
                        continue;
                    } else {
                        String trim2 = word2.text.replace(" ", "").trim();
                        if (trim2.equals("充电") && word2.centerX() > i * 0.45f) {
                            Logger.log(this, "兜底：识别到「充电」文字 @" + word2.centerX() + "," + word2.centerY() + "，取中心点写入配置");
                            return word2;
                        }
                    }
                }
            }
            for (ScreenOcr.Word word3 : list) {
                if (word3 != null && word3.text != null) {
                    if (word3.text.isEmpty()) {
                        continue;
                    } else {
                        String trim3 = word3.text.replace(" ", "").trim();
                        if (trim3.startsWith("加油") && !trim3.contains("充电")) {
                            if (trim3.contains("便宜")) {
                                continue;
                            } else if (word3.centerX() > i * 0.45f) {
                                c = 39322;
                            } else if (word3.centerY() < i2 * 0.3f) {
                                c = 39322;
                            } else {
                                if (word3.centerY() <= i2 * 0.85f) {
                                    int centerX = i - word3.centerX();
                                    Logger.log(this, "按左右卡片镜像点「充电」卡片 @" + centerX + "," + word3.centerY() + "（左卡「" + trim3 + "」@" + word3.centerX() + "," + word3.centerY() + "）");
                                    return new ScreenOcr.Word("充电", new Rect(centerX - 2, word3.centerY() - 2, centerX + 2, word3.centerY() + 2));
                                }
                                c = 39322;
                            }
                        }
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for (ScreenOcr.Word word4 : list) {
                if (word4 != null && word4.text != null && word4.text.contains("充")) {
                    if (sb.length() > 150) {
                        break;
                    }
                    sb.append('[').append(word4.text.replace(" ", "")).append('@').append(word4.centerX()).append(',').append(word4.centerY()).append(" h=").append(word4.height()).append(']');
                }
            }
            Logger.log(this, "充电卡片文字没认出来，候选含「充」的词：" + ((Object) sb));
        }
        return word;
    }

    /**
     * 2.1.164：推广浮层上的「领取」类按钮（收下 / 立即领取 / 一键领取…）。它们不是关闭按钮，
     * 点了会直接跳进活动页。只认整词、且屏上只有一个，避免把「5张待领取」这种页面自带文案当按钮。
     */
    private ScreenOcr.Word findPromoAccept(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        int w = realScreen()[0];
        int h = realScreen()[1];
        ScreenOcr.Word only = null;
        int count = 0;
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null || word.text.isEmpty()) {
                continue;
            }
            String trim = word.text.replace(" ", "").trim();
            if (!trim.equals("收下") && !trim.equals("开心收下") && !trim.equals("立即领取")
                    && !trim.equals("一键领取") && !trim.equals("领取福利") && !trim.equals("去领取")) {
                continue;
            }
            if (word.centerY() < h * 0.2f || word.centerY() > h * 0.92f) {
                continue;
            }
            if (word.centerX() < w * 0.05f || word.centerX() > w * 0.95f) {
                continue;
            }
            only = word;
            count++;
        }
        return count == 1 ? only : null;
    }

    private boolean isLauncherForeground() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return false;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg == null) {
                return false;
            }
            String p = pkg.toString().toLowerCase(Locale.US);
            return p.contains("launcher") || p.endsWith(".home") || p.contains("workspace");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 2.1.289（用户口径：出现弹窗先图像+文字识别，判断关闭相关的文字或图标具体位置再点）：
     * 关闭键识别从「只认正文区」放开到整屏（含右上角 ×、顶部「跳过 / 关闭广告」），并按「像不像关闭键」
     * 打分选最优，而不是取列表里第一个命中的词 —— 同屏既有「取消」又有右上角 × 时，原来会点错位置。
     */
    private ScreenOcr.Word findCloseButton(List<ScreenOcr.Word> list) {
        if (!isScreenDimmed() && isLauncherForeground()) {
            return null;
        }
        if (list == null || list.isEmpty()) {
            return null;
        }
        int w = realScreen()[0];
        int h = realScreen()[1];
        ScreenOcr.Word best = null;
        int bestScore = -1;
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null) {
                continue;
            }
            String t = word.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty() || t.length() > 8) {
                continue;
            }
            if (t.contains("签到") || t.contains("会员") || t.contains("车主") || t.contains("充电")) {
                continue;
            }
            int cx = word.centerX();
            int cy = word.centerY();
            // 整屏搜索：原来限制 y 0.18~0.86h，全屏广告右上角的 × / 跳过常在 0.03~0.12h，被整段漏掉
            if (cy < h * 0.03f || cy > h * 0.94f || cx < w * 0.02f || cx > w * 0.98f) {
                continue;
            }
            if (word.height() > h * 0.10f) {
                continue;
            }
            int base = closeTextScore(t);
            if (base <= 0) {
                continue;
            }
            // 关闭符越靠四角（尤其右上角）越可信：全屏广告的 × 就在右上
            int dcx = Math.min(Math.abs(cx), Math.abs(w - cx));
            int dcy = Math.min(Math.abs(cy), Math.abs(h - cy));
            int corner = 30 - (dcx * 30 / Math.max(1, w / 2)) - (dcy * 30 / Math.max(1, h / 2));
            int score = base + Math.max(0, corner);
            if (score > bestScore) {
                bestScore = score;
                best = word;
            }
        }
        return best;
    }

    /** 关闭类文字的分值：单字符 × / ✕ / ✖ 最高，「关闭 / 跳过」次之，「取消 / 以后再说」最低。 */
    private int closeTextScore(String t) {
        if (t == null || t.isEmpty()) {
            return 0;
        }
        String s = t.replace(" ", "").replace("\u3000", "").trim();
        // 2.1.304：屏上出现「领取/立即/购买/开通/续费/去抢」这类字的绝对不是关闭键，
        // 不管它长得像不像「关闭」，一律不计分 —— 这是以前误点进活动页的主要来源。
        if (s.contains("领取") || s.contains("立即") || s.contains("购买") || s.contains("开通")
                || s.contains("续费") || s.contains("去抢") || s.contains("抽奖") || s.contains("报名")
                || s.contains("查看") || s.contains("详情") || s.contains("同意") || s.contains("允许")) {
            return 0;
        }
        if (s.length() == 1) {
            char c = s.charAt(0);
            // 2.1.304：OCR 常把 × 读成 x/X/乂/ㄨ/✗，这些单字符同样按最高分处理
            if (c == '\u00d7' || c == '\u2715' || c == '\u2716' || c == '\u2717' || c == '\u4e42'
                    || c == '\u3128' || c == 'X' || c == 'x') {
                return 100;
            }
        }
        if (s.equals("关闭") || s.equals("关闭广告") || s.equals("关闭此广告") || s.equals("关闭页面")) {
            return 90;
        }
        if (s.equals("跳过") || s.equals("跳过广告") || s.equals("跳过此页")) {
            return 85;
        }
        if (s.equals("知道了") || s.equals("我知道了")) {
            return 80;
        }
        // 2.1.304：全屏广告常见的几个「软关闭」，比「取消」更可信
        if (s.equals("残忍离开") || s.equals("不感兴趣") || s.equals("关闭此页面")) {
            return 75;
        }
        if (s.equals("取消") || s.equals("忽略") || s.equals("不再提示") || s.equals("暂不需要")) {
            return 60;
        }
        if (s.equals("以后再说") || s.equals("下次再说") || s.equals("暂不") || s.equals("稍后")
                || s.equals("稍后再说") || s.equals("放弃")) {
            return 55;
        }
        String[] kw = this.kwClose;
        if (kw != null) {
            for (String k : kw) {
                if (k != null && !k.isEmpty() && s.equals(k)) {
                    return 50;
                }
            }
        }
        return 0;
    }

    /**
     * 2.1.165：findCloseGlyph 是整屏像素连通域扫描（1216×2688 一帧几百万像素）。tick 里
     * nodeFirstPass 会在同一张截图上一遍遍走 tryClosePopup，每次重扫，直接把主线程卡死成
     * 「Application Not Responding」（2.1.164 现场 ANR 栈就停在这里，整轮只剩心跳）。按帧缓存，同一张截图只扫一次。
     */
    private int[] findCloseGlyphCached(Bitmap bitmap) {
        long now = System.currentTimeMillis();
        if (this.glyphCacheValid && bitmap == this.glyphCacheFrame && now - this.glyphCacheAt < 1500L) {
            return this.glyphCacheResult;
        }
        int[] result = findCloseGlyph(bitmap);
        this.glyphCacheFrame = bitmap;
        this.glyphCacheResult = result;
        this.glyphCacheAt = now;
        this.glyphCacheValid = true;
        return result;
    }

    /**
     * 2.1.166：原实现是反编译产物，内层 `while (true)` 少了退出条件（扩散到 dy=2 之后就原地空转），
     * 一旦遇上大面积白色区域（滴滴新人礼那种整页白卡的 WebView）就在主线程死循环 70 秒以上，
     * 现场 ANR 栈就停在这里、整轮只剩心跳。这里按原来的判定口径（白点、尺寸比例、填充率、
     * 四周变暗、靠屏幕下方居中）重写成有界连通域扫描，任何输入都在常数时间内结束。
     */
    private int[] findCloseGlyph(Bitmap bitmap) {
        return findCloseGlyph(bitmap, false);
    }

    /**
     * 2.1.316（用户口径）：活动浮层上的白色 × 常常压在浅色卡片/浅色页面上，四周并不暗，
     * 原来「四周必须变暗」这条就把整屏广告漏掉了。识别到这类浮层标志文字时走 loose：
     * 四周变暗比例门槛从 50% 降到 10%，并要求 × 落在屏幕下半部分（这类浮层的 × 都在下半屏），
     * 其余尺寸/填充率门槛一个不放宽。
     */
    private int[] findCloseGlyph(Bitmap bitmap, boolean loose) {
        if (bitmap == null) {
            return null;
        }
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w < 200 || h < 400) {
            return null;
        }
        int w3 = w / 3;
        int h3 = h / 3;
        if (w3 < 40 || h3 < 80) {
            return null;
        }
        int[] lum = new int[w3 * h3];
        boolean[] white = new boolean[w3 * h3];
        try {
            Bitmap small = Bitmap.createScaledBitmap(bitmap, w3, h3, false);
            small.getPixels(lum, 0, w3, 0, 0, w3, h3);
            if (small != bitmap) {
                small.recycle();
            }
        } catch (Throwable t) {
            return null;
        }
        for (int i = 0; i < lum.length; i++) {
            int c = lum[i];
            int r = (c >> 16) & 255;
            int g = (c >> 8) & 255;
            int b = c & 255;
            int y = (((r * 299) + (g * 587)) + (b * 114)) / 1000;
            lum[i] = y;
            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            white[i] = y >= 222 && max - min <= 30;
        }
        int x0 = 1;
        int x1 = w3 - 1;
        int y0 = (int) (h3 * 0.03f);
        int y1 = (int) (h3 * 0.96f);
        boolean[] seen = new boolean[w3 * h3];
        int[] queue = new int[w3 * h3];
        int[] best = null;
        int bestScore = Integer.MIN_VALUE;
        final int compCap = 24000;
        for (int sy = y0; sy < y1; sy++) {
            for (int sx = x0; sx < x1; sx++) {
                int idx = sy * w3 + sx;
                if (!white[idx] || seen[idx]) {
                    continue;
                }
                int head = 0;
                int tail = 0;
                queue[tail++] = idx;
                seen[idx] = true;
                int minX = sx;
                int maxX = sx;
                int minY = sy;
                int maxY = sy;
                int count = 0;
                boolean overflow = false;
                while (head < tail) {
                    int cur = queue[head++];
                    int cy = cur / w3;
                    int cx = cur - cy * w3;
                    count++;
                    if (count > compCap) {
                        overflow = true;
                        break;
                    }
                    if (cx < minX) minX = cx;
                    if (cx > maxX) maxX = cx;
                    if (cy < minY) minY = cy;
                    if (cy > maxY) maxY = cy;
                    for (int dy = -1; dy <= 1 && !overflow; dy++) {
                        int ny = cy + dy;
                        if (ny < 0 || ny >= h3) {
                            continue;
                        }
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = cx + dx;
                            if (nx < 0 || nx >= w3) {
                                continue;
                            }
                            int ni = ny * w3 + nx;
                            if (!white[ni] || seen[ni]) {
                                continue;
                            }
                            if (tail >= queue.length) {
                                overflow = true;
                                break;
                            }
                            seen[ni] = true;
                            queue[tail++] = ni;
                        }
                    }
                }
                if (overflow) {
                    continue;
                }
                int bw = maxX - minX + 1;
                int bh = maxY - minY + 1;
                if (bw < w3 * 0.016f || bw > w3 * 0.09f) {
                    continue;
                }
                if (bh < h3 * 0.007f || bh > h3 * 0.042f) {
                    continue;
                }
                float ratio = (float) bw / (float) bh;
                if (ratio < 0.55f || ratio > 1.8f) {
                    continue;
                }
                float fill = (float) count / (float) (bw * bh);
                if (fill < 0.1f || fill > 0.8f) {
                    continue;
                }
                int ringAll = 0;
                int ringDark = 0;
                int ry0 = Math.max(0, minY - 3);
                int ry1 = Math.min(h3 - 1, maxY + 3);
                int rx0 = Math.max(0, minX - 3);
                int rx1 = Math.min(w3 - 1, maxX + 3);
                for (int ry = ry0; ry <= ry1; ry++) {
                    for (int rx = rx0; rx <= rx1; rx++) {
                        if (rx >= minX && rx <= maxX && ry >= minY && ry <= maxY) {
                            continue;
                        }
                        ringAll++;
                        if (lum[ry * w3 + rx] < 115) {
                            ringDark++;
                        }
                    }
                }
                if (ringAll == 0 || ringDark < ringAll * (loose ? 0.10f : 0.5f)) {
                    continue;
                }
                if (loose) {
                    // 2.1.339（用户口径）：loose 档只认「浮层卡片右上角」那一段 —— 屏高 3%~52%。
                    // 原来要求「必须在下半屏」，正好把首页宫格/营销卡列表区当成关闭键，一点就跳页。
                    int gy = (minY + maxY) / 2 * 3;
                    if (gy < h * 0.03f || gy > h * 0.52f) {
                        continue;
                    }
                }
                int cx = (minX + maxX) / 2;
                int cy = (minY + maxY) / 2;
                // 2.1.381：自家悬浮条现在可触摸了，关闭键候选必须按真实矩形排除，别再按「屏高 90% 以下」这种旧假设。
                if (this.runBar != null && insideRunBar(cx * 3, cy * 3)) {
                    continue;
                }
                int score = ((int) (120.0f * fill))
                        + (Math.max(0, 760 - Math.abs(cx - (int) (w3 * 0.92f)) - Math.abs(cy - (int) (h3 * 0.09f))) / 3)
                        + (Math.max(0, 620 - Math.abs(cx - (int) (w3 * 0.08f)) - Math.abs(cy - (int) (h3 * 0.09f))) / 4)
                        + (Math.max(0, 520 - Math.abs(cx - (w3 / 2)) - Math.abs(cy - (int) (h3 * 0.73f))) / 5);
                if (score > bestScore) {
                    bestScore = score;
                    best = new int[]{cx * 3, cy * 3};
                }
            }
        }
        if (best != null) {
            return best;
        }
        // 2.1.320（用户口径）：关闭键候选再扩一类 —— 右上角「纯色小连通块」。
        // 很多浮层（半透明黑圆底白 ×、彩卡右上角白 ×）既不压暗屏、四周也不够暗，上面那套
        // 「白色字形 + 四周变暗」的判据会整屏漏掉。这里只看右上角：白块尺寸 1.8%~6.5% 屏宽、
        // 近方（0.7~1.5）、填充 0.42~0.92，且它四周必须是「非白」底色（这样首页白底标题栏上的
        // 扫一扫、切换加油这类图标会被底色条件挡掉，不会把首页图标当成关闭键）。
        return findCloseBlobTopRight(bitmap, loose);
    }

    private Bitmap blobCacheFrame;
    private int[] blobCacheResult;
    private long blobCacheAt;

    /** 同一帧只算一次（缩位图 + 连通域扫描开销不小，逐帧重复会让链路变慢）。 */
    private int[] findCloseBlobTopRight(Bitmap bitmap, boolean loose) {
        long now = System.currentTimeMillis();
        if (bitmap != null && bitmap == this.blobCacheFrame && now - this.blobCacheAt < 1200L) {
            return this.blobCacheResult;
        }
        int[] r = findCloseBlobTopRightRaw(bitmap, loose);
        this.blobCacheFrame = bitmap;
        this.blobCacheResult = r;
        this.blobCacheAt = now;
        return r;
    }

    /** 2.1.320（用户口径）：右上角纯色小连通块作为关闭键候选，返回屏幕像素中心 {x,y}，没有返回 null。 */
    private int[] findCloseBlobTopRightRaw(Bitmap bitmap, boolean loose) {
        if (bitmap == null) {
            return null;
        }
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w < 200 || h < 400) {
            return null;
        }
        int w3 = w / 3;
        int h3 = h / 3;
        int[] px = new int[w3 * h3];
        try {
            Bitmap small = Bitmap.createScaledBitmap(bitmap, w3, h3, false);
            small.getPixels(px, 0, w3, 0, 0, w3, h3);
            if (small != bitmap) {
                small.recycle();
            }
        } catch (Throwable t) {
            return null;
        }
        boolean[] white = new boolean[w3 * h3];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 255;
            int g = (c >> 8) & 255;
            int b = c & 255;
            int y = (((r * 299) + (g * 587)) + (b * 114)) / 1000;
            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            white[i] = y >= 226 && max - min <= 26;
        }
        int sx0 = (int) (w3 * 0.72f);
        int sy0 = (int) (h3 * 0.01f);
        int sy1 = (int) (h3 * 0.24f);
        boolean[] seen = new boolean[w3 * h3];
        int[] queue = new int[w3 * h3];
        int[] best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int sy = sy0; sy < sy1; sy++) {
            for (int sx = sx0; sx < w3 - 1; sx++) {
                int idx = sy * w3 + sx;
                if (!white[idx] || seen[idx]) {
                    continue;
                }
                int head = 0;
                int tail = 0;
                queue[tail++] = idx;
                seen[idx] = true;
                int minX = sx, maxX = sx, minY = sy, maxY = sy, count = 0;
                boolean overflow = false;
                while (head < tail) {
                    int cur = queue[head++];
                    int cy = cur / w3;
                    int cx = cur - cy * w3;
                    count++;
                    if (count > 3000) {
                        overflow = true;
                        break;
                    }
                    if (cx < minX) minX = cx;
                    if (cx > maxX) maxX = cx;
                    if (cy < minY) minY = cy;
                    if (cy > maxY) maxY = cy;
                    for (int dy = -1; dy <= 1 && !overflow; dy++) {
                        int ny = cy + dy;
                        if (ny < 0 || ny >= h3) {
                            continue;
                        }
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = cx + dx;
                            if (nx < 0 || nx >= w3) {
                                continue;
                            }
                            int ni = ny * w3 + nx;
                            if (!white[ni] || seen[ni]) {
                                continue;
                            }
                            if (tail >= queue.length) {
                                overflow = true;
                                break;
                            }
                            seen[ni] = true;
                            queue[tail++] = ni;
                        }
                    }
                }
                if (overflow || count < 12) {
                    continue;
                }
                int bw = maxX - minX + 1;
                int bh = maxY - minY + 1;
                if (bw < w3 * 0.018f || bw > w3 * 0.065f) {
                    continue;
                }
                if (bh < h3 * 0.007f || bh > h3 * 0.038f) {
                    continue;
                }
                float ratio = (float) bw / (float) bh;
                if (ratio < 0.70f || ratio > 1.50f) {
                    continue;
                }
                float fill = (float) count / (float) (bw * bh);
                if (fill < 0.42f || fill > 0.92f) {
                    continue;
                }
                int cx = (minX + maxX) / 2;
                int cy = (minY + maxY) / 2;
                if (cx < w3 * 0.80f) {
                    continue;
                }
                // 2.1.321：状态栏（电池/5G 这些白图标）也在右上角，必须排除；
                // 浮层关闭键一般在屏幕 7%~30% 高度这一段。
                if (cy < h3 * 0.075f || cy > h3 * 0.30f) {
                    continue;
                }
                // 四周底色必须「非白」——白底标题栏上的图标（扫一扫、切换加油）靠这条被排除。
                int ringAll = 0, ringNotWhite = 0;
                int ry0 = Math.max(0, minY - 4), ry1 = Math.min(h3 - 1, maxY + 4);
                int rx0 = Math.max(0, minX - 4), rx1 = Math.min(w3 - 1, maxX + 4);
                for (int ry = ry0; ry <= ry1; ry++) {
                    for (int rx = rx0; rx <= rx1; rx++) {
                        if (rx >= minX && rx <= maxX && ry >= minY && ry <= maxY) {
                            continue;
                        }
                        ringAll++;
                        if (!white[ry * w3 + rx]) {
                            ringNotWhite++;
                        }
                    }
                }
                if (ringAll == 0 || ringNotWhite < ringAll * 0.55f) {
                    continue;
                }
                int score = ((int) (200.0f * fill))
                        + (Math.max(0, 900 - Math.abs(cx - (w3 - 2)) - Math.abs(cy - (int) (h3 * 0.06f))) / 3);
                if (score > bestScore) {
                    bestScore = score;
                    best = new int[]{cx * 3, cy * 3};
                }
            }
        }
        if (best != null) {
            Logger.log(this, "关闭键候选（右上角纯色小连通块）：@" + best[0] + "," + best[1]);
        }
        return best;
    }

    private AccessibilityNodeInfo findCloseNodeByTree() {
        AccessibilityNodeInfo accessibilityNodeInfo;
        ArrayList arrayList;
        Iterator<AccessibilityNodeInfo> it;
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        if (rootInActiveWindow == null) {
            return null;
        }
        ArrayList arrayList2 = new ArrayList();
        collectNodes(rootInActiveWindow, arrayList2, 0);
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        Rect rect = new Rect();
        AccessibilityNodeInfo accessibilityNodeInfo2 = null;
        int i3 = -1;
        Iterator<AccessibilityNodeInfo> it2 = arrayList2.iterator();
        while (it2.hasNext()) {
            AccessibilityNodeInfo next = it2.next();
            if (next == null) {
                accessibilityNodeInfo = rootInActiveWindow;
                arrayList = arrayList2;
                it = it2;
            } else {
                CharSequence contentDescription = next.getContentDescription();
                CharSequence text = next.getText();
                String viewIdResourceName = next.getViewIdResourceName();
                String trim = contentDescription == null ? "" : contentDescription.toString().trim();
                String trim2 = text == null ? "" : text.toString().trim();
                String lowerCase = viewIdResourceName != null ? viewIdResourceName.toLowerCase(Locale.US) : "";
                accessibilityNodeInfo = rootInActiveWindow;
                arrayList = arrayList2;
                String str = trim + "|" + trim2 + "|" + lowerCase;
                String lowerCase2 = str.toLowerCase(Locale.US);
                boolean z = true;
                boolean z2 = str.contains("×") || str.contains("✕") || str.contains("✖") || str.contains("╳");
                it = it2;
                if (!lowerCase2.contains("关闭") && !lowerCase2.contains("close") && !lowerCase2.contains("dismiss") && !lowerCase2.contains("cancel")) {
                    z = false;
                }
                boolean z3 = z;
                if (z2 || z3) {
                    next.getBoundsInScreen(rect);
                    if (!rect.isEmpty()) {
                        int centerY = rect.centerY();
                        int centerX = rect.centerX();
                        if (centerY >= i2 * 0.2f && centerY <= i2 * 0.92f && centerX >= i * 0.18f && centerX <= i * 0.82f && rect.width() <= i * 0.3f && rect.height() <= i2 * 0.12f && trim2.length() <= 4 && trim.length() <= 8) {
                            int abs = ((z2 ? 4 : lowerCase.contains("close") ? 3 : 2) * 100000) - (Math.abs(centerX - (i / 2)) + Math.abs(centerY - ((int) (i2 * 0.715f))));
                            if (abs > i3) {
                                i3 = abs;
                                accessibilityNodeInfo2 = next;
                            }
                            rootInActiveWindow = accessibilityNodeInfo;
                            arrayList2 = arrayList;
                            it2 = it;
                        }
                    }
                }
            }
            rootInActiveWindow = accessibilityNodeInfo;
            arrayList2 = arrayList;
            it2 = it;
        }
        return accessibilityNodeInfo2;
    }

    private boolean inTapBand(ScreenOcr.Word word, float f, float f2) {
        int i = realScreen()[1];
        int i2 = realScreen()[0];
        int centerY = word.centerY();
        int centerX = word.centerX();
        if (i > 0 && (centerY < i * f || centerY > i * f2)) {
            return false;
        }
        return i2 <= 0 || (centerX >= i2 * 0.03f && centerX <= i2 * 0.97f);
    }

    /**
     * 2.1.408（用户口径・全机型适配）：签到记录只存「签到领券」那张局部卡，绝不存整屏。
     * vivo V2313A 实测：会员中心这一页是 WebView，控件树 168 个节点里只有「会员中心」一个文字节点，
     * 卡片里的「已签到 / 第2天…第5天」小灰字 OCR 也读不出来，旧的三条定位路（格子 / 已签到按钮 / 连续签到+优惠券）全断，
     * 于是每轮都退成整屏图。这里改成用「签到领券」标题行做锚，上下留白全按屏高比例算（不写死像素）。
     * 该机实测：标题 960~1005，卡片真实范围 925~1230，公式得 931~1257，正好包住整张卡。
     * 标题被 OCR 和副标题并成一串（"签到领券 本轮签到完所"）也算命中 —— 只要含「签到领券」即可。
     */
    private ScreenOcr.Word findWordContains(List<ScreenOcr.Word> list, String str) {
        if (list == null || list.isEmpty() || str == null) {
            return null;
        }
        String target = ScreenOcr.norm(str);
        ScreenOcr.Word best = null;
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null || word.text.isEmpty()) {
                continue;
            }
            boolean hit = ScreenOcr.norm(word.text).contains(target);
            if (!hit && !word.parts.isEmpty()) {
                for (ScreenOcr.Word part : word.parts) {
                    if (part != null && part.text != null && ScreenOcr.norm(part.text).contains(target)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit && (best == null || word.box.top < best.box.top)) {
                best = word;
            }
        }
        return best;
    }

    private boolean isSignCellWord(ScreenOcr.Word word) {
        if (word == null || word.text == null) {
            return false;
        }
        String t = ScreenOcr.norm(word.text);
        return t.matches("第[1-5一二三四五]天") || t.equals("已签到") || t.equals("立即签到") || t.startsWith("再连签");
    }

    private int[] signCardBand(List<ScreenOcr.Word> list, int h) {
        if (list == null || list.isEmpty() || h <= 0) {
            return null;
        }
        ScreenOcr.Word title = findWordContains(list, NEW_SIGN_TITLE);
        if (title == null) {
            return null;
        }
        int cellBottom = -1;
        for (ScreenOcr.Word word : list) {
            if (isSignCellWord(word)) {
                cellBottom = Math.max(cellBottom, word.box.bottom);
            }
        }
        int minH = (int) (h * 0.09f);
        int maxH = (int) (h * 0.32f);
        int top = Math.max(0, title.box.top - ((int) (h * 0.012f)));
        int bottom = cellBottom > title.box.bottom
                ? Math.min(h, cellBottom + ((int) (h * 0.02f)))
                : Math.min(h, title.box.bottom + ((int) (h * 0.105f)));
        if (bottom - top < minH) {
            bottom = Math.min(h, top + minH);
        }
        if (bottom - top > maxH) {
            bottom = Math.min(h, top + maxH);
        }
        if (top > ((int) (h * 0.62f)) || bottom - top < minH) {
            return null;
        }
        Logger.log(this, "签到卡按「签到领券」标题行定位：y " + top + "~" + bottom
                + "（屏高 " + h + "，标题框 " + title.box.top + "~" + title.box.bottom + "）");
        return new int[]{top, bottom};
    }

    private ScreenOcr.Word findExactWord(List<ScreenOcr.Word> list, String str, float f, float f2) {
        if (list == null) {
            return null;
        }
        String target = ScreenOcr.norm(str);
        // 第一步：整行等于目标词
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty() && ScreenOcr.norm(word.text).equals(target) && inTapBand(word, f, f2)) {
                return word;
            }
        }
        // 第二步：整行被别的东西并在一起（「已签到 签到」「第3天 第4天」）时，
        // 用行内每个小词自己的框，拿到按钮真正的中心，避免点到两格缝里
        for (ScreenOcr.Word word : list) {
            if (word == null || word.parts.isEmpty()) {
                continue;
            }
            for (ScreenOcr.Word part : word.parts) {
                if (ScreenOcr.norm(part.text).equals(target) && inTapBand(part, f, f2)) {
                    return part;
                }
            }
        }
        return null;
    }

    /**
     * 2.1.357（用户口径）：home_fuel 只可能是首页底部那个「加油／充电」入口，它的相对 Y 一定在 52%~93% 之间。
     * 配置里存成顶部（<12% 高）的就是老版本把能源选择页标题「加油／充电」写进去了（540,141 = 首页「车主」页签），
     * 这种脏坐标一律不认，直接当没有配置、用本帧 OCR 重新学一次正确的，避免每轮都点进「添加爱车」反复重跑。
     */
    private boolean homeFuelCfgValid() {
        if (!CoordBook.has(this, A_HOME_FUEL)) {
            return false;
        }
        int[] rs = realScreen();
        int[] px = CoordBook.getPx(this, A_HOME_FUEL, rs[0], rs[1]);
        if (px == null) {
            return false;
        }
        if (px[1] < rs[1] * 0.12f) {
            Logger.log(this, "配置里的 home_fuel 存在顶部标题带（@" + px[0] + "," + px[1] + "，相对Y " + (px[1] * 100 / rs[1]) + "%），是旧版误写进去的页面标题：作废，按本帧 OCR 重新学");
            return false;
        }
        return true;
    }

    private ScreenOcr.Word findHomeFuel(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty() || !isTravelHomePage(list)) {
            return null;
        }
        int i = realScreen()[1];
        ScreenOcr.Word word = null;
        for (ScreenOcr.Word word2 : list) {
            if (word2 != null && word2.text != null && !word2.text.isEmpty()) {
                String trim = word2.text.replace(" ", "").replace("|", "").trim();
                if (trim.contains("加油") && trim.contains("充电") && trim.length() <= 8 && !trim.matches(".*[0-9¥元度折券减享].*")) {
                    int centerY = word2.centerY();
                    if (centerY >= i * 0.52f && centerY <= i * 0.93f && (word == null || trim.length() < word.text.replace(" ", "").trim().length())) {
                        word = word2;
                    }
                }
            }
        }
        return word;
    }

    /**
     * 2.1.160：锁屏密码键盘不一定在「活动窗口」里（SystemUI 的 keyguard 窗口经常让
     * getRootInActiveWindow() 返回 null，节点与截图一起变成黑屏读不到）。这里把 getWindows()
     * 里的所有根节点都试一遍，找到带数字键的那个。
     */
    private AccessibilityNodeInfo rootForKeys() {
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        if (rootInActiveWindow != null && findKeyByDigit(rootInActiveWindow, '1') != null) {
            return rootInActiveWindow;
        }
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                    if (w == null) {
                        continue;
                    }
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && findKeyByDigit(r, '1') != null) {
                        return r;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return rootInActiveWindow;
    }

    private AccessibilityNodeInfo keyNode(char c) {
        AccessibilityNodeInfo r = rootForKeys();
        AccessibilityNodeInfo n = r == null ? null : findKeyByDigit(r, c);
        if (n != null) {
            return n;
        }
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                    if (w == null) {
                        continue;
                    }
                    AccessibilityNodeInfo rr = w.getRoot();
                    AccessibilityNodeInfo nn = rr == null ? null : findKeyByDigit(rr, c);
                    if (nn != null) {
                        return nn;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private AccessibilityNodeInfo findKeyByDigit(AccessibilityNodeInfo accessibilityNodeInfo, char c) {
        String valueOf = String.valueOf(c);
        ArrayList arrayList = new ArrayList();
        collectNodes(accessibilityNodeInfo, arrayList, 0);
        for (Object __o3 : arrayList) {
            AccessibilityNodeInfo accessibilityNodeInfo2 = (AccessibilityNodeInfo) __o3;
            String normalizeKeyText = normalizeKeyText(accessibilityNodeInfo2.getText());
            String normalizeKeyText2 = normalizeKeyText(accessibilityNodeInfo2.getContentDescription());
            if (valueOf.equals(normalizeKeyText) || valueOf.equals(normalizeKeyText2)) {
                return accessibilityNodeInfo2;
            }
        }
        return null;
    }

    private ScreenOcr.Word findSignButton(List<ScreenOcr.Word> list) {
        if (list == null) {
            return null;
        }
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        ScreenOcr.Word word = null;
        for (ScreenOcr.Word word2 : list) {
            if (word2 != null && word2.text != null) {
                String trim = word2.text.replace(" ", "").replace("\u3000", "").trim();
                if ((trim.equals("签到") || trim.equals("签 到") || trim.equals("立即签到")) && word2.centerY() >= i2 * 0.2f && word2.centerY() <= i2 * 0.84f && word2.centerX() >= i * 0.04f && word2.centerX() <= i * 0.96f && word == null) {
                    word = word2;
                }
            }
        }
        if (word == null) {
            // 「已签到 签到」这种被并成一行的，用行内小词拿到「签到」按钮自己的框
            for (ScreenOcr.Word word3 : list) {
                if (word3 == null || word3.parts.isEmpty()) {
                    continue;
                }
                for (ScreenOcr.Word part : word3.parts) {
                    String trim2 = part.text.replace(" ", "").replace("\u3000", "").trim();
                    if ((trim2.equals("签到") || trim2.equals("立即签到")) && part.centerY() >= i2 * 0.2f && part.centerY() <= i2 * 0.84f && part.centerX() >= i * 0.04f && part.centerX() <= i * 0.96f) {
                        word = part;
                        break;
                    }
                }
                if (word != null) {
                    break;
                }
            }
        }
        return word;
    }

    private int findSignRowY(Bitmap bitmap, int i, int i2) {
        float[] fArr = {0.14f, 0.281f, 0.424f, 0.567f, 0.711f};
        int i3 = (int) (i2 * 0.62f);
        int max = Math.max(4, (int) (i2 * 0.006f));
        int i4 = -1;
        int i5 = 0;
        for (int i6 = (int) (i2 * 0.3f); i6 <= i3; i6 += max) {
            int length = fArr.length;
            int i7 = 0;
            int i8 = 0;
            while (i8 < length) {
                int i9 = i8;
                int i10 = i7;
                i7 = warmFraction(bitmap, (int) (((float) i) * fArr[i8]), i6, i, i2) >= 0.3f ? i10 + 1 : i10;
                i8 = i9 + 1;
            }
            int i11 = i7;
            if (i11 > i5) {
                i5 = i11;
                i4 = i6;
            }
        }
        if (i5 < 2) {
            return -1;
        }
        Logger.log(this, "图像识别：签到格子行 y=" + i4 + "（" + i5 + "/5 格是暖色底）");
        return i4;
    }

    private AccessibilityNodeInfo findUnlockConfirm(AccessibilityNodeInfo accessibilityNodeInfo) {
        ArrayList arrayList = new ArrayList();
        collectNodes(accessibilityNodeInfo, arrayList, 0);
        String[] strArr = {"确定", "确认", "解锁", "OK", "ok", "✓", "✔", "回车"};
        for (Object __o4 : arrayList) {
            AccessibilityNodeInfo accessibilityNodeInfo2 = (AccessibilityNodeInfo) __o4;
            CharSequence text = accessibilityNodeInfo2.getText();
            CharSequence contentDescription = accessibilityNodeInfo2.getContentDescription();
            for (String str : strArr) {
                if ((text != null && text.toString().contains(str)) || (contentDescription != null && contentDescription.toString().contains(str))) {
                    return accessibilityNodeInfo2;
                }
            }
        }
        return null;
    }

    /** 2.1.180：只打印本轮 OCR 耗时构成（不参与任何判断），用来定位慢在哪一段。 */
    private void logOcrStats() {
        try {
            long calls = PaddleOcr.statCalls.getAndSet(0);
            long detMs = PaddleOcr.statDetMs.getAndSet(0);
            long recMs = PaddleOcr.statRecMs.getAndSet(0);
            long boxes = PaddleOcr.statRecBoxes.getAndSet(0);
            long totalMs = PaddleOcr.statTotalMs.getAndSet(0);
            if (calls <= 0) {
                return;
            }
            Logger.log(this, "OCR 计时：本帧数 " + calls + "，引擎总 " + totalMs + "ms（均 " + (totalMs / calls) + "ms）；det " + detMs + "ms；rec " + recMs + "ms / " + boxes + " 框（均 " + (boxes > 0 ? recMs / boxes : 0) + "ms）；det 执行器 " + PaddleOcr.detEp);
        } catch (Throwable ignored) {
        }
    }

    private void finish(int i, String str) {
        releaseUnlockWakeLock();
        if (this.finishedOnce) {
            return;
        }
        this.finishedOnce = true;
        this.busy = false;
        if (this.shotFallback != null && this.handler != null) {
            this.handler.removeCallbacks(this.shotFallback);
            this.shotFallback = null;
        }
        this.fastHop = 0;
        this.fastRetry = 0;
        this.fastChainRunning = false;
        this.fastWaitingShot = false;
        this.fastUsed = false;
        this.paused = false;
        try {
            Logger.log(this, "本机坐标配置：已学 " + CoordBook.count(this) + " 个" + (this.misTapRestarts > 0 ? "；本轮误触硬重启 " + this.misTapRestarts + " 次：" + String.join(" ｜ ", this.misTapSites) : "") + "（按机型/分辨率/密度分桶，卸载重装后首次仍会自动重学）");
        } catch (Throwable th) {
        }
        if (i == 1 || i == 2) {
            Handler handler = this.handler;
            if (handler != null) {
                handler.postDelayed(new Runnable() {
                    @Override // java.lang.Runnable
                    public final void run() {
                        CheckinAccessibilityService.this.hideRunBar();
                    }
                }, 25000L);
            }
        } else {
            hideRunBar();
        }
        restoreKeyguardIfDisabled();
        Handler handler2 = this.handler;
        if (handler2 != null) {
            handler2.removeCallbacks(this.tick);
            this.handler.removeCallbacks(this.timeoutTask);
        }
        releaseWake();
        logOcrStats();
        Logger.log(this, "结束（耗时 " + ((System.currentTimeMillis() - this.taskStart) / 1000.0d) + " 秒）：" + str + (this.ocrError.isEmpty() ? "" : "，OCR 备注：" + this.ocrError));
        Config.setLastResult(this, str);
        // 2.1.218：记录里带上这一轮的总用时（用户要求记录列表每条都显示用时）
        Records.add(this, i == 1 ? 1 : i == 2 ? 2 : i == 9 ? 4 : 3, str, this.sourceLabel, this.lastShotPath,
                System.currentTimeMillis() - this.taskStart, chainModesText());
        broadcastResult(i, str);
        // 2.1.307（用户口径）：每轮结束自动上传一份日志到远程（邮件/HTTP），3 小时节流、失败静默
        LogUploader.autoIfDue(this, "本轮结束：" + str);
        if (i != 3) {
            Config.resetFail(this);
            if (i != 9) {
                Notifier.notify(this, i == 1 ? 2 : 3, i == 1 ? "签到成功" : "今天已签到", str);
            }
            if (i == 1 || i == 2) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> CheckinAccessibilityService.this.grabCoupons(), 700L);
                return;
            }
            return;
        }
        int incFail = Config.incFail(this);
        Notifier.notify(this, 4, "签到未成功", str);
        if (incFail < 3) {
            CheckinScheduler.scheduleRetry(this, incFail * 3);
            Logger.log(this, "已安排第 " + incFail + " 次重试（" + (incFail * 3) + " 分钟）");
        } else {
            Logger.log(this, "连续失败 3 次，今日停止自动重试，请人工检查");
            Notifier.notify(this, 4, "连续失败，已暂停今日自动重试", str);
            Config.resetFail(this);
        }
    }

    private void forceStage(int i, long j) {
        if (i != 3) {
            // 2.1.364：离开「找滴滴充电」这个阶段，就撤掉「点完加油/充电直接点充电」的待办，避免错阶段乱点。
            this.pendingChargeAt = 0L;
        }
        this.stage = i;
        this.stageStart = j;
        this.stageEnterAt = j;
        this.closeCount = 0;
        this.nextDelay = 360L;
        this.settledStageHint = -1;
        this.settledStageFrames = 0;
        this.popupCheckedKey = Integer.MIN_VALUE;
        if (i == 6) {
            this.signIdleWait = 0;
        }
    }

    private String foregroundPkg() {
        CharSequence packageName;
        try {
            AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
            if (rootInActiveWindow != null && (packageName = rootInActiveWindow.getPackageName()) != null) {
                return packageName.toString();
            }
            return "";
        } catch (Throwable th) {
            return "";
        }
    }

    private String fpDump() {
        String execRootQuiet = execRootQuiet("dumpsys fingerprint 2>/dev/null | head -3");
        if (execRootQuiet == null) {
            return "读不到";
        }
        String trim = execRootQuiet.replace('\n', ' ').trim();
        return trim.length() > 160 ? trim.substring(0, 160) : trim;
    }

    public static CheckinAccessibilityService getInstance() {
        return sInstance;
    }

    private void gotoCouponPage(final Handler handler, final int i) {
        if (this.paused) {
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage10(handler, i);
                }
            }, 500L);
        } else if (i <= 10) {
            captureScreenForCoupon(new ShotCallback() {
                @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
                public final void onShot(Bitmap bitmap, String str) {
                    (CheckinAccessibilityService.this).handleGotoCouponPage22(handler, i, bitmap, str);
                }
            });
        } else {
            Logger.log(this, "抓券：跳转步数超限，放弃");
            endTargetAndHome();
        }
    }

    /**
     * 2.1.363（用户口径·弹窗伪特征收紧）：本帧是不是「主线页」——首页 / 能源选择页 / 我的 / 会员中心 / 签到页。
     * guessPage() 只认「我的 + 消息」那种底栏组合，滴滴出行首页在它眼里是 0，所以这里单独拼一条完整判据，
     * 供弹窗判定使用：主线页上的 × 字形、已学小图都不算关闭图标（除非屏幕被压暗）。
     */
    private boolean mainlinePageFrame(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        if (guessPage(list) > 0) {
            return true;
        }
        if (isTravelHomePage(list) || looksLikeDidiHome(list) || looksLikeDidiHomePage(list)) {
            return true;
        }
        if (findExactWord(list, "选择能源类型", 0f, 1f) != null
                || findExactWord(list, "充电就是快", 0f, 1f) != null
                || findExactWord(list, "切换加油", 0f, 1f) != null) {
            return true;
        }
        if (looksLikeMyPage(list) || isMemberCenterPage(list) || onSignCardPage(list)) {
            return true;
        }
        return findExactWord(list, "我的", 0.6f, 1f) != null;
    }

    private int guessPage(List<ScreenOcr.Word> list) {
        int i = realScreen()[1];
        boolean z = false;
        boolean z2 = false;
        boolean z3 = false;
        boolean z4 = false;
        boolean z5 = false;
        boolean z6 = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace("|", "").replace(" ", "").trim();
                if (trim.endsWith("会员中心") && word.centerY() < i * 0.12f) {
                    z = true;
                }
                if (trim.equals("立即续费") || trim.equals("签到记录") || trim.equals("会员规则说明")) {
                    z2 = true;
                }
                if ((trim.contains("常用") || trim.contains("附近") || trim.contains("切换加油") || trim.contains("搜索附近的场站")) && word.centerY() < i * 0.13f) {
                    z3 = true;
                }
                if (trim.equals("我的") && word.centerY() > i * 0.6f) {
                    z4 = true;
                }
                if (trim.equals("消息") && word.centerY() > i * 0.6f) {
                    z6 = true;
                }
                if (trim.equals("充电订单") || trim.equals("充电余额") || trim.equals("收藏")) {
                    z5 = true;
                }
            }
        }
        if (z) {
            return 6;
        }
        if (z2 && !z4) {
            return 6;
        }
        // 2.1.403（用户口径・全机型适配）：本帧没有底栏「我的」二字、但头部/卡片出现「我的」页文字特征
        // （里程 / 更多成就 / 消息 / 优惠券 / 邀请有礼…，凑够 2 个）时，也认作「我的」页。
        // 红魔 NX809J 实测：点完「我的」那一帧只渲染出这几行字，底栏还没画出来 → guessPage=0 → 被判跑偏杀进程重跑。
        if (isRealMinePage(list)) {
            return 4;
        }
        if (z4 && z3) {
            return 4;
        }
        if (z5) {
            return 5;
        }
        if (z4 && z3) {
            return 4;
        }
        return (z4 && z6) ? 2 : 0;
    }

    private void hardenKeepAlive() {
        if (!hasRoot()) {
            Logger.log(this, "无 root：跳过保活加固（只靠前台服务 + 闹钟 + 心跳）");
            return;
        }
        try {
            int myPid = Process.myPid();
            execRoot("cmd deviceidle whitelist +com.doubao.autocheckin");
            execRoot("am set-standby-bucket com.doubao.autocheckin active");
            execRoot("am set-inactive com.doubao.autocheckin false");
            execRoot("appops set com.doubao.autocheckin RUN_IN_BACKGROUND allow");
            execRoot("appops set com.doubao.autocheckin RUN_ANY_IN_BACKGROUND allow");
            execRoot("appops set com.doubao.autocheckin WAKE_LOCK allow");
            execRoot("echo -1000 > /proc/" + myPid + "/oom_score_adj");
            Logger.log(this, "保活加固：电池白名单 + 活跃桶 + 禁止冻结 + oom_score_adj=-1000（pid " + myPid + "）");
        } catch (Throwable th) {
            Logger.log(this, "保活加固失败：" + th);
        }
    }

    private boolean hasDigitKeys() {
        return keyNode('1') != null;
    }

    private boolean hasRoot() {
        if (!Config.silentRoot(this)) {
            if (!this.silentRootLogged) {
                this.silentRootLogged = true;
                Logger.log(this, "未开启「静默 root」：全程不使用 root（不影响无 root 运行）");
            }
            return false;
        }
        if (Config.forceNoRoot(this)) {
            if (!this.forcedNoRootLogged) {
                this.forcedNoRootLogged = true;
                Logger.log(this, "调试开关：强制按「无 root 手机」运行，跳过所有 root 命令");
            }
            return false;
        }
        int i = this.rootProbe;
        if (i >= 0) {
            return i == 1;
        }
        Logger.log(this, "正在请求 root 授权，如果手机上弹出「超级用户」请求请点【允许】并勾选记住");
        for (String str : SU_CANDIDATES) {
            if (probeSu(str)) {
                this.rootProbe = 1;
                this.suPath = str;
                Logger.log(this, "root 探测：可用（" + str + "）");
                return true;
            }
        }
        this.rootProbe = 0;
        Logger.log(this, "root 探测：不可用（已试过 " + SU_CANDIDATES.length + " 个绝对路径，请在 KernelSU/Magisk 里给本 App 授权）");
        return false;
    }

    private boolean hasSignCardWords(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        Iterator<ScreenOcr.Word> it = list.iterator();
        while (it.hasNext()) {
            String replace = it.next().text.replace(" ", "").replace("\u3000", "");
            if (replace.matches(".*第[1-5一二三四五]天.*") || replace.contains("已签到") || replace.contains("立即签到") || replace.contains("签到记录")) {
                return true;
            }
        }
        return false;
    }

    private void healKeyguardIfLeftDisabled() {
        String execRootQuiet;
        if (this.keyguardTemporarilyDisabled || !hasRoot() || (execRootQuiet = execRootQuiet("locksettings get-disabled")) == null || !execRootQuiet.trim().toLowerCase().contains("true")) {
            return;
        }
        execRootQuiet("locksettings set-disabled false --user 0");
        Logger.log(this, "发现上次遗留的「锁屏已关闭」状态，已复原（凭据与指纹未改动）");
    }

    private void hideRunBar() {
        WindowManager windowManager;
        try {
            View view = this.runBar;
            if (view != null && (windowManager = this.runBarWm) != null) {
                windowManager.removeView(view);
            }
        } catch (Throwable th) {
            Logger.log(this, "移除执行中悬浮条失败：" + th);
        }
        this.runBar = null;
        this.runBarText = null;
        this.runBarBtn = null;
    }

    /**
     * 2.1.381（用户口径）：「执行中/暂停」这条悬浮条从 2.1.298 起是"不可触摸窗口"，
     * 于是「暂停」按钮永远收不到点击（用户反馈：执行暂停功能写坏了）。
     * 现在窗口恢复可触摸，就靠这个真实矩形来区分「这是自家悬浮条」和「这是滴滴页面」：
     * 落点/文字中心在矩形内 → 自家 UI，不当链路目标、不当关闭键候选。
     */
    private boolean insideRunBar(int x, int y) {
        View view = this.runBar;
        if (view == null) {
            return false;
        }
        try {
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) {
                return false;
            }
            // 四周各留 8px 余量，避免边框/阴影擦边
            return x >= loc[0] - 8 && x <= loc[0] + w + 8 && y >= loc[1] - 8 && y <= loc[1] + h + 8;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private long humanDelay() {
        return ((long) (Math.random() * 90.0d)) + SETTLE_MIN_MS;
    }

    private boolean isChargeHomePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean z = false;
        boolean z2 = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains("搜索附近的场站") || trim.contains("切换加油")) {
                    return true;
                }
                if ((trim.contains("常用") || trim.contains("附近")) && word.centerY() < realScreen()[1] * 0.15f) {
                    z = true;
                }
                if (trim.contains("/度") || trim.contains("距您") || trim.contains("停车减免")) {
                    z2 = true;
                }
            }
        }
        return z && z2;
    }

    private boolean isForeignForeground(String str) {
        return (str == null || str.isEmpty() || str.equals(this.pkg) || str.equals(getPackageName()) || str.startsWith("android") || str.contains("systemui") || str.contains("permissioncontroller") || str.contains("packageinstaller") || str.contains("settings")) ? false : true;
    }

    private boolean isFuelHomePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains("搜索附近的加油站") || trim.contains("满200必省") || trim.contains("油站免费领")) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isKeyguardLocked() {
        try {
            KeyguardManager keyguardManager = (KeyguardManager) getSystemService("keyguard");
            if (keyguardManager != null) {
                return keyguardManager.isKeyguardLocked();
            }
            return false;
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 2.1.163：部分机型的锁屏密码键盘没有「确认」键，输满位数后由系统自己提交，
     * 解锁状态比 isKeyguardLocked() 的下一次读数晚 0.5~1.5 秒。这里最多等 count*250ms，
     * 一旦解开就返回 true，避免把已经成功的一轮误记成「未解开」而重复输密码。
     */
    private boolean waitKeyguardGone(int count) {
        for (int i = 0; i < count; i++) {
            if (!isKeyguardLocked()) {
                return true;
            }
            sleepQuietly(250L);
        }
        return !isKeyguardLocked();
    }

    private boolean isMemberCenterPage(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        int i = realScreen()[1];
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.equals("立即续费") || trim.equals("签到记录") || trim.startsWith("第1天")) {
                    return true;
                }
                if (trim.endsWith("会员中心") && word.centerY() < i * 0.12f) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isNavigationApp(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        for (String str2 : NAV_PKGS) {
            if (str.equals(str2) || str.startsWith(str2)) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.415：给权限自动化收尾用——判断当前前台是不是本 App。 */
    public boolean isOwnAppForeground() {
        return getPackageName().equals(foregroundPkg());
    }

    private boolean isOwnOverlayWord(ScreenOcr.Word word) {
        if (this.runBar == null || word == null || word.text == null) {
            return false;
        }
        String trim = word.text.replace(" ", "").trim();
        if (trim.contains("执行中") || trim.contains("已暂停") || trim.equals("暂停") || trim.equals("继续")) {
            // 2.1.381：悬浮条早就不在屏幕底部了（顶部居中），按真实窗口矩形判定，别再拿「屏高 82% 以下」猜。
            return insideRunBar(word.centerX(), word.centerY());
        }
        return false;
    }

    private boolean isPaused() {
        return this.paused;
    }

    private boolean isSamePageTap(String str) {
        // 2.1.278（用户口径）：首页「加油/充电」刚拉起时页面还在做入场位移，识别帧的 y 与点击落点
        // 会差上百像素，点下去 App 吞掉不跳。这类「页面没动」必须原地按本帧识别位置补点，
        // 不能干等 2 秒再判坐标校验失败、杀进程重开（用户看到的现象就是「首页都就绪了还被杀重开」）。
        return A_HOME_FUEL.equals(str) || A_ENERGY_CHARGE.equals(str) || A_CHARGE_MINE.equals(str) || A_MINE_MEMBER.equals(str) || A_SIGN_DAY.equals(str) || A_SIGN_CELL.equals(str) || A_COUPON_ENTRY.equals(str);
    }

    private boolean isScheduledSource(String str) {
        if (str == null) {
            return false;
        }
        return str.contains("定时") || str.contains("闹钟");
    }

    private boolean isScreenDimmed() {
        Bitmap bitmap = this.lastFrame;
        if (bitmap == null) {
            return false;
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width < 50 || height < 100) {
            return false;
        }
        int max = Math.max(4, width / 60);
        int max2 = Math.max(6, height / 80);
        int i = 0;
        int i2 = 0;
        for (int i3 = max2; i3 < height - max2; i3 += max2) {
            for (int i4 = max; i4 < width - max; i4 += max) {
                int pixel = bitmap.getPixel(i4, i3);
                i2++;
                if ((((((pixel >> 16) & 255) * 299) + (((pixel >> 8) & 255) * 587)) + ((pixel & 255) * 114)) / 1000 < 95) {
                    i++;
                }
            }
        }
        return i2 != 0 && ((float) i) / ((float) i2) >= 0.45f;
    }

    private boolean isSignCardPageStrong(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains(NEW_SIGN_TITLE) || trim.contains("签到记录") || trim.contains("连续签到") || trim.matches("第[0-9一二三四五六七八九十]+天")) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isSignPageLike(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains(NEW_SIGN_TITLE) || trim.contains("已签到") || trim.contains("签到记录") || trim.matches("第[0-9]+天") || trim.contains("连续签到")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 2.1.322（用户口径）：这一帧是不是「会员中心」页 —— 认到会员页特征就够，不再依赖「签到」两个字。
     *  判据：顶部「会员中心」标题 + 任一会员页特征（立即续费/持有会员/到期/不自动续费/充电会员…），
     *  或者「立即续费 + 到期」这类强特征对。 */
    private boolean isMemberPageByFeature(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int h = realScreen()[1];
        boolean title = false;
        int feat = 0;
        boolean renew = false;
        boolean expire = false;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.equals("会员中心") && w.centerY() <= h * 0.35f) {
                title = true;
            }
            if (t.contains("立即续费") || t.contains("持有会员") || t.contains("不自动续费")
                    || t.equals("到期") || t.contains("到期") || t.contains("充电会员")
                    || t.contains("会员权益") || t.contains("累计已省") || t.contains("开通会员")) {
                feat++;
            }
            if (t.contains("续费")) {
                renew = true;
            }
            if (t.contains("到期") || t.matches(".*20[0-9]{2}[./-][0-9]{1,2}[./-][0-9]{1,2}.*")) {
                expire = true;
            }
        }
        if (title && feat >= 1) {
            return true;
        }
        return renew && expire;
    }

    /** 会员中心页命中的特征词，只用于日志。 */
    private String memberPageHint(List<ScreenOcr.Word> list) {
        StringBuilder sb = new StringBuilder();
        if (list == null) {
            return "";
        }
        int h = realScreen()[1];
        String[] keys = new String[]{"会员中心", "充电会员", "持有会员", "立即续费", "不自动续费", "到期", "累计已省", "会员权益"};
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            for (String k : keys) {
                if (t.contains(k) && sb.indexOf(k) < 0) {
                    if (sb.length() > 0) {
                        sb.append('/');
                    }
                    sb.append(k);
                }
            }
        }
        return sb.toString();
    }

    /** 2.1.320（用户口径）：是不是首页，只看一条 —— 本帧识别到「加油/充电」文字就标记为首页。
     *  原来那套「更多服务」「顶部车主+出行/送货/旅行」旁证已整块删除（那个标记永久不再启动）。 */
    private boolean isTravelHomePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty() || isChargeHomePage(list) || isFuelHomePage(list)) {
            return false;
        }
        return hasFuelText(list);
    }

    /** 本帧有没有「加油/充电」这几个字（只管文字本身，不掺任何页面旁证）。 */
    private boolean hasFuelText(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null || word.text.isEmpty()) {
                continue;
            }
            String trim = word.text.replace(" ", "").replace("|", "").trim();
            if (trim.contains("加油") && trim.contains("充电") && trim.length() <= 8
                    && !trim.matches(".*[0-9¥元度折券减享].*")) {
                return true;
            }
        }
        return false;
    }

    private void killTargetBeforeLaunch() {
        try {
            String str = this.pkg;
            String targetPackage = (str == null || str.isEmpty()) ? Config.targetPackage(this) : this.pkg;
            if (targetPackage != null && !targetPackage.isEmpty()) {
                if (!hasRoot()) {
                    // 2.1.166（用户口径）：开跑前先把滴滴结束掉。无 root 做不到 force-stop，
                    // 就压到后台再用 killBackgroundProcesses 清掉它的后台进程，然后重新拉起首页。
                    try {
                        performGlobalAction(GLOBAL_ACTION_HOME);
                        sleepQuietly(350L);
                        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                        if (am != null) {
                            am.killBackgroundProcesses(targetPackage);
                        }
                        Logger.log(this, "无 root：已把 " + targetPackage + " 压到后台并清掉后台进程，稍后重新拉起");
                        sleepQuietly(400L);
                    } catch (Throwable t) {
                        Logger.log(this, "无 root 结束目标后台进程失败：" + t);
                    }
                    return;
                }
                String execRoot = execRoot("am force-stop " + targetPackage);
                Logger.log(this, "开跑前已结束目标 App 进程：" + targetPackage + (execRoot == null ? "" : "（" + execRoot.trim() + "）"));
                String execRoot2 = execRoot("settings put system accelerometer_rotation 0;settings get system accelerometer_rotation");
                Logger.log(this, "开跑前自动旋转已关闭(root)：" + (execRoot2 == null ? "null" : execRoot2.trim()));
                sleepQuietly(700L);
            }
        } catch (Throwable th) {
            Logger.log(this, "开跑前结束目标进程失败：" + th);
        }
    }

    private void handleAbortByUser27() {
        if (this.busy) {
            Logger.log(this, "收到停止指令，立刻结束本次签到");
            finish(9, "已手动停止");
        }
    }

    private void handleCaptureScreen40(ShotCallback shotCallback) {
        if (this.busy) {
            startShot(shotCallback);
        } else {
            this.ocrBusy = false;
        }
    }

    private void handleCaptureScreenForCoupon41(ShotCallback shotCallback) {
        startShot(shotCallback);
    }

    private void handleDetectCycleDay8(Bitmap bitmap, List list, String str) {
        if (list == null || list.isEmpty()) {
            Logger.log(this, "签到天数识别：OCR 无文本（" + str + "）");
            return;
        }
        saveCardCrop(bitmap, list);
        DayInfo parseCycleDay = parseCycleDay(list, bitmap);
        int i = parseCycleDay.day;
        if (i < 1 && parseCycleDay.streak < 1) {
            Logger.log(this, "签到天数识别：页面没读到第N天/已签到");
        } else {
            SignCycle.save(this, i, "OCR", parseCycleDay.streak);
            Logger.log(this, "签到天数识别：页面显示第 " + i + " 天，连续 " + parseCycleDay.streak + " 天（" + parseCycleDay.src + "）");
        }
    }

    private void handleGotoCouponPage10(Handler handler, int i) {
        gotoCouponPage(handler, i);
    }

    private void handleGotoCouponPage11(Handler handler) {
        readCouponList(handler, 0);
    }

    private void handleGotoCouponPage12(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage13(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage14(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage15(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage16(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage17(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage18(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage19(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage20(Handler handler, int i) {
        gotoCouponPage(handler, i + 1);
    }

    private void handleGotoCouponPage21(final Handler handler, final int i, List list, String str) {
        String str2;
        String str3;
        ScreenOcr.Word word = null;
        ScreenOcr.Word word2 = null;
        ScreenOcr.Word word3 = null;
        int[] realScreen = realScreen();
        int i2 = realScreen[1];
        ScreenOcr.Word findExactWord = findExactWord(list, "未使用", 0.0f, 0.6f);
        if (findExactWord != null) {
            // 2.1.291（用户口径）：链路里没有「点未使用筛选」这一步 —— 优惠券页默认就是未使用页签，
            // 认出「未使用」只作为「已到优惠券列表」的证据，不点它，直接读第一行有效期。
            this.couponTapTry = 0;
            this.couponGrabTaps = 0;
            Logger.log(this, "抓券：已到优惠券列表（认出「未使用」页签，按链路不点筛选），直接读第一行有效期");
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage11(handler);
                }
            }, 700L);
            return;
        }
        if (isMemberPage(list)) {
            // 2.1.273（用户口径）：这是全流程唯一允许的返回动作 —— 会员中心/签到页退回「我的」页再点优惠券。
            Logger.log(this, "抓券：当前在会员中心/签到页，按「会员中心→我的」返回一次找「我的」页");
            backFromMemberCenterToMine();
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage12(handler, i);
                }
            }, 600L);
            return;
        }
        Iterator it = list.iterator();
        while (true) {
            str2 = "";
            str3 = " ";
            if (!it.hasNext()) {
                word = null;
                break;
            }
            word3 = (ScreenOcr.Word) it.next();
            if (word3 != null && word3.text != null) {
                String trim = word3.text.replace(" ", "").trim();
                float centerY = word3.centerY() / i2;
                if (centerY >= 0.18f && centerY <= 0.55f) {
                    if (trim.contains("优惠券") && trim.length() <= 8) {
                        word = word3;
                        break;
                    }
                    if (trim.equals("券") || trim.equals("券包")) {
                        break;
                    }
                }
            }
        }
        if (word != null) {
            Logger.log(this, "抓券：点「优惠券」入口：" + word.text + " @" + word.centerX() + "," + word.centerY());
            markChainMode("优惠券", "文字识别");
            anchorTap(A_COUPON_ENTRY, "优惠券入口", word);
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage13(handler, i);
                }
            }, 800L);
            return;
        }
        ScreenOcr.Word word4 = null;
        Iterator it2 = list.iterator();
        while (true) {
            if (!it2.hasNext()) {
                word2 = word4;
                break;
            }
            word2 = (ScreenOcr.Word) it2.next();
            if (word2 != null) {
                ScreenOcr.Word word5 = word4;
                if (word2.text != null) {
                    String trim2 = word2.text.replace(str3, str2).trim();
                    String str4 = str2;
                    String str5 = str3;
                    float centerY2 = word2.centerY() / i2;
                    if (centerY2 > 0.15f && centerY2 < 0.55f && trim2.matches("[0-9]+张")) {
                        break;
                    }
                    word4 = word5;
                    str2 = str4;
                    str3 = str5;
                } else {
                    word4 = word5;
                }
            }
        }
        int[] px = CoordBook.getPx(this, A_COUPON_ENTRY, realScreen[0], i2);
        // 2.1.148：坐标记忆只在本页确实是「我的」页时才用。
        // 之前不管在哪一页都按坐标点 (425,930)，停在会员中心时这坐标落在"本月会员权益"上，
        // 于是连点 8 次都没跳转 —— 这就是"乱点多次"的来源之一。
        if (px != null && !looksLikeMyPage(list) && findExactWord(list, "优惠券", 0.0f, 1.0f) == null && findExactWord(list, "充电余额", 0.0f, 0.8f) == null && findExactWord(list, "充电订单", 0.0f, 0.8f) == null) {
            StringBuilder sbWait = new StringBuilder();
            for (int k = 0; k < list.size() && k < 8; k++) {
                ScreenOcr.Word w0 = (ScreenOcr.Word) list.get(k);
                if (w0 != null) {
                    sbWait.append("\"").append(w0.text).append("\" ");
                }
            }
            // 2.1.216：这里原来是无上限自等（每 600ms 一帧），实测出现过「前台停在桌面天气页」
            // 时白等 20 秒以上、整轮不打印结束。加个上限：连续 4 帧都不是「我的」页就放弃本轮抓券收工。
            if (i >= 4) {
                Logger.log(this, "抓券：连续 " + i + " 帧都不在「我的」页，本轮放弃抓券直接收工，不再干等：" + ((Object) sbWait));
                return;
            }
            Logger.log(this, "抓券：这一帧不是「我的」页，不盲点坐标，等下一帧（第 " + (i + 1) + "/4）：" + ((Object) sbWait));
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    gotoCouponPage(handler, i + 1);
                }
            }, 600L);
            return;
        }
        if (px != null) {
            // 2.1.395：同一屏反复点同一个「优惠券」坐标最多 3 次（实测点进「充电余额」钱包页后会连点 10 次白烧 10 秒）。
            // 到上限就不点了，按「本轮抓券收工」处理，不改链路、不点别处、不盲滑。
            if (this.couponGrabTaps >= 3) {
                Logger.log(this, "抓券：连着 " + this.couponGrabTaps + " 次点「优惠券」入口都没进券列表，本轮放弃抓券直接收工（不点别处）");
                this.couponGrabTaps = 0;
                endTargetAndHome();
                return;
            }
            this.couponGrabTaps++;
            Logger.log(this, "抓券：按本机已学坐标点「优惠券」入口 @" + px[0] + "," + px[1] + "（第 " + this.couponGrabTaps + "/3 次）");
            markChainMode("优惠券", "坐标");
            tapPoint(px[0], px[1], "优惠券入口(坐标)");
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage14(handler, i);
                }
            }, 850L);
            return;
        }
        boolean z = (findExactWord(list, "充电余额", 0.0f, 0.6f) == null && findExactWord(list, "充电订单", 0.0f, 0.7f) == null && findExactWord(list, "我的奖励", 0.0f, 0.7f) == null) ? false : true;
        if (word2 != null) {
            float[] fArr = {0.011f, 0.019f, 0.004f};
            int min = Math.min(this.couponTapTry, fArr.length - 1);
            this.couponTapTry++;
            int centerY3 = word2.centerY() + ((int) (i2 * fArr[min]));
            Logger.log(this, "抓券：按「" + word2.text + "」定位「优惠券」文字 @" + word2.centerX() + "," + centerY3 + "（第 " + (min + 1) + " 种偏移）");
            tapPoint(word2.centerX(), centerY3, "「我的」页优惠券文字(按N张定位)");
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage15(handler, i);
                }
            }, 850L);
            return;
        }
        if (z) {
            ScreenOcr.Word findBest = findBest(list, new String[]{"优惠券"}, 0.1f, 0.6f);
            if (findBest != null) {
                Logger.log(this, "抓券：「我的」页识别到「" + findBest.text + "」@" + findBest.centerX() + "," + findBest.centerY());
                CoordBook.putPx(this, A_COUPON_ENTRY, findBest.centerX(), findBest.centerY(), realScreen[0], i2, findBest.text);
                tapWord(findBest, "「我的」页优惠券");
            } else {
                Logger.log(this, "抓券：「我的」页这一帧没认出「优惠券」，等下一帧");
            }
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage16(handler, i);
                }
            }, 2200L);
            return;
        }
        if (findExactWord(list, "加油充电", 0.0f, 0.14f) != null) {
            Logger.log(this, "抓券：能源选择页，点「充电」");
            tapEnergyChargeCard("抓券：能源选择页「充电」", findChargeCardLabel(list), list);
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage17(handler, i);
                }
            }, 750L);
            return;
        }
        if (findBest(list, new String[]{"常用", "附近"}, 0.0f, 0.16f) != null) {
            Logger.log(this, "抓券：在充电首页，点底部「我的」");
            if (tapMineTab(list)) {
                handler.postDelayed(new Runnable() {
                    @Override // java.lang.Runnable
                    public final void run() {
                        (CheckinAccessibilityService.this).handleGotoCouponPage18(handler, i);
                    }
                }, 650L);
                return;
            }
        }
        if (tapMineTab(list)) {
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGotoCouponPage19(handler, i);
                }
            }, 600L);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i3 = 0; i3 < list.size() && i3 < 30; i3++) {
            ScreenOcr.Word word6 = (ScreenOcr.Word) list.get(i3);
            if (word6 != null) {
                sb.append("\"").append(word6.text).append("\" ");
            }
        }
        Logger.log(this, "抓券：认不出这屏（" + list.size() + " 条）：" + ((Object) sb) + "；按用户口径不按返回，本轮抓券直接收工（签到结果已判过，券下一轮再抓）");
        return;
    }

    private void handleGotoCouponPage22(final Handler handler, final int i, Bitmap bitmap, String str) {
        if (bitmap == null) {
            Logger.log(this, "抓券：截图失败 " + str);
        } else {
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str2) {
                    (CheckinAccessibilityService.this).handleGotoCouponPage21(handler, i, list, str2);
                }
            });
        }
    }

    private void handleGrabCoupons9(Handler handler) {
        gotoCouponPage(handler, 0);
    }

    private void handleObserve3(List list, String str) {
        this.ocrBusy = false;
        if (str != null) {
            this.ocrError = str;
        }
        ArrayList arrayList = new ArrayList();
        if (list != null) {
            arrayList.addAll(list);
        }
        arrayList.addAll(nodeWords());
        this.lastFrameWords = new java.util.ArrayList<>();
        if (list != null && !list.isEmpty()) {
            for (Object o : list) {
                if (o instanceof ScreenOcr.Word) {
                    this.lastFrameWords.add((ScreenOcr.Word) o);
                }
            }
            this.lastFrameCacheOk = !this.lastFrameWords.isEmpty();
        } else {
            this.lastFrameCacheOk = false;
        }
        onWords(arrayList);
    }

    private void handleObserve4(int i, Bitmap bitmap, String str) {
        if (!this.busy) {
            this.ocrBusy = false;
            return;
        }
        if (bitmap != null) {
            this.lastFrame = bitmap;
            this.tplThumbGray = null;
            this.tplThumbSrc = null;
            this.lastFrameLuma = frameLuma(bitmap);
            // 2.1.196：屏幕像素和上一帧完全一致（典型是「等页面加载」的空转帧），直接复用上次识别结果，
            // 不重复跑 det+rec。这是纯提速，识别的文字、坐标、判定全部沿用上一帧的真实结果。
            long fh = frameHash(bitmap);
            if (this.tapFrameHashOk && fh == this.tapFrameHash && System.currentTimeMillis() - this.tapFrameHashAt < 900) {
                Logger.log(this, "点击后页面像素还没变（还在切换），这一帧不识别，稍后再截");
                this.ocrBusy = false;
                this.settleUntil = 0L;
                Handler handler = this.handler != null ? this.handler : new Handler(Looper.getMainLooper());
                handler.postDelayed(this.tick, 90L);
                return;
            }
            if (this.lastFrameCacheOk && fh == this.lastFrameHash && i == this.lastFrameRoi && !this.lastFrameWords.isEmpty()) {
                Logger.log(this, "本帧与上一帧像素一致，复用上次识别结果（" + this.lastFrameWords.size() + " 条），跳过 det+rec");
                if (this.pendAnchor != null) {
                    this.stablePendFrames++;
                }
                this.ocrBusy = false;
                ArrayList merged = new ArrayList();
                merged.addAll(this.lastFrameWords);
                merged.addAll(nodeWords());
                onWords(merged);
                return;
            }
            // 2.1.243：页面还在切换时的半加载帧不做 OCR —— 这类帧识别出来的都是骨架/占位，白烧 0.5~1 秒。
            // 等像素连续两帧一致（页面停住）再识别；最多等 3 次，避免动图页面卡住。
            if (this.stableWait < 3 && this.lastStableHash != 0L && fh != this.lastStableHash) {
                this.stableWait++;
                this.lastStableHash = fh;
                this.ocrBusy = false;
                this.settleUntil = 0L;
                Handler h2 = this.handler != null ? this.handler : new Handler(Looper.getMainLooper());
                h2.postDelayed(this.tick, 110L);
                return;
            }
            this.stableWait = 0;
            this.lastStableHash = fh;
            this.lastFrameHash = fh;
            this.lastFrameRoi = i;
            this.lastFrameCacheOk = false;
            ScreenOcr.recognize(bitmap, roiFor(i), new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str2) {
                    (CheckinAccessibilityService.this).handleObserve3(list, str2);
                }
            });
        } else {
            this.ocrError = str;
            List<ScreenOcr.Word> nodeWords = nodeWords();
            this.ocrBusy = false;
            onWords(nodeWords);
        }
    }

    private void handleOnServiceConnected0() {
        ScreenOcr.warmup(this);
    }

    private void handleOnServiceConnected1() {
        if (hasRoot()) {
            Logger.log(this, "root 已授权：早晨锁屏时用 root 注入按键解锁");
        } else {
            Logger.log(this, "未使用 root（设置页「静默 root」未开启）：早晨靠无障碍点键盘，锁屏密码解锁可能失败，需要 root 请在 root 管理器授权后再打开该开关");
        }
    }

    private void handleOnWords5(List list) {
        // 2.1.384：每出一帧就打一次时间戳，供看门狗判"主循环卡住"。
        this.lastTickAt = System.currentTimeMillis();
        this.ocrBusySince = 0L;
        if (this.busy) {
            try {
                list.removeIf(new Predicate() {
                    @Override // java.util.function.Predicate
                    public final boolean test(Object obj) {
                        return CheckinAccessibilityService.this.isOwnOverlayWord((ScreenOcr.Word) obj);
                    }
                });
            } catch (Throwable th) {
            }
            if (isOwnAppForeground()) {
                Logger.log(this, "等待滴滴切到前台…（当前仍是我方界面）");
                this.nextDelay = 300L;
                this.handler.postDelayed(this.tick, 420L);
                return;
            }
            try {
                logWords(list);
                this.lastWords = list;
                step(list);
                if (this.busy) {
                    long currentTimeMillis = System.currentTimeMillis();
                    long j = this.settleUntil;
                    this.handler.postDelayed(this.tick, currentTimeMillis < j ? j - currentTimeMillis : jumpDelay(this.nextDelay));
                }
            } catch (Throwable th2) {
                Logger.log(this, "执行异常：" + th2);
                {
                    java.io.StringWriter sw = new java.io.StringWriter();
                    th2.printStackTrace(new java.io.PrintWriter(sw));
                    String[] st = sw.toString().split("\n");
                    for (int si = 0; si < st.length && si < 12; si++) {
                        Logger.log(this, "  堆栈" + si + "：" + st[si].trim());
                    }
                }
                finish(3, "执行异常：" + th2.getClass().getSimpleName());
            }
        }
    }

    private void handleReadCouponList23(Handler handler, int i) {
        readCouponList(handler, i);
    }

    private void handleReadCouponList24(Handler handler, int i) {
        readCouponList(handler, i + 1);
    }

    private void handleReadCouponList25(Bitmap bitmap, final int i, final Handler handler, List list, String str) {
        String parseTopExpire = Coupons.parseTopExpire(list);
        List<Coupons.Item> parse = Coupons.parse(list);
        if (parseTopExpire.isEmpty()) {
            ShotArchive.save(this, bitmap, "coupon-" + System.currentTimeMillis());
        }
        if (parseTopExpire.isEmpty() && i < 1) {
            Logger.log(this, "抓券：这一屏没读到有效期（可能还没加载完），重拍一次");
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleReadCouponList24(handler, i);
                }
            }, 600L);
            return;
        }
        Coupons.save(this, Coupons.homeCount(this), parse, parseTopExpire);
        Logger.log(this, "优惠券已更新：最上面到期 " + (parseTopExpire.isEmpty() ? "未识别" : parseTopExpire) + "，识别到签到券 " + parse.size() + " 张");
        try {
            Intent intent = new Intent(ACTION_RESULT);
            intent.setPackage(getPackageName());
            intent.putExtra("refresh_coupons", true);
            intent.putExtra("status", 1);
            sendBroadcast(intent);
        } catch (Throwable th) {
        }
        endTargetAndHome();
    }

    private void handleReadCouponList26(final int i, final Handler handler, final Bitmap bitmap, String str) {
        if (bitmap == null) {
            Logger.log(this, "抓券：券列表截图失败 " + str);
        } else {
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str2) {
                    (CheckinAccessibilityService.this).handleReadCouponList25(bitmap, i, handler, list, str2);
                }
            });
        }
    }

    private void handleRequestEnergyPageOcr6(List list, String str) {
        this.energyOcrBusy = false;
        ScreenOcr.Word findChargeCardLabel = findChargeCardLabel(list);
        if (findChargeCardLabel == null) {
            Logger.log(this, "能源选择页复识别仍没认出「充电」卡片，本帧 " + list.size() + " 条");
            return;
        }
        CoordBook.putPx(this, A_ENERGY_CHARGE, findChargeCardLabel.centerX(), findChargeCardLabel.centerY(), realScreen()[0], realScreen()[1], findChargeCardLabel.text);
        this.energyOcrTries = 0;
        Logger.log(this, "能源选择页复识别到「" + findChargeCardLabel.text + "」@" + findChargeCardLabel.centerX() + "," + findChargeCardLabel.centerY() + "，已记住，下一个 tick 直接点");
    }

    private void handleRequestEnergyPageOcr7(Bitmap bitmap, String str) {
        if (bitmap != null) {
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str2) {
                    (CheckinAccessibilityService.this).handleRequestEnergyPageOcr6(list, str2);
                }
            });
        } else {
            this.energyOcrBusy = false;
            Logger.log(this, "能源选择页复识别拿不到截图：" + str);
        }
    }

    private void handleRequestKeypadOcr38(List list, String str) {
        this.a11yKeyOcrBusy = false;
        learnKeypadPoints(list);
    }

    private void handleRequestKeypadOcr39(Bitmap bitmap, String str) {
        if (bitmap != null) {
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str2) {
                    (CheckinAccessibilityService.this).handleRequestKeypadOcr38(list, str2);
                }
            });
        } else {
            this.a11yKeyOcrBusy = false;
            Logger.log(this, "锁屏键盘识别拿不到截图：" + str);
        }
    }

    private void handleShootAfterAlign28(int i, String str, int i2) {
        shootAfterAlign(i, str, i2);
    }

    private void handleShootAfterAlign29(int i, String str, int i2) {
        shootAfterAlign(i, str, i2 + 1);
    }

    private void handleShootAfterAlign30(int i, String str, int i2) {
        shootAfterAlign(i, str, i2);
    }

    private void handleShootAfterAlign31(int i, String str) {
        shootAfterAlign(i, str, 0);
    }

    private void handleShootAfterAlign32(int i, String str, int i2) {
        shootAfterAlign(i, str, i2);
    }

    private void handleShootAfterAlign33(int i, String str, int i2) {
        shootAfterAlign(i, str, i2 + 1);
    }

    private void handleShootAfterAlign34(int i, String str, int i2) {
        shootAfterAlign(i, str, i2 + 1);
    }

    private void handleShootAfterAlign35(final int code, final String msg, final int attempt, int w, int h, Bitmap bitmap, List words, String err) {
        if (looksLikeSignRecordPage(words) && !this.recordBackTried) {
            this.recordBackTried = true;
            Logger.log(this, "截图时停在「签到记录」页（没有签到卡）；按用户口径不按返回，直接拿这张整屏当凭证，走签到成功判定");
        }
        if (!this.popupCloseTried && attempt == 0 && closeSignPopup(words)) {
            this.popupCloseTried = true;
            Logger.log(this, "签到成功后弹窗遮住了截图，先点「我知道了」关掉再重拍");
            this.handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleShootAfterAlign31(code, msg);
                }
            }, 700L);
            return;
        }
        // 2.1.341（用户口径：进入会员中心就要把「签到领券」局部图放进记录页）：
        // 截图这一帧单独跑的 OCR 有时返回空（模型刚初始化/超时），空表什么特征都定位不到，只能退成整屏。
        // 这里用主流程本帧已识别到的文字兜底，保证局部卡片区域算得出来。
        java.util.List<ScreenOcr.Word> rectWords = words;
        if (rectWords == null || rectWords.isEmpty()) {
            // 2.1.343：优先用「判收工那一帧」的文字（一定含签到卡），比截图时的本帧文字可靠。
            if (this.signShotWords != null && !this.signShotWords.isEmpty()) {
                rectWords = this.signShotWords;
                Logger.log(this, "截图这帧 OCR 是空的，改用判收工那一帧识别到的 " + rectWords.size() + " 条文字定位签到卡区域");
            } else {
                rectWords = this.lastWords;
            }
            if (rectWords != null && !rectWords.isEmpty()) {
                Logger.log(this, "截图这帧 OCR 是空的，改用主流程本帧识别到的 " + rectWords.size() + " 条文字定位签到卡区域");
            }
        }
        int[] rect = computeCardRect(rectWords, w, h);
        boolean memberPage = rect != null || isSignPageLike(rectWords) || onSignCardPage(rectWords) || anyOf(rectWords, new String[]{"本月会员权益", NEW_SIGN_TITLE, "立即续费"});
        if (rect == null && memberPage) {
            float[] ct = CoordBook.get(this, A_CARD_TOP);
            float[] cb = CoordBook.get(this, A_CARD_BOTTOM);
            if (ct != null && cb != null && cb[0] > ct[0]) {
                int top = Math.max(0, Math.round(ct[0] * h));
                int bot = Math.min(h, Math.round(cb[0] * h));
                if (bot - top >= ((int) (h * 0.09f)) && top <= ((int) (h * 0.62f))) {
                    rect = new int[]{top, bot};
                    Logger.log(this, "卡片区域按本机已学卡边：" + top + "~" + bot);
                }
            }
            if (rect == null) {
                rect = computeCardRectByImage(w, h);
                if (rect != null) {
                    Logger.log(this, "卡片区域改由图像识别定位（行自适应）：" + rect[0] + "~" + rect[1]);
                }
            }
            if (rect == null) {
                // 最后一层兜底（2.1.408）：统一走 signCardBand，标题行被 OCR 并成一串也算命中。
                int[] band = signCardBand(rectWords, h);
                if (band != null) {
                    rect = band;
                    Logger.log(this, "卡片区域按「签到领券」标题行兜底：" + band[0] + "~" + band[1]);
                }
            }
        }
        Bitmap archived = bitmap;
        if (rect != null) {
            try {
                archived = Bitmap.createBitmap(bitmap, 0, rect[0], w, rect[1] - rect[0]);
                Logger.log(this, "截图只保留签到卡区域：" + rect[0] + "~" + rect[1] + "（高 " + (rect[1] - rect[0]) + "px）");
            } catch (Throwable th) {
                archived = bitmap;
                Logger.log(this, "签到卡裁剪失败，改存整屏：" + th);
            }
        } else {
            Logger.log(this, "截图未定位到签到卡，暂存整屏");
        }
        this.lastShotPath = saveShot(archived, code != 1 ? "ok" : "skip");
        Bitmap archivedCopy = archived.copy(Bitmap.Config.ARGB_8888, false);
        if (archived != bitmap) {
            archived.recycle();
        }
        DayInfo info = parseCycleDay(rectWords == null || rectWords.isEmpty() ? words : rectWords, bitmap);
        if (info.day >= 1) {
            SignCycle.save(this, info.day, "OCR", info.streak);
            Logger.log(this, "签到天数识别：页面显示第 " + info.day + " 天，连续 " + info.streak + " 天（" + info.src + "）");
        } else {
            Logger.log(this, "签到天数识别：页面没读到第N天/已签到");
        }
        if (archivedCopy != null && !archivedCopy.isRecycled()) {
            int d = this.signCycleDay;
            if (d < 1) {
                d = SignCycle.day(this);
            }
            SignGuard.judgeShotAsync(this, archivedCopy, d, this.lastShotPath, code == 1);
        }
        finish(code, msg);
    }

    private void handleShootAfterAlign36(final int i, final int i2, final String str, final Bitmap bitmap, String str2) {
        if (bitmap != null) {
            int[] realScreen = realScreen();
            final int i3 = realScreen[0];
            final int i4 = realScreen[1];
            ScreenOcr.recognize(bitmap, new ScreenOcr.Callback() {
                @Override // com.doubao.autocheckin.ScreenOcr.Callback
                public final void onDone(List list, String str3) {
                    (CheckinAccessibilityService.this).handleShootAfterAlign35(i2, str, i, i3, i4, bitmap, list, str3);
                }
            });
            return;
        }
        if (i < 6) {
            Logger.log(this, "成功截图失败：" + str2 + "，0.7 秒后重拍（第 " + (i + 1) + " 次）");
            this.handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleShootAfterAlign29(i2, str, i);
                }
            }, 700L);
        } else {
            Logger.log(this, "成功截图连续失败，放弃截图先结束：" + str2);
            finish(i2, str);
        }
    }

    private void handleShootAfterAlign37(int i, String str) {
        if (this.busy) {
            finish(i, str);
        }
    }

    private void handleShowRunBar2(View view) {
        togglePause();
    }

    private void launchTarget() {
        try {
            if (!hasRoot()) {
                launchTargetNoRoot();
                return;
            }
            String execRoot = execRoot("monkey -p " + this.pkg + " -c android.intent.category.LAUNCHER 1");
            if (execRoot != null && execRoot.contains("Events injected")) {
                Logger.log(this, "root monkey 拉起目标 App 成功");
                return;
            }
            Logger.log(this, "root monkey 拉起失败，回退 startActivity：" + (execRoot == null ? "null" : execRoot.trim()));
            Intent launchIntentForPackage2 = getPackageManager().getLaunchIntentForPackage(this.pkg);
            if (launchIntentForPackage2 == null) {
                Logger.log(this, "未找到目标 App：" + this.pkg);
            } else {
                launchIntentForPackage2.addFlags(270565376);
                startActivity(launchIntentForPackage2);
            }
        } catch (Exception e) {
            Logger.log(this, "启动 App 失败：" + e);
        }
    }

    /**
     * 2.1.384（实测修正）：这台 vivo 上用 Launcher intent 连拉 5 次都停在 com.bbk.launcher2 前台，
     * 而显式组件（com.sdu.didi.psnger/com.didi.sdk.app.MainActivity）一次就起来。
     * 所以改成：显式组件优先 → 连续 3 次还不行，先把我方 MainActivity 顶到前台再拉（前台 Activity
     * 拉起别的 App 不受"后台启动 Activity"限制）→ 计数清零重来。
     * 清任务栈的 FLAG_ACTIVITY_CLEAR_TASK 保留（2.1.335 修过的深层页恢复问题不能回退）。
     */
    private void launchTargetNoRoot() {
        Intent li = getPackageManager().getLaunchIntentForPackage(this.pkg);
        if (li == null) {
            Logger.log(this, "未找到目标 App：" + this.pkg);
            return;
        }
        this.relaunchTries++;
        ComponentName cn = li.getComponent();
        boolean started = false;
        if (cn != null) {
            try {
                Intent it = new Intent(Intent.ACTION_MAIN);
                it.addCategory(Intent.CATEGORY_LAUNCHER);
                it.setComponent(cn);
                it.addFlags(270565376);
                startActivity(it);
                started = true;
            } catch (Throwable t) {
                Logger.log(this, "显式组件拉起失败：" + t);
            }
        }
        if (!started) {
            try {
                li.addFlags(270565376);
                startActivity(li);
                started = true;
            } catch (Throwable t2) {
                Logger.log(this, "Launcher intent 拉起失败：" + t2);
            }
        }
        Logger.log(this, "无 root：第 " + this.relaunchTries + " 次拉起 " + this.pkg + "（"
                + (cn == null ? "包名 intent" : "显式组件 " + cn.flattenToShortString()) + "，清任务栈，避免恢复上次深层页）");
        if (this.relaunchTries >= 3) {
            Logger.log(this, "拉起滴滴已连续 " + this.relaunchTries + " 次，先把我方界面顶到前台再拉一次");
            try {
                Intent mine = new Intent(this, MainActivity.class);
                mine.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(mine);
            } catch (Throwable ignored) {
            }
            Handler h = this.handler;
            if (h != null) {
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent l2 = getPackageManager().getLaunchIntentForPackage(CheckinAccessibilityService.this.pkg);
                            if (l2 != null) {
                                ComponentName c2 = l2.getComponent();
                                if (c2 != null) {
                                    Intent i2 = new Intent(Intent.ACTION_MAIN);
                                    i2.addCategory(Intent.CATEGORY_LAUNCHER);
                                    i2.setComponent(c2);
                                    i2.addFlags(270565376);
                                    startActivity(i2);
                                } else {
                                    l2.addFlags(270565376);
                                    startActivity(l2);
                                }
                                Logger.log(CheckinAccessibilityService.this, "无 root：我方界面置顶后再拉起了一次 " + CheckinAccessibilityService.this.pkg);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }, 700L);
            }
            this.relaunchTries = 0;
        }
    }

    private void learnKeypadPoints(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            Logger.log(this, "锁屏键盘识别：这一帧没有文字");
            return;
        }
        int i = realScreen()[1];
        HashMap hashMap = new HashMap();
        int[] iArr = null;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null) {
                char digit = digitOfKeyText(word.text);
                if (digit != 0) {
                    if (word.centerY() > i * 0.42f && word.height() < i * 0.1f && !hashMap.containsKey(Character.valueOf(digit))) {
                        hashMap.put(Character.valueOf(digit), new int[]{word.centerX(), word.centerY()});
                    }
                } else if (iArr == null && word.centerY() > i * 0.5f && (normalizeKeyText(word.text).contains("确定") || normalizeKeyText(word.text).contains("确认") || normalizeKeyText(word.text).contains("解锁") || normalizeKeyText(word.text).equals("完成") || normalizeKeyText(word.text).equalsIgnoreCase("ok"))) {
                    iArr = new int[]{word.centerX(), word.centerY()};
                }
            }
        }
        if (hashMap.size() >= 4) {
            // 2.1.168：原来是「整帧至少 6 个数字键才采信、并且覆盖旧值」，锁屏动画里常常只露 4~5 个，
            // 于是一帧都学不到、反复空跑。改成合并：见过的键留着，新帧读到的更新。
            this.a11yKeyPts.putAll(hashMap);
            if (iArr != null) {
                this.a11yConfirmPt = iArr;
            }
            Logger.log(this, "锁屏键盘已学 " + this.a11yKeyPts.size() + " 个数字键坐标（本帧 " + hashMap.size() + " 个）" + (this.a11yConfirmPt == null ? "（没找到确认键）" : "，确认键 @" + this.a11yConfirmPt[0] + "," + this.a11yConfirmPt[1]));
            return;
        }
        StringBuilder sb = new StringBuilder();
        Iterator<ScreenOcr.Word> it = list.iterator();
        while (true) {
            if (!it.hasNext()) {
                break;
            }
            ScreenOcr.Word next = it.next();
            if (next != null && next.text != null) {
                if (sb.length() > 160) {
                    sb.append("…");
                    break;
                }
                sb.append('[').append(next.text.replace("\n", " ")).append('@').append(next.centerY()).append(']');
            }
        }
        Logger.log(this, "锁屏键盘识别：这一帧 " + list.size() + " 个词，只学到 " + hashMap.size() + " 个数字键，先不采信；词=" + ((Object) sb));
    }

    private void learnSignRowCoords(List<ScreenOcr.Word> list, int[] iArr) {
        int i = 0;
        int i2;
        char c;
        int i3;
        if (list == null || iArr == null) {
            return;
        }
        char c2 = 0;
        if (iArr[0] <= 0 || iArr[1] <= 0) {
            return;
        }
        TreeMap treeMap = new TreeMap();
        int i4 = -1;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null) {
                String trim = word.text.replace("|", "").replace(" ", "").replace("\u3000", "").trim();
                if (trim.matches("第[1-5]天")) {
                    int parseInt = Integer.parseInt(trim.substring(1, 2));
                    if (!treeMap.containsKey(Integer.valueOf(parseInt))) {
                        treeMap.put(Integer.valueOf(parseInt), Integer.valueOf(word.centerX()));
                    }
                    i4 = Math.max(i4, word.centerY());
                }
            }
        }
        if (treeMap.size() < 2 || i4 <= 0) {
            return;
        }
        ArrayList arrayList = new ArrayList();
        ArrayList arrayList2 = new ArrayList(treeMap.keySet());
        for (int i5 = 0; i5 < arrayList2.size(); i5++) {
            for (int i6 = i5 + 1; i6 < arrayList2.size(); i6++) {
                int intValue = ((Integer) arrayList2.get(i5)).intValue();
                int intValue2 = ((Integer) arrayList2.get(i6)).intValue();
                arrayList.add(Float.valueOf((((Integer) treeMap.get(Integer.valueOf(intValue2))).intValue() - ((Integer) treeMap.get(Integer.valueOf(intValue))).intValue()) / (intValue2 - intValue)));
            }
        }
        Collections.sort(arrayList);
        float floatValue = ((Float) arrayList.get(arrayList.size() / 2)).floatValue();
        if (floatValue < iArr[0] * 0.08f || floatValue > iArr[0] * 0.25f) {
            Logger.log(this, "格子行步长异常（" + Math.round(floatValue) + "px），不学这一排");
            return;
        }
        Iterator it = arrayList.iterator();
        while (it.hasNext()) {
            float floatValue2 = ((Float) it.next()).floatValue();
            if (Math.abs(floatValue2 - floatValue) > floatValue * 0.08f) {
                Logger.log(this, "这一排格子间距不一致（" + Math.round(floatValue2) + " vs " + Math.round(floatValue) + "px），不学这一排");
                return;
            }
        }
        int intValue3 = ((Integer) treeMap.get(Integer.valueOf(((Integer) arrayList2.get(0)).intValue()))).intValue();
        int r15 = ((Integer) arrayList2.get(0)).intValue();
        int i7 = 0;
        int i8 = 1;
        while (i8 <= 5) {
            int round = Math.round(intValue3 + ((i8 - r15) * floatValue));
            if (round < iArr[c2] * 0.03f) {
                i = i7;
                i2 = intValue3;
                c = c2;
                i3 = i8;
            } else if (round > iArr[c2] * 0.97f) {
                i = i7;
                i2 = intValue3;
                c = c2;
                i3 = i8;
            } else if (CoordBook.has(this, A_SIGN_DAY + i8)) {
                i = i7;
                i2 = intValue3;
                c = c2;
                i3 = i8;
            } else {
                i3 = i8;
                i2 = intValue3;
                CoordBook.putPx(this, A_SIGN_DAY + i8, round, i4, iArr[c2], iArr[1], "第" + i8 + "天");
                c = 0;
                CoordBook.putPx(this, A_SIGN_CELL + i3, round, i4 - ((int) (iArr[1] * 0.045f)), iArr[0], iArr[1], "圆圈" + i3);
                i7++;
                i8 = i3 + 1;
                intValue3 = i2;
                c2 = c;
            }
            i7 = i;
            i8 = i3 + 1;
            intValue3 = i2;
            c2 = c;
        }
        int i9 = i7;
        if (i9 > 0) {
            Logger.log(this, "按这一排格子推算出 " + i9 + " 天的签到位置（步长 " + Math.round(floatValue) + "px，行 y=" + i4 + "）");
        }
    }

    /**
     * 2.1.157：滴滴登录页识别。换机/掉登录后，点「充电」「我的」都会弹出这层登录浮层
     * （嗨，欢迎回来 / +86 手机号 / 下一步），原来会被当成「没进到目标页」→ 返回 → 重点，一直循环，
     * 表现就是用户看到的「乱点、反复进入」。这里直接判死：没登录就别跑，立刻结束并说明原因。
     */
    private boolean isDidiLoginPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean hi = findExactWord(list, "嗨，欢迎回来", 0.0f, 1.0f) != null
                || findExactWord(list, "嗨,欢迎回来", 0.0f, 1.0f) != null
                || findExactWord(list, "欢迎回来", 0.0f, 0.6f) != null;
        boolean loginTip = findExactWord(list, "登录后更精彩，美好出行即将开始", 0.0f, 1.0f) != null
                || findExactWord(list, "登录后更精彩", 0.0f, 0.8f) != null;
        boolean plus86 = findExactWord(list, "+86", 0.0f, 0.5f) != null;
        boolean next = findExactWord(list, "下一步", 0.2f, 0.8f) != null;
        boolean rule = false;
        for (ScreenOcr.Word w : list) {
            if (w != null && w.text != null && w.text.contains("阅读并同意")) {
                rule = true;
                break;
            }
        }
        if (hi && (loginTip || next)) {
            return true;
        }
        if (loginTip && (plus86 || next || rule)) {
            return true;
        }
        return plus86 && next && rule;
    }

    private void logWords(List<ScreenOcr.Word> list) {
        if (isDidiLoginPage(list)) {
            Logger.log(this, "命中滴滴登录页（嗨，欢迎回来 / +86 / 下一步）：滴滴已掉登录，停止本轮，避免反复点进登录页");
            finish(9, "滴滴未登录：请先在滴滴里完成登录，再点手动执行签到");
            return;
        }
        if (list == null || list.isEmpty()) {
            Logger.log(this, "阶段 " + stageName() + " 未识别到任何文字");
            return;
        }
        StringBuilder append = new StringBuilder("阶段 ").append(stageName()).append(" 识别 ").append(list.size()).append(" 条：");
        int i = 0;
        for (ScreenOcr.Word word : list) {
            int i2 = i + 1;
            if (i < 14 && word != null && !word.text.isEmpty()) {
                append.append("\"").append(word.text).append("\"(").append(word.centerX()).append(",").append(word.centerY()).append(") ");
            }
            i = i2;
        }
        Logger.log(this, append.toString());
    }

    private boolean looksLikeActivityPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        // 2.1.203：滴滴首页 / 更多服务页 / 充电首页本身就带「我的奖励」「邀请好友」这类字样，
        // 之前会被误判成活动页 → 白按一次返回，把滴滴顶到桌面再重拉（实测白丢 2~3 秒，还可能跑偏）。
        // 这些主流程页先用页面特征挡掉。
        int homeMarks = 0;
        String[] homeKeys = new String[]{"出行", "送货", "加油充电", "输入目的地", "青桔骑行", "特价拼车", "搜索附近的场站", "切换加油", "站点巴士", "城际拼车"};
        for (ScreenOcr.Word word0 : list) {
            if (word0 == null || word0.text == null) {
                continue;
            }
            String t0 = word0.text.replace(" ", "").trim();
            for (String k0 : homeKeys) {
                if (t0.equals(k0)) {
                    homeMarks++;
                    break;
                }
            }
        }
        if (homeMarks >= 2) {
            return false;
        }
        boolean z = false;
        boolean z2 = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.equals("常用") || trim.equals("附近") || trim.contains(NEW_SIGN_TITLE) || trim.matches("第[0-9一二三四五六七八九十]+天") || trim.equals("滴滴充电") || trim.equals("小桔充电")) {
                    return false;
                }
                if (trim.equals("充电余额") || trim.equals("充电订单") || trim.equals("收藏") || trim.equals("优惠券") || trim.equals("会员中心")) {
                    z = true;
                }
                if (!z2) {
                    String[] strArr = kwActivity;
                    int length = strArr.length;
                    int i = 0;
                    while (true) {
                        if (i >= length) {
                            break;
                        }
                        if (trim.contains(strArr[i])) {
                            z2 = true;
                            break;
                        }
                        i++;
                    }
                }
            }
        }
        if (z) {
            return false;
        }
        return z2;
    }

    private boolean looksLikeChargeStationList(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean z = false;
        boolean z2 = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains("/度") || trim.contains("元/度")) {
                    z = true;
                }
                if (trim.matches(".*[0-9]+(\\.[0-9]+)?k?m.*") && trim.length() <= 8) {
                    z2 = true;
                }
                if (z && z2) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 2.1.200：主流程的「我的」页特征（档案/绑定车辆/充电余额/充电订单/我的奖励）。
     *  2.1.402（用户口径・全机型适配）：判定一律以本帧文字为准，不再依赖某一种版式的固定几行字。
     *  红魔 NX809J 的「我的」页头部就是「里程 / 更多成就 / 消息」这三块（没有档案也没有充电余额），
     *  旧词表认不出来 —— 结果被误触兜底当成「活动/门票页」，白杀一次滴滴进程重跑。 */
    private boolean isRealMinePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int weak = 0;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            // 强特征：只有「我的」页才有的入口
            if (t.equals("档案") || t.equals("充电余额") || t.equals("电余额") || t.equals("充电订单")
                    || t.equals("我的奖励") || t.equals("添加爱车") || t.startsWith("绑定车辆")) {
                return true;
            }
            // 弱特征：各机型「我的」页头部/卡片上的字，凑够 2 个才认
            if (t.equals("里程") || t.contains("更多成就") || t.equals("消息") || t.equals("优惠券")
                    || t.equals("邀请有礼") || t.equals("福利兑换") || t.equals("客服中心")
                    || t.contains("信息待完善") || t.equals("切换加油")) {
                weak++;
            }
        }
        return weak >= 2;
    }

    /** 2.1.200：滴滴另一种「我的」版式（充电小程序：邀请有礼/福利兑换/客服中心/充电开票/金融专区…）。
     *  这一版式上也可能出现「会员中心」字样，但点进去不是签到用的会员中心，必须整轮退出重走。 */
    private boolean isVariantMinePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int n = 0;
        // 2.1.215：真「我的」页下半屏也有「邀请有礼 / 福利兑换」，拿它们当特征会误判（实测第 4 轮误判后
        // 按返回，白丢 3~4 秒）。这里只保留另一种版式独有的字样：活动中心 / 金融专区 / 充电开票 等。
        String[] keys = new String[]{"活动中心", "金融专区", "充电开票", "超时占用订单", "停车费申诉", "我要合作"};
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            for (String k : keys) {
                if (t.equals(k) || t.contains(k)) {
                    n++;
                    break;
                }
            }
            if (n >= 2) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.320（用户口径）：滴滴首页特征 —— 识别到「加油/充电」文字即首页（唯一路径），
     *  另保留「输入目的地」「打车+出行」两条旁证给深层页退出的判断用。 */
    private boolean looksLikeDidiHomePage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        if (findExactWord(list, "加油充电", 0.5f, 0.95f) != null) {
            return true;
        }
        if (findExactWord(list, "输入目的地", 0.0f, 1.0f) != null) {
            return true;
        }
        boolean taxi = findExactWord(list, "打车", 0.0f, 1.0f) != null;
        boolean travel = findExactWord(list, "出行", 0.0f, 0.3f) != null;
        return taxi && travel;
    }

    /** 2.1.158：优惠券列表（抓券收尾后滴滴会停在这一页）。 */
    private boolean looksLikeCouponList(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        boolean t = findExactWord(list, "优惠券列表", 0.0f, 1.0f) != null;
        boolean f = findExactWord(list, "未使用", 0.0f, 1.0f) != null;
        return t && f;
    }

    private boolean isMemberPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int height = realScreen()[1];
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null) {
                continue;
            }
            String t = ScreenOcr.norm(word.text);
            if (t.isEmpty()) {
                continue;
            }
            if (t.equals("立即续费") || t.equals("签到记录") || t.equals("会员规则") || t.equals("无忧开会员")) {
                return true;
            }
            if (t.contains("签到领券") || t.contains("本月会员权益") || t.contains("持有会员") || t.contains("累计已省") || t.contains("最高可得")) {
                return true;
            }
            if (t.endsWith("会员中心") && word.centerY() < height * 0.12f) {
                return true;
            }
        }
        return false;
    }

    /**
     * 2.1.377（用户口径・底层逻辑）：「会员中心」这一步不写死坐标、不写死比例。
     * 取点算法统一为「首次在本机真实页面上认到 → 取中心点 → 写本机坐标配置 → 之后只读配置点击」：
     *   ① 到达判据：本帧必须认到「会员中心」这个入口（控件树节点优先，控件树没有就用本帧 OCR 文字），
     *      认不到说明「我的」页还没切完，这一帧不点、等下一帧（不加固定等待、不补点）。
     *   ② 有配置：只读配置坐标点，不再识别、不再算比例。
     *   ③ 没配置（首次安装）：节点在就用节点 bounds 中心；节点不在就用 OCR 文字框中心；
     *      两种情况都会把真实坐标写进 mine_member，换机型/换分辨率由各机自己算，代码里没有固定值。
     */
    private void flowMemberStep(int next, long now, List<ScreenOcr.Word> list) {
        int[] scr = realScreen();
        int[] px = CoordBook.getPx(this, A_MINE_MEMBER, scr[0], scr[1]);
        ScreenOcr.Word node = nodeExact(TX_MEMBER);
        ScreenOcr.Word word = null;
        if (node == null && list != null) {
            for (String n : TX_MEMBER) {
                word = findExactWord(list, n, 0.25f, 1.0f);
                if (word != null) {
                    break;
                }
            }
        }
        if (node == null && word == null) {
            // 2.1.382（用户口径 A 方案）：vivo 这类机器上点「我的」会被吞 —— ACTION_CLICK 返回成功，
            // 但页面仍停在充电首页/站列表（08:28:45 实测），「会员中心」入口永远不出现，只能等满 15 秒超时。
            // 这里只补一次：点完 1.6 秒后，确认「本帧仍不是我的页」（onMyPageStrict 为假）且确实是站列表/充电首页，
            // 就用配置里同一个坐标，以真实手势再点一次「我的」。不点别处、不加滑动、不改坐标、不加步骤。
            int[] minePx = CoordBook.getPx(this, A_CHARGE_MINE, scr[0], scr[1]);
            // 2.1.391：补点前先确认本帧没有被整屏活动浮层压住 —— 浮层盖在屏幕上时，
            // 底栏「我的」的坐标点下去必然落进浮层（实测「免费领260度电」那轮就是这么乱的），
            // 所以浮层在就一律不补点，交给弹窗步先关，或等满 15 秒超时重跑。
            String mineAdTitle = wholeScreenAdOverlayTitle(list);
            if (mineAdTitle != null) {
                if (!this.mineOverlayHoldLogged) {
                    this.mineOverlayHoldLogged = true;
                    Logger.log(this, "「我的」补点被拦：本帧压着整屏浮层「" + mineAdTitle
                            + "」，底栏坐标点下去必落进浮层，这一帧不补点、不点底栏");
                }
            }
            if (minePx != null && !this.mineRetryDone && this.mineTapAt > 0L && now - this.mineTapAt >= 1600L
                    && !onMyPageStrict(list)
                    && mineAdTitle == null
                    && (onStationListPage(list) || findBest(list, new String[]{"距您", "度"}, 0.0f, 1.0f) != null)) {
                long waited = now - this.mineTapAt;
                this.mineRetryDone = true;
                this.mineTapAt = now;
                // 清掉「同一坐标 1.5 秒内去重」的记忆，保证这一下真的发出去
                this.lastTapX = -1;
                this.lastTapY = 0;
                Logger.log(this, "「我的」点完 " + waited + "ms 页面还停在充电首页/站列表（这一下被吞），"
                        + "按同一配置坐标 @" + minePx[0] + "," + minePx[1] + " 补点一次（只点「我的」，不点别处）");
                this.actedThisPass = true;
                this.lastFrameCacheOk = false;
                this.stablePendFrames = 0;
                if (this.lastFrame != null) {
                    this.tapFrameHash = frameHash(this.lastFrame);
                    this.tapFrameHashAt = now;
                    this.tapFrameHashOk = true;
                }
                tap(minePx[0], minePx[1]);
                this.settleUntil = now + 200L;
                this.nextDelay = 120L;
                return;
            }
            Logger.log(this, "本页「会员中心」入口还没出现（我的页没到/没渲染完），这一帧不点，等下一帧");
            this.nextDelay = 200L;
            return;
        }
        if (px != null) {
            markChainMode("会员中心", "坐标");
            Logger.log(this, "「会员中心」读配置坐标 @" + px[0] + "," + px[1] + " 直接点（只读配置，不取坐标）");
            tapPoint(px[0], px[1], "「会员中心」（配置坐标）");
            enter(next, now);
            return;
        }
        ScreenOcr.Word hit = node != null ? node : word;
        String how = node != null ? "节点文字" : "OCR 文字";
        CoordBook.putPx(this, A_MINE_MEMBER, hit.centerX(), hit.centerY(), scr[0], scr[1], "会员中心");
        Logger.log(this, "首次安装：「会员中心」按" + how + "取中心点 @" + hit.centerX() + "," + hit.centerY()
                + "（本机 " + scr[0] + "×" + scr[1] + "，不按百分比），已写入配置 " + A_MINE_MEMBER);
        markChainMode("会员中心", how);
        tapPoint(hit.centerX(), hit.centerY(), "「会员中心」（" + how + "，已写配置）");
        enter(next, now);
    }

    /** 2.1.303：记一步的执行方式（只用于记录页显示，不影响链路）。 */
    private void markChainMode(String step, String mode) {
        this.chainModes.put(step, mode);
        Logger.log(this, "执行方式：" + step + "（" + mode + "）");
    }

    /** 2.1.303：把本轮各步执行方式拼成一行文字（固定链路顺序，缺的步不显示）。 */
    private String chainModesText() {
        StringBuilder sb = new StringBuilder();
        String[] order = {"加油/充电", "充电", "我的", "会员中心", "签到", "优惠券"};
        for (String name : order) {
            String mode = this.chainModes.get(name);
            if (mode == null && "优惠券".equals(name)) {
                // 抓券是收工之后才跑的动作，这里按配置状态如实标注（有坐标就直点、没坐标才识别）
                mode = CoordBook.has(this, A_COUPON_ENTRY) ? "坐标" : "文字识别";
            }
            if (mode == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" → ");
            }
            sb.append(name).append("（").append(mode).append("）");
        }
        return sb.toString();
    }

    /**
     * 2.1.301：严格判「这一帧是不是主流程的「我的」页」。
     * 充电首页（常用|附近、站列表）上也有「收藏」两个字，老的 isRealMinePage 会把它当成「我的」页，
     * 结果在「找我的」和「找会员中心」之间来回跳。这里要求命中 ≥2 个「我的」页独有字样，
     * 并且这一帧不能是充电首页/站列表。
     */
    private boolean onMyPageStrict(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        // 「我的」页顶部也有「切换加油」，「常用/附近」在两种页上都可能出现，不能拿来排除；
        // 只用「我的」页绝不可能出现的场站列表字样排除。
        if (findBest(list, new String[]{"距您", "搜索附近的场站"}, 0.0f, 1.0f) != null
                || findBest(list, new String[]{"度"}, 0.0f, 1.0f) != null && findBest(list, new String[]{"￥", "¥"}, 0.0f, 1.0f) != null) {
            return false;
        }
        int n = 0;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            if (t.equals("充电余额") || t.equals("充电订单") || t.equals("档案") || t.equals("我的奖励")
                    || t.equals("绑定车辆") || t.equals("添加爱车") || t.contains("充电会员")
                    || t.startsWith("鄂A") || t.contains("信息待完善")) {
                n++;
            }
        }
        return n >= 2;
    }

    private boolean looksLikeMyPage(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        int i = realScreen()[1];
        boolean z = false;
        boolean z2 = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.equals("充电订单") || trim.equals("充电余额") || trim.equals("收藏")) {
                    z = true;
                }
                if (trim.equals("我的") && word.centerY() > i * 0.6f) {
                    z2 = true;
                }
            }
        }
        return z && z2;
    }

    private boolean looksLikeNavigationPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.equals("开始导航") || trim.equals("路线偏好") || trim.equals("避开拥堵") || trim.equals("我的位置") || trim.equals("实时路况") || trim.equals("导航开始")) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean looksLikeOffTrackPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty() || guessPage(list) > 0) {
            return false;
        }
        // 2.1.403（用户口径・全机型适配）：链路上任何一页先按文字认出来，就不算「跑偏」。
        // 实测红魔 NX809J：点完「我的」那一帧只有「里程 / 更多成就 / 消息 / 全部订单 / 消息中心」这些字，
        // 「我的」这个底栏文字还没渲染进本帧 —— guessPage 认不出（返回 0），
        // 而 KW_OFF_TRACK 里的「全部订单 / 消息中心」正好命中 2 个，于是被当成「误进非主线页」杀掉滴滴重跑，
        // 白丢 4~15 秒。这里补一条：本帧只要是链路上的某一页（我的页 / 会员中心 / 签到卡 / 首页 / 能源页），
        // 一律不判跑偏，交给各步自己的文字判据去推进。
        if (isRealMinePage(list) || isVariantMinePage(list) || isMemberPage(list) || isMemberCenterPage(list)
                || onSignCardPage(list) || isSignPageLike(list) || isSignCardPageStrong(list)
                || looksLikeDidiHomePage(list) || isChargeHomePage(list) || isFuelHomePage(list)
                || energyPageWordsOnFrame()) {
            return false;
        }
        int i = 0;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                String[] strArr = KW_OFF_TRACK;
                int length = strArr.length;
                int i2 = 0;
                while (true) {
                    if (i2 >= length) {
                        break;
                    }
                    if (trim.contains(strArr[i2])) {
                        i++;
                        break;
                    }
                    i2++;
                }
            }
        }
        return i >= 2;
    }

    private boolean looksLikePopup(List<ScreenOcr.Word> list) {
        Iterator<ScreenOcr.Word> it = list.iterator();
        while (true) {
            if (!it.hasNext()) {
                return false;
            }
            ScreenOcr.Word next = it.next();
            if (next != null && !next.text.isEmpty() && next.text.length() <= 5) {
                for (String str : this.kwPopup) {
                    if (str != null && !str.isEmpty() && next.text.contains(str)) {
                        return true;
                    }
                }
            }
        }
    }

    /**
     * 2.1.289（用户口径）：本帧是否存在「明确的关闭证据」——单字符关闭符 / 压暗屏 + 关闭文字 /
     * 压暗屏 + 无障碍关闭节点 / 压暗屏 + 图像识别到白色 × 图形。认不到任何一条就不动，绝不盲点。
     */
    /**
     * 2.1.400（用户口径）：本帧到底是不是「滴滴的页面」—— 只认滴滴的常驻词。
     * 用途有两个：①弹窗盘点前先过这道闸，手机桌面/别的 App 上的白块一律不再当关闭键；
     * ②前台读不到包名（vivo 偶发）时用它区分「滴滴白页」和「被踢回桌面」。
     * 不认自家悬浮条的文字（暂停/继续），否则桌面那帧会因为自己的悬浮条被判成滴滴页。
     */
    private boolean frameLooksLikeDidi(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null || w.text.isEmpty()) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty() || isOwnOverlayText(t)) {
                continue;
            }
            for (String kw : DIDI_PAGE_WORDS) {
                if (t.contains(kw)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 滴滴主线上会出现的**专属**词（弹窗/浮层盖着页面时底栏这些字也还在，所以可以拿它当「人在滴滴里」的证据）。
     *  2.1.402（用户口径・全机型适配）：这里只留滴滴独有的字样，把「我的 / 签到 / 优惠券 / 地图 / 出行 / 车主」
     *  这类到处都有的通用词全部剔掉 —— 实测红魔上启动那一帧像素还是手机桌面（OCR 认出 MT管理器/闲鱼/红魔商城），
     *  却因为桌面上的通用词过了这道闸，把桌面上的字当「跳过」在 @1071,2409 连点了两次。 */
    private static final String[] DIDI_PAGE_WORDS = new String[]{
            "滴滴", "加油充电", "加油/充电", "选择能源类型", "充电就是快", "加油真便宜",
            "切换加油", "搜索附近场站", "输入目的地", "您想去哪里", "青桔", "滴滴充电",
            "签到领券", "本月会员权益", "持有会员", "充电余额", "充电订单", "优惠券列表", "会员中心"
    };

    private boolean popupEvidenceOnFrame(List<ScreenOcr.Word> list) {
        // 2.1.362（用户口径·弹窗伪特征收紧）：本帧如果已经是「能判定的主线页」（首页/能源页/我的/会员中心），
        // 又没被压暗、也没有广告浮层标志，那屏上的 × 字形和已学关闭小图都不算关闭图标 ——
        // 首页地址胶囊、宫格旁边的浅底白块就是被它们认成关闭键，一点就点到「车主」页签，整轮白烧。
        // 文字关闭键（×/关闭/跳过/知道了）与无障碍关闭节点照旧生效，口径没变：认不到关闭图标就继续下一步。
        boolean mainlineNoOverlay = mainlinePageFrame(list) && !isScreenDimmed();
        if (this.lastFrame != null && !mainlineNoOverlay) {
            // 2.1.339（用户口径）：判定弹窗只认「严格的 ×/✕/✖ 字形」，loose 档（四周只需 10% 变暗）
            // 不再参与判定 —— 首页宫格、营销卡旁边那些浅底白块就是被它认成关闭键乱点的。
            if (findCloseGlyphCached(this.lastFrame) != null) {
                return true;
            }
        }
        ScreenOcr.Word cw0 = findCloseButton(list);
        if (cw0 != null) {
            return true;
        }
        try {
            if (findCloseNodeByTree() != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        if (mainlineNoOverlay) {
            return false;
        }
        java.util.Map<String, PopupBook.Entry> all0 = PopupBook.load(this);
        for (PopupBook.Entry pe0 : all0.values()) {
            if (pe0.tpl == null || pe0.tpl.isEmpty() || pe0.patchPx <= 0) {
                continue;
            }
            if (PopupBook.isDemoted(this, pe0.sig)) {
                continue;
            }
            if (matchTplOnFrame(pe0.tpl, pe0.patchPx) != null) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.320：老的多证据判弹窗实现（压暗/关键词/浮层标志）已停用，保留源码仅供查证，不再被调用。 */
    private boolean popupEvidenceLegacyUnused(List<ScreenOcr.Word> list) {
        boolean dim = isScreenDimmed();
        // 2.1.304：屏上出现只有广告浮层才会写的「跳过/跳过广告/关闭广告/关闭此广告/残忍离开」时，
        // 即使屏幕没被压暗也按弹窗处理（首页内嵌浮层、半屏广告就属于这种），先关掉再走后面的步骤。
        if (list != null) {
            for (ScreenOcr.Word w : list) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").replace("\u3000", "").trim();
                if (t.equals("跳过广告") || t.equals("关闭广告") || t.equals("关闭此广告")
                        || t.equals("残忍离开") || t.equals("跳过此页")) {
                    return true;
                }
                // 2.1.316（用户口径）：滴滴自己的领券浮层没有「关闭」两个字，整屏还能不压暗，
                // 但它一定会带「全部收下 / 全部领取 / 一键收下」这种只有浮层才写的按钮，
                // 命中就按弹窗处理，先去找关闭键，找到才点。
                if (isAdOverlayMarker(t)) {
                    return true;
                }
            }
        }
        ScreenOcr.Word cw = findCloseButton(list);
        if (cw != null) {
            String t = cw.text == null ? "" : cw.text.replace(" ", "").trim();
            if (t.length() == 1) {
                return true;   // × / ✕ / ✖ 这种单字符只在浮层上出现
            }
            if (dim) {
                return true;
            }
        }
        if (dim) {
            try {
                if (findCloseNodeByTree() != null) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            if (findCloseGlyphCached(this.lastFrame) != null) {
                return true;
            }
        }
        return false;
    }

    /** 2.1.316：只有领券/活动浮层才会出现的按钮文案，命中它才允许按「浅底白 ×」找关闭图形。 */
    private boolean isAdOverlayMarker(String t) {
        return t.equals("全部收下") || t.equals("一键收下") || t.equals("全部领取")
                || t.equals("一键领取") || t.equals("全部接受");
    }

    private boolean looksLikeAdOverlay(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            if (isAdOverlayMarker(w.text.replace(" ", "").replace("\u3000", "").trim())) {
                return true;
            }
        }
        return false;
    }

    private boolean looksLikeSignRecordPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean z = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                if (trim.contains(NEW_SIGN_TITLE) || trim.contains("会员权益") || trim.contains("权益说明") || trim.contains("立即续费") || trim.contains("本月会员") || trim.matches("第[0-9一二三四五六七八九十]+天")) {
                    return false;
                }
                if (trim.contains("签到记录")) {
                    z = true;
                }
            }
        }
        return z;
    }

    private boolean looksLikeStationDetail(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        // 2.1.393（真机实测）：原关键词表里有「充电中」，而锁屏/桌面的充电组件上就有「充电中：98%」这行字，
        // 于是开跑第 1 帧（那时滴滴还没起来、屏幕还是锁屏）就被判成「误入充电站详情页」→ 结束进程整轮重跑，
        // 每轮白花 5~6 秒。这里去掉「充电中」，只留真正只出现在站详情页的强特征词。
        String[] strArr = {"开始充电", "立即充电", "扫码充电", "扫枪充电", "充电枪", "枪号", "场站详情", "站点详情", "电桩详情", "充电桩详情", "场站信息"};
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String trim = word.text.replace(" ", "").trim();
                for (String str : strArr) {
                    if (trim.contains(str)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private String maskPin(String str) {
        return (str == null || str.isEmpty()) ? "未设置" : str.substring(0, 1) + "****" + str.substring(str.length() - 1);
    }

    private boolean nodeFirstPass() {
        try {
            List<ScreenOcr.Word> nodeWords = nodeWords();
            if (nodeWords.size() < 2) {
                return false;
            }
            this.actedThisPass = false;
            try {
                step(nodeWords);
                if (!this.busy) {
                    return true;
                }
                if (!this.actedThisPass) {
                    return false;
                }
                long currentTimeMillis = System.currentTimeMillis();
                long j = this.settleUntil;
                this.handler.postDelayed(this.tick, currentTimeMillis < j ? j - currentTimeMillis : jumpDelay(this.nextDelay));
                return true;
            } catch (Throwable th) {
                Logger.log(this, "控件树快路径异常：" + th);
                return false;
            }
        } catch (Throwable th2) {
            return false;
        }
    }

    private List<ScreenOcr.Word> nodeWords() {
        ArrayList arrayList = new ArrayList();
        try {
            AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
            if (rootInActiveWindow != null) {
                collect(rootInActiveWindow, arrayList, 0);
            }
        } catch (Throwable th) {
            Logger.log(this, "读取控件文字失败：" + th);
        }
        // 2.1.263：控件框越出屏幕的（底部 tab 的 bounds 常比屏宽多一截）一律不收，
        // 否则它的中心落在屏外/空白处，点了页面不动还白等一轮。文字识别那一路仍会认出这一屏的字。
        try {
            int[] scr = realScreen();
            java.util.Iterator it = arrayList.iterator();
            while (it.hasNext()) {
                ScreenOcr.Word w = (ScreenOcr.Word) it.next();
                if (w == null) {
                    it.remove();
                    continue;
                }
                if (w.box.left < 0 || w.box.top < 0 || w.box.right > scr[0] || w.box.bottom > scr[1]
                        || w.centerX() < 4 || w.centerX() > scr[0] - 4 || w.centerY() < 4 || w.centerY() > scr[1] - 4) {
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
        }
        return arrayList;
    }

    private String normalizeKeyText(CharSequence charSequence) {
        if (charSequence == null) {
            return "";
        }
        String replace = charSequence.toString().replace(" ", "");
        StringBuilder sb = new StringBuilder(replace.length());
        for (char c : replace.toCharArray()) {
            if (!Character.isWhitespace(c)) {
                if (c < 65296 || c > 65305) {
                    sb.append(c);
                } else {
                    sb.append((char) ((c - 65296) + 48));
                }
            }
        }
        return sb.toString();
    }

    private void observe() {
        // 2.1.286（用户口径：回到 2.1.256 的流程口径）：这里不做任何「坐标直点」「分页 ROI」旁路，
        // 每帧照旧整屏截图 + 识别；弹窗判断、文字取坐标全部走原链路，绝不提前盲点。
        final int i = this.stage;
        captureScreen(new ShotCallback() {
            @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
            public final void onShot(Bitmap bitmap, String str) {
                (CheckinAccessibilityService.this).handleObserve4(i, bitmap, str);
            }
        });
    }

    private String ocrTitleHint(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return "OCR 无文本";
        }
        StringBuilder sb = new StringBuilder("屏上文字：");
        int i = 0;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                if (sb.length() > 120) {
                    break;
                }
                sb.append(word.text.replace(" ", "").trim()).append(" | ");
                i++;
                if (i >= 8) {
                    break;
                }
            }
        }
        return sb.toString();
    }

    private boolean onSignCardPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty() || anyOf(list, NOT_SIGN_PAGE)) {
            return false;
        }
        int[] realScreen = realScreen();
        if (computeCardRect(list, realScreen[0], realScreen[1], true) != null) {
            return true;
        }
        return anyOf(list, new String[]{"签到记录", "立即签到", NEW_SIGN_TITLE, "第1天", "第2天", "第3天", "第4天", "第5天"});
    }

    private void onWords(final List<ScreenOcr.Word> list) {
        this.handler.post(new Runnable() {
            @Override // java.lang.Runnable
            public final void run() {
                (CheckinAccessibilityService.this).handleOnWords5(list);
            }
        });
    }

    private static String pageSignature(List<ScreenOcr.Word> list) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        if (list != null) {
            for (ScreenOcr.Word word : list) {
                if (word != null && word.text != null) {
                    sb.append(word.text).append('@').append(word.centerX()).append(',').append(word.centerY()).append(';');
                    i++;
                    if (i >= 12) {
                        break;
                    }
                }
            }
        }
        return sb.toString();
    }

    private DayInfo parseCycleDay(List<ScreenOcr.Word> list, Bitmap bitmap) {
        int i;
        Iterator<ScreenOcr.Word> it;
        Bitmap bitmap2 = bitmap;
        ArrayList<int[]> arrayList = new ArrayList();
        int i2 = 0;
        int i3 = 0;
        int i4 = 0;
        boolean z = false;
        StringBuilder sb = new StringBuilder();
        for (Iterator<ScreenOcr.Word> it2 = list.iterator(); it2.hasNext(); it2 = it) {
            ScreenOcr.Word next = it2.next();
            String replace = next.text.replace("|", "").replace(" ", "").replace("\u3000", "").replace(" ", "");
            Matcher matcher = Pattern.compile("第([1-5一二三四五])天").matcher(replace);
            if (matcher.find()) {
                it = it2;
                int cnDay = cnDay(matcher.group(1));
                if (cnDay > 0) {
                    if (replace.contains("已签到") || replace.contains("已领取")) {
                        if (cnDay > i4) {
                            i4 = cnDay;
                        }
                        Logger.log(this, "签到天数：文字「" + replace + "」里同时出现「已签到」和第 " + cnDay + " 天（OCR 会把相邻格子并成一行，只作参考，天数以已签到个数+待签按钮为准）");
                        i4 = i4;
                    } else {
                        arrayList.add(new int[]{cnDay, next.centerX(), next.centerY()});
                    }
                }
            } else {
                it = it2;
            }
            if (replace.equals("签到") || replace.equals("立即签到") || replace.equals("去签到")) {
                z = true;
            }
            if (replace.contains("已签到") || replace.contains("已领取")) {
                i3++;
            }
            if (!(replace.contains("最高") || replace.contains("可得") || replace.contains("优惠券") || replace.contains("元") || replace.contains("奖励") || replace.contains("领"))) {
                Matcher matcher2 = Pattern.compile("(?:已)?连续签到[^0-9０-９]{0,4}([0-9０-９]{1,2})天").matcher(replace);
                if (matcher2.find()) {
                    i2 = Math.max(i2, Integer.parseInt(matcher2.group(1).replace("０", "0").replace("１", "1").replace("２", "2").replace("３", "3").replace("４", "4").replace("５", "5").replace("６", "6").replace("７", "7").replace("８", "8").replace("９", "9")));
                    if (sb.length() < 60) {
                        sb.append(replace.length() > 24 ? replace.substring(0, 24) : replace).append("|");
                    }
                }
            }
        }
        int i5 = 0;
        if (bitmap2 == null || arrayList.size() < 3) {
            i = 0;
        } else {
            StringBuilder sb2 = new StringBuilder();
            for (int[] iArr : arrayList) {
                boolean circleFilled = circleFilled(bitmap2, iArr[1], iArr[2]);
                sb2.append("第").append(iArr[0]).append("天=").append(circleFilled ? "已" : "未").append(" ");
                if (circleFilled && iArr[0] > i5) {
                    i5 = iArr[0];
                }
                bitmap2 = bitmap;
            }
            i = 0;
            Logger.log(this, "签到天数像素判定：" + ((Object) sb2));
        }
        int i6 = (i2 < 1 || i2 > 5) ? i : i2;
        int countSignedLabels = countSignedLabels(list);
        int i7 = 0;
        String str = "";
        if (z && countSignedLabels >= 0 && countSignedLabels <= 4) {
            i7 = countSignedLabels + 1;
            str = "待签按钮";
        } else if (!z && countSignedLabels >= 1 && countSignedLabels <= 5) {
            i7 = countSignedLabels;
            str = "已签到个数";
        } else if (i6 >= 1) {
            i7 = i6;
            str = "文案";
        } else if (i4 >= 1) {
            i7 = i4;
            str = "已签到文字";
        } else if (i5 >= 1) {
            i7 = i5;
            str = "像素";
        }
        if (z && i7 == 0) {
            str = "待签";
        }
        DayInfo dayInfo = new DayInfo();
        dayInfo.day = (i7 < 1 || i7 > 5) ? 0 : i7;
        dayInfo.streak = (i2 < 1 || i2 > 400) ? 0 : i2;
        dayInfo.src = str;
        Logger.log(this, "签到天数识别素材：格子 " + arrayList.size() + " 个，已签到标记 " + i3 + " 处，文案=" + i2 + "，像素=" + i5 + "，原文「" + ((Object) sb) + "」，采用" + (dayInfo.day >= 1 ? "第" + dayInfo.day + "天(" + str + ")" : "无"));
        return dayInfo;
    }

    private int pendingCycleDay(List<ScreenOcr.Word> list) {
        int countSignedLabels = countSignedLabels(list);
        boolean z = findSignButton(list) != null;
        if (z && countSignedLabels >= 0 && countSignedLabels <= 4) {
            return countSignedLabels + 1;
        }
        if (!z && countSignedLabels >= 1 && countSignedLabels <= 5) {
            return countSignedLabels;
        }
        if (list != null) {
            for (ScreenOcr.Word word : list) {
                if (word != null && word.text != null) {
                    Matcher matcher = Pattern.compile("第([1-5])天").matcher(word.text.replace("|", "").replace(" ", "").replace("\u3000", "").trim());
                    if (matcher.find()) {
                        char charAt = ("第" + matcher.group(1) + "天").charAt(1);
                        int cnDay = (charAt < '1' || charAt > '5') ? cnDay(String.valueOf(charAt)) : charAt - '0';
                        if (cnDay >= 1 && cnDay <= 5) {
                            return cnDay;
                        }
                    } else {
                        continue;
                    }
                }
            }
        }
        return 0;
    }

    /** 精确找「第N天」这个标签（整行或被并成一行时按行内小词找）。 */
    private ScreenOcr.Word findDayLabel(List<ScreenOcr.Word> list, int day) {
        if (list == null || day < 1 || day > 5) {
            return null;
        }
        String target = "第" + day + "天";
        for (ScreenOcr.Word word : list) {
            if (word == null) {
                continue;
            }
            if (ScreenOcr.norm(word.text).equals(target)) {
                return word;
            }
            for (ScreenOcr.Word part : word.parts) {
                if (ScreenOcr.norm(part.text).equals(target)) {
                    return part;
                }
            }
        }
        return null;
    }

    /** 待签的「签到」按钮横向落在哪个「第N天」标签下面，就判定今天是第几天。 */
    private int resolveSignDayGeom(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int width = realScreen()[0];
        int[] dayX = new int[6];
        boolean[] has = new boolean[6];
        for (ScreenOcr.Word word : list) {
            if (word == null) {
                continue;
            }
            noteDayLabel(word, dayX, has);
            for (ScreenOcr.Word part : word.parts) {
                noteDayLabel(part, dayX, has);
            }
        }
        ScreenOcr.Word button = findSignButton(list);
        if (button == null) {
            return 0;
        }
        int bestDay = 0;
        int bestDx = Integer.MAX_VALUE;
        for (int d = 1; d <= 5; d++) {
            if (!has[d]) {
                continue;
            }
            int dx = Math.abs(dayX[d] - button.centerX());
            if (dx < bestDx) {
                bestDx = dx;
                bestDay = d;
            }
        }
        if (bestDay == 0 || bestDx > width * 0.18f) {
            return 0;
        }
        return bestDay;
    }

    private void noteDayLabel(ScreenOcr.Word word, int[] dayX, boolean[] has) {
        if (word == null || word.text == null) {
            return;
        }
        String t = ScreenOcr.norm(word.text);
        if (t.length() != 3 || !t.startsWith("第") || !t.endsWith("天")) {
            return;
        }
        char ch = t.charAt(1);
        int day = (ch >= '1' && ch <= '5') ? (ch - '0') : cnDay(String.valueOf(ch));
        if (day < 1 || day > 5) {
            return;
        }
        if (!has[day]) {
            dayX[day] = word.centerX();
            has[day] = true;
        }
    }

    private ScreenOcr.Word pendingDayCell(List<ScreenOcr.Word> list) {
        if (list == null) {
            return null;
        }
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null) {
                String trim = word.text.replace(" ", "").replace("\u3000", "").trim();
                if (trim.matches("第[1-5一二三四五]天")) {
                    char charAt = trim.charAt(1);
                    int cnDay = (charAt < '1' || charAt > '5') ? cnDay(String.valueOf(charAt)) : charAt - '0';
                    int i = this.signCycleDay;
                    if (cnDay == i || i == 0) {
                        return word;
                    }
                } else {
                    continue;
                }
            }
        }
        return null;
    }

    private boolean performClick(AccessibilityNodeInfo accessibilityNodeInfo) {
        AccessibilityNodeInfo accessibilityNodeInfo2 = accessibilityNodeInfo;
        for (int i = 0; i < 4 && accessibilityNodeInfo2 != null; i++) {
            if (accessibilityNodeInfo2.isClickable()) {
                return accessibilityNodeInfo2.performAction(16);
            }
            accessibilityNodeInfo2 = accessibilityNodeInfo2.getParent();
        }
        return accessibilityNodeInfo != null && accessibilityNodeInfo.performAction(16);
    }

    private String pinToKeyCodes(String str) {
        StringBuilder sb = new StringBuilder();
        for (char c : str.toCharArray()) {
            if (c >= '0' && c <= '9') {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append((c - '0') + 7);
            }
        }
        return sb.toString();
    }

    /**
     * 2.1.273（用户口径）：返回键全流程只允许「会员中心/签到页 → 我的页」这一处、用一次。
     * 其余场景（关弹窗、误入其他页面、深层页、被导航抢前台、坐标校验失败）一律禁止发返回 ——
     * 在滴滴首页按返回就是「再按一次退出应用」，在别的页面则会把滴滴按到后台，只能重新拉起。
     * 这些场景改走「弹窗关闭库点关闭键」或「结束滴滴进程从头重跑」。
     */
    private boolean backAllowedForMemberCenter;

    /** 被禁止的返回请求次数：连续攒到 4 次说明确实卡住了，直接杀进程重跑，避免空转。 */
    private int backDeniedCount;

    /** 唯一合法的返回：会员中心/签到页退回「我的」页（签到完去点优惠券那一步）。 */
    private void backFromMemberCenterToMine() {
        this.backAllowedForMemberCenter = true;
        pressBack();
    }

    private void pressBack() {
        if (!this.backAllowedForMemberCenter) {
            this.backDeniedCount++;
            Logger.log(this, "禁止返回：这一步不允许发返回键（返回只用于「会员中心→我的」一次），改走关闭键/重跑兜底（第 " + this.backDeniedCount + " 次）");
            if (this.backDeniedCount >= 4) {
                this.backDeniedCount = 0;
                restartByMisTap("流程外反复需要返回（返回键已禁用）", System.currentTimeMillis());
            } else {
                this.stageStart = System.currentTimeMillis();
                this.nextDelay = 420L;
            }
            return;
        }
        this.backAllowedForMemberCenter = false;
        this.backDeniedCount = 0;
        try {
            Logger.log(this, "「会员中心→我的」按返回" + (performGlobalAction(1) ? "已发送" : "被拒绝"));
            this.actedThisPass = true;
            long humanDelay = humanDelay();
            this.settleUntil = System.currentTimeMillis() + humanDelay;
            this.nextDelay = humanDelay;
        } catch (Throwable th) {
            Logger.log(this, "按返回键失败：" + th);
        }
    }

    private boolean probeSu(String str) {
        try {
            if (!new File(str).exists()) {
                return false;
            }
            java.lang.Process start = new ProcessBuilder(str, "-c", "id").redirectErrorStream(true).start();
            if (!start.waitFor(2500L, TimeUnit.MILLISECONDS)) {
                start.destroy();
                Logger.log(this, "「" + str + " -c id」2.5 秒没返回（可能在等授权弹窗）");
                return false;
            }
            BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(start.getInputStream()));
            StringBuilder sb = new StringBuilder();
            while (true) {
                String readLine = bufferedReader.readLine();
                if (readLine == null) {
                    break;
                }
                sb.append(readLine).append(' ');
            }
            String sb2 = sb.toString();
            Logger.log(this, "「" + str + "」输出：" + sb2.trim());
            return start.exitValue() == 0 && sb2.contains("uid=0");
        } catch (Throwable th) {
            return false;
        }
    }

    private void readCouponList(final Handler handler, final int i) {
        if (this.paused) {
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleReadCouponList23(handler, i);
                }
            }, 500L);
        } else {
            captureScreenForCoupon(new ShotCallback() {
                @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
                public final void onShot(Bitmap bitmap, String str) {
                    (CheckinAccessibilityService.this).handleReadCouponList26(i, handler, bitmap, str);
                }
            });
        }
    }

    /**
     * 2.1.306（用户口径）：只读手机真实分辨率，App 内不内置任何分辨率。
     * 取尺寸、读缓存、兜底顺序全部在 {@link Screen} 里（getRealSize → getRealMetrics → metrics）。
     */
    private int[] realScreen() {
        return Screen.size(this);
    }

    private void recoverFromNavigation(String str) {
        long currentTimeMillis = System.currentTimeMillis();
        if (currentTimeMillis - this.lastNavRecoverAt < 2500) {
            this.nextDelay = 520L;
            return;
        }
        this.lastNavRecoverAt = currentTimeMillis;
        this.navRecoverCount++;
        Logger.log(this, "前台被导航应用占用（" + str + "，多半是误点了充电站的定位/导航箭头），第 " + this.navRecoverCount + " 次退出");
        if (hasRoot() && !str.startsWith("导航")) {
            execRoot("am force-stop " + str);
        }
        // 2.1.273：被别的 App 抢前台不再用返回键逐级退，直接回桌面重新拉起滴滴。
        if (this.navRecoverCount >= 3) {
            Logger.log(this, "连续 3 次被导航抢走，回桌面重新拉起滴滴");
            this.navRecoverCount = 0;
        }
        sendHome();
        this.stage = 3;
        this.stageStart = currentTimeMillis;
        this.closeCount = 0;
        this.actedThisPass = false;
        stashResetForRecover();
        launchTarget();
        this.nextDelay = 900L;
    }

    private void relaunchTargetIfStale() {
        long currentTimeMillis = System.currentTimeMillis();
        if (currentTimeMillis - this.lastRelaunchAt < 1800) {
            return;
        }
        this.lastRelaunchAt = currentTimeMillis;
        launchTarget();
    }

    private void releaseWake() {
        try {
            PowerManager.WakeLock wakeLock = this.wakeLock;
            if (wakeLock != null && wakeLock.isHeld()) {
                this.wakeLock.release();
            }
        } catch (Exception e) {
        }
        this.wakeLock = null;
    }

    private void requestEnergyPageOcr() {
        int i;
        if (this.energyOcrBusy || (i = this.energyOcrTries) >= 3) {
            return;
        }
        this.energyOcrBusy = true;
        this.energyOcrTries = i + 1;
        captureScreenForCoupon(new ShotCallback() {
            @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
            public final void onShot(Bitmap bitmap, String str) {
                (CheckinAccessibilityService.this).handleRequestEnergyPageOcr7(bitmap, str);
            }
        });
    }

    private void requestKeypadOcr() {
        if (this.a11yKeyOcrBusy) {
            return;
        }
        this.a11yKeyOcrBusy = true;
        this.a11yKeyOcrTries++;
        captureScreenForCoupon(new ShotCallback() {
            @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
            public final void onShot(Bitmap bitmap, String str) {
                (CheckinAccessibilityService.this).handleRequestKeypadOcr39(bitmap, str);
            }
        });
    }

    private void restartByMisTap(String str, long j) {
        // 2.1.324（用户口径）：误触与超时同一口径 —— 结束滴滴进程、重新开始签到流程，不设次数上限，不再「收工」。
        this.misTapRestarts++;
        if (this.misTapSites.size() < 8) {
            this.misTapSites.add(str);
        }
        Logger.log(this, "误触兜底：立即结束「" + this.pkg + "」进程并重新开始一轮（" + str + "，本轮第 " + this.misTapRestarts + " 次，不设上限）");
        killDidiAndRelaunch();
    }

    /** 2.1.322（用户口径）：超时不再「如实收工」，一律结束滴滴进程 + 重新开始签到流程，没有次数上限。
     *  触发条件只有一个：本阶段页面停留超过 15 秒（PAGE_STAY_TIMEOUT_MS）。 */
    private void timeoutRestart(String str, long j) {
        this.timeoutRestarts++;
        Logger.log(this, "超时兜底：本阶段页面已停留超过 " + (PAGE_STAY_TIMEOUT_MS / 1000) + " 秒（" + str
                + "）：结束「" + this.pkg + "」进程并重新开始签到流程（本轮超时第 " + this.timeoutRestarts + " 次）");
        auditConfigFromFrame(this.lastFrameWords, "超时重跑：" + str);
        killDidiAndRelaunch();
    }

    /** 结束滴滴进程、清掉本轮状态、重新拉起（超时/误触共用；这里不做任何 finish）。 */
    private void killDidiAndRelaunch() {
        if (hasRoot()) {
            String execRoot = execRoot("am force-stop " + this.pkg);
            Logger.log(this, "已用 root 结束滴滴进程" + ((execRoot == null || execRoot.trim().isEmpty()) ? "" : "：" + execRoot.trim()));
        } else {
            sendHome();
            try {
                Object systemService = getSystemService("activity");
                if (systemService instanceof ActivityManager) {
                    ((ActivityManager) systemService).killBackgroundProcesses(this.pkg);
                    Logger.log(this, "无 root：已把滴滴压到后台并清掉它的后台进程");
                } else {
                    Logger.log(this, "无 root：已把滴滴压到后台（拿不到 ActivityManager，跳过清进程）");
                }
            } catch (Throwable th) {
                Logger.log(this, "无 root：清后台进程失败（" + th.getClass().getSimpleName() + "），只压后台");
            }
        }
        resetRoundProgress();
        forceStage(2, System.currentTimeMillis());
        this.nextDelay = 700L;
        sleepQuietly(450L);
        launchTarget();
    }

    /** 重跑前把「本轮已做过几次」的计数全部清零，否则重跑后「我的」「会员中心」会因为计数满而不再点。 */
    private void resetRoundProgress() {
        this.stageTimeoutRestarts = 0;
        this.stallTicks = 0;
        this.lastPageSig = "";
        this.blackFrameRetry = 0;
        this.unknownPageSince = 0L;
        this.overlayCoolUntil = 0L;
        this.lastRelaunchAt = 0L;
        this.memberTapCount = 0;
        this.lastMemberTapAt = 0L;
        this.immediateMineTaps = 0;
        this.mineTapDone = 0;
        this.mineStableSig = null;
        this.mineTapStripSig = null;
        this.lastMineTapAt = 0L;
        this.signIdleWait = 0;
        this.signTapCount = 0;
        this.signCoordRetry = false;
        this.signPageEnterAt = 0L;
        this.signShotWords = null;
        this.signIdleLogAt = 0L;
        // 2.1.373（实测 bug）：本轮流程状态也必须跨轮清零。原来这几项只在进程里存着，
        // 第二轮开跑时 flowSignTapped/flowSignShotOk/flowBackDone/flowCouponTapped 还是上一轮的 true，
        // 结果第二轮跳过「点签到 / 截图 / 返回」，2 秒就报「签到完成」，记录页也没有新截图（07:33:12 那轮 6.66 秒复现）。
        this.flowSignTapped = false;
        this.flowSignShotOk = false;
        this.signCardTopHint = -1;
        this.signCardBottomHint = -1;
        this.flowBackDone = false;
        this.flowCouponTapped = false;
        this.flowCouponFrames = 0;
        this.couponGrabTaps = 0;
        this.couponTapTry = 0;
        this.mineTapAt = 0L;
        this.mineRetryDone = false;
        this.relaunchTries = 0;
        // 2.1.385：开跑复位看门狗时间戳，否则会拿上一轮的旧 lastTickAt 判"主循环卡住"（实测 08:48:25 误触发并白拉 3 次滴滴）。
        this.lastTickAt = System.currentTimeMillis();
        this.ocrBusySince = 0L;
        this.ocrWatchWasBusy = false;
        this.shotPending = false;
        this.signDay = 0;
        this.liveNodeX = 0;
        this.liveNodeY = 0;
        this.energyRetapDone = false;
        this.backDeniedCount = 0;
        this.backAllowedForMemberCenter = false;
    }

    private void restoreKeyguardIfDisabled() {
        if (this.keyguardTemporarilyDisabled) {
            this.keyguardTemporarilyDisabled = false;
            execRootQuiet("locksettings set-disabled false --user 0");
            String execRootQuiet = execRootQuiet("locksettings get-disabled");
            Logger.log(this, "锁屏已恢复启用（get-disabled=" + (execRootQuiet == null ? "读不到" : execRootQuiet.trim()) + "）");
        }
    }

    private Rect roiFor(int stage) {
        // 2.1.286（用户口径：回到 2.1.256）：不做分页 ROI 收窄，每帧一律整屏识别。
        // 2.1.284 的「首页下半屏 / 能源页右半屏 / 常用页底部右下」实测把页面判定带偏、还拖慢了跳转，已整块撤回。
        return null;
    }

    private void saveCardCrop(Bitmap bitmap, List<ScreenOcr.Word> list) {
        String str;
        if (bitmap == null || bitmap.getWidth() <= 0 || (str = this.lastShotPath) == null || str.isEmpty()) {
            return;
        }
        try {
            int[] computeCardRect = signCardBand(list, bitmap.getHeight());
            if (computeCardRect == null) {
                computeCardRect = computeCardRect(list, bitmap.getWidth(), bitmap.getHeight());
            }
            if (computeCardRect == null) {
                return;
            }
            Bitmap createBitmap = Bitmap.createBitmap(bitmap, 0, computeCardRect[0], bitmap.getWidth(), computeCardRect[1] - computeCardRect[0]);
            File file = new File(currentShotCardPath());
            FileOutputStream fileOutputStream = new FileOutputStream(file);
            try {
                createBitmap.compress(Bitmap.CompressFormat.PNG, 100, fileOutputStream);
                if (createBitmap != bitmap) {
                    createBitmap.recycle();
                }
                Logger.log(this, "签到卡片裁剪已保存：" + file.getName() + "（" + computeCardRect[0] + "~" + computeCardRect[1] + "）");
            } finally {
                fileOutputStream.close();
            }
        } catch (Throwable th) {
            Logger.log(this, "签到卡片裁剪失败：" + th);
        }
    }

    private String saveShot(Bitmap bitmap, String str) {
        if (bitmap == null) {
            return "";
        }
        try {
            File file = new File(getFilesDir(), "shots");
            if (!file.exists() && !file.mkdirs()) {
                return "";
            }
            String str2 = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(new Date()) + "-" + str + ".png";
            File file2 = new File(file, str2);
            FileOutputStream fileOutputStream = new FileOutputStream(file2);
            try {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fileOutputStream);
                fileOutputStream.close();
                Config.setLastShot(this, file2.getAbsolutePath());
                // 2.1.256：截图已经成功落盘，前面失败重拍留下的「截图失败，错误码 3」不能继续挂在结果备注里
                this.ocrError = "";
                Logger.log(this, "截图已保存：" + str2);
                ShotArchive.save(this, bitmap, str2);
                return file2.getAbsolutePath();
            } catch (Throwable th) {
                fileOutputStream.close();
                throw th;
            }
        } catch (Exception e) {
            Logger.log(this, "写入截图失败：" + e);
            return "";
        }
    }

    /** 2.1.328（用户口径）：点完「签到」立刻截图存进记录页，然后马上进入下一轮点击
     *  （返回「我的」→「优惠券」），不再停在签到校验阶段等格子变化、不再空转等渲染。 */
    private void signShotAndNext(long j, String how) {
        Logger.log(this, "签到已点击（" + how + "）：立即截图存进记录页，随后立刻进入下一轮（返回「我的」→「优惠券」）");
        saveSignCoordIfNeeded();
        succeedAndShot(1, "签到已点击");
    }

    private void saveSignCoordIfNeeded() {
        int i;
        if (this.signByCoord || (i = this.signCycleDay) < 1 || i > 5 || this.signTapX <= 0 || this.signTapY <= 0) {
            return;
        }
        int[] realScreen = realScreen();
        CoordBook.putPx(this, A_SIGN_DAY + this.signCycleDay, this.signTapX, this.signTapY, realScreen[0], realScreen[1], "签到按钮");
        Logger.log(this, "已确认第 " + this.signCycleDay + " 天的签到坐标（" + this.signTapX + "," + this.signTapY + "），本机共 " + CoordBook.count(this) + " 个锚点");
    }

    private void sendHome() {
        try {
            Intent intent = new Intent("android.intent.action.MAIN");
            intent.addCategory("android.intent.category.HOME");
            intent.addFlags(268435456);
            startActivity(intent);
            sleepQuietly(260L);
        } catch (Throwable th) {
        }
    }

    private void shootAfterAlign(final int i, final String str, final int i2) {
        if (this.paused) {
            this.handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleShootAfterAlign28(i, str, i2);
                }
            }, 500L);
            return;
        }
        captureScreen(new ShotCallback() {
            @Override // com.doubao.autocheckin.CheckinAccessibilityService.ShotCallback
            public final void onShot(Bitmap bitmap, String str2) {
                (CheckinAccessibilityService.this).handleShootAfterAlign36(i2, i, str, bitmap, str2);
            }
        });
        if (i2 == 0) {
            final int rid = this.runId;
            Runnable fallback = new Runnable() {
                @Override
                public void run() {
                    // 2.1.254：只收自己这一轮。上一轮的兜底若在新一轮里才醒来，必须整段作废。
                    if (rid != CheckinAccessibilityService.this.runId || CheckinAccessibilityService.this.finishedOnce || !CheckinAccessibilityService.this.busy) {
                        Logger.log(CheckinAccessibilityService.this, "上一轮的截图兜底已过期（轮号 " + rid + " ≠ 当前 " + CheckinAccessibilityService.this.runId + "），丢弃");
                        return;
                    }
                    CheckinAccessibilityService.this.finish(i, str);
                }
            };
            this.shotFallback = fallback;
            this.handler.postDelayed(fallback, 22000L);
        }
    }

    private void showRunBar() {
        try {
            if (this.runBar != null) {
                updateRunBar();
                return;
            }
            WindowManager windowManager = (WindowManager) getSystemService("window");
            this.runBarWm = windowManager;
            if (windowManager == null) {
                return;
            }
            LinearLayout linearLayout = new LinearLayout(this);
            linearLayout.setOrientation(0);
            linearLayout.setGravity(16);
            GradientDrawable gradientDrawable = new GradientDrawable();
            gradientDrawable.setColor(-401271531);
            gradientDrawable.setCornerRadius(dp(18));
            gradientDrawable.setStroke(dp(1), 1714631475);
            linearLayout.setBackground(gradientDrawable);
            linearLayout.setPadding(dp(6), dp(5), dp(6), dp(5));
            // 2.1.392（用户口径）：悬浮窗只留「暂停/继续」按钮，屏幕上不再有任何文字提示，
            // 所有文字（执行中/已暂停/当前阶段）一律收进 App 内显示，避免文字压住滴滴页面/被 OCR 当成页面文字。
            this.runBarText = null;
            TextView textView2 = new TextView(this);
            this.runBarBtn = textView2;
            textView2.setTextColor(-15043);
            this.runBarBtn.setTextSize(12.0f);
            this.runBarBtn.setPadding(dp(14), dp(5), dp(14), dp(5));
            this.runBarBtn.setClickable(true);
            this.runBarBtn.setOnClickListener(new View.OnClickListener() {
                @Override // android.view.View.OnClickListener
                public final void onClick(View view) {
                    (CheckinAccessibilityService.this).handleShowRunBar2(view);
                }
            });
            linearLayout.addView(this.runBarBtn);
            updateRunBar();
            WindowManager.LayoutParams layoutParams = new WindowManager.LayoutParams();
            layoutParams.type = 2032;
            layoutParams.format = -3;
            // 2.1.298：这条悬浮条原来在屏幕底部，正好盖在滴滴底部标签行上，手势点「首页」「我的」会被它吃掉；
            // 当时给它加了 FLAG_NOT_TOUCHABLE(16) 并挪到屏幕顶部居中。
            // 2.1.381（用户口径：「执行暂停」坏了）：FLAG_NOT_TOUCHABLE 是整窗口级标志，
            // 加上之后窗口里任何按钮都收不到触摸 —— 「暂停」按钮形同摆设，按下去毫无反应。
            // 修法：① 去掉 FLAG_NOT_TOUCHABLE，只保留 NOT_FOCUSABLE(8) + NOT_TOUCH_MODAL(32) + LAYOUT_IN_SCREEN(256)，
            //      窗口只在自身那一小块范围内接触摸，窗口外的点击照旧透给滴滴；
            // ② 它现在在屏幕顶部居中（约 屏宽×38%~62%、y 屏高 6.8%~9.4%），链路里要点的坐标都在中部/底部，
            //      不会撞上；为防万一，点击底层加一道「落点落在悬浮条内就下移 40dp」的避让；
            // ③ 悬浮条是否属于自家 UI 的判定改成按窗口真实矩形算，不再用「屏高 82% 以下」那种旧假设。
            layoutParams.flags = 296;
            layoutParams.width = -2;
            layoutParams.height = -2;
            layoutParams.gravity = 49;
            // 2.1.393（真机实测）：去掉文字后这条悬浮条只剩「暂停」一颗按钮，宽度收窄到正好压在屏幕顶部中间，
            // 而滴滴每页的标题栏（首页 tab 行、能源页「加油充电」、会员中心/电池页标题）恰好也在 y≈100~200，
            // 截图里能看到「暂停」直接盖住了标题、把「车主」tab 挡住。改为贴在状态栏那一行（y=2dp），
            // 状态栏的时间/信号/电量本来就不参与 OCR 与链路判据，不会撞上任何要识别的字。
            layoutParams.y = dp(2);
            this.runBarWm.addView(linearLayout, layoutParams);
            this.runBar = linearLayout;
            Logger.log(this, "已显示执行中悬浮条（只保留暂停/继续按钮，屏幕上不再显示任何文字提示）");
        } catch (Throwable th) {
            Logger.log(this, "显示执行中悬浮条失败：" + th);
        }
    }

    private void showWakeScreen() {
        try {
            Intent intent = new Intent(this, (Class<?>) WakeActivity.class);
            intent.addFlags(872415232);
            startActivity(intent);
            Logger.log(this, "无 root：已拉起点亮/解锁界面");
        } catch (Throwable th) {
            Logger.log(this, "无 root：拉起点亮/解锁界面失败 " + th);
        }
    }

    private void sleepQuietly(long j) {
        try {
            Thread.sleep(j);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String stageName() {
        return stageNameOf(this.stage);
    }

    private String stageNameOf(int i) {
        switch (i) {
            case 1:
                return "启动";
            case 2:
                return "找首页加油/充电";
            case 3:
                return "找滴滴充电";
            case 4:
                return "找我的";
            case 5:
                return "找会员中心";
            case 6:
                return "找签到";
            case 7:
                return "校验结果";
            default:
                return String.valueOf(i);
        }
    }

    private void startPulse() {
        final long j = this.taskStart;
        Thread thread = new Thread(new Runnable() {
            @Override // java.lang.Runnable
            public void run() {
                while ((CheckinAccessibilityService.this).busy) {
                    try {
                        Thread.sleep(10000L);
                        if (!(CheckinAccessibilityService.this).busy) {
                            return;
                        } else {
                            Logger.log(CheckinAccessibilityService.this, "运行心跳 " + ((System.currentTimeMillis() - j) / 1000) + " 秒");
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "checkin-pulse");
        thread.setDaemon(true);
        thread.start();
    }

    private void startShot(final ShotCallback shotCallback) {
        // 2.1.265：限流改成“真到点才判定”。原来只在排任务前算一次间隔，
        // 两条截图路径在同一 tick 里排进去时仍会连拍两次，系统直接回错误码 3。
        long wait = 600 - (System.currentTimeMillis() - this.lastShotAt);
        if (wait > 0) {
            Handler h = this.handler != null ? this.handler : new Handler(Looper.getMainLooper());
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    startShot(shotCallback);
                }
            }, wait);
            return;
        }
        this.lastShotAt = System.currentTimeMillis();
        final AtomicBoolean done = new AtomicBoolean(false);
        final ShotCallback guarded = new ShotCallback() {
            @Override
            public void onShot(Bitmap bitmap, String str) {
                if (done.compareAndSet(false, true)) {
                    shotCallback.onShot(bitmap, str);
                }
            }
        };
        try {
            takeShot(guarded);
        } catch (Throwable th) {
            if (done.compareAndSet(false, true)) {
                shotCallback.onShot(null, "截图异常：" + th);
            }
        }
        // 2.1.165：takeScreenshot 在某些状态（刚解开锁屏、系统忙）会一直不回调，而 tick 靠 ocrBusy
        // 这个开关节流，回调不来就等于整轮卡死、只剩「运行心跳」。6 秒没回调就按失败交给上层重试。
        Handler handler = this.handler != null ? this.handler : new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (done.compareAndSet(false, true)) {
                    Logger.log(CheckinAccessibilityService.this, "截图 6 秒没有回调（系统卡住），按截图失败继续");
                    shotCallback.onShot(null, "截图超时（系统没回调）");
                }
            }
        }, 6000L);
    }

    private void startWatchdog() {
        final long j = this.taskStart;
        Thread thread = new Thread(new Runnable() {
            @Override // java.lang.Runnable
            public void run() {
                while ((CheckinAccessibilityService.this).busy) {
                    try {
                        Thread.sleep(1000L);
                        if (System.currentTimeMillis() - (CheckinAccessibilityService.this).lastRotGuardAt > 10000) {
                            CheckinAccessibilityService.this.lastRotGuardAt = System.currentTimeMillis();
                            String rotNow = (CheckinAccessibilityService.this).execRootQuiet("settings get system accelerometer_rotation");
                            if (rotNow != null && !"0".equals(rotNow.trim())) {
                                (CheckinAccessibilityService.this).execRoot("settings put system accelerometer_rotation 0");
                                Logger.log(CheckinAccessibilityService.this, "运行期间发现自动旋转被打开(rot=" + rotNow.trim() + ")，已强制关闭");
                            }
                        }
                        // 2.1.384（实测 bug）：这台 vivo 上出现过进「会员中心」后整整 87 秒没有任何新帧
                        //（进程当时是 D 状态），期间 15 秒超时判定被一起冻住，恢复后滴滴已经掉到后台、连拉 5 次
                        // 都起不来，整轮报废（08:36:18~08:37:45）。这里每秒盯两件事：
                        // ① 识别是不是卡住了（ocrBusy 一直为真）；② 主循环是不是停了（lastTickAt 很久不动）。
                        long nowTick = System.currentTimeMillis();
                        boolean busyOcr = CheckinAccessibilityService.this.ocrBusy;
                        if (busyOcr && !CheckinAccessibilityService.this.ocrWatchWasBusy) {
                            CheckinAccessibilityService.this.ocrBusySince = nowTick;
                        }
                        CheckinAccessibilityService.this.ocrWatchWasBusy = busyOcr;
                        if (busyOcr && CheckinAccessibilityService.this.ocrBusySince > 0
                                && nowTick - CheckinAccessibilityService.this.ocrBusySince > 9000
                                && CheckinAccessibilityService.this.busy && !CheckinAccessibilityService.this.paused) {
                            Logger.log(CheckinAccessibilityService.this, "识别卡住 "
                                    + (nowTick - CheckinAccessibilityService.this.ocrBusySince) + "ms 没回调，丢弃这一帧重新截图");
                            CheckinAccessibilityService.this.ocrBusySince = nowTick;
                            CheckinAccessibilityService.this.ocrBusy = false;
                            final Handler hOcr = CheckinAccessibilityService.this.handler;
                            if (hOcr != null) {
                                hOcr.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (CheckinAccessibilityService.this.busy && hOcr != null) {
                                            hOcr.postDelayed(CheckinAccessibilityService.this.tick, 120L);
                                        }
                                    }
                                });
                            }
                        }
                        long lastTick = CheckinAccessibilityService.this.lastTickAt;
                        // 只在"本轮正在跑"时判卡住：本轮结束后不再出新帧，误判会把滴滴在后台反复拉起（实测 08:48:25 就误触发过）。
                        if (CheckinAccessibilityService.this.busy && !CheckinAccessibilityService.this.paused
                                && lastTick > 0 && nowTick - lastTick > 12000) {
                            Logger.log(CheckinAccessibilityService.this, "主循环卡住 " + (nowTick - lastTick)
                                    + "ms 没有出新帧，主动把滴滴拉回前台再继续");
                            CheckinAccessibilityService.this.lastTickAt = nowTick;
                            final Handler hTick = CheckinAccessibilityService.this.handler;
                            if (hTick != null) {
                                hTick.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        CheckinAccessibilityService.this.launchTarget();
                                    }
                                });
                            }
                        }
                        if (!(CheckinAccessibilityService.this).paused) {
                            long currentTimeMillis = (System.currentTimeMillis() - j) - (CheckinAccessibilityService.this).pausedAccum;
                            if (currentTimeMillis > 200000) {
                                Logger.log(CheckinAccessibilityService.this, "看门狗触发：已运行 " + (currentTimeMillis / 1000) + " 秒，强制结束");
                                (CheckinAccessibilityService.this).finish(3, "整体执行超时（" + (currentTimeMillis / 1000) + " 秒），看门狗强制结束");
                                return;
                            }
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "checkin-watchdog");
        thread.setDaemon(true);
        thread.start();
    }

    private void stashResetForRecover() {
        this.lastPageSig = "";
        this.stallTicks = 0;
        this.backOffCount = 0;
        this.scrollChargeCount = 0;
        this.ownerServiceClicked = false;
        this.homeTapCount = 0;
    }

    /** 2.1.284：局部识别（右半屏/底部右下）裁掉了左侧「常用/附近」，
     *  用同一屏顶栏的「切换加油」「搜索附近的场站」判断"这是常用|附近页"。 */
    private boolean onStationListPage(List<ScreenOcr.Word> list) {
        return findBest(list, new String[]{"切换加油"}, 0.0f, 0.14f) != null
                || findBest(list, new String[]{"搜索附近的场站"}, 0.0f, 0.18f) != null;
    }

    private void step(List<ScreenOcr.Word> list) {
        int i;
        int[] findCloseGlyph;
        int i2;
        ScreenOcr.Word findExactWord;
        String execRoot;
        this.frameWords.clear();
        if (list != null) {
            this.frameWords.addAll(list);
        }
        // 2.1.279：先复查上一步点的关闭键有没有真的关掉弹窗（关掉才写配置）
        try {
            verifyPendingPopup(this.frameWords);
        } catch (Throwable ignore) {
        }
        this.lastSignPageSeen = isSignCardPageStrong(list);
        try {
            int stepLog = flowStepOf(this.frameWords);
            if (stepLog > 0) {
                Logger.log(this, "本帧识别：第 " + stepLog + " 步页面");
            }
        } catch (Throwable th) {
        }
        // 2.1.252：坐标直通已停用。实测首跳「更多服务」有时点不开（落进站点巴士卡片），
        // 之后 3 跳都在错误页面里"合法"点下去，最后整条链走废。
        // 现在每帧都确认"当前是第几步、该点哪个坐标"，落错页能立刻发现并纠正，不再连锁。
        if (this.fastChainRunning || this.fastHop > 0) {
            this.fastChainRunning = false;
            this.fastHop = 0;
        }
        long currentTimeMillis = System.currentTimeMillis();
        if (currentTimeMillis > this.navCoolUntil && looksLikeActivityPage(list)) {
            // 2.1.188：识别到活动/广告页先按一次返回退出去（最多 2 次），不立刻杀进程重跑。
            if (this.activityBackTries < 2) {
                this.activityBackTries++;
                Logger.log(this, "识别到活动/广告页（" + ocrTitleHint(list) + "），按用户口径不按返回，直接结束滴滴进程从头重跑（第 " + this.activityBackTries + "/2 次）");
                this.navCoolUntil = System.currentTimeMillis() + 1200L;
                restartByMisTap("活动/广告页：" + ocrTitleHint(list), currentTimeMillis);
                return;
            }
            restartByMisTap("误进活动/广告页：" + ocrTitleHint(list), currentTimeMillis);
            return;
        }
        this.nextDelay = 360L;
        if (misPageGuard(list, currentTimeMillis)) {
            return;
        }
        // 2.1.169：手机上部被遮挡时，系统 zgesture 的「口袋防误触」页会抢走整屏、拦截所有触摸，
        // 锁屏键盘根本顶不出来。这种情况再点下去只会对空白处乱点，直接报清楚原因。
        if (looksLikePocketPage(list)) {
            this.pocketSeen++;
            if (this.pocketSeen <= 2) {
                Logger.log(this, "屏幕被系统「口袋防误触」页占着（手机上部被遮挡），第 " + this.pocketSeen + " 次，先点亮重试");
                wakeDisplayByActivity();
                this.nextDelay = 900L;
                return;
            }
            Logger.log(this, "手机上部持续被遮挡：系统防误触页挡住整屏，触摸全被拦截，本轮停止");
            Notifier.notify(this, 4, "手机上部被遮挡", "系统「口袋防误触」页挡住了屏幕，自动签到被拦住。请把手机从保护套/口袋/遮挡物里拿出来、露出屏幕上部，下一轮会自动重试。");
            finish(9, "手机上部被遮挡（系统「口袋防误触」页占屏），触摸被系统拦截，无法解锁与签到");
            return;
        }
        this.pocketSeen = 0;
        // 2.1.170：黑帧改用「整帧平均亮度」判定。原来按「识别条数 <= 3」判，锁屏键盘页
        // 只有十来个词、暗色页面更少，会被误判成黑帧 → 反复点亮重截，锁屏永远解不开。
        boolean blackFrame = this.lastFrameLuma >= 0f ? this.lastFrameLuma < 6f : list.size() <= 3;
        if (blackFrame) {
            int i3 = this.blackFrameRetry;
            if (i3 < 5) {
                int i4 = i3 + 1;
                this.blackFrameRetry = i4;
                if (i4 >= 2 && (execRoot = execRoot("dumpsys power | grep mWakefulness=")) != null && execRoot.contains("Dozing")) {
                    execRoot("input keyevent 224");
                    Logger.log(this, "屏幕处于 Dozing，已用 root 唤醒一次");
                    sleepQuietly(350L);
                }
                // 2.1.169：不再往黑屏上「触摸点亮」——这台机器触摸点亮会掉进系统「口袋防误触」页，
                // 整页白卡挡住锁屏键盘；改成用 WakeActivity（setTurnScreenOn）正规点亮并保亮。
                wakeDisplayByActivity();
                sleepQuietly(450L);
                Logger.log(this, "识别结果只有 " + list.size() + " 条，疑似黑帧，已用点亮界面唤醒重截（第 " + this.blackFrameRetry + " 次）");
                this.nextDelay = 450L;
                return;
            }
        } else {
            this.blackFrameRetry = 0;
        }
        // 2.1.170：本机（809）实测存在「屏幕明明是锁屏，KeyguardManager 却报未锁」的情况，
        // 此时流程会把锁屏当成滴滴页面去点坐标 → 乱点。这里补一层帧内容判定。
        boolean lockedNow = isKeyguardLocked()
                || (currentTimeMillis > this.frameLockIgnoreUntil && looksLikeKeyguardFrame(list));
        if (lockedNow) {
            acquireUnlockWakeLock();
            if (this.lockFirstSeenAt == 0) {
                this.lockFirstSeenAt = currentTimeMillis;
                this.lockEnterCount++;
                Logger.log(this, "检测到锁屏，开始自动解锁（预算 45 秒，本轮第 " + this.lockEnterCount + " 次）");
                if (this.lockEnterCount > 8) {
                    // 不把锁屏当普通页面去点坐标（那就是乱点），次数超了就带原因收工
                    Logger.log(this, "本轮判锁屏已触发 " + this.lockEnterCount + " 次，判锁屏异常，结束本轮");
                    finish(3, "锁屏判定反复触发（本轮 " + this.lockEnterCount + " 次），已停止解锁与点击操作，避免乱点。");
                    return;
                }
            }
            // 2.1.168：先把「这一帧已经识别到的数字键」当成本机键盘坐标 —— 这台机器的锁屏键盘
            // 控件树里根本没有数字节点（dump 只有 2 个 FrameLayout），节点输入永远不可能成功，
            // 能用的只有引擎读出来的字。识全 PIN 需要的数字就立刻输入，不再白等一轮截图。
            if (unlockPinByCurrentFrame(list)) {
                return;
            }
            if (currentTimeMillis - this.lockFirstSeenAt > UNLOCK_BUDGET_MS) {
                Logger.log(this, "锁屏 " + ((currentTimeMillis - this.lockFirstSeenAt) / 1000) + " 秒仍未解开，放弃本轮，交给 5 分钟后的重试");
                finish(3, "锁屏未能自动解锁（已尝试 " + this.unlockTryCount + " 次）。" + (Config.pin(this).isEmpty() ? "还没填写锁屏密码，请到 App 设置 → 锁屏解锁密码里填手机密码" : "请确认锁屏密码是 " + maskPin(Config.pin(this)) + "，或把锁屏改成滑动解锁"));
                return;
            }
            if (currentTimeMillis - this.lastUnlockTryAt > 2500) {
                this.lastUnlockTryAt = currentTimeMillis;
                this.unlockTryCount++;
                // 2.1.178：解锁成功时 unlockByA11y 会把 unlockTryCount 复位成 0，原来这里直接读字段打日志，
                // 结果日志恒为「第 0 次尝试」，看着像没尝试过。先把序号存下来，日志按真实第几次打。
                int tryNo = this.unlockTryCount;
                Logger.log(this, "屏幕锁屏中，第 " + tryNo + " 次尝试自动解锁…");
                tryUnlockKeyguard();
                // 2.1.177：唤醒界面（setTurnScreenOn + showWhenLocked）解除锁屏要 300~800ms 才落地，
                // 原来这里立刻复查、一发现还锁着就判「解锁失败」，把明明已经解开的一轮否掉。
                // 改成先给 1.5 秒宽限再看，宽限内解开就正常继续（实测 809 无 root 就是这样解开的）。
                if (waitKeyguardGone(5)) {
                    Logger.log(this, "锁屏已解开（第 " + tryNo + " 次尝试），继续签到");
                    this.lockFirstSeenAt = 0L;
                    this.frameLockIgnoreUntil = currentTimeMillis + 3000L;
                    this.unlockTryCount = 0;
                    this.settleUntil = 520 + currentTimeMillis;
                } else {
                    Notifier.notify(this, 4, "需要解锁手机", "自动签到现在被锁屏挡住了，请解锁手机，解锁后会自动继续。");
                    Logger.log(this, "自动解锁第 " + tryNo + " 次还没解开，继续重试");
                    // 2.1.177：不再断言「无 root 解不开」。809 上无 root 实测可以解开，
                    // 所以这里只按次数兜底（10 次 / 45 秒预算），到点才带原因结束，避免空转。
                    if (this.unlockTryCount >= 10) {
                        Logger.log(this, "锁屏连续 10 次仍未解开，结束本轮，交给 5 分钟后的重试");
                        finish(3, "锁屏连续 10 次没能自动解开。请确认 App 里填的锁屏密码与手机一致（" + maskPin(Config.pin(this)) + "），或把锁屏改成滑动解锁；解锁后 5 分钟内会自动重试。");
                        return;
                    }
                }
            }
            this.nextDelay = 750L;
            return;
        }
        if (checkPendingAnchor(list, currentTimeMillis)) {
            return;
        }
        if (this.stage == 2 && (findExactWord = findExactWord(list, "跳过", 0.5f, 1.0f)) != null) {
            tapWord(findExactWord, "跳过开屏广告");
            return;
        }
        if (tryLaunchDialog(list)) {
            return;
        }
        // 2.1.386（用户口径）：整屏活动浮层「免费领260度电」这类不再由这条旧路径自己点 ×，
        // 一律交回「弹窗（OCR 关按钮）」那一步处理（见 tryClosePopup / wholeScreenAdOverlayTitle）。
        {
            if (this.stage == 7 || !tryEscapeDanger(list, currentTimeMillis)) {
                String foregroundPkg = foregroundPkg();
                if (isNavigationApp(foregroundPkg) || looksLikeNavigationPage(list)) {
                    recoverFromNavigation(foregroundPkg.isEmpty() ? "导航应用" : foregroundPkg);
                    return;
                }
                // 2.1.400（用户口径）：被踢回手机桌面（launcher）且本帧没有滴滴的任何常驻词时，
                // 立刻把滴滴拉回来，不再干等「页面停留超过 15 秒」那条超时去杀进程重跑。
                if (isOwnAppForeground() || isForeignForeground(foregroundPkg) || (foregroundPkg.isEmpty() && anyOf(list, this.kwSelfPage))
                        || (isLauncherForeground() && !frameLooksLikeDidi(list))) {
                    Logger.log(this, "前台是「" + (foregroundPkg.isEmpty() ? "我方/未知" : foregroundPkg) + "」，不是滴滴，重新拉起滴滴…");
                    relaunchTargetIfStale();
                    this.nextDelay = 520L;
                    return;
                }
                int i6 = this.stage;
                // 2.1.322（用户口径）：超时口径只有一条 —— 本阶段页面停留超过 15 秒。
                // 12 秒级/25 秒级的小超时、「连续 3 次超时就收工」这一整套全部删除，改为结束滴滴进程重新开始签到流程。
                if (i6 == 7 || i6 == 1) {
                    i = i6;
                } else {
                    i = i6;
                    long j2 = this.stageEnterAt;
                    // 2.1.400：关窗后的宽限期内不判超时 —— 刚关掉弹窗那一两帧页面还在重绘，
                    // 按 15 秒口径去杀进程重跑就是「关闭成功反而终止」的直接原因。
                    boolean inGraceForTimeout = currentTimeMillis < this.postCloseGraceUntil;
                    if (!inGraceForTimeout && j2 > 0 && currentTimeMillis - j2 > PAGE_STAY_TIMEOUT_MS) {
                        // 超时把这一帧当「全部步骤再识别一次」，复核坐标与弹窗数据并写回配置，再重跑
                        auditConfigFromFrame(list, "阶段「" + stageNameOf(this.stage) + "」页面停留超过 15 秒");
                        this.backOffCount = 0;
                        timeoutRestart("阶段「" + stageNameOf(this.stage) + "」页面停留超过 15 秒没有推进", currentTimeMillis);
                        return;
                    }
                }
                int i8 = i;
                if (i8 != 7 && i8 != 6 && looksLikeOffTrackPage(list)) {
                    restartByMisTap("误进非主线页：" + ocrTitleHint(list), currentTimeMillis);
                    return;
                }
                boolean blankTick = list == null || list.isEmpty() || list.size() <= 2
                        || ocrTitleHint(list).contains("无文本");
                if (blankTick) {
                    // 2.1.266：白屏/骨架屏（页面正在渲染）不是“跑偏”，也不算“认不出页面”，
                    // 否则刚点完「充电」等页面出来的那几秒会被判成未知页，把滴滴重新拉起从首页重走。
                    this.unknownPageSince = 0L;
                } else if (guessPage(list) > 0) {
                    this.offTrackBackCount = 0;
                    this.unknownPageSince = 0L;
                } else if (this.stage != 7) {
                    // 2.1.367（用户口径）：删掉「连续 9 秒认不出页面就重拉滴滴」这条旧兜底。
                    // 超时口径只有一条：本阶段页面停留超过 15 秒 → 结束滴滴进程重新开始签到流程。
                    this.unknownPageSince = 0L;
                } else {
                    this.unknownPageSince = 0L;
                }
                int i9 = this.stage;
                if (i9 != 7 && i9 != 6 && currentTimeMillis >= this.postCloseGraceUntil && looksLikeStationDetail(list)) {
                    int i10 = this.stationDetailBackCount;
                    this.stationDetailBackCount = 0;
                    Logger.log(this, "误入充电站详情页（第 " + (i10 + 1) + " 次）；按用户口径不按返回，结束滴滴进程从头重跑");
                    restartByMisTap("误入充电站详情页", currentTimeMillis);
                    return;
                }
                // 2.1.400（用户口径）：弹窗盘点改成「每帧都问一次」。
                // 原来这段按 (阶段 × settledStageHint) 算一个键，同一阶段同一个 hint 只查一次 ——
                // 页面稳下来之后 hint 就不再变，于是同一阶段第二个、第三个弹窗全被这条键挡掉，
                // 现场表现就是「好几个页面都有弹窗，但遇到弹窗没执行关闭」。内部靠 overlayCoolUntil 防连点，
                // 帧内图形扫描本身有按帧缓存、弹窗库为空时几乎零开销，所以每帧问是安全的。
                boolean popupClosedNow = false;
                if (this.stage != 7 && this.closeCount < 8) {
                    popupClosedNow = tryClosePopup(list);
                }
                if (popupClosedNow) {
                    Logger.log(this, "弹窗盘点（" + stageName() + "）：识别到弹窗，已点关闭，接着走后面的步骤");
                    return;
                }
                if (this.stage != 7 && currentTimeMillis - this.popupNoneLogAt > 3000L) {
                    this.popupNoneLogAt = currentTimeMillis;
                    Logger.log(this, "弹窗盘点（" + stageName() + "）：没识别到弹窗，直接执行后面的步骤");
                }
                {
                    // 2.1.400：关窗后 3 秒宽限期 —— 不判卡住、不判超时重启，先把页面稳下来。
                    boolean inGrace = currentTimeMillis < this.postCloseGraceUntil;
                    if (inGrace) {
                        this.stallTicks = 0;
                        this.lastPageSig = "";
                        if (currentTimeMillis - this.graceLogAt > 1500L) {
                            this.graceLogAt = currentTimeMillis;
                            Logger.log(this, "关窗后宽限期（还剩 " + Math.max(0L, this.postCloseGraceUntil - currentTimeMillis)
                                    + "ms）：本帧不判卡住、不判超时，等页面自己稳下来");
                        }
                    } else {
                        this.postCloseGraceUntil = 0L;
                    }
                    if (frameOnlyOwnOverlay(list)) {
                        // 2.1.324（用户口径）：滴滴纯白页（整屏只剩我们的悬浮条）不参与「页面卡住」判定，
                        // 也不在这里重跑 —— 只等「页面停留超过 15 秒」那一条超时口径去结束进程重启。
                        this.stallTicks = 0;
                        this.lastPageSig = "";
                        long now1 = currentTimeMillis;
                        if (now1 - this.ownOverlayLogAt > 5000L) {
                            this.ownOverlayLogAt = now1;
                            Logger.log(this, "整屏只有自家悬浮条（" + stageNameOf(this.stage) + "），按白页等待：不做卡住判定、不重跑，等页面停留满 15 秒超时口径重跑");
                        }
                        return;
                    }
                    if (this.stage != 6) {
                        String pageSignature = pageSignature(list);
                        if (pageSignature.equals(this.lastPageSig)) {
                            this.stallTicks++;
                        } else {
                            this.lastPageSig = pageSignature;
                            this.stallTicks = 0;
                            this.backOffCount = 0;
                        }
                        ScreenOcr.Word stallClose = (this.stallTicks >= 7 && this.stage != 7 && this.stallCloseTaps < 2) ? findCloseButton(list) : null;
                        if (stallClose != null) {
                            this.stallCloseTaps++;
                            this.stallTicks = 0;
                            Logger.log(this, "页面卡住（第 " + this.stallCloseTaps + "/2 次），屏上认到「" + stallClose.text + "」先点掉");
                            tapWord(stallClose, "卡点兜底：关闭弹窗");
                            this.closeCount++;
                            this.stageStart = currentTimeMillis;
                            this.nextDelay = 560L;
                            return;
                        }
                        if (this.stallTicks >= 14) {
                            this.stallTicks = 0;
                            this.stallCloseTaps = 0;
                            int i12 = this.backOffCount;
                            this.backOffCount = 0;
                            this.lastPageSig = "";
                            Logger.log(this, "页面连续 14 次没有变化，停在「" + stageNameOf(this.stage) + "」；按用户口径不按返回，结束滴滴进程从头重跑");
                            restartByMisTap("页面卡住不动：" + stageNameOf(this.stage), currentTimeMillis);
                            return;
                        }
                    }
                    switch (this.stage) {
                        case 1:
                            this.stage = 2;
                            this.stageStart = currentTimeMillis;
                            doOwner(list, currentTimeMillis);
                            return;
                        case 2:
                            doOwner(list, currentTimeMillis);
                            return;
                        case 3:
                            doCharge(list, currentTimeMillis);
                            return;
                        case 4:
                            doMine(list, currentTimeMillis);
                            return;
                        case 5:
                            doMember(list, currentTimeMillis);
                            return;
                        case 6:
                            doSign(list, currentTimeMillis);
                            return;
                        case 7:
                            doVerify(list, currentTimeMillis);
                            return;
                        default:
                            finish(3, "未知阶段 " + this.stage);
                            return;
                    }
                }
            }
        }
    }

    private void submitKeyguard() {
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        AccessibilityNodeInfo findUnlockConfirm = rootInActiveWindow == null ? null : findUnlockConfirm(rootInActiveWindow);
        if (findUnlockConfirm != null) {
            Logger.log(this, "点解锁确认键（节点）");
            performClick(findUnlockConfirm);
            sleepQuietly(650L);
        } else {
            if (this.a11yConfirmPt == null) {
                sleepQuietly(500L);
                return;
            }
            Logger.log(this, "点解锁确认键 @" + this.a11yConfirmPt[0] + "," + this.a11yConfirmPt[1]);
            int[] iArr = this.a11yConfirmPt;
            tap(iArr[0], iArr[1]);
            sleepQuietly(650L);
        }
    }

    private void succeedAndShot(int i, String str) {
        // 2.1.253：门禁。只有走到签到阶段（找签到/校验）才允许判「今天已经签过了」。
        // 实测有轮次在阶段 2（找车主分类）就误判收工，记录里还没有截图，等于白跑一轮。
        if (i == 2 && str != null && str.contains("已经签过了") && this.stage != 6 && this.stage != 7) {
            Logger.log(this, "拦下误判：当前停在「" + stageNameOf(this.stage) + "」不是签到阶段，忽略「今天已经签过了」，继续走流程");
            return;
        }
        // 2.1.254：把每次判收工的来源打出来（结果 + 阶段 + 调用点），用于定位"半路误判已签到"。
        String where = "?";
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            where = st.length > 1 ? (st[1].getMethodName() + ":" + st[1].getLineNumber()) : "?";
        } catch (Throwable ignored) {
        }
        // 2.1.354（修「会员中心反复判收工」）：原来截图收尾要进行 2~3 秒（对齐 + 截图 + 裁剪 + 存图），
        // 这期间 tick 每帧还会再进 doSign 判一次收工，日志里就是连打 2~3 条「判收工」，
        // 白烧 2 帧 OCR（实测 04:24:20/21/21 连打三次，多花约 5 秒）。
        // 现在收尾一开始就直接返回，既不重复判、也不重复打日志。
        if (this.shotPending) {
            this.nextDelay = 250L;
            return;
        }
        Logger.log(this, "判收工：结果=" + str + " ｜ 阶段=" + stageNameOf(this.stage) + " ｜ 调用点=" + where);
        this.shotPending = true;
        shootAfterAlign(i, str, 0);
    }

    private void swipeOnKeyguard() {
        try {
            int i = realScreen()[0];
            int i2 = realScreen()[1];
            Path path = new Path();
            path.moveTo(i * 0.5f, i2 * 0.85f);
            path.lineTo(i * 0.5f, i2 * 0.25f);
            Logger.log(this, "锁屏上滑（露出密码键盘）" + (dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0L, 320L)).build(), null, null) ? "已发送" : "被系统拒绝"));
            sleepQuietly(380L);
        } catch (Throwable th) {
            Logger.log(this, "锁屏上滑失败：" + th);
        }
    }

    private void takeShot(final ShotCallback shotCallback) {
        takeScreenshot(0, getMainExecutor(), new AccessibilityService.TakeScreenshotCallback() {
            @Override // android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
            public void onFailure(int i) {
                shotCallback.onShot(null, "截图失败，错误码 " + i);
            }

            @Override // android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
            public void onSuccess(AccessibilityService.ScreenshotResult screenshotResult) {
                try {
                    Bitmap wrapHardwareBuffer = Bitmap.wrapHardwareBuffer(screenshotResult.getHardwareBuffer(), screenshotResult.getColorSpace());
                    if (wrapHardwareBuffer == null) {
                        shotCallback.onShot(null, "截图解码为空");
                    } else {
                        shotCallback.onShot(wrapHardwareBuffer.copy(Bitmap.Config.ARGB_8888, false), null);
                    }
                } catch (Throwable th) {
                    shotCallback.onShot(null, "截图转换失败：" + th);
                }
            }
        });
    }

    /** 2.1.300：按坐标找最内层可点击节点并 ACTION_CLICK。
     *  实测这台机上「合成手势」在页面切换/骨架屏阶段会被吞（点 3~6 次页面不动），
     *  而同一坐标走控件 ACTION_CLICK 一次就进 —— 所以所有点击都先走节点、节点点不到再退回合手势。
     *  触点坐标本身仍然只来自「本帧文字识别」或「配置里的坐标」，不改链路、不改坐标口径。 */
    private boolean clickNodeAt(int x, int y, String label) {
        try {
            android.view.accessibility.AccessibilityNodeInfo best = findClickableNodeAt(x, y);
            if (best == null) {
                return false;
            }
            boolean ok = best.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            if (ok) {
                Logger.log(this, "按坐标点到控件节点（" + label + "）并用 ACTION_CLICK 点击成功");
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 2.1.361：这个坐标上到底有没有可点控件（只查不点），用来判断控件树是否已经跟上。 */
    private boolean nodeClickableAt(int x, int y) {
        return findClickableNodeAt(x, y) != null;
    }

    private android.view.accessibility.AccessibilityNodeInfo findClickableNodeAt(int x, int y) {
        try {
            int[] scr = realScreen();
            android.view.accessibility.AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return null;
            }
            java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            android.view.accessibility.AccessibilityNodeInfo best = null;
            int bestArea = Integer.MAX_VALUE;
            int guard = 0;
            android.graphics.Rect r = new android.graphics.Rect();
            while (!q.isEmpty() && guard++ < 4000) {
                android.view.accessibility.AccessibilityNodeInfo n = q.poll();
                if (n == null) {
                    continue;
                }
                int count = n.getChildCount();
                for (int k = 0; k < count; k++) {
                    android.view.accessibility.AccessibilityNodeInfo c = n.getChild(k);
                    if (c != null) {
                        q.add(c);
                    }
                }
                if (!n.isClickable()) {
                    continue;
                }
                n.getBoundsInScreen(r);
                if (x < r.left || x > r.right || y < r.top || y > r.bottom) {
                    continue;
                }
                int area = r.width() * r.height();
                // 整屏/半个屏大的容器节点不能当点击目标（点下去等于点空白）
                if (area > 0 && area < bestArea && area < (long) scr[0] * scr[1] * 0.45f) {
                    bestArea = area;
                    best = n;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean tap(int i, int i2) {
        try {
            Path path = new Path();
            path.moveTo(i, i2);
            return dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0L, 100L)).build(), null, null);
        } catch (Throwable th) {
            Logger.log(this, "坐标点击失败：" + th);
            return false;
        }
    }

    /** 2.1.220：本帧是否足以确认「能源选择页」真的在屏上（而不是还在渲染 / 已滑到别的页）。 */
    private boolean energyCardFrameReady(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        if (findExactWord(list, "加油充电", 0.0f, 0.14f) == null) {
            return false;
        }
        if (findChargeCardLabel(list) != null) {
            return true;
        }
        if (findExactWord(list, "切换加油", 0.0f, 0.25f) != null) {
            return true;
        }
        if (findBest(list, new String[]{"充电就是快", "加油真便宜"}, 0.0f, 1.0f) != null) {
            return true;
        }
        ScreenOcr.Word wA = findExactWord(list, "加油", 0.0f, 0.3f);
        ScreenOcr.Word wC = findExactWord(list, "充电", 0.0f, 0.3f);
        return wA != null && wC != null;
    }

    private boolean tapEnergyChargeCard(String str, ScreenOcr.Word word, List<ScreenOcr.Word> frame) {
        ArrayList arrayList;
        AccessibilityNodeInfo accessibilityNodeInfo;
        int i = realScreen()[0];
        int i2 = realScreen()[1];
        int[] pxCfg = CoordBook.getPx(this, A_ENERGY_CHARGE, i, i2);
        if (pxCfg != null) {
            // 2.1.293（用户口径）：首次 OCR 学到坐标后，这一步一律只读配置坐标直点，不再识别、不加等待
            Logger.log(this, str + "：按本机配置坐标直点「充电就是快」（不识别）@" + pxCfg[0] + "," + pxCfg[1]);
            markChainMode("充电", "坐标");
            beginAnchorCheck(A_ENERGY_CHARGE, 3, 3);
            tapPoint(pxCfg[0], pxCfg[1], str);
            return true;
        }
        if (word != null && frame != null && energyCardFrameReady(frame)) {
            // 2.1.293：首次安装这一轮用文字识别定位置，并写入本机配置，后续就不再识别
            CoordBook.putPx(this, A_ENERGY_CHARGE, word.centerX(), word.centerY(), i, i2, word.text);
            Logger.log(this, str + "：首次文字识别取坐标：「" + word.text + "」@" + word.centerX() + "," + word.centerY() + "，已写入配置，下次直接读坐标");
            markChainMode("充电", "文字识别");
            beginAnchorCheck(A_ENERGY_CHARGE, 3, 3);
            tapWord(word, str);
            return true;
        }
        int[] px = CoordBook.getPx(this, A_ENERGY_CHARGE, i, i2);
        if (px != null) {
            // 2.1.220：这一屏还没认出「能源选择页」的卡片（页面还在渲染、本帧只剩标题）时，
            // 不许按旧坐标盲点 —— 盲点就会点进「充电站列表」，表现为反复进入、乱点。
            if (frame == null || !energyCardFrameReady(frame)) {
                Logger.log(this, str + "：这一帧还没认出能源选择页的充电卡片，先不按旧坐标点，等下一帧");
                return false;
            }
            Logger.log(this, str + "：按本机已学坐标点 @" + px[0] + "," + px[1]);
            markChainMode("充电", "坐标");
            beginAnchorCheck(A_ENERGY_CHARGE, 3, 3);
            tapPoint(px[0], px[1], str);
            return true;
        }
        if (word != null) {
            Logger.log(this, str + "：识别到卡片文字「" + word.text + "」@" + word.centerX() + "," + word.centerY() + "，已记住");
            CoordBook.putPx(this, A_ENERGY_CHARGE, word.centerX(), word.centerY(), i, i2, word.text);
            beginAnchorCheck(A_ENERGY_CHARGE, 3, 3);
            tapWord(word, str);
            return true;
        }
        AccessibilityNodeInfo rootInActiveWindow = getRootInActiveWindow();
        if (rootInActiveWindow != null) {
            ArrayList arrayList2 = new ArrayList();
            collectNodes(rootInActiveWindow, arrayList2, 0);
            Rect rect = new Rect();
            AccessibilityNodeInfo accessibilityNodeInfo2 = null;
            int i3 = 0;
            for (Object __o5 : arrayList2) {
                AccessibilityNodeInfo accessibilityNodeInfo3 = (AccessibilityNodeInfo) __o5;
                if (accessibilityNodeInfo3 == null) {
                    arrayList = arrayList2;
                    accessibilityNodeInfo = rootInActiveWindow;
                } else if (accessibilityNodeInfo3.isClickable()) {
                    accessibilityNodeInfo3.getBoundsInScreen(rect);
                    if (rect.isEmpty()) {
                        arrayList = arrayList2;
                        accessibilityNodeInfo = rootInActiveWindow;
                    } else {
                        arrayList = arrayList2;
                        accessibilityNodeInfo = rootInActiveWindow;
                        if (rect.width() * rect.height() <= i * i2 * 0.55f && rect.centerX() >= i * 0.5f && rect.centerY() >= i2 * 0.18f && rect.centerY() <= i2 * 0.55f && rect.width() >= i * 0.3f && rect.height() >= i2 * 0.1f) {
                            int width = rect.width() * rect.height();
                            if (width > i3) {
                                i3 = width;
                                accessibilityNodeInfo2 = accessibilityNodeInfo3;
                            }
                            rootInActiveWindow = accessibilityNodeInfo;
                            arrayList2 = arrayList;
                        }
                    }
                } else {
                    arrayList = arrayList2;
                    accessibilityNodeInfo = rootInActiveWindow;
                }
                rootInActiveWindow = accessibilityNodeInfo;
                arrayList2 = arrayList;
            }
            if (accessibilityNodeInfo2 != null) {
                accessibilityNodeInfo2.getBoundsInScreen(rect);
                Logger.log(this, str + "：按无障碍卡片节点点 @" + rect.centerX() + "," + rect.centerY());
                CoordBook.putPx(this, A_ENERGY_CHARGE, rect.centerX(), rect.centerY(), i, i2, "能源选择卡片");
                markChainMode("充电", "文字识别");
                beginAnchorCheck(A_ENERGY_CHARGE, 3, 3);
                tap(rect.centerX(), rect.centerY());
                return true;
            }
        }
        requestEnergyPageOcr();
        Logger.log(this, str + "：这一帧没认出「充电」卡片，原地等下一帧，不乱点");
        this.nextDelay = 300L;
        return false;
    }

    private boolean tapMineTab(List<ScreenOcr.Word> list) {
        if (list == null) {
            return false;
        }
        int i = realScreen()[1];
        ScreenOcr.Word word = null;
        for (ScreenOcr.Word word2 : list) {
            if (word2.text != null) {
                String trim = word2.text.replace(" ", "").trim();
                if (trim.endsWith("我的") && trim.length() <= 6 && word2.centerY() >= i * 0.6f && (word == null || word2.centerY() > word.centerY())) {
                    word = word2;
                }
            }
        }
        if (word == null) {
            return false;
        }
        Logger.log(this, "抓券：点底部「我的」@" + word.centerX() + "," + word.centerY());
        this.actedThisPass = true;
        tap(word.centerX(), word.centerY());
        return true;
    }

    /** 2.1.196：给整屏算一个粗哈希（24x48 灰度抽样），用来判断「这一帧和上一帧像素是否完全一致」。 */
    private long frameHash(Bitmap bitmap) {
        try {
            int w = 24;
            int h = 48;
            Bitmap small = Bitmap.createScaledBitmap(bitmap, w, h, false);
            int[] px = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            if (small != bitmap) {
                small.recycle();
            }
            long hash = 1125899906842597L;
            for (int p : px) {
                hash = (hash * 31) + (long) ((p & 0xF0F0F0F0) | (p >>> 24));
            }
            return hash;
        } catch (Throwable th) {
            return System.nanoTime();
        }
    }

    /** 2.1.317（用户口径）：底层逻辑里没有的步骤，一律不许点。
     *  「更多服务」「车主服务」「未使用」筛选、「签到有礼」「会员卡」「领券/领取福利」都不在
     *  加油/充电 → 充电 → 我的 → 会员中心 → 返回 → 优惠券 这条链路上，
     *  任何点击目标命中它们就当场拦掉、不点、日志留痕，杜绝以后再冒出来。 */
    private boolean isOffChainClickTarget(String label, String targetText) {
        String s = ((label == null ? "" : label) + " " + (targetText == null ? "" : targetText))
                .replace(" ", "").replace("\u3000", "");
        if (s.isEmpty()) {
            return false;
        }
        String[] off = new String[]{"更多服务", "车主服务", "未使用", "签到有礼", "会员卡",
                "领券", "领取福利", "滴滴有礼", "全部收下", "一键收下", "领取免单"};
        for (int i = 0; i < off.length; i++) {
            if (s.contains(off[i])) {
                return true;
            }
        }
        return false;
    }

    private void tapPoint(int i, int i2, String str) {
        tapPoint(i, i2, str, false);
    }

    /**
     * 2.1.394（用户口径，提速）：底栏「我的」这一下改走真实手势，不再先 ACTION_CLICK 控件节点。
     * 依据：三段真机日志里「我的」用节点 ACTION_CLICK 点下去 100% 被吞（页面仍停站列表，只能等
     * 4 秒补点窗口再点一次），而同一坐标的合手势补点 100% 生效 —— 说明滴滴底栏 tab 不吃节点点击。
     * 只改注入通道（手势 / 节点点击），坐标来源、链路、判定全部不变。
     */
    private void tapPoint(int i, int i2, String str, boolean gestureFirst) {
        long currentTimeMillis = System.currentTimeMillis();
        if (isOffChainClickTarget(str, null)) {
            Logger.log(this, "链路外点击已拦截：「" + str + "」不在底层逻辑里，这一下不点 @" + i + "," + i2);
            this.nextDelay = 300L;
            return;
        }
        // 2.1.261：识别框中心偶尔越过屏宽/屏高（框被右边缘裁掉），点出去是空点。
        // 这里只把越界的坐标收进屏内 8px，不改识别结果、不改任何存档坐标。
        int[] scr = realScreen();
        int cx = i;
        int cy = i2;
        if (cx < 8) {
            cx = 8;
        }
        if (cy < 8) {
            cy = 8;
        }
        if (cx > scr[0] - 8) {
            cx = scr[0] - 8;
        }
        if (cy > scr[1] - 8) {
            cy = scr[1] - 8;
        }
        if (cx != i || cy != i2) {
            Logger.log(this, "识别坐标（" + i + "," + i2 + "）越出屏幕 " + scr[0] + "×" + scr[1] + "，收到屏内 " + cx + "," + cy + " 再点");
            i = cx;
            i2 = cy;
        }
        // 2.1.381：悬浮条恢复可触摸后，若链路落点正好压在它身上，会先被它吃掉。
        // 不猜、不改任何存档坐标：只在这一次点击时把落点挪到悬浮条下沿再往下 24px（同一元素的下方仍是可点区）。
        if (insideRunBar(i, i2)) {
            try {
                int[] loc = new int[2];
                this.runBar.getLocationOnScreen(loc);
                int shifted = loc[1] + this.runBar.getHeight() + dp(24);
                Logger.log(this, "落点（" + i + "," + i2 + "）压在自家悬浮条上，这次改点它下沿 " + i + "," + shifted + "（只影响这一下，坐标配置不动）");
                i2 = shifted;
            } catch (Throwable ignored) {
            }
        }
        String foregroundPkg = foregroundPkg();
        if (!foregroundPkg.isEmpty() && !foregroundPkg.equals(this.pkg) && (foregroundPkg.equals(getPackageName()) || foregroundPkg.contains("launcher"))) {
            Logger.log(this, "点「" + str + "」前前台还是「" + foregroundPkg + "」，这次点击取消，先把滴滴拉到前台");
            relaunchTargetIfStale();
            this.nextDelay = 600L;
            return;
        }
        if (i == this.lastTapX && i2 == this.lastTapY && currentTimeMillis - this.lastTapAt < 1500) {
            this.nextDelay = 380L;
            return;
        }
        this.lastTapX = i;
        this.lastTapY = i2;
        this.lastTapAt = currentTimeMillis;
        this.lastFrameCacheOk = false;
        this.stablePendFrames = 0;
        if (this.lastFrame != null) {
            this.tapFrameHash = frameHash(this.lastFrame);
            this.tapFrameHashAt = currentTimeMillis;
            this.tapFrameHashOk = true;
        } else {
            this.tapFrameHashOk = false;
        }
        Logger.log(this, "点击" + str + " @" + i + "," + i2);
        this.actedThisPass = true;
        if (gestureFirst) {
            // 2.1.394：底栏 tab（「我的」）不走节点 ACTION_CLICK，直接发真实手势（实测这一下必生效）
            Logger.log(this, "这一下按真实手势发（底栏 tab 不吃节点点击，2.1.394 提速）");
            tap(i, i2);
            long humanDelay0 = humanDelay();
            this.nextDelay = humanDelay0;
            this.settleUntil = currentTimeMillis + humanDelay0;
            Logger.log(this, "等页面切换 " + humanDelay0 + "ms");
            return;
        }
        // 2.1.300：这台机上「合成手势」在骨架屏/页面切换阶段会被吞（同一坐标点 3~6 次页面不动），
        // 而 adb input tap 能点动、控件 ACTION_CLICK 也能点动 —— 说明是注入通道的问题，不是坐标错。
        // 所以所有点击先按坐标找可点击控件节点、用 ACTION_CLICK 点一次；找不到节点才退回合手势。
        // 坐标来源没变（本帧文字识别 / 配置坐标），链路也没有多一步。
        boolean nodeClicked = clickNodeAt(i, i2, str);
        if (!nodeClicked) {
            Logger.log(this, "这一下没找到可点控件节点（控件树还没跟上），退回合手势点击，只点 1 次不补点");
            tap(i, i2);
        }
        long humanDelay = humanDelay();
        this.nextDelay = humanDelay;
        this.settleUntil = currentTimeMillis + humanDelay;
        Logger.log(this, "等页面切换 " + humanDelay + "ms");
    }

    /**
     * 2.1.320（用户口径）：「我的」这两下要强制连续点两次 —— 点完第一下立刻再来一下，
     * 中间不做页面判定、不加等待延时。坐标只来自本机配置（不识别）。
     * 第二下走原始手势发出，并先清掉「同一坐标 1.5 秒内去重」的记忆，保证两下真的都点出去。
     */
    /** 2.1.169：点亮屏幕不再用「触摸黑屏」——改走 WakeActivity（setTurnScreenOn + 保亮）。 */
    private void wakeDisplayByActivity() {
        long currentTimeMillis = System.currentTimeMillis();
        if (currentTimeMillis - this.lastWakeActivityAt < 2500) {
            return;
        }
        this.lastWakeActivityAt = currentTimeMillis;
        showWakeScreen();
    }

    private long lastWakeActivityAt;

    /** 2.1.169：系统「口袋防误触」页（手机上部被遮挡时 zgesture 抢走整屏、触摸全被拦截）。 */
    private boolean looksLikePocketPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ScreenOcr.Word word : list) {
            if (word == null || word.text == null) {
                continue;
            }
            String trim = word.text.replace(" ", "").replace("\u3000", "").trim();
            if (trim.contains("防误触") || trim.contains("请勿遮挡") || trim.contains("遮挡手机")) {
                return true;
            }
        }
        return false;
    }

    private void tapScreenToWake() {
        // 2.1.169：这条路已经废弃——黑屏上点一下不会点亮屏幕（实测 809 上点完仍是黑帧），
        // 反而会在传感器被遮挡时把系统「口袋防误触」页拽到前台挡住锁屏键盘。
        wakeDisplayByActivity();
    }

    private void tapWord(ScreenOcr.Word word, String str) {
        if (word == null) {
            return;
        }
        if (isOffChainClickTarget(str, word.text)) {
            Logger.log(this, "链路外点击已拦截：「" + str + " / " + word.text + "」不在底层逻辑里，这一下不点");
            this.nextDelay = 300L;
            return;
        }
        int centerX = word.centerX();
        int centerY = word.centerY();
        long currentTimeMillis = System.currentTimeMillis();
        if (centerX == this.lastTapX && centerY == this.lastTapY && currentTimeMillis - this.lastTapAt < 1500) {
            this.nextDelay = 380L;
            return;
        }
        this.lastTapX = centerX;
        this.lastTapY = centerY;
        this.lastTapAt = currentTimeMillis;
        Logger.log(this, "点击" + str + "：\"" + word.text + "\" @" + centerX + "," + centerY);
        this.actedThisPass = true;
        tap(centerX, centerY);
        long humanDelay = humanDelay();
        this.nextDelay = humanDelay;
        this.settleUntil = currentTimeMillis + humanDelay;
        Logger.log(this, "等页面切换 " + humanDelay + "ms");
    }

    private void togglePause() {
        long currentTimeMillis = System.currentTimeMillis();
        if (this.paused) {
            this.paused = false;
            long j = this.pauseBeganAt;
            if (j > 0) {
                this.pausedAccum += currentTimeMillis - j;
            }
            this.pauseBeganAt = 0L;
            this.stageStart = currentTimeMillis;
            // 2.1.381：阶段停留 15 秒超时看的是 stageEnterAt，不是 stageStart。
            // 原来只重置了 stageStart，暂停 20 秒再点「继续」会立刻被判「本阶段停留超过 15 秒」，
            // 直接结束滴滴进程重跑 —— 用户看到的现象就是「一按暂停整轮就废了」。这里把两个计时一起重置。
            this.stageEnterAt = currentTimeMillis;
            this.settleUntil = 200 + currentTimeMillis;
            this.nextDelay = 360L;
            Logger.log(this, "用户点了「继续」：从第「" + stageNameOf(this.stage) + "」步接着走");
            Handler handler = this.handler;
            if (handler != null) {
                handler.removeCallbacks(this.tick);
                this.handler.post(this.tick);
            }
        } else {
            this.paused = true;
            this.pauseBeganAt = currentTimeMillis;
            Logger.log(this, "用户点了「暂停」：停在第「" + stageNameOf(this.stage) + "」步");
        }
        updateRunBar();
    }

    /**
     * 2.1.386（用户口径）：整屏活动浮层的标题识别 —— 只用来「让弹窗那一步知道这帧有浮层压着页面」，
     * 不再自己点 ×。判据沿用原来那条：本帧 OCR 里有 kwAdOverlay 里的词（如「免费领260度电」里的「度电」），
     * 且该词中心在屏幕上半部分（y ≤ 0.58h），下半部分的同名词多半是页面正文，不算浮层。
     */
    private String wholeScreenAdOverlayTitle(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        int h = realScreen()[1];
        int w0 = realScreen()[0];
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null || w.text.isEmpty()) {
                continue;
            }
            String t = w.text.replace(" ", "").trim();
            for (String kw : kwAdOverlay) {
                if (t.contains(kw)) {
                    if (w.centerY() <= h * 0.58f) {
                        // 2.1.393（真机实测·弹窗伪特征收紧）：站列表页里嵌着一条「免费领260度电」的横幅广告，
                        // 它的字也是这套关键词，旧判据只看「在屏幕上半部」就认成了整屏活动浮层 →
                        // 于是对一个正常站列表页去跑「弹窗关按钮」，把页面上某个 OCR 出来的 x 苍蝇字当关闭键点了，
                        // 点进了别的页面（电池长效守护），「我的」永远到不了、15 秒超时整轮重跑。
                        // 整屏浮层标题一定是「大字号 + 水平居中」的，横幅广告的字小而偏左，按这两条硬条件区分。
                        boolean bigTitle = w.height() >= h * 0.028f;
                        boolean centered = Math.abs(w.centerX() - w0 / 2f) <= w0 * 0.20f;
                        if (bigTitle && centered) {
                            return t;
                        }
                    }
                    break;
                }
            }
        }
        return null;
    }

    /** 2.1.221：只认真正的「同意 / 我已知晓」短按钮，整行协议正文（含《》、协议、勾选、阅读）一律不点。 */
    private ScreenOcr.Word findConfirmButton(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty() || this.kwConfirm == null) {
            return null;
        }
        ArrayList<ScreenOcr.Word> ok = new ArrayList<>();
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty() || t.length() > 8) {
                continue;
            }
            if (t.contains("《") || t.contains("》") || t.contains("协议") || t.contains("勾选")
                    || t.contains("阅读") || t.contains("隐私") || t.contains("权益")) {
                continue;
            }
            ok.add(w);
        }
        if (ok.isEmpty()) {
            return null;
        }
        return findBest(ok, this.kwConfirm, 0.25f, 0.95f);
    }

    /** 2.1.221：服务协议 WebView（点错会越点越深、整轮跑废）。 */
    private boolean looksLikeAgreementWebview(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int hits = 0;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "");
            if (t.contains("请您仔细阅读本协议") || t.contains("本协议") || t.contains("服务协议持续使用")) {
                hits += 1;
            }
            if (t.contains("尊敬的用户，感谢您使用")) {
                hits += 2;
            }
        }
        return hits >= 2;
    }

    /** 2.1.221：「365天电池守护」这类付费保障推广页，不是会员中心/签到页。 */
    private boolean looksLikeBatteryGuardPage(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        boolean daysGuard = false;
        boolean myGuard = false;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "");
            if (t.contains("365天电池守护") || t.contains("多买多享电池有保障")) {
                daysGuard = true;
            }
            if (t.contains("我的保障") || t.contains("当前累计保障金额")) {
                myGuard = true;
            }
        }
        return daysGuard && myGuard;
    }

    /**
     * 2.1.239：整屏「领取福利 / 立即领取」活动卡（双旦、新人礼这类）压在我的页/会员中心上时，
     * 卡片把页面压暗、页面文字还可能照常识别出来——于是按坐标点「会员中心」就会点到卡片上，
     * 等于乱点进活动页，整轮卡死。这里单独认这张卡，关闭图标一律先用图像识别（白 × 连通域）定位，
     * 认不到才按返回，绝不在卡片上盲点其它位置。
     */
    private boolean closeWelfareCard(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) return false;
        ScreenOcr.Word cta = findPromoAccept(list);
        if (cta == null) return false;
        boolean hint = false;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null || w.text.isEmpty()) continue;
            if (w.centerY() >= cta.centerY()) continue;
            String t = w.text.replace(" ", "");
            if (t.contains("福利") || t.contains("券包") || t.contains("抵扣") || t.contains("礼")) {
                hint = true;
                break;
            }
        }
        if (!hint) return false;
        int wpx = realScreen()[0];
        int ctaBottom = cta.centerY() + cta.height() / 2;
        int[] g = findCloseGlyphCached(this.lastFrame);
        if (g == null || g[1] <= ctaBottom + 4 || Math.abs(g[0] - cta.centerX()) > wpx * 0.22f) {
            // 认不到关闭图标就什么都不点：宁可这一帧放过，也不能点到卡片上的「领取福利」进活动页
            Logger.log(this, "福利活动卡：「" + cta.text + "」在屏上，但图像识别没定位到关闭图标，本帧不点");
            return false;
        }
        Logger.log(this, "福利活动卡：「" + cta.text + "」盖住页面，图像识别到关闭图标 @" + g[0] + "," + g[1] + "，点掉后继续");
        tap(g[0], g[1]);
        this.closeCount++;
        afterPopupClosed();
        return true;
    }

    /**
     * 2.1.400（用户口径）：关掉一次弹窗之后必须「接着走后面的步骤」，不许掉进重启。
     * 原来关窗只把 stageStart 重置，但卡住计数（stallTicks/lastPageSig）、认不出页面的计时、
     * 误触返回次数、站详情计数全都留着上一帧的脏值 —— 关窗后紧接着那一帧往往还是半渲染帧，
     * 于是立刻被判「跑偏/卡住」，下一秒就是「页面停留超过 15 秒 → 结束滴滴进程重跑」，
     * 现场表现就是用户说的「一次关闭成功后流程终止并重启」。
     * 这里统一做三件事：①冷却 700ms 防同帧连点；②清空所有卡住/跑偏的脏计数；③给 3 秒宽限期，
     * 宽限期内不判卡住、不判超时重启，让页面自己稳下来再判。
     */
    private void afterPopupClosed() {
        long now = System.currentTimeMillis();
        this.stageStart = now;
        this.nextDelay = 520L;
        this.overlayCoolUntil = now + 700L;
        this.postCloseGraceUntil = now + 3000L;
        this.stallTicks = 0;
        this.lastPageSig = "";
        this.unknownPageSince = 0L;
        this.backOffCount = 0;
        this.stationDetailBackCount = 0;
        this.popupCheckedKey = Integer.MIN_VALUE;
    }

    /** 2.1.273：弹窗签名 —— 取弹窗里最靠上、长度 3~16、不是页面常驻词的标题行前 10 字。 */
    /**
     * 2.1.313（用户口径）：流程超时的「全量复核」。
     * 用当前这一帧的整屏 OCR 结果（等于把全部步骤再整屏识别一次），逐条核对坐标入口与弹窗数据：
     * 本帧认出哪个入口，就按本帧位置更新那条配置；认不出的条目配置不动。
     * 只写配置、只关弹窗，不点任何链路外的步骤。
     */
    private void auditConfigFromFrame(List<ScreenOcr.Word> list, String why) {
        if (list == null || list.isEmpty()) {
            Logger.log(this, "【全量复核】触发（" + why + "）：本帧没识别出文字，配置不动");
            return;
        }
        int[] rs = realScreen();
        int w = rs[0];
        int h = rs[1];
        StringBuilder sb = new StringBuilder();
        // 2.1.378（用户口径）：全量复核只做「补学」——某个入口从来没学过才按本帧补一条；
        // 已经学过的坐标一律不再覆写（否则同一台机器上坐标会在一轮轮之间被本帧抖动来回改，
        // 违背「首次识别一次写配置、之后每轮只读配置」的底层逻辑）。
        ScreenOcr.Word fuel = findHomeFuel(list);
        if (fuel != null) {
            int[] oldFuel = CoordBook.getPx(this, A_HOME_FUEL, w, h);
            if (oldFuel == null) {
                CoordBook.putPx(this, A_HOME_FUEL, fuel.centerX(), fuel.centerY(), w, h, fuel.text);
                sb.append(" 加油/充电@").append(fuel.centerX()).append(",").append(fuel.centerY()).append("(补学)");
            } else {
                sb.append(" 加油/充电@").append(oldFuel[0]).append(",").append(oldFuel[1]).append("(每帧节点取点,不复核)");
            }
        }
        ScreenOcr.Word card = findChargeCardLabel(list);
        if (card != null) {
            int[] oldCharge = CoordBook.getPx(this, A_ENERGY_CHARGE, w, h);
            if (oldCharge == null) {
                CoordBook.putPx(this, A_ENERGY_CHARGE, card.centerX(), card.centerY(), w, h, card.text);
                sb.append(" 充电@").append(card.centerX()).append(",").append(card.centerY()).append("(补学)");
            } else {
                sb.append(" 充电@").append(oldCharge[0]).append(",").append(oldCharge[1]).append("(只读,不复核)");
            }
        }
        // 2.1.338（用户口径）：「我的」只认图标参考图对照来的中心点，全量复核不得用文字坐标覆写它。
        int[] mineCfg = CoordBook.getPx(this, A_CHARGE_MINE, w, h);
        sb.append(" 我的@").append(mineCfg == null ? "未学" : (mineCfg[0] + "," + mineCfg[1] + "(图标识别,不复核)"));
        ScreenOcr.Word coupon = findExactWord(list, "优惠券", 0.0f, 1.0f);
        if (coupon != null) {
            int[] oldCoupon = CoordBook.getPx(this, A_COUPON_ENTRY, w, h);
            if (oldCoupon == null) {
                CoordBook.putPx(this, A_COUPON_ENTRY, coupon.centerX(), coupon.centerY(), w, h, coupon.text);
                sb.append(" 优惠券@").append(coupon.centerX()).append(",").append(coupon.centerY()).append("(补学)");
            } else {
                sb.append(" 优惠券@").append(oldCoupon[0]).append(",").append(oldCoupon[1]).append("(只读,不复核)");
            }
        }
        // 2.1.377（用户口径）：「会员中心」坐标只由它自己那一步在本机页面上学到、写一次配置；
        // 全量复核一律不许用任何比例/固定值覆写它（这正是之前会员中心被写成 55.3%/60.5% 点空、卡满 15 秒重跑的原因）。
        int[] mmCfg = CoordBook.getPx(this, A_MINE_MEMBER, w, h);
        sb.append(" 会员中心@").append(mmCfg == null ? "未学" : (mmCfg[0] + "," + mmCfg[1] + "(本机取点,不复核)"));
        Logger.log(this, "【全量复核】触发（" + why + "）：本帧 " + list.size() + " 条文字，配置已按本帧复核 →" + sb);
        if (popupEvidenceOnFrame(list)) {
            boolean closed = tryClosePopup(list);
            Logger.log(this, "【全量复核】本帧有明确关闭证据，尝试关闭弹窗：" + (closed ? "已点关闭" : "没认出可点的关闭键，不动"));
        }
    }

    private String popupSig(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return isScreenDimmed() ? ("dim@" + frameSigHash()) : ("blank@" + frameSigHash());
        }
        int h = realScreen()[1];
        String best = null;
        float bestY = Float.MAX_VALUE;
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.length() < 3 || t.length() > 16 || isCloseWordText(t)) {
                continue;
            }
            if (t.contains("签到") || t.contains("会员") || t.contains("充电") || t.contains("加油")
                    || t.contains("优惠券") || t.equals("我的") || t.contains("加油充电")) {
                continue;
            }
            // 2.1.339（用户口径）：主线页的常驻词（顶部导航、底部标签、搜索框、扫一扫…）一律不许当弹窗签名，
            // 之前「扫一扫」「武汉>」「美景天城D栋」就是这么被学进弹窗库的。
            if (isMainPageWord(t)) {
                continue;
            }
            // 2.1.279：本软件自己的提示语（悬浮窗/无障碍引导）不能当作弹窗特征，否则会把桌面上的
            // 自家文案学成弹窗签名，下一轮拿着错误签名去点无关位置。
            // 2.1.324（用户口径）：把「执行中 暂停」这条自家悬浮条也彻底排掉 —— 它曾被学成弹窗签名
            // 「执行中暂停 → 关闭键 @600,291」，之后每帧都拿这条记录去点 (600,291)，属于链路外点击。
            if (isOwnOverlayText(t)) {
                continue;
            }
            if (w.centerY() < h * 0.04f || w.centerY() > h * 0.5f) {
                continue;
            }
            if (w.centerY() < bestY) {
                bestY = w.centerY();
                best = t;
            }
        }
        if (best == null) {
            return isScreenDimmed() ? ("dim@" + frameSigHash()) : ("blank@" + frameSigHash());
        }
        // 2.1.304：签名里去掉数字与标点，广告标题上的日期/编号每天都变，留着就会认不出以前的记录
        String norm = best.replaceAll("[0-9０-９\\p{Punct}·•、,，。.！!？?（）()\\[\\]【】]", "");
        if (norm.length() < 3) {
            norm = best;
        }
        return norm.length() > 10 ? norm.substring(0, 10) : norm;
    }

    /** 2.1.339：滴滴主线页面的常驻文案，永远不能当弹窗签名。 */
    private boolean isMainPageWord(String t) {
        if (t == null) {
            return true;
        }
        String s = t.replace(" ", "").replace("\u3000", "").trim();
        String[] fixed = {"出行", "送货", "旅行", "车主", "首页", "消息", "行程", "我的", "扫一扫", "乘车码",
                "切换加油", "常用", "附近", "地图", "搜索附近的场站", "距离最近", "返回", "定位",
                "立即选车", "选择用车时间", "输入目的地", "输入目地", "预约打车", "接送机", "包时用车",
                "帮你叫车", "偏好设置", "特价拼车", "顺风车", "代驾", "滴滴宠物", "快送跑腿", "酒店",
                "更多服务", "打车", "站点巴士", "会员中心", "充电会员", "立即续费", "持有会员"};
        for (String f : fixed) {
            if (s.equals(f) || s.contains(f)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 2.1.324（用户口径）：本软件自己的悬浮条 / 引导提示语，永远不能当弹窗签名、也不能当弹窗去关。
     * 「执行中 暂停」这条跑动悬浮条就是被学脏过的那条。
     */
    private boolean isOwnOverlayText(String t) {
        if (t == null) {
            return false;
        }
        String s = t.replace(" ", "").replace("\u3000", "").trim();
        if (s.isEmpty()) {
            return false;
        }
        return s.contains("执行中") || s.contains("暂停") || s.contains("点此") || s.contains("签到助手")
                || s.contains("无障碍") || s.contains("未开启") || s.contains("自动签到") || s.contains("机器码")
                || s.contains("识别号") || s.contains("辅助功能") || s.contains("弹窗");
    }

    /** 整屏只有我们自己的悬浮条文字、没有任何页面文字（典型就是滴滴纯白页）—— 这不是弹窗。 */
    private boolean frameOnlyOwnOverlay(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return false;
        }
        int other = 0;
        // 2.1.326：状态栏那一条（时间/电量/信号/网速）不能算「页面文字」，否则纯白页上读到
        // 「D45④」这种电量碎片就判不出白页，会按「页面卡住 14 帧」反复杀进程重跑。
        int statusBarBottom = Math.round(realScreen()[1] * 0.05f);
        for (ScreenOcr.Word w : list) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty() || isOwnOverlayText(t)) {
                continue;
            }
            if (w.centerY() < statusBarBottom) {
                continue;
            }
            other++;
        }
        return other == 0;
    }

    /** 认「关闭键文字」：只认整词，不做包含匹配（「会员中心」里含「会」之类不能算）。 */
    private boolean isCloseWordText(String t) {
        if (t == null || t.isEmpty()) {
            return false;
        }
        // 2.1.279：去掉“关闭弹窗”这种自家提示语，它曾把桌面上的自家文案当成关闭键点下去。
        String[] dict = {"×", "x", "X", "乂", "ㄨ", "✕", "✖", "✗", "关闭", "跳过", "我知道了", "知道了",
                "以后再说", "下次再说", "暂不", "暂不需要", "不再提示", "取消", "忽略",
                "跳过广告", "跳过此页", "关闭广告", "关闭此广告", "关闭页面", "残忍离开", "不感兴趣"};
        for (String d : dict) {
            if (t.equalsIgnoreCase(d)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 2.1.273（用户口径）：弹窗关闭的唯一通路 —— 认关闭键、点了、并把「弹窗签名 → 关闭键」写进配置。
     *
     * <p>顺序：① 本机弹窗关闭库里同签名的记录（必须本帧有识别证据才点，绝不按记下的坐标盲点）
     * ② 本帧 OCR 认到的关闭文字 ③ 无障碍树里的关闭节点 ④ 整屏被压暗时图像识别定位到的关闭图形（白 ×）。
     * 认到任一就点掉并学进配置，后续同类弹窗直接照配置点。</p>
     *
     * <p>四路都认不到就返回 false，由调用方结束滴滴进程从头重跑 —— 不用返回键关弹窗。</p>
     */
    /** 2.1.274：学「关闭键小图」时的像素边长（对应 1/8 缩略图上的 12px 窗口）。 */
    private static final int POPUP_TPL_PX = 96;

    // 2.1.279（用户口径）：弹窗关闭键「先点、再看弹窗是否真的关掉」，关掉了才把
    // 「签名 → 关闭键参数（文字/图形小图）+ 刚点的坐标」写进本地配置；没关掉不写，避免脏数据。
    private String pendPopupSig;
    private String pendPopupMode;
    private String pendPopupLabel;
    private String pendPopupTpl;
    private int pendPopupX;
    private int pendPopupY;
    private int pendPopupPx;
    private int pendPopupTries;
    private long pendPopupAt;
    private String pendPopupFrameSig;
    /** 2.1.290（用户口径）：第一次遇到这类弹窗时截下来的整屏样本文件名（files/popups/ 下）。 */
    private String pendPopupShot;

    private void clearPendingPopup() {
        this.pendPopupSig = null;
        this.pendPopupMode = null;
        this.pendPopupLabel = null;
        this.pendPopupTpl = null;
        this.pendPopupX = 0;
        this.pendPopupY = 0;
        this.pendPopupPx = 0;
        this.pendPopupTries = 0;
        this.pendPopupAt = 0L;
        this.pendPopupFrameSig = null;
        this.pendPopupShot = null;
    }

    private String popupFrameSigNow() {
        return (isScreenDimmed() ? "dim@" : "nrm@") + frameSigHash();
    }

    /**
     * 2.1.290（用户口径）：遇到弹窗先把这一帧整屏截图存成「弹窗样本」，再分析关闭键。
     * 样本只落本机 data 私有目录（files/popups/），保留最近 20 例，文件名带弹窗签名便于人工核对。
     */
    private String savePopupShot(String sig) {
        Bitmap b = this.lastFrame;
        if (b == null) {
            return null;
        }
        try {
            File dir = new File(getFilesDir(), "popups");
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            File[] old = dir.listFiles();
            if (old != null && old.length >= 20) {
                java.util.Arrays.sort(old, new java.util.Comparator<File>() {
                    @Override
                    public int compare(File a, File c) {
                        return Long.compare(a.lastModified(), c.lastModified());
                    }
                });
                for (int i = 0; i <= old.length - 20; i++) {
                    //noinspection ResultOfMethodCallIgnored
                    old[i].delete();
                }
            }
            String safe = (sig == null ? "popup" : sig).replaceAll("[^0-9A-Za-z_\\-]", "_");
            String name = "popup-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(new java.util.Date()) + "-" + safe + ".png";
            File f = new File(dir, name);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                b.compress(Bitmap.CompressFormat.PNG, 90, fos);
            }
            File[] after = dir.listFiles();
            int n = after == null ? 1 : after.length;
            Logger.log(this, "弹窗样本已存档（第 " + n + " 例）：files/popups/" + name);
            return name;
        } catch (Throwable t) {
            Logger.log(this, "弹窗样本存档失败：" + t);
            return null;
        }
    }

    /** 点了关闭键之后登记一次「待验证」，600ms 后再判弹窗是否消失。 */
    private void armPendingPopup(String sig, String mode, String label, int x, int y, String tpl, int px) {
        this.pendPopupSig = sig;
        this.pendPopupMode = mode;
        this.pendPopupLabel = label;
        this.pendPopupX = x;
        this.pendPopupY = y;
        this.pendPopupTpl = tpl;
        this.pendPopupPx = px;
        this.pendPopupTries = 0;
        this.pendPopupAt = System.currentTimeMillis();
        this.pendPopupFrameSig = popupFrameSigNow();
    }

    /** 2.1.339：这一帧在刚才那个点位附近还能不能认出同一颗关闭图标（字形/小图/文字/节点都算）。 */
    private boolean closeCandidateNear(int px, int py, List<ScreenOcr.Word> list) {
        int tol = Math.max(36, realScreen()[0] / 28);
        if (this.lastFrame != null) {
            int[] g = findCloseGlyphCached(this.lastFrame);
            if (nearPt(g, px, py, tol)) {
                return true;
            }
            int[] b = findCloseBlobTopRight(this.lastFrame, false);
            if (nearPt(b, px, py, tol)) {
                return true;
            }
            int[] g2 = findCloseGlyph(this.lastFrame, true);
            if (nearPt(g2, px, py, tol)) {
                return true;
            }
        }
        if (this.pendPopupMode != null && this.pendPopupMode.equals("word") && this.pendPopupLabel != null
                && list != null) {
            for (ScreenOcr.Word w : list) {
                if (w == null || w.text == null) {
                    continue;
                }
                String t = w.text.replace(" ", "").replace("\u3000", "").trim();
                if (!t.equals(this.pendPopupLabel)) {
                    continue;
                }
                if (Math.abs(w.centerX() - px) <= tol && Math.abs(w.centerY() - py) <= tol) {
                    return true;
                }
            }
        }
        if (this.pendPopupMode != null && (this.pendPopupMode.equals("node") || this.pendPopupMode.equals("glyph"))
                && this.pendPopupTpl != null && !this.pendPopupTpl.isEmpty() && this.pendPopupPx > 0) {
            int[] m = matchTplOnFrame(this.pendPopupTpl, this.pendPopupPx);
            if (nearPt(m, px, py, tol)) {
                return true;
            }
        }
        return false;
    }

    private static boolean nearPt(int[] pt, int px, int py, int tol) {
        return pt != null && Math.abs(pt[0] - px) <= tol && Math.abs(pt[1] - py) <= tol;
    }

    /**
     * 2.1.279：每帧开头复查「上一帧点的关闭键到底有没有把弹窗关掉」。
     * 关掉了 → 才算学会：把签名与这次命中的关闭键参数（文字 / 图形小图）连同刚点的坐标写进配置。
     * 没关掉 → 同一坐标再点一次；仍没关掉 → 不写配置，交给上层换候选，绝不把无效坐标污染配置。
     */
    private void verifyPendingPopup(List<ScreenOcr.Word> list) {
        if (this.pendPopupSig == null || this.pendPopupAt == 0L) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - this.pendPopupAt < 600L) {
            return;
        }
        String sigNow = popupFrameSigNow();
        boolean changed = !sigNow.equals(this.pendPopupFrameSig);
        boolean samePopup = false;
        try {
            samePopup = this.pendPopupSig.equals(popupSig(list));
        } catch (Throwable ignore) {
        }
        // 2.1.339（用户口径：只有真关掉才允许入库）：判「关掉了」的唯一硬条件是
        // 刚才点的那颗关闭图标在同位置已经找不到了。原来的「帧指纹变了就算关」形同虚设 ——
        // 状态栏时钟每帧都在变，于是首页上随便点到一个白块也会被当成关掉并学成弹窗特征。
        boolean stillThere = closeCandidateNear(this.pendPopupX, this.pendPopupY, list);
        boolean gone = !stillThere && changed;
        if (gone) {
            // 2.1.362（用户口径·弹窗伪特征收紧）：如果这一帧其实是能判定的主线页、又没压暗、也没有浮层标志，
            // 那刚才点的根本不是弹窗关闭键（首页地址胶囊/浅底白块），一律不入库，避免把脏特征写进配置反复乱点。
            if (mainlinePageFrame(list) && !isScreenDimmed()) {
                Logger.log(this, "弹窗特征「" + this.pendPopupSig + "」是在主线页「" + stageName()
                        + "」上被当成关闭键的 → 不入库（弹窗伪特征收紧）");
                clearPendingPopup();
                return;
            }
            // 2.1.324（用户口径）：自家悬浮条文字永远不进弹窗库。
            if (isOwnOverlayText(this.pendPopupSig)) {
                Logger.log(this, "弹窗特征「" + this.pendPopupSig + "」是本软件自己的悬浮条/提示语，不写入弹窗配置");
                clearPendingPopup();
                return;
            }
            int w = realScreen()[0];
            // 2.1.304：学的时候按「截图真实屏高」存基准高，跟点击坐标同一坐标系，还原不再整体上移
            int h = realScreen()[1];
            PopupBook.learnFull(this, this.pendPopupSig, this.pendPopupMode, this.pendPopupLabel,
                    this.pendPopupX / (float) w, this.pendPopupY / (float) h, h,
                    this.pendPopupTpl, this.pendPopupPx, this.pendPopupShot);
            int cases = PopupBook.count(this);
            Logger.log(this, "弹窗已关闭：第 " + cases + " 例弹窗特征已写入本地配置 —— 特征「"
                    + this.pendPopupSig + "」→ 关闭键 " + this.pendPopupMode + "/" + this.pendPopupLabel
                    + " @" + this.pendPopupX + "," + this.pendPopupY
                    + (this.pendPopupShot == null ? "" : "，样本 files/popups/" + this.pendPopupShot)
                    + "（files/config/popup_buttons.txt）");
            clearPendingPopup();
            return;
        }
        if (this.pendPopupTries < 1) {
            this.pendPopupTries++;
            this.pendPopupAt = now;
            this.pendPopupFrameSig = sigNow;
            Logger.log(this, "点了关闭键但弹窗还在（" + this.pendPopupSig + "），同点再试一次 @"
                    + this.pendPopupX + "," + this.pendPopupY);
            tap(this.pendPopupX, this.pendPopupY);
            return;
        }
        // 2.1.320（用户口径）：特征命中了、点两次也关不掉 → 把这条特征降级（以后不再按存档坐标直关，
        // 改回本帧重新找关闭图标），并留一张 unresolved 样本，便于事后复盘这条脏特征。
        PopupBook.demote(this, this.pendPopupSig);
        String shotFail = savePopupShot("unresolved-" + this.pendPopupSig);
        Logger.log(this, "关闭键连点 2 次弹窗仍在（" + this.pendPopupSig + "）：该特征已降级（写入 popup_demoted.txt，"
                + "以后不再按存档坐标直关，改回本帧重新找关闭图标）；样本 files/popups/"
                + (shotFail == null ? "(无)" : shotFail) + "；不写配置，交给上层换候选");
        clearPendingPopup();
    }

    /** 小图匹配用的 1/8 缩略图灰度（同一帧只算一次，避免每类弹窗都重算一遍）。 */
    private int[] tplThumbGray;
    private Bitmap tplThumbSrc;
    private int tplThumbW;
    private int tplThumbH;

    /**
     * 2.1.274：当前帧的 1/8 缩略图灰度。学小图和找小图都用它取像素 —— 两边采样方式必须完全一致，
     * 否则学到的图在下一帧里跟自己都对不上（第一版就是这么写成「永远匹配不上」的）。
     */
    private int[] frameThumb8() {
        Bitmap b = this.lastFrame;
        if (b == null) {
            return null;
        }
        if (this.tplThumbGray != null && b == this.tplThumbSrc) {
            return this.tplThumbGray;
        }
        int w = b.getWidth();
        int h = b.getHeight();
        int w8 = Math.max(24, w / 8);
        int h8 = Math.max(48, h / 8);
        try {
            Bitmap small = Bitmap.createScaledBitmap(b, w8, h8, true);
            int[] px = new int[w8 * h8];
            small.getPixels(px, 0, w8, 0, 0, w8, h8);
            if (small != b) {
                small.recycle();
            }
            int[] gray = new int[w8 * h8];
            for (int i = 0; i < gray.length; i++) {
                int c = px[i];
                gray[i] = ((((c >> 16) & 255) * 299) + (((c >> 8) & 255) * 587) + ((c & 255) * 114)) / 1000;
            }
            this.tplThumbGray = gray;
            this.tplThumbSrc = b;
            this.tplThumbW = w8;
            this.tplThumbH = h8;
            return gray;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 2.1.274（用户口径）：把关闭键周围截成小图，写进本机配置（只本机用，不上传、不跨机型）。
     * 存 "均值:512位十六进制"，256 个灰阶点，取法与大图完全同源；图案太平（方差过小）不学。
     */
    private String cropTplHex(int cx, int cy, int patchPx) {
        int[] g = frameThumb8();
        Bitmap b = this.lastFrame;
        if (g == null || b == null) {
            return null;
        }
        int w = b.getWidth();
        int h = b.getHeight();
        int w8 = this.tplThumbW;
        int h8 = this.tplThumbH;
        int side = Math.min(patchPx, Math.min(w, h));
        int win = Math.max(8, side / 8);
        if (w8 <= win + 2 || h8 <= win + 2) {
            return null;
        }
        int x8 = Math.max(0, Math.min(w8 - win - 1, (cx - side / 2) / 8));
        int y8 = Math.max(0, Math.min(h8 - win - 1, (cy - side / 2) / 8));
        int[] t = new int[256];
        int sum = 0;
        for (int j = 0; j < 16; j++) {
            int yy = y8 + (j * win) / 16;
            for (int i = 0; i < 16; i++) {
                int v = g[yy * w8 + x8 + (i * win) / 16];
                t[j * 16 + i] = v;
                sum += v;
            }
        }
        int mean = sum / 256;
        long var = 0;
        for (int i = 0; i < 256; i++) {
            int d = t[i] - mean;
            var += (long) d * d;
        }
        if (var / 256 < 90) {
            Logger.log(this, "弹窗关闭键小图太平（方差 " + (var / 256) + "），不学这张图");
            return null;
        }
        StringBuilder sb = new StringBuilder(530);
        sb.append(String.format("%03d:", Math.max(0, Math.min(255, mean))));
        for (int i = 0; i < 256; i++) {
            sb.append(String.format("%02x", Math.max(0, Math.min(255, t[i]))));
        }
        return sb.toString();
    }

    /**
     * 2.1.274（用户口径）：用学到的小图在本帧全屏找同一个图案，找到返回其中心坐标，否则 null。
     *
     * <p>1/8 缩略图整屏滑窗（步长 1，先按窗口均值把亮度拉平再比形状）：</p>
     * <ul>
     *   <li>最优平均差 ≤ 8 灰阶 —— 必须真的长得像（同源采样下自己对自己是 0，异页实测 28~34）；</li>
     *   <li>最优与次优至少拉开 5 灰阶 —— 屏上有两处长得差不多时不敢点（宁可不点）。</li>
     * </ul>
     */
    private int[] matchTplOnFrame(String tpl, int patchPx) {
        int[] g = frameThumb8();
        Bitmap b = this.lastFrame;
        if (g == null || b == null || tpl == null || patchPx <= 0) {
            return null;
        }
        int colon = tpl.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String hex = tpl.substring(colon + 1);
        if (hex.length() < 512) {
            return null;
        }
        int tplMean;
        int[] tp = new int[256];
        try {
            tplMean = Integer.parseInt(tpl.substring(0, colon).trim());
            for (int i = 0; i < 256; i++) {
                tp[i] = Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
        } catch (Throwable t) {
            return null;
        }
        int w = b.getWidth();
        int h = b.getHeight();
        int w8 = this.tplThumbW;
        int h8 = this.tplThumbH;
        int win = Math.max(8, Math.min(patchPx, Math.min(w, h)) / 8);
        if (w8 <= win + 4 || h8 <= win + 4) {
            return null;
        }
        int xs = Math.max(1, w8 / 30);
        int xe = Math.min(w8 - win - 1, (int) (w8 * 0.97f));
        int ys = Math.max(1, h8 / 20);
        int ye = Math.min(h8 - win - 1, (int) (h8 * 0.95f));
        if (xe <= xs || ye <= ys) {
            return null;
        }
        long best = Long.MAX_VALUE;
        long second = Long.MAX_VALUE;
        int bx = -1;
        int by = -1;
        for (int y8 = ys; y8 <= ye; y8++) {
            for (int x8 = xs; x8 <= xe; x8++) {
                long sum = 0;
                int wmean = 0;
                for (int j = 0; j < 16; j++) {
                    int rowBase = (y8 + (j * win) / 16) * w8 + x8;
                    for (int i = 0; i < 16; i++) {
                        wmean += g[rowBase + (i * win) / 16];
                    }
                }
                wmean /= 256;
                int shift = wmean - tplMean;
                for (int j = 0; j < 16; j++) {
                    int rowBase = (y8 + (j * win) / 16) * w8 + x8;
                    int tplBase = j * 16;
                    for (int i = 0; i < 16; i++) {
                        int d = g[rowBase + (i * win) / 16] - shift - tp[tplBase + i];
                        sum += d < 0 ? -d : d;
                    }
                }
                if (sum < best) {
                    second = best;
                    best = sum;
                    bx = x8;
                    by = y8;
                } else if (sum < second) {
                    second = sum;
                }
            }
        }
        if (bx < 0 || second == Long.MAX_VALUE) {
            return null;
        }
        double bestAvg = best / 256.0;
        double gap = (second - best) / 256.0;
        if (bestAvg > 8.0 || gap < 5.0) {
            Logger.log(this, "弹窗小图没过门槛（最优差 " + String.format("%.1f", bestAvg)
                    + "，与次优差 " + String.format("%.1f", gap) + "），不点");
            return null;
        }
        int cx = (bx + win / 2) * 8;
        int cy = (by + win / 2) * 8;
        Logger.log(this, "弹窗小图命中 @" + cx + "," + cy + "（最优差 " + String.format("%.1f", bestAvg)
                + "，与次优差 " + String.format("%.1f", gap) + "）");
        return new int[]{cx, cy};
    }

    /**
     * 2.1.274：无标题弹窗的画面指纹 —— 12×20 灰阶采样做 FNV 哈希。
     * 用来把「没有可读标题的压暗弹窗」分成不同签名，避免所有压暗弹窗共用 "dim" 一个签名、
     * 学到一次就把后面所有弹窗都按同一个坐标点。
     */
    private String frameSigHash() {
        int[] g = frameThumb8();
        if (g == null) {
            return "0";
        }
        int w8 = this.tplThumbW;
        int h8 = this.tplThumbH;
        long hash = -3750763034362895579L;
        for (int r = 0; r < 20; r++) {
            int y = Math.max(0, Math.min(h8 - 1, h8 / 16 + (int) ((h8 - h8 / 8) * r / 19f)));
            for (int c = 0; c < 12; c++) {
                int x = Math.max(0, Math.min(w8 - 1, w8 / 16 + (int) ((w8 - w8 / 8) * c / 11f)));
                hash ^= (g[y * w8 + x] / 16);
                hash *= 1099511628211L;
            }
        }
        String hex = Long.toHexString(hash);
        return hex.length() > 10 ? hex.substring(hex.length() - 10) : hex;
    }

    private boolean closePopupByEvidence(List<ScreenOcr.Word> list, String why) {
        int w = realScreen()[0];
        int h = realScreen()[1];
        // 2.1.324（用户口径）：整屏只有我们自己的悬浮条（滴滴纯白页）时，这一帧根本不是弹窗 ——
        // 不截图、不进弹窗库、更不去点任何「关闭键」，交给「页面停留超过 15 秒」的超时口径处理。
        if (frameOnlyOwnOverlay(list)) {
            long now0 = System.currentTimeMillis();
            if (now0 - this.ownOverlayLogAt > 5000L) {
                this.ownOverlayLogAt = now0;
                Logger.log(this, "整屏只有自家悬浮条「" + wordsDump(list) + "」，按白页处理：不判弹窗、不点关闭，等页面停留满 15 秒按超时口径结束滴滴进程重跑（" + why + "）");
            }
            return false;
        }
        // 2.1.362（用户口径·弹窗伪特征收紧）：本帧是能判定的主线页、又没压暗、也没广告浮层标志时，
        // 一律不当弹窗 —— 不查库里学到的特征、不扫图形 ×、不截图存档，避免把首页地址胶囊学成关闭键。
        // 2.1.391（修 2.1.387 的死代码）：站列表上压着整屏活动浮层（如「免费领260度电」）时，
        // 底栏「我的」两字仍在屏上 → mainlinePageFrame() 恒为真 → 下面 2.1.362 那条收紧会先 return，
        // 2.1.387 专门开的窄口子永远走不到，浮层关不掉、后面按坐标点底栏就点进浮层（实测乱点根因）。
        // 这里把窄口子的判据提到收紧之前：三重条件（站列表 + 认到浮层标题 + 屏没压暗）同时成立才放行，
        // 首页/我的页/会员中心/签到页等其它主线页不受影响。
        boolean adTitleOnStation = !isScreenDimmed() && looksLikeChargeStationList(list)
                && wholeScreenAdOverlayTitle(list) != null;
        if (mainlinePageFrame(list) && !isScreenDimmed() && !adTitleOnStation) {
            long nowFalse = System.currentTimeMillis();
            if (nowFalse - this.popupFalseAt > 5000L) {
                this.popupFalseAt = nowFalse;
                Logger.log(this, "弹窗伪特征收紧：本帧是主线页「" + stageName() + "」、屏没压暗 → 不当弹窗，"
                        + "不按库里特征/图形 × 点关闭（" + why + "）");
            }
            return false;
        }
        if (adTitleOnStation) {
            Logger.log(this, "站列表压着整屏活动浮层「" + wholeScreenAdOverlayTitle(list)
                    + "」且屏没压暗 → 放行窄口子，只认关闭键关掉它（不当主线页拦死）");
        }
        String sig = popupSig(list);
        // 2.1.317（用户口径）：遇到弹窗「先截图、再分析」。这一帧整屏先落成样本存 files/popups/，
        // 然后再走库/文字/节点/图形四路找关闭键 —— 关掉了就把这张样本和关闭键一起写成弹窗特征；
        // 四路都没认出来时样本也留着（文件名带 unresolved-），便于复盘这一步到底长什么样。
        if (this.pendPopupShot == null) {
            this.pendPopupShot = savePopupShot(sig);
        }
        PopupBook.Entry e = PopupBook.lookup(this, sig);
        boolean fuzzy = false;
        if (e == null) {
            // 2.1.304：同一类广告弹窗的标题常带不同日期/编号，精确签名对不上时按相似度找同一类，
            // 命中仍然直接读配置里的关闭坐标点（阈值 0.62，宁可不认也不乱点）
            e = PopupBook.lookupFuzzy(this, sig);
            fuzzy = e != null;
        }
        if (e != null) {
            // 2.1.290（用户口径）：特征已入库就直接关 —— 本帧还能认出同样的关闭文字时用本帧位置更准，
            // 认不出就按配置里记下的关闭坐标点（那是第一次遇到时截图实测出来的，不是猜的）。
            ScreenOcr.Word hit = "word".equals(e.mode) ? findExactWord(list, e.label, 0f, 1f) : null;
            int tx = hit != null ? hit.centerX() : Math.round(e.rx * w);
            // 2.1.304：还原纵向坐标用「学的时候那张截图的屏高」，避免状态栏/导航栏高度抖动造成整屏比例偏移
            int baseH = e.baseH > 0 ? e.baseH : h;
            int ty = hit != null ? hit.centerY() : Math.round(e.ry * baseH);
            Logger.log(this, "弹窗特征" + (fuzzy ? "模糊命中（相似度 " + String.format("%.2f", PopupBook.lastFuzzyScore)
                    + "，签名「" + e.sig + "」）" : "命中")
                    + "（" + (e.shot == null || e.shot.isEmpty() ? "无样本图" : "样本 " + e.shot)
                    + "）：" + e.mode + "/" + e.label + " → 直接点关闭 @" + tx + "," + ty + "，" + why);
            tap(tx, ty);
            armPendingPopup(sig, e.mode, e.label, tx, ty, e.tpl, e.patchPx);
            this.closeCount++;
            afterPopupClosed();
            return true;
        }
        ScreenOcr.Word close = findCloseButton(list);
        if (close != null) {
            tapWord(close, "弹窗关闭「" + close.text + "」" + why);
            armPendingPopup(sig, "word", close.text, close.centerX(), close.centerY(),
                    cropTplHex(close.centerX(), close.centerY(), POPUP_TPL_PX), POPUP_TPL_PX);
            this.closeCount++;
            afterPopupClosed();
            return true;
        }
        AccessibilityNodeInfo node2 = findCloseNodeByTree();
        if (node2 != null) {
            Rect rect2 = new Rect();
            node2.getBoundsInScreen(rect2);
            if (!performClick(node2)) {
                tap(rect2.centerX(), rect2.centerY());
            }
            armPendingPopup(sig, "node", "关闭节点", rect2.centerX(), rect2.centerY(),
                    cropTplHex(rect2.centerX(), rect2.centerY(), POPUP_TPL_PX), POPUP_TPL_PX);
            Logger.log(this, "弹窗关闭（无障碍关闭节点）：@" + rect2.centerX() + "," + rect2.centerY() + "，" + why);
            this.closeCount++;
            afterPopupClosed();
            return true;
        }
        boolean adOverlay = looksLikeAdOverlay(list);
        // 2.1.387（用户口径）：站列表上真压着整屏活动浮层（本帧认到浮层标题、屏幕没压暗、人在站列表）时，
        // 允许这一步认「严格 × 字形」当关闭键 —— 这是「弹窗（OCR 关按钮）」唯一放宽的窄口子，只对这张浮层生效；
        // 首页/我的页等主线页仍按 2.1.362 的收紧口径（× 字形不算关闭图标）。
        boolean adTitleOverlay = adTitleOnStation;
        // 2.1.400（用户口径·证据与动作必须一致）：这一帧既然已经被「关闭图标」证据放进来（上面的
        // popupEvidenceOnFrame 只有认出 × 字形/关闭文字/关闭节点/已学小图才放行），那认到的图标就必须真去点 ——
        // 原来这里还额外要求「屏幕压暗 / 广告浮层标志」，白底浮层、活动卡这类没压暗的弹窗全被漏掉，
        // 现场日志就是「候选=图形×@498,183」但一行点击都没有，弹窗步整段空转（用户：OCR 弹窗识别是废的）。
        // 但「证据即点」不能放太宽：实测桌面壁纸上的白块会被认成 ×@915,333 / @459,498，
        // 所以严格档再加一条几何硬门限 —— 关闭键只可能在右上角那一片（右侧 38%、屏高 42% 以内），
        // 屏幕中部的白块（头像、图标）一律不当关闭键。
        int[] g2 = null;
        boolean dimNow = isScreenDimmed();
        if (dimNow || adOverlay || adTitleOverlay) {
            g2 = findCloseGlyph(this.lastFrame, true);
        }
        if (g2 == null) {
            int[] gs = findCloseGlyphCached(this.lastFrame);
            if (gs != null) {
                int tw = realScreen()[0];
                int th = realScreen()[1];
                boolean topRight = gs[0] >= tw * 0.62f && gs[1] <= th * 0.42f;
                if (topRight) {
                    g2 = gs;
                } else {
                    Logger.log(this, "弹窗图形候选 @" + gs[0] + "," + gs[1] + " 不在右上角（不在关闭键该在的位置），"
                            + "不当关闭键、不点，继续后面的步骤（" + why + "）");
                }
            }
        }
        if (g2 != null) {
            Logger.log(this, "弹窗关闭（图像识别到关闭图形）：@" + g2[0] + "," + g2[1]
                    + "（压暗=" + dimNow + " 广告浮层=" + adOverlay + " 浮层标题=" + adTitleOverlay + "），" + why);
            tap(g2[0], g2[1]);
            armPendingPopup(sig, "glyph", "glyph", g2[0], g2[1],
                    cropTplHex(g2[0], g2[1], POPUP_TPL_PX), POPUP_TPL_PX);
            this.closeCount++;
            afterPopupClosed();
            return true;
        }
        // 2.1.274（用户口径）：本帧连关闭键都认不出来时，用库里学过的所有「关闭键小图」再全屏找一次 ——
        // 弹窗换了位置/换了字号也能对上，对上了就点掉，接着走后面的步骤。
        java.util.Map<String, PopupBook.Entry> all = PopupBook.load(this);
        for (PopupBook.Entry pe : all.values()) {
            if (pe.tpl == null || pe.tpl.isEmpty() || pe.patchPx <= 0) {
                continue;
            }
            if (PopupBook.isDemoted(this, pe.sig)) {
                continue;
            }
            int[] m2 = matchTplOnFrame(pe.tpl, pe.patchPx);
            if (m2 != null) {
                Logger.log(this, "弹窗关闭（已学小图兜底命中「" + pe.sig + "」）：@" + m2[0] + "," + m2[1] + "，" + why);
                tap(m2[0], m2[1]);
                this.closeCount++;
                afterPopupClosed();
                return true;
            }
        }
        if (this.pendPopupShot == null) {
            this.pendPopupShot = savePopupShot("unresolved-" + sig);
        }
        StringBuilder cand = new StringBuilder();
        ScreenOcr.Word cw = findCloseButton(list);
        if (cw != null) {
            cand.append("文字「").append(cw.text).append("」@").append(cw.centerX()).append(",").append(cw.centerY());
        }
        int[] gxLoose = this.lastFrame == null ? null : findCloseGlyph(this.lastFrame, true);
        if (gxLoose != null) {
            if (cand.length() > 0) {
                cand.append("；");
            }
            cand.append("图形×@").append(gxLoose[0]).append(",").append(gxLoose[1]);
        }
        Logger.log(this, "弹窗认不到关闭键（" + why + "）：库/文字/节点/图形四路都没识别证据，不点、也不按返回"
                + "；本帧证据 压暗=" + isScreenDimmed() + " 浮层标志=" + looksLikeAdOverlay(list)
                + " 候选=" + (cand.length() == 0 ? "无" : cand.toString())
                + " 样本=files/popups/" + (this.pendPopupShot == null ? "(无)" : this.pendPopupShot));
        return false;
    }

    private boolean tryClosePopup(List<ScreenOcr.Word> list) {
        // 2.1.399（用户口径）：能源选择页没有弹窗 —— 这一阶段整段跳过弹窗识别与判定，不做任何关闭动作。
        if (this.stage == ST_CHARGE) {
            return false;
        }
        // 2.1.400（用户口径）：弹窗只在「滴滴在前台」时判。原来前台是手机桌面/别的 App（滴滴被划掉、
        // 被系统清掉）时也在跑弹窗盘点，桌面壁纸上的白块被当成 × 记成弹窗样本、还按证据去点，
        // 等于在桌面/别人家页面上乱扫；这一帧根本不是弹窗，直接跳过。
        String fgNow = foregroundPkg();
        if (!fgNow.isEmpty() && !fgNow.equals(this.pkg)) {
            return false;
        }
        // 2.1.400：桌面（launcher）上永远不判弹窗。vivo 上取不到 root 时 foregroundPkg() 会是空串，
        // 光靠上面那条挡不住 —— 实测 00:50:05 / 00:50:22 两帧就是手机桌面，壁纸上的白块被认成 ×@459,498，
        // 一点就把流程点进别的页面。这里再加两道：①前台是 launcher；②本帧 OCR 里连一个滴滴的常驻词都没有。
        if (isLauncherForeground()) {
            return false;
        }
        if (!frameLooksLikeDidi(list)) {
            long nowL = System.currentTimeMillis();
            if (nowL - this.popupNoneLogAt > 5000L) {
                this.popupNoneLogAt = nowL;
                Logger.log(this, "弹窗盘点：本帧 OCR 里没有滴滴的任何常驻词（前台=" + (fgNow.isEmpty() ? "读不到" : fgNow)
                        + "），按「不在滴滴页面」处理，不判弹窗、不点任何位置");
            }
            return false;
        }
        if (System.currentTimeMillis() >= this.overlayCoolUntil && closeWelfareCard(list)) {
            return true;
        }
        if (System.currentTimeMillis() < this.overlayCoolUntil || isMemberCenterPage(list) || onSignCardPage(list)) {
            return false;
        }
        // 2.1.386（用户口径）：站列表页平时不判弹窗（怕点到自带 banner），但本帧有整屏活动浮层
        //（如「免费领260度电」压着站列表、把底部「我的」的点击吃掉）时，仍走这一步用 OCR 认到的文字关闭键关掉。
        String adTitle = wholeScreenAdOverlayTitle(list);
        if (adTitle == null && findBest(list, new String[]{"常用", "附近"}, 0.0f, 0.14f) != null) {
            return false;
        }
        // 2.1.320（用户口径）：判弹窗只认「本帧识别到关闭图标」，不再掺弹窗关键词。
        if (!popupEvidenceOnFrame(list)) {
            return false;
        }
        if (looksLikeChargeStationList(list) && !isScreenDimmed() && adTitle == null) {
            Logger.log(this, "充电站列表页看起来像弹窗，但屏幕没被压暗（是自带 banner），不点");
            return false;
        }
        if (adTitle != null) {
            Logger.log(this, "站列表上压着整屏活动浮层「" + adTitle + "」，交弹窗那一步用 OCR 关闭键关掉");
        }
        long now = System.currentTimeMillis();
        // 2.1.273（用户口径）：关弹窗只认「关闭键」——库里学到的、本帧文字、无障碍关闭节点、图形 ×。
        if (closePopupByEvidence(list, "弹窗盘点")) {
            this.stageStart = now;
            return true;
        }
        // 剩下唯一还允许点的，就是协议类弹窗的「同意 / 我已知晓」短按钮。
        ScreenOcr.Word confirm = findConfirmButton(list);
        if (confirm != null) {
            tapWord(confirm, "弹窗「" + confirm.text + "」");
            this.closeCount++;
            this.stageStart = now;
            return true;
        }
        // 2.1.320（用户口径）：没找到可点的关闭图标，就当这一帧不是弹窗 —— 不按返回、不杀进程，
        // 直接继续执行后面的步骤（原来"认不到关闭键就结束滴滴重拉"的分支已整块删除，
        // 首页营销卡就是被它白费掉一轮的）。
        Logger.log(this, "本帧有关闭图标但没找到可点位置（" + ocrTitleHint(list) + "）：按口径不当弹窗，继续执行下一步");
        return false;
    }

    private boolean tryEscapeDanger(List<ScreenOcr.Word> list, long j) {
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                for (String str : DANGER_PAGES) {
                    // 「我的」页和会员中心页本身就有「添加爱车」「解锁车主权益」这类运营卡，
                    // 在这些页上不能当危险页退出，否则会退回能源选择页重新进一遍（=反复进入）
                    if ((str.contains("爱车") || str.contains("车主权益")) && (looksLikeMyPage(list) || isMemberPage(list))) {
                        continue;
                    }
                    if (word.text.contains(str)) {
                        Logger.log(this, "误入「" + str + "」页面；按用户口径不按返回，结束滴滴进程从头重跑");
                        restartByMisTap("误入「" + str + "」页面", j);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean tryLaunchDialog(List<ScreenOcr.Word> list) {
        boolean z = false;
        for (ScreenOcr.Word word : list) {
            if (word != null && !word.text.isEmpty()) {
                String[] strArr = this.kwLaunchPopup;
                int length = strArr.length;
                int i = 0;
                while (true) {
                    if (i >= length) {
                        break;
                    }
                    String str = strArr[i];
                    if (str != null && !str.isEmpty() && word.text.contains(str)) {
                        z = true;
                        break;
                    }
                    i++;
                }
                if (z) {
                    break;
                }
            }
        }
        if (!z) {
            return false;
        }
        ScreenOcr.Word findBest = findBest(list, this.kwLaunchAlways, 0.4f, 0.98f);
        if (findBest != null) {
            tapWord(findBest, "系统弹窗「始终打开」");
            enter(2, System.currentTimeMillis());
            return true;
        }
        ScreenOcr.Word findBest2 = findBest(list, this.kwLaunchOnce, 0.4f, 0.98f);
        if (findBest2 == null) {
            return false;
        }
        tapWord(findBest2, "系统弹窗「仅打开一次」");
        enter(2, System.currentTimeMillis());
        return true;
    }

    private void tryUnlockKeyguard() {
        String pin = Config.pin(this);
        if (pin == null || pin.isEmpty()) {
            Logger.log(this, "未设置锁屏密码，跳过自动解锁");
            return;
        }
        if (!hasRoot()) {
            Logger.log(this, "无 root：用无障碍在锁屏上输入密码解锁（密码 " + maskPin(pin) + "）");
            showWakeScreen();
            sleepQuietly(350L);
            if (unlockByA11y(pin)) {
                Logger.log(this, "无障碍解锁成功，继续签到");
                return;
            } else {
                Logger.log(this, "无 root：本轮还没解开锁屏，下一次 tick 继续试");
                return;
            }
        }
        Logger.log(this, "锁屏窗口包名：" + foregroundPkg());
        if (hasRoot() && unlockByRoot(pin)) {
            Logger.log(this, "root 注入解锁成功，继续签到");
            return;
        }
        for (int i = 0; i < 2 && !hasDigitKeys(); i++) {
            swipeOnKeyguard();
        }
        boolean typePinByNodes = typePinByNodes(pin);
        if (!typePinByNodes) {
            Logger.log(this, "节点点到一半失败，改用节点坐标手势输入");
            typePinByNodes = typePinByNodeBounds(pin);
        }
        if (!typePinByNodes) {
            Logger.log(this, "无障碍节点与坐标手势都失败，且 root 不可用，等待人工解锁");
            return;
        }
        clickUnlockConfirm();
        sleepQuietly(SETTLE_MIN_MS);
        Logger.log(this, "已输入锁屏密码，当前锁屏状态：" + (isKeyguardLocked() ? "仍锁着" : "已解开"));
    }

    private boolean typePinByLearnedKeys(String str) {
        for (char c : str.toCharArray()) {
            int[] iArr = this.a11yKeyPts.get(Character.valueOf(c));
            if (iArr == null) {
                Logger.log(this, "学到的键盘里没有数字「" + c + "」");
                return false;
            }
            tap(iArr[0], iArr[1]);
            sleepQuietly(110L);
        }
        return true;
    }

    private boolean typePinByNodeBounds(String str) {
        for (char c : str.toCharArray()) {
            AccessibilityNodeInfo findKeyByDigit = keyNode(c);
            if (findKeyByDigit == null) {
                return false;
            }
            Rect rect = new Rect();
            findKeyByDigit.getBoundsInScreen(rect);
            if (rect.isEmpty()) {
                return false;
            }
            Logger.log(this, "坐标点数字「" + c + "」@" + rect.centerX() + "," + rect.centerY());
            tap(rect.centerX(), rect.centerY());
            sleepQuietly(110L);
        }
        return true;
    }

    private boolean typePinByNodes(String str) {
        for (char c : str.toCharArray()) {
            AccessibilityNodeInfo findKeyByDigit = keyNode(c);
            if (findKeyByDigit == null) {
                Logger.log(this, "锁屏键盘节点里没有数字「" + c + "」");
                return false;
            }
            if (!performClick(findKeyByDigit)) {
                Logger.log(this, "数字「" + c + "」节点点不动（安全锁屏），改用坐标");
                return false;
            }
            sleepQuietly(100L);
        }
        return true;
    }

    private boolean unlockByA11y(String str) {
        if (!isKeyguardLocked()) {
            return true;
        }
        if (this.a11yTypeFailCount >= 3) {
            Logger.log(this, "无 root：连续 " + this.a11yTypeFailCount + " 次输入都没解开，交给人工解锁（防止被系统锁禁）");
            Notifier.notify(this, 4, "需要先解锁手机", "自动输入锁屏密码没解开，请核对 App 里的锁屏密码，或手动解锁一次后会自动继续。");
            return false;
        }
        hideRunBar();   // 2.1.160：悬浮条会压在密码键盘上、还会污染锁屏识别，解锁期间先收起来
        ensureKeypadVisible();
        Logger.log(this, "无 root 解锁：键盘" + (hasDigitKeys() ? "已就绪" : "还没探到") + "，已学数字键 " + this.a11yKeyPts.size() + " 个" + (this.a11yConfirmPt == null ? "，未学确认键" : "，确认键已学"));
        if (hasDigitKeys()) {
            boolean typePinByNodes = typePinByNodes(str);
            if (!typePinByNodes) {
                typePinByNodes = typePinByNodeBounds(str);
            }
            if (typePinByNodes) {
                submitKeyguard();
                if (waitKeyguardGone(5)) {
                    this.a11yTypeFailCount = 0;
                    this.a11yKeyPts.clear();
                    this.a11yConfirmPt = null;
                    Logger.log(this, "无障碍节点输入密码解锁成功（输满位数系统自动提交）");
                    releaseUnlockWakeLock();
                    this.lockFirstSeenAt = 0L;
                    this.unlockTryCount = 0;
                    wakeToHome();
                    return true;
                }
            }
        }
        if (!this.a11yKeyPts.isEmpty()) {
            if (typePinByLearnedKeys(str)) {
                submitKeyguard();
                if (!isKeyguardLocked()) {
                    this.a11yTypeFailCount = 0;
                    this.a11yKeyPts.clear();
                    this.a11yConfirmPt = null;
                    Logger.log(this, "按学到的键盘坐标输入密码解锁成功");
                    releaseUnlockWakeLock();
                    this.lockFirstSeenAt = 0L;
                    this.unlockTryCount = 0;
                    wakeToHome();
                    return true;
                }
            }
            this.a11yTypeFailCount++;
            // 2.1.168：学到的键坐标不再清空（清了下一帧还得重学，锁屏又会自己息屏）
            Logger.log(this, "锁屏键盘坐标保留 " + this.a11yKeyPts.size() + " 个键，下次直接复用");
        }
        // 2.1.177：唤醒界面请求解除锁屏是异步的，这里再给一次宽限，别把已解开的当成失败
        if (waitKeyguardGone(3)) {
            this.a11yTypeFailCount = 0;
            this.lockFirstSeenAt = 0L;
            this.unlockTryCount = 0;
            releaseUnlockWakeLock();
            Logger.log(this, "解锁界面已解除锁屏（宽限内复查通过）");
            wakeToHome();
            return true;
        }
        requestKeypadOcr();
        return false;
    }

    private boolean unlockByRoot(String str) {
        int i;
        pinToKeyCodes(str);
        execRoot("input keyevent 224");
        sleepQuietly(350L);
        execRoot("wm dismiss-keyguard");
        sleepQuietly(450L);
        if (!isKeyguardLocked()) {
            Logger.log(this, "wm dismiss-keyguard 已消掉锁屏");
            wakeToHome();
            return true;
        }
        int i2 = realScreen()[0];
        int i3 = realScreen()[1];
        int i4 = 1;
        while (true) {
            if (i4 > 2 || (i = this.pinSubmitCount) >= 3) {
                break;
            }
            this.pinSubmitCount = i + 1;
            execRoot("input swipe " + (i2 / 2) + " " + ((int) (i3 * 0.85f)) + " " + (i2 / 2) + " " + ((int) (i3 * 0.25f)) + " 300");
            Logger.log(this, "root 注入第 " + i4 + " 轮：密码键盘" + (waitForDigitKeys(1200L) ? "已出现" : "未探到") + "，逐位输入");
            for (char c : str.toCharArray()) {
                if (c >= '0' && c <= '9') {
                    execRoot("input keyevent " + ((c - '0') + 7));
                    sleepQuietly(80L);
                }
            }
            execRoot("input keyevent 66");
            sleepQuietly(550L);
            if (!isKeyguardLocked()) {
                Logger.log(this, "root 注入解锁成功（第 " + i4 + " 轮），解锁后指纹服务：" + fpDump());
                restoreKeyguardIfDisabled();
                wakeToHome();
                return true;
            }
            Logger.log(this, "root 注入第 " + i4 + " 轮没解开");
            i4++;
        }
        // 2.1.305（用户口径）：禁止再关闭手机锁屏。这里连 locksettings 一个字节都不写，
        // 只做「点亮 + wm dismiss-keyguard + 上滑」这类不改系统设置的尝试，解不开就等手机自己解锁。
        Logger.log(this, "PIN 注入无效：按用户口径不关闭系统锁屏，只做点亮/上滑尝试（不改密码、不碰指纹）");
        Logger.log(this, "解锁前指纹状态：" + fpDump());
        if (this.keyguardBypassTried) {
            Logger.log(this, "解锁失败（本轮已提交 " + this.pinSubmitCount + " 次 PIN，未再尝试清凭据），不动锁屏密码与指纹，等手机自己解锁后继续");
            return false;
        }
        this.keyguardBypassTried = true;
        int i5 = realScreen()[0];
        int i6 = realScreen()[1];
        for (int i7 = 0; i7 < 3 && isKeyguardLocked(); i7++) {
            execRoot("input keyevent 224");
            sleepQuietly(260L);
            execRoot("wm dismiss-keyguard");
            sleepQuietly(320L);
            if (isKeyguardLocked()) {
                execRoot("input swipe " + (i5 / 2) + " " + ((int) (i6 * 0.8f)) + " " + (i5 / 2) + " " + ((int) (i6 * 0.24f)) + " 300");
                sleepQuietly(600L);
            }
        }
        boolean z = !isKeyguardLocked();
        Logger.log(this, "点亮/上滑后：" + (z ? "已解开" : "仍锁着（未修改锁屏设置，等手机自己解锁后继续）"));
        Logger.log(this, "解锁后指纹状态：" + fpDump());
        if (z) {
            wakeToHome();
        }
        return z;
    }

    private void updateRunBar() {
        // 2.1.392：悬浮窗没有文字了，只切按钮文案
        if (this.runBarBtn == null) {
            return;
        }
        this.runBarBtn.setText(this.paused ? "继续" : "暂停");
    }

    /** 2.1.392：把运行状态交给 App 内显示（屏幕上不再有文字提示）。 */
    public boolean isPausedState() {
        return this.paused;
    }

    /** 2.1.392：当前阶段名，供 App 内显示「执行中 · 第 X 步」。 */
    public String liveStageName() {
        return stageName();
    }

    private boolean waitForDigitKeys(long j) {
        long currentTimeMillis = System.currentTimeMillis() + j;
        while (System.currentTimeMillis() < currentTimeMillis) {
            if (hasDigitKeys()) {
                return true;
            }
            sleepQuietly(150L);
        }
        return false;
    }

    private void wakeToHome() {
        showRunBar();   // 2.1.160：解锁完成，把「执行中 暂停」悬浮条放回来
        if (hasRoot()) {
            execRoot("input keyevent 224");
            sleepQuietly(380L);
            execRoot("input keyevent 3");
            sleepQuietly(650L);
            Logger.log(this, "解锁后已点亮屏幕并回到桌面");
            return;
        }
        showWakeScreen();
        sleepQuietly(350L);
        performGlobalAction(2);
        sleepQuietly(400L);
        Logger.log(this, "无 root：已点亮屏幕并回到桌面");
    }

    private float warmFraction(Bitmap bitmap, int i, int i2, int i3, int i4) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int max = Math.max(0, i - ((int) (i3 * 0.028f)));
        int min = Math.min(width - 1, i + ((int) (i3 * 0.028f)));
        int max2 = Math.max(0, i2 - ((int) (i4 * 0.009f)));
        int min2 = Math.min(height - 1, i2 + ((int) (i4 * 0.009f)));
        int i5 = 0;
        int i6 = 0;
        for (int i7 = max2; i7 <= min2; i7 += 2) {
            for (int i8 = max; i8 <= min; i8 += 2) {
                int pixel = bitmap.getPixel(i8, i7);
                int i9 = (pixel >> 16) & 255;
                int i10 = pixel & 255;
                i6++;
                if (i9 >= 230 && i9 - i10 >= 15) {
                    i5++;
                }
            }
        }
        if (i6 == 0) {
            return 0.0f;
        }
        return i5 / i6;
    }

    private ScreenOcr.Word wordWith(List<ScreenOcr.Word> list, String str) {
        if (list == null) {
            return null;
        }
        int i = realScreen()[1];
        ScreenOcr.Word word = null;
        for (ScreenOcr.Word word2 : list) {
            if (word2.text != null && word2.text.replace(" ", "").contains(str)) {
                if (word2.centerY() > i * 0.18f) {
                    return word2;
                }
                if (word == null) {
                    word = word2;
                }
            }
        }
        return word;
    }

    private String wordsDump(List<ScreenOcr.Word> list) {
        if (list == null || list.isEmpty()) {
            return "屏上无可读文字";
        }
        StringBuilder sb = new StringBuilder("屏上文字：");
        int i = 0;
        for (ScreenOcr.Word word : list) {
            if (word != null && word.text != null && !word.text.trim().isEmpty()) {
                sb.append("\"").append(word.text.replace(" ", "")).append("\"@").append(word.centerX()).append(",").append(word.centerY()).append(" ");
                i++;
                if (i >= 24) {
                    break;
                }
            }
        }
        return sb.toString();
    }

    public void abortByUser() {
        this.abortRequested = true;
        if (this.handler == null) {
            this.handler = new Handler(Looper.getMainLooper());
        }
        this.handler.post(new Runnable() {
            @Override // java.lang.Runnable
            public final void run() {
                (CheckinAccessibilityService.this).handleAbortByUser27();
            }
        });
    }

    public void grabCoupons() {
        final Handler handler = new Handler(Looper.getMainLooper());
        if (this.paused) {
            handler.postDelayed(() -> CheckinAccessibilityService.this.grabCoupons(), 600L);
            return;
        }
        if (this.busy) {
            Logger.log(this, "签到还在收尾，0.8 秒后重试抓券");
            handler.postDelayed(() -> CheckinAccessibilityService.this.grabCoupons(), 800L);
            return;
        }
        try {
            Intent launchIntentForPackage = getPackageManager().getLaunchIntentForPackage(Config.targetPackage(this));
            if (launchIntentForPackage != null) {
                launchIntentForPackage.addFlags(268435456);
                startActivity(launchIntentForPackage);
            }
            handler.postDelayed(new Runnable() {
                @Override // java.lang.Runnable
                public final void run() {
                    (CheckinAccessibilityService.this).handleGrabCoupons9(handler);
                }
            }, 900L);
        } catch (Throwable th) {
            Logger.log(this, "抓券：拉起滴滴失败 " + th);
            hideRunBar();
        }
    }

    public boolean isBusy() {
        return this.busy;
    }

    @Override // android.accessibilityservice.AccessibilityService
    public void onAccessibilityEvent(AccessibilityEvent accessibilityEvent) {
    }

    @Override // android.app.Service
    public void onDestroy() {
        sInstance = null;
        sConnected = false;
        beatHandler.removeCallbacksAndMessages(null);
        // 2.1.297（用户口径：流程不能走一半就断）：跑到一半被系统断开时记下续跑点，
        // 3 分钟内自愈重连后自动把这一轮重跑一遍，不会停在半路。
        if (this.busy) {
            A11yKeeper.markResume(this, this.stage);
            Logger.log(this, "无障碍服务在流程中间被系统断开了（当前第 " + this.stage + " 阶段），已记续跑点，重连后自动重跑这一轮");
        }
        // 2.1.242：服务被系统回收/解绑时，3 秒、20 秒各补一次自愈，不等 4 小时兜底闹钟
        try {
            A11yKeeper.scheduleQuickGuard(this, 3000L, 1211);
            A11yKeeper.scheduleQuickGuard(this, 20000L, 1212);
        } catch (Throwable ignored) {
        }
        hideRunBar();
        Handler handler = this.handler;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        releaseWake();
        super.onDestroy();
    }

    @Override // android.accessibilityservice.AccessibilityService
    public void onInterrupt() {
        Logger.log(this, "无障碍服务被中断");
        sConnected = false;
        try {
            A11yKeeper.scheduleQuickGuard(this, 3000L, 1211);
        } catch (Throwable ignored) {
        }
    }

    @Override // android.app.Service
    public boolean onUnbind(Intent intent) {
        sConnected = false;
        Logger.log(this, "无障碍服务被系统解绑，已安排 3 秒 / 20 秒后自愈重绑");
        try {
            A11yKeeper.scheduleQuickGuard(this, 3000L, 1211);
            A11yKeeper.scheduleQuickGuard(this, 20000L, 1212);
        } catch (Throwable ignored) {
        }
        return true;    // 允许系统重新绑定本服务
    }

    @Override // android.accessibilityservice.AccessibilityService
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        sConnected = true;
        sConnectedAt = System.currentTimeMillis();
        A11yKeeper.beat(this);
        // 2.1.300：每 10 秒写一次心跳，让保活能分清「服务活着」和「设置写着开、其实已解绑」，
        // 不再靠「10 分钟没心跳」去强写设置（那等于每 10 分钟把自己踢下线一次）。
        beatHandler.removeCallbacks(beatTick);
        beatHandler.postDelayed(beatTick, 10 * 1000L);
        // 2.1.172：服务起来就把系统的「口袋防误触」静默关掉（只在 nubia 这类有该键的机器上生效），
        // 否则该页会把整屏触摸拦在系统层，后面任何点击都落空。
        try {
            PocketGuard.apply(this);
        } catch (Throwable ignored) {
        }
        this.handler = new Handler(Looper.getMainLooper());
        this.kwOwner = getResources().getStringArray(R.array.kw_owner);
        this.kwCharge = getResources().getStringArray(R.array.kw_charge);
        this.kwMember = getResources().getStringArray(R.array.kw_member);
        this.kwCheckin = getResources().getStringArray(R.array.kw_checkin);
        this.kwSigned = getResources().getStringArray(R.array.kw_signed);
        this.kwSuccess = getResources().getStringArray(R.array.kw_success);
        this.kwClose = getResources().getStringArray(R.array.kw_close);
        this.kwConfirm = getResources().getStringArray(R.array.kw_confirm);
        this.kwPopup = getResources().getStringArray(R.array.kw_popup);
        this.kwLaunchAlways = getResources().getStringArray(R.array.kw_launch_always);
        this.kwLaunchOnce = getResources().getStringArray(R.array.kw_launch_once);
        this.kwLaunchPopup = getResources().getStringArray(R.array.kw_launch_popup);
        this.kwSelfPage = getResources().getStringArray(R.array.kw_self_page);
        this.kwOwnerService = getResources().getStringArray(R.array.kw_owner_service);
        this.kwSignCard = getResources().getStringArray(R.array.kw_sign_card);
        CoordBook.migrateVersion(this, 174);
        CoordBook.clearSignDaysIfBelow(this, 178);
        Notifier.init(this);
        Logger.log(this, "无障碍服务已连接（识别方式：" + (Build.VERSION.SDK_INT >= 30 ? "截图 + PaddleOCR PP-OCRv4（内嵌，图像+文字识别）" : "控件文字（Android 11 以下无截图）") + "）");
        if (License.locked(this)) {
            Logger.log(this, "授权未通过，无障碍服务只保持连接，不加载流程也不排程");
            return;
        }
        // 2.1.297：掉线自愈续跑。markResume 只记 3 分钟内的中断，过期不追。
        final int resumeStage = A11yKeeper.takeResume(this);
        if (resumeStage > 0) {
            Logger.log(this, "无障碍已自动重连，把刚被断掉的那一轮重跑一遍（原中断在第 " + resumeStage + " 阶段）");
            this.handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        startTask("无障碍掉线自动续跑");
                    } catch (Throwable t) {
                        Logger.log(CheckinAccessibilityService.this, "续跑失败：" + t);
                    }
                }
            }, 1200L);
        }
        new Thread(new Runnable() {
            @Override // java.lang.Runnable
            public final void run() {
                CheckinAccessibilityService.this.handleOnServiceConnected0();
            }
        }, "ocr-warmup").start();
        this.handler.postDelayed(new Runnable() {
            @Override // java.lang.Runnable
            public final void run() {
                (CheckinAccessibilityService.this).handleOnServiceConnected1();
            }
        }, 2500L);
        CheckinScheduler.scheduleDaily(this);
        CheckinScheduler.scheduleReminderDaily(this);
    }

    public void startTask(String str) {
        String str2;
        Records.Item item;
        if (this.handler == null) {
            this.handler = new Handler(Looper.getMainLooper());
        }
        if (this.busy) {
            Logger.log(this, "已有任务在执行，忽略本次触发：" + str);
            return;
        }
        long currentTimeMillis = System.currentTimeMillis();
        if (str != null && str.equals(this.lastStartSource) && currentTimeMillis - this.lastStartAt < 4000) {
            Logger.log(this, "4 秒内收到同一来源的重复触发（" + str + "），忽略，避免连跑两轮");
            return;
        }
        this.lastStartAt = currentTimeMillis;
        str2 = "";
        this.lastStartSource = str == null ? "" : str;
        boolean z = str != null && (str.contains("手动") || str.contains("强制"));
        if (!Config.isEnabled(this) && !z) {
            Logger.log(this, "自动签到开关已关闭，跳过：" + str);
            return;
        }
        if (!Config.isEnabled(this) && z) {
            Logger.log(this, "自动签到开关是关的，但本次是" + str + "（用户手动点），照常执行");
        }
        License.State state = License.state(this);
        if (!state.canRun()) {
            Logger.log(this, "授权未通过（" + state.desc() + "，机器码 " + state.machine + "，识别号 " + state.idCode + "），跳过本次" + str);
            Toast.makeText(this, "未激活（" + state.desc() + "），请打开 App 购买并激活", 1).show();
            try {
                Intent intent = new Intent(this, (Class<?>) MainActivity.class);
                intent.addFlags(268435456);
                startActivity(intent);
                return;
            } catch (Throwable th) {
                return;
            }
        }
        if (SignGuard.okToday(this) && !z) {
            Logger.log(this, "今天已签到成功（第 " + SignGuard.okDay(this) + " 天 · " + SignGuard.okHow(this) + "），后台判定今天不再跑流程，明天 " + String.format(Locale.CHINA, "%02d:%02d", Integer.valueOf(Config.hour(this)), Integer.valueOf(Config.minute(this))) + " 再自动执行；本次触发：" + str);
            return;
        }
        if (SignGuard.okToday(this) && z) {
            Logger.log(this, "今天已签到成功（第 " + SignGuard.okDay(this) + " 天 · " + SignGuard.okHow(this) + "），本次是" + str + "，照常跑一轮复核（签到页会判「已签到」后收工、刷新截图）");
        }
        if (isScheduledSource(str) && (item = Records.todayDoneWithShot(this)) != null) {
            StringBuilder append = new StringBuilder().append("今天已打卡（").append(item.statusText()).append(" · ").append(item.timeText());
            if (item.shotPath != null && !item.shotPath.trim().isEmpty()) {
                str2 = "，截图 " + item.shotPath;
            }
            Logger.log(this, append.append(str2).append("），跳过本次").append(str).toString());
            return;
        }
        this.busy = true;
        this.ocrBusy = false;
        this.finishedOnce = false;
        this.misBacks = 0;
        final int roundId = this.runIdRef.incrementAndGet();
        this.runId = roundId;
        if (this.shotFallback != null && this.handler != null) {
            this.handler.removeCallbacks(this.shotFallback);
        }
        this.shotFallback = null;
        ShotArchive.pruneIfDue(this);
        this.abortRequested = false;
        this.activityBackTries = 0;
        this.lastPageSig = "";
        this.stallTicks = 0;
        this.backOffCount = 0;
        this.closeCount = 0;
        this.scrollChargeCount = 0;
        this.scrollMemberCount = 0;
        this.scrollSignCount = 0;
        this.signTapCount = 0;
        this.signCycleDay = 0;
        this.signByCoord = false;
        this.signCoordRetry = false;
        this.signTapX = -1;
        this.signTapY = -1;
        this.signSignedBefore = -1;
        this.signUpExtra = 0;
        this.ownerServiceClicked = false;
        this.homeTapCount = 0;
        // 2.1.179：didiDeepBacks 原来不随每轮开始复位，会跨轮累积成 3。
        // 一旦上一轮把 3 次「退深层页」额度用完，下一轮就跳过退页、直接重新拉起回到
        // 仍是深层页（优惠券列表），最后报「首页顶部没找到「车主」分类」白白失败一轮。
        this.didiDeepBacks = 0;
        this.actedThisPass = false;
        this.lastTapX = -1;
        this.lastTapY = -1;
        this.lastTapAt = 0L;
        this.lastUnlockTryAt = 0L;
        this.lockFirstSeenAt = 0L;
        this.unlockTryCount = 0;
        this.lockEnterCount = 0;
        this.frameLockIgnoreUntil = 0L;
        this.lastShotPath = "";
        this.ocrError = "";
        this.sourceLabel = str != null ? str : "";
        this.pkg = Config.targetPackage(this);
        long currentTimeMillis2 = System.currentTimeMillis();
        this.taskStart = currentTimeMillis2;
        // 2.1.340（实测 bug）：每轮开跑时把「本轮已点过几次我的 / 会员中心 / 签到」这些计数一并复位。
        // 原来只在「误触兜底重跑」里复位 —— 于是本轮结束后再跑一轮时，mineTapDone 还是上一轮的 1，
        // 「我的」根本不点，直接拿上一轮的条带指纹判「页面切走了」就进「找会员中心」，
        // 在「充电站列表」页上按 597,1452 点一下（那里什么都没有）→ 卡 15 秒 → 杀掉滴滴重跑（2.1.339 复测轮实测 29.9 秒）。
        resetRoundProgress();
        this.stage = 1;
        this.stageStart = currentTimeMillis2;
        // 2.1.328（必需）：阶段停留计时也必须跟着新一轮清零。原来这里没清 stageEnterAt，
        // 上一轮的进入时刻会跨轮残留（上一轮 17:42 开始，下一轮 17:43:28 开跑 4 秒就被判「停留超过 1 分钟」白重启一次）。
        // 超时口径收到 15 秒后，这个残留在开跑瞬间就会误触发，所以必须一并清零。
        this.stageEnterAt = currentTimeMillis2;
        this.nextDelay = 360L;
        Logger.log(this, "==== 开始执行（" + str + "），目标包名 " + this.pkg + " ====");
        // 2.1.306（用户口径）：每轮先把手机真实分辨率读出来并写入本地配置，坐标全部按它换算
        Logger.log(this, Screen.describe(this));
        CoordBook.syncProfile(this);
        Logger.log(this, "开跑时指纹服务：" + fpDump());
        acquireWake();
        // 2.1.223：抢在滴滴冷启动的那几秒里把 OCR 引擎（ONNX 模型）预热好，
        // 免得「点了执行 → 好几秒没动静」里还夹着一次模型加载。
        new Thread(() -> {
            try {
                PaddleOcr.ensureInit(this);
            } catch (Throwable ignored) {
            }
        }, "ocr-warm").start();
        hardenKeepAlive();
        healKeyguardIfLeftDisabled();
        this.keyguardBypassTried = false;
        this.pinSubmitCount = 0;
        if (isKeyguardLocked() && hasRoot()) {
            String pin = Config.pin(this);
            if (pin.isEmpty()) {
                Logger.log(this, "未设置解锁密码，锁屏状态下无法自动解锁（请在设置→锁屏解锁密码里填写）");
                Notifier.notify(this, 4, "请先填写解锁密码", "自动签到要在解锁状态下进行：请在 App 设置里填写手机锁屏密码后重试。");
            } else if (unlockByRoot(pin)) {
                Logger.log(this, "root 注入解锁成功，继续签到");
            } else {
                Logger.log(this, "自动解锁未成功，等待手动解锁（解锁后自动继续）");
            }
        }
        killTargetBeforeLaunch();
        launchTarget();
        this.settleUntil = System.currentTimeMillis() + LAUNCH_GAP_MS;
        this.handler.postDelayed(this.tick, LAUNCH_GAP_MS);
        this.handler.postDelayed(this.timeoutTask, TASK_TIMEOUT_MS);
        this.blackFrameRetry = 0;
        this.shotPending = false;
        this.recordBackTried = false;
        this.shotBackCount = 0;
        this.activityBackCount = 0;
        this.overlayCoolUntil = 0L;
        this.popupCloseTried = false;
        this.adOverlayTaps = 0;
        this.navRecoverCount = 0;
        this.lastNavRecoverAt = 0L;
        this.stationDetailBackCount = 0;
        this.chargeIdleWait = 0;
        this.signIdleWait = 0;
        this.immediateMineTaps = 0;
        this.memberTapCount = 0;
        this.chainModes.clear();
        this.skipOnceLogged = false;
        this.paused = false;
        this.pausedAccum = 0L;
        this.pauseBeganAt = 0L;
        startWatchdog();
        startPulse();
        showRunBar();
    }

    // ===================== 2.1.366 节点文字流程（唯一取坐标方式） =====================
    /** 链路五个入口一律「节点文字/描述取 bounds 中心 → 写配置 → 以后只读配置坐标」。 */
    private static final String A_SIGN_BTN = "sign_btn";
    private static final String[] TX_FUEL = {"加油/充电", "加油充电", "加油／充电"};
    /** 2.1.367：「充电就是快」只用于 OCR 文本识别（该页是 H5，控件树没有文字），不再走节点文字。 */
    private static final String[] TX_CHARGE = {"充电就是快"};
    private static final String[] TX_MINE = {"我的"};
    private static final String[] TX_MEMBER = {"会员中心"};
    private static final String[] TX_SIGN = {"签到", "立即签到", "去签到"};
    private static final String[] TX_COUPON = {"优惠券", "我的优惠券", "优惠券中心"};

    /** 本轮流程状态（2.1.366）。 */
    private boolean flowSignTapped = false;
    /** 2.1.370：本轮判出来的签到天数（本页「已签到」格数 / 第 N 天），0 表示还没判。 */
    private int signDay = 0;
    private boolean flowSignShotOk = false;
    /** 2.1.405：会员中心那几帧里记下来的「签到领券」卡片纵向范围（截图那一刻这一帧可能还没渲染出这几个字）。 */
    private int signCardTopHint = -1;
    private int signCardBottomHint = -1;
    private boolean flowBackDone = false;
    private boolean flowCouponTapped = false;
    private int flowCouponFrames = 0;

    // 2.1.382（用户口径 A 方案）：点「我的」后如果这一下被吞（页面仍停在充电首页/站列表），
    // 允许用配置里同一个坐标补点一次 —— 只补「我的」这一下，不点别处、不加滑动、不改坐标。
    private long mineTapAt = 0L;
    private boolean mineRetryDone = false;
    /** 2.1.391：整屏浮层把「我的」压住时拦住补点的日志一次性开关。 */
    private boolean mineOverlayHoldLogged = false;

    // 2.1.384：卡死兜底用。lastTickAt 记录"最近一次真的出了一帧"的时刻；ocrBusySince 记录识别开始时刻。
    private volatile long lastTickAt = 0L;
    private volatile long ocrBusySince = 0L;
    private volatile boolean ocrWatchWasBusy = false;
    private int relaunchTries = 0;

    /**
     * 控件树里按「文字或描述完全相等」找目标节点，取最靠下的那个（底栏 tab / 主按钮都在页面下部），
     * 整块容器（宽近满屏或高过 1/5 屏）不算点击目标。
     */
    private ScreenOcr.Word nodeExact(String[] names) {
        java.util.List<ScreenOcr.Word> nw = nodeWords();
        int[] scr = realScreen();
        ScreenOcr.Word best = null;
        for (ScreenOcr.Word w : nw) {
            if (w == null || w.text == null) {
                continue;
            }
            String t = w.text.replace(" ", "").replace("\u3000", "").trim();
            if (t.isEmpty()) {
                continue;
            }
            boolean hit = false;
            for (String n : names) {
                if (n != null && t.equals(n)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                continue;
            }
            if (w.box.width() <= 0 || w.box.height() <= 0) {
                continue;
            }
            if (w.box.width() > scr[0] * 0.92f) {
                continue;
            }
            if (w.box.height() > scr[1] * 0.22f) {
                continue;
            }
            if (best == null || w.centerY() > best.centerY()) {
                best = w;
            }
        }
        return best;
    }

    /** 一步：等本页节点出现（页面到达判据）→ 没配置就用节点坐标写配置 → 按配置坐标点 → 切下一步。 */
    private void flowNodeStep(String key, String label, String[] names, int next, long now) {
        int[] scr = realScreen();
        int[] px = CoordBook.getPx(this, key, scr[0], scr[1]);
        ScreenOcr.Word w = nodeExact(names);
        // 2.1.368（用户口径）：到达判据 —— 本帧控件树里必须出现该页的节点，才允许点。
        // 页面还没切完时底栏节点不存在，此时按配置坐标点会点空/点到内容区，必须先等节点出现。
        if (w == null) {
            Logger.log(this, "本页「" + label + "」节点还没出现（页面没到），这一帧不点，等下一帧");
            this.nextDelay = 200L;
            return;
        }
        if (px == null) {
            CoordBook.putPx(this, key, w.centerX(), w.centerY(), scr[0], scr[1], label);
            Logger.log(this, "首次安装：「" + label + "」取节点 bounds 中心 @" + w.centerX() + "," + w.centerY()
                    + "（本机 " + scr[0] + "×" + scr[1] + "），已写入配置 " + key);
            markChainMode(label, "节点文字");
            tapPoint(w.centerX(), w.centerY(), "「" + label + "」（节点文字，已写配置）", A_CHARGE_MINE.equals(key));
        } else {
            markChainMode(label, "坐标");
            Logger.log(this, "「" + label + "」读配置坐标 @" + px[0] + "," + px[1] + " 直接点（只读配置，不取坐标）");
            tapPoint(px[0], px[1], "「" + label + "」（配置坐标）", A_CHARGE_MINE.equals(key));
        }
        if (A_CHARGE_MINE.equals(key)) {
            // 2.1.382（用户口径 A 方案）：记下「我的」这一下的时刻，供后面判断"这一下是不是被吞了"。
            this.mineTapAt = now;
            this.mineRetryDone = false;
            // 2.1.399（提速，只动等待）：这条链现在点得早，站列表还在渲染时底栏「我的」会把点击吞掉，
            // 原来要等一整帧 OCR（3 秒）才补点。这里改成 900ms 后只看控件树（几毫秒、不做识别）：
            // 「会员中心」还没出现、底栏「我的」还在 → 按同一配置坐标补点一次（只补一次、不点别处）。
            this.handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!busy || paused || mineRetryDone || stage != ST_MEMBER) {
                        return;
                    }
                    if (nodeExact(TX_MEMBER) != null) {
                        return;
                    }
                    if (nodeExact(TX_MINE) == null) {
                        return;
                    }
                    int[] s2 = realScreen();
                    int[] m = CoordBook.getPx(CheckinAccessibilityService.this, A_CHARGE_MINE, s2[0], s2[1]);
                    if (m == null) {
                        return;
                    }
                    mineRetryDone = true;
                    Logger.log(CheckinAccessibilityService.this, "「我的」这一下被吞（900ms 后底栏还停在站列表、会员中心没出现），按同一配置坐标 @" + m[0] + "," + m[1] + " 用真实手势早补点一次");
                    tapRetrySameSpot(m[0], m[1], "「我的」（早补点，真实手势）");
                }
            }, 900L);
        }
        enter(next, now);
    }

    /**
     * 2.1.367（用户口径）：H5 页（如「选择能源类型」）控件树里没有文字，这一步改为 OCR 文本识别取坐标。
     * 没配置 → 本帧 OCR 认出「充电就是快」，取框中心写配置并点；已有配置 → 只读配置坐标点，不跑识别。
     */
    private void flowOcrStep(String key, String label, String[] names, int next,
                             List<ScreenOcr.Word> list, long now) {
        int[] scr = realScreen();
        int[] px = CoordBook.getPx(this, key, scr[0], scr[1]);
        // 2.1.379（用户口径）：「充电就是快」这一步仍然只读配置坐标、不跑文字识别取点；
        // 但点之前必须确认「选择能源类型」这一屏已经真的渲染出来。
        // 之前少了这道闸门：点「加油/充电」后 0.2 秒就按配置坐标点，页面还在动画/渲染，点击被吞掉，
        // 页面停在能源选择页 → 「我的」节点永远不出现 → 卡满 15 秒超时重跑（两轮 26 秒就是这么来的）。
        // 2.1.380：这一页是 H5，控件树里经常根本没有文字（2.1.379 只按节点判会把流程卡死），
        // 所以判据取二选一：控件树认到能源页，或本帧弹窗识别那趟 OCR 里出现「选择能源类型/充电就是快」。
        // 这里只是"到没到这一页"的放行条件，不参与取坐标，取坐标仍然只读配置。
        // 2.1.399（用户口径）：能源选择页这一屏不再做到达判定（没有弹窗、不需要确认），
        // 有配置坐标就直接点，延迟 0；判定只在「首装没坐标要靠 OCR 学一次」时由识别结果自己保证。
        if (px != null) {
            markChainMode(label, "坐标");
            Logger.log(this, "「" + label + "」读配置坐标 @" + px[0] + "," + px[1] + " 直接点（只读配置，不取坐标）");
            tapPoint(px[0], px[1], "「" + label + "」（配置坐标）");
            enter(next, now);
            return;
        }
        // 2.1.370（用户口径）：先按本帧控件树里的节点文字取 bounds 中心写配置；
        // 这一页是 H5、控件树里压根没有文字时，才退到 OCR 文本识别（同一份配置，都会写进去）。
        ScreenOcr.Word node = nodeExact(names);
        if (node != null) {
            CoordBook.putPx(this, key, node.centerX(), node.centerY(), scr[0], scr[1], label);
            Logger.log(this, "首次安装：节点文字「" + label + "」取 bounds 中心 @" + node.centerX() + ","
                    + node.centerY() + "（本机 " + scr[0] + "×" + scr[1] + "），已写入配置 " + key);
            markChainMode(label, "节点文字");
            tapPoint(node.centerX(), node.centerY(), "「" + label + "」（节点文字，已写配置）");
            enter(next, now);
            return;
        }
        ScreenOcr.Word w = null;
        for (String n : names) {
            w = findExactWord(list, n, 0.0f, 1.0f);
            if (w != null) {
                break;
            }
        }
        if (w == null) {
            Logger.log(this, "OCR 里还没出现「" + label + "」，这一帧不点，等下一帧");
            this.nextDelay = 200L;
            return;
        }
        int cx = w.centerX();
        int cy = w.centerY();
        CoordBook.putPx(this, key, cx, cy, scr[0], scr[1], label);
        Logger.log(this, "首次安装：OCR 认出「" + label + "」@" + cx + "," + cy + "（本机 " + scr[0] + "×" + scr[1]
                + "），已写入配置 " + key);
        markChainMode(label, "OCR 文字");
        tapPoint(cx, cy, "「" + label + "」（OCR 文字，已写配置）");
        enter(next, now);
    }

    /** 点完「签到」立即截图：2.1.404 起只存「签到领券」那张局部图（整屏图不落盘），放进记录页。 */
    private void shotSignCard() {
        final long rid = this.runId;
        this.shotPending = true;
        Logger.log(this, "签到已点击：立即截图存入记录页");
        captureScreen(new ShotCallback() {
            @Override
            public void onShot(Bitmap bitmap, String err) {
                CheckinAccessibilityService.this.shotPending = false;
                if (rid != CheckinAccessibilityService.this.runId || CheckinAccessibilityService.this.finishedOnce
                        || !CheckinAccessibilityService.this.busy) {
                    return;
                }
                if (bitmap == null) {
                    Logger.log(CheckinAccessibilityService.this, "签到截图没拿到画面（" + err + "），下一帧再补");
                    return;
                }
                // 2.1.404（用户口径）：签到记录里只放「签到领券」那张局部图 —— 恢复旧版做法，
                // 全屏截图不再落盘、也不再进记录（点开记录看大图看到的也是这张局部图）。
                Bitmap card = makeSignCardBitmap(bitmap);
                String path = saveShot(card != null ? card : bitmap, "sign");
                if (card != null) {
                    card.recycle();
                }
                if (path != null && !path.isEmpty()) {
                    lastShotPath = path;
                }
                flowSignShotOk = true;
                Logger.log(CheckinAccessibilityService.this, "签到局部图已存进记录页：" + (path == null ? "" : path));
            }
        });
    }

    /**
     * 2.1.404（用户口径）：只裁「签到领券」那张进度卡，整屏图不存。
     * 取纵向范围的三级兜底（全按本帧文字，不写死某机型的百分比）：
     *   ① 本帧 OCR 里有「签到领券」→ 用它上下各留一点边；
     *   ② 控件树/OCR 里有「第N天 / 连续签到…优惠券」这些卡片字 → computeCardRect 算；
     *   ③ 都认不到（整页还没渲染）→ 先不裁，拿整屏图顶上，避免记录里空图。
     */
    /**
     * 2.1.405（用户口径）：截图那一刻（点完签到/判完已签到）这一帧经常还没把「签到领券」这几个字渲染出来，
     * 于是裁不出局部图、退化成整屏图。所以在会员中心的每一帧先把卡片纵向范围记下来给截图用。
     */
    private void rememberSignCardRect(List<ScreenOcr.Word> list) {
        try {
            if (list == null || list.isEmpty()) {
                return;
            }
            int[] scr = realScreen();
            int top;
            int bottom;
            int[] band = signCardBand(list, scr[1]);
            if (band != null) {
                top = Math.max(0, band[0]);
                bottom = Math.min(scr[1], band[1]);
            } else {
                int[] r = computeCardRect(list, scr[0], scr[1]);
                if (r == null) {
                    return;
                }
                top = Math.max(0, r[0]);
                bottom = Math.min(scr[1], r[1]);
            }
            if (bottom - top >= 60) {
                this.signCardTopHint = top;
                this.signCardBottomHint = bottom;
            }
        } catch (Throwable ignored) {
        }
    }

    private Bitmap makeSignCardBitmap(Bitmap b) {
        if (b == null) {
            return null;
        }
        try {
            int w = b.getWidth();
            int h = b.getHeight();
            int top = -1;
            int bottom = -1;
            int[] band = signCardBand(this.frameWords, h);
            if (band != null) {
                top = Math.max(0, band[0]);
                bottom = Math.min(h, band[1]);
            } else {
                int[] r = computeCardRect(this.frameWords, w, h);
                if (r != null) {
                    top = Math.max(0, r[0]);
                    bottom = Math.min(h, r[1]);
                }
            }
            if ((top < 0 || bottom - top < 60) && this.signCardTopHint >= 0 && this.signCardBottomHint - this.signCardTopHint >= 60) {
                top = this.signCardTopHint;
                bottom = this.signCardBottomHint;
                Logger.log(this, "签到卡片这一帧没渲染出来，用前面帧记下的位置裁剪：y " + top + "~" + bottom);
            }
            if (top < 0 || bottom - top < 60) {
                Logger.log(this, "签到卡片没找到「签到领券」文字框，这一轮记录先按整屏图存");
                return null;
            }
            Bitmap crop = Bitmap.createBitmap(b, 0, top, w, bottom - top);
            Logger.log(this, "签到局部图裁剪：y " + top + "~" + bottom + "（" + w + "×" + (bottom - top) + "）");
            return crop;
        } catch (Throwable th) {
            Logger.log(this, "签到卡片裁剪失败：" + th);
            return null;
        }
    }

}
