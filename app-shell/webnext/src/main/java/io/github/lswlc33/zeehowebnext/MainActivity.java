package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.net.VpnService;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import io.github.lswlc33.zeehowebnext.cast.ZeehoCastBridge;
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastShell;

import java.util.Locale;

/**
 * 极核面板的纯 WebView 壳。
 *
 * 不打包任何网页资源，只做四件事：
 *   1. 首次启动把线上单文件页面缓存到 files/webcache；
 *   2. 后续启动从本地快照加载，后台静默检查 version.json 并下载新快照；
 *   3. 新快照只在下次冷启动或用户空闲 5 秒时启用；
 *   4. 把系统栏/刘海/键盘 insets 和深浅色通过 ZeehoShell 桥告诉网页。
 */
public final class MainActivity extends Activity {

    private static final String TAG = "ZeehoWebNext";
    static final String PROD_BASE_FOR_CACHE = "https://lswlc33.github.io/zeeho-3d-models/";
    private static final String PREFS = "webnext";
    private static final String K_DARK = "last_dark";
    private static final String[] INDUCTIVE_THEME_KEYS = {"page", "surface", "inset", "text", "muted", "primary",
        "onPrimary", "primaryContainer", "onPrimaryContainer", "success", "warning", "danger"};
    private static final String K_BACKGROUND = "last_theme_background";
    private Integer themeBackground;
    private static final String K_CHECK = "last_check_at";
    /**
     * 上次运行时的**壳 versionCode**（见 checkShellUpgrade）。
     *
     * 为什么需要：壳更新后页面可能跑不起来（桥接约定变了），或者线上面板已经换了一版而本地
     * 快照还是旧的。以前只有"每 30 秒一次"的常规检查，而用户升级完立刻打开、页面又恰好跑不起来时，
     * 那次检查还没来得及触发就已经卡住了。这里在启动时比一次 versionCode：
     * 变了就**立刻重查一次远端 build**（不等节流），但不预先丢掉 active——
     * 弱网下丢缓存等于首屏直接白屏，宁可先用旧的、下好了新的再切。
     */
    private static final String K_SHELL_VC = "last_shell_vc";
    private static final long IDLE_MS = 5000;
    private static final long BACK_EXIT_MS = 2000;
    private static final long UPDATE_CHECK_GAP_MS = 30000;
    private static final int REQ_LOCATION = 1002;
    private static final int REQ_VPN = 1004;
    /** 网页 <input type=file>（抓取账号 id 选二维码图）的请求码；不能与上面重复。 */
    private static final int REQ_FILE_CHOOSER = 1005;
    /** 网页 getUserMedia（投屏页摄像头扫码）的请求码；不能与上面重复。 */
    private static final int REQ_CAMERA = 1006;
    private static final int REQ_AUDIO = 1010;
    private static final String AUDIO_RECORD_JS =
        "(function(ticket,generation){try{return window.top===window&&!document.querySelector('iframe,frame')"
        + "&&!document.hidden&&window.APP.audioSources.captureCurrent(ticket,generation)===true;}catch(e){return false;}})";

    /** 原生 request 无 main-frame 字段，额外核验顶层面板正在等待的扫码动作；含 frame 的文档不放行。 */
    private static final String CAMERA_SCAN_JS =
        "(function(ticket,generation){try{var A=window.APP,U=window.UI,s=A&&A.cast&&A.cast.CS;"
            + "return window.top===window&&!document.querySelector('iframe,frame')&&!document.hidden"
            + "&&A.inShell()===true&&s&&s.scan&&!s.scan.cancelled&&s.scan.pending===true"
            + "&&s.scan.handle===s.handle&&s.scan.gen===s.gen&&U.currentSheet()===s.handle&&s.scan.ticket===ticket&&String(s.scan.gen)===generation;"
            + "}catch(e){return false;}})";

    private static final String BACK_JS =
        "(function(){try{"
            + "if(window.APP&&typeof window.APP.back==='function'){var r=window.APP.back();if(r)return r;}"
            + "var s=document.querySelector('.sheet.show');"
            + "if(s){window.UI.back();return 'sheet';}"
            + "if(window.APP&&window.APP.state&&window.APP.state.tab!=='home'){"
            + "var t=document.querySelector('.tab[data-tab=home]');"
            + "if(t){t.click();return 'home';}}"
            + "return 'exit';}catch(e){return 'exit';}})()";

    /**
     * 空闲判定：**有弹层就算忙**（用户正看着一层东西，别在这时候整页 reload 把内容抽走），
     * 或者**焦点在任何一个可编辑元素上**。
     *
     * 以前只认 INPUT / TEXTAREA 两个 tagName：contenteditable、<select>、以及"输入法开着但
     * activeElement 已经不是 input"的情况都会被判成 idle，于是新快照会在用户正在填东西时
     * 提为 active 并 reload——表单内容直接丢掉。现在用 isContentEditable + tagName 一起判。
     */
    private static final String IDLE_JS =
        "(function(){var a=document.activeElement;var t=a&&a.tagName;"
            + "var edit=!!a&&(a.isContentEditable===true||t==='INPUT'||t==='TEXTAREA'||t==='SELECT');"
            + "return (document.querySelector('.sheet.show')||document.querySelector('dialog[open]')||edit)?'busy':'idle';})()";

    private FrameLayout root;
    private WebView webView;
    private WebCache cache;
    private ShellBridge bridge;
    private PanelLine panelLine;
    /** 「App 代发请求」桥（页面里的 window.ZeehoShellTxn）：账号页选备用通道时经它发请求。 */
    private WebRequestBridge txnBridge;
    private volatile MarketRoute marketRoute;
    /**
     * 车机投屏的 JS 桥（页面里的 {@code window.ZeehoCast}）。
     * 必须留字段强引用：WebView 侧不保证持住 JavaBridge 对象，被 GC 掉的表现是
     * 页面调 {@code window.ZeehoCast.xxx()} 报 “object has no method”。
     */
    private ZeehoCastBridge castBridge;
    private String baseUrl = PROD_BASE_FOR_CACHE;
    private String versionName = "1.0";
    private int versionCode;
    private boolean debugBuild;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final NearbyVehicle nearbyVehicle = new NearbyVehicle(this, main);
    private static final int REQ_NEARBY_PERMISSION = 0x5D08;
    private WallpaperTransferJobs.FrozenNavigation nearbyPermissionNavigation, nearbyPermissionResult;

    /** 每条线最多一个运行任务和一个待办；慢磁盘不能让点击/生命周期堆出无界线程或队列。 */
    static final class LatestWork {
        private final java.util.concurrent.atomic.AtomicReference<Runnable> pending =
            new java.util.concurrent.atomic.AtomicReference<>();
        private final java.util.concurrent.atomic.AtomicBoolean running =
            new java.util.concurrent.atomic.AtomicBoolean();
        private final java.util.concurrent.ExecutorService io;

        LatestWork(String name) {
            io = java.util.concurrent.Executors.newSingleThreadExecutor(work -> {
                Thread thread = new Thread(work, name);
                thread.setDaemon(true);
                return thread;
            });
        }

        void execute(Runnable work) {
            pending.set(work);
            schedule();
        }

        private void schedule() {
            if (running.compareAndSet(false, true)) io.execute(this::drain);
        }

        private void drain() {
            try {
                Runnable work;
                while ((work = pending.getAndSet(null)) != null) {
                    try { work.run(); }
                    catch (RuntimeException failure) {
                        // 不把可能带凭据/接口正文的异常内容写入普通日志。
                        Log.w(TAG, "shell background work failed: " + failure.getClass().getSimpleName());
                    }
                }
            } finally {
                running.set(false);
                if (pending.get() != null) schedule();
            }
        }
    }

    private volatile WallpaperTransferJobs wallpaperJobs;
    private final Object inductiveUserLock = new Object();
    private volatile InductiveUserSession inductiveUserSession;
    private volatile Ae4ControllerWrite ae4ControllerWrite;
    private static final int REQ_AE4_CONTROLLER_PERMISSION = 0x5D07;
    private boolean ae4PermissionPending;
    /** 一次性调试入口许可：由 {@link #postOpenBtDebug} 置位，{@code beginInductiveSession(mode=debug)} 消费。 */
    private volatile long btDebugEntryAllowedAt;
    private volatile String btDebugEntryVin = "";
    private volatile long btDebugEntryFrame;
    private static final int REQ_INDUCTIVE_USER_PERMISSION = 0x5D05;
    private InductiveUserSession inductivePermissionSession;
    private static final int REQ_RIDE_PERMISSION = 0x5D06;
    private volatile NativeStore.Session rideUiSession;
    private volatile String rideUiNavigation = "", rideUiTicket = "";
    private volatile String requestedRideId = "";
    private volatile long requestedRideAt;
    private boolean requestedRideWakePending, requestedRideWakeInFlight;
    private long requestedRideWakeSequence;
    private int requestedRideWakeRetries;
    private volatile String ridePermissionNavigation;
    private NativeStore.Session ridePermissionSession;
    private volatile boolean ridePermissionGps;
    private volatile String ridePermissionReason = "";
    private volatile WallpaperTransferJobs.FrozenNavigation wallpaperNavigation;
    private volatile boolean wallpaperReady;
    private static final int REQ_WALLPAPER_PERMISSION = 0x5D04;
    private WallpaperTransferJobs.FrozenNavigation wallpaperPermissionNavigation;
    private String wallpaperPermissionTicket;
    private String wallpaperRequestedPermission;
    private java.util.function.Consumer<Boolean> wallpaperPermissionCallback;
    private static final LatestWork INDUCTIVE_ENTRY_IO = new LatestWork("inductive-entry");
    private static final LatestWork PAUSE_IO = new LatestWork("shell-lifecycle");
    private static final LatestWork RESUME_IO = new LatestWork("shell-resume");
    private static final java.util.concurrent.atomic.AtomicBoolean PAUSE_RECONCILE =
        new java.util.concurrent.atomic.AtomicBoolean();
    // 只在 UI 线程读写；后台完成回调必须再次核对，离开/重载后不能补开旧页面。
    private long inductiveEntrySequence;
    private long inductiveEntryDeadline;
    private WebCache.Navigation inductiveEntryNavigation;
    private boolean inductiveEntryPending;
    private boolean inductiveLaunching;
    /**
     * 前台限定的 GPS 速度（孪生仪表的第二速度源，2026-11-08）。
     *
     * 只用 {@link LocationManager} 的原生定位，不碰模块 App 的感应链路；一次只登记一个监听器，
     * 生命周期与 inductive 会话同一套门（onStop / 导航变更 / 文档失信任一律撤掉）。
     * 字段跨 JS 桥线程与 UI 线程读写，故都用 volatile，登记/注销另用 {@link #gpsSpeedLock}
     * 串起来（否则 onPause 的注销可能插在 begin 的"已检查"和"已登记"之间，留下一个后台监听器）。
     */
    private volatile LocationManager gpsLocationManager;
    private volatile LocationListener gpsLocationListener;
    /**
     * 登记/注销的"代次"。每次 stop 或新的 begin 都 +1，**登记是在锁外做的**（见 beginGpsSpeed），
     * 所以登记回来必须比对代次：代次变了说明期间已经有人撤过权，自己刚登记的监听器要自己摘掉。
     * 这样锁内的临界区只搬字段、不含 Binder IPC，主线程的 onPause 不会被一次 requestLocationUpdates 挡住。
     */
    private final java.util.concurrent.atomic.AtomicLong gpsGeneration =
        new java.util.concurrent.atomic.AtomicLong();
    /** 登记/注销共用的极小临界区：只搬字段，不碰 IPC/IO。 */
    private final Object gpsSpeedLock = new Object();
    /** 当前登记在 LocationManager 上的提供者（gps / network），没在听时为空串。 */
    private volatile String gpsProvider = "";
    /** 最近一条**通过校验**的 fix：m/s * 3.6 得到的 km/h；没有有效 fix 时保持 NaN。 */
    private volatile double gpsSpeedKph = Double.NaN;
    /** 那条 fix 的 System.currentTimeMillis()，与 gpsSpeedKph 成对，绝不单独更新。 */
    private volatile long gpsSpeedAt;
    /** 单调序号，每接受一条有效 fix +1，供页面判断"这条读数是不是新的"。 */
    private final java.util.concurrent.atomic.AtomicLong gpsSpeedSequence =
        new java.util.concurrent.atomic.AtomicLong();
    /** 本次监听绑定的导航 id；只有它的 begin/poll/end 有效，别的文档不能接管监听器。 */
    private volatile String gpsNavigationId = "";
    private volatile int insetTop;
    private volatile int insetBottom;
    private volatile int insetLeft;
    private volatile int insetRight;
    private volatile boolean dark = true;
    private volatile boolean resumed;
    private volatile long resumeWorkSequence;
    private boolean pageLoaded;
    private boolean initRunning;
    private boolean updateRunning;
    /** 手动「更新并重启」已经受理（含等在途检查）。连点不能变成两轮下载。 */
    private boolean restartQueued;
    private volatile boolean destroyed;
    private volatile boolean engineBlocked;
    private long lastInteractionAt;
    private long startAt;
    private boolean backInFlight;
    /** 渲染进程崩过、还没等到新的 page commit（见 onRenderProcessGone / onBackPressed）。 */
    private boolean rendererDied;
    private long lastBackAt;
    private boolean idleApplyInFlight;
    /** onShowFileChooser 挂起的回调：选完图（或取消）必须回调一次，否则网页的 file input 会永久卡死。 */
    private ValueCallback<Uri[]> pendingFileUpload;
    private long lastCheckAt;
    /** 上次检查面板更新的**墙上时钟**（写进 K_CHECK）；lastCheckAt 是本进程内用的 elapsedRealtime。 */
    private long lastWallCheckAt;
    private String pendingGeoOrigin;
    private GeolocationPermissions.Callback pendingGeoCallback;
    /**
     * getUserMedia 挂起的授权请求（投屏页摄像头扫码）。
     * 必须在拿到权限结果、页面被销毁、或渲染进程崩溃时**恰好回一次** {@code deny()}，
     * 否则页面那句 {@code await getUserMedia} 永不 settle，扫码按钮会一直转圈。
     */
    private PermissionRequest pendingMediaRequest;
    private WebCache.Navigation pendingMediaNavigation;
    /** 系统权限结果没有 request 身份；旧对话框返回前不接下一轮，防迟到授权落到新请求。 */
    private boolean cameraPermissionInFlight;
    private final Object cameraScanLock = new Object();
    private final CameraScanBridge cameraScanBridge = new CameraScanBridge();
    // JS 桥在线程池上运行：可信文档快照、代次撤销与 UI 授权共用这把小锁，不在桥线程读 WebView。
    private WebCache.Navigation trustedCameraNavigation;
    private CameraScanTicket activeCameraScan;
    private CameraScanTicket pendingMediaTicket;
    private long cameraScanSequence;
    private final AudioRecordingBridge audioRecordingBridge = new AudioRecordingBridge();
    private CameraScanTicket activeAudioRecording, pendingAudioTicket;
    private PermissionRequest pendingAudioRequest;
    private WebCache.Navigation pendingAudioNavigation;
    private boolean audioPermissionInFlight;

    private View overlay;
    private View splash;
    private TextView overlayTitle;
    private TextView overlayStatus;
    private TextView overlayDetail;
    private ProgressBar overlayProgress;
    private Button overlayRetry;
    private Button overlayReset;
    private boolean overlayError;
    /** 慢网下载和解析允许等 3 分钟；真实网络/校验失败仍走各自的恢复出口。 */
    private static final long BOOT_READY_TIMEOUT_MS = 180_000L;
    /** 页面是否已在这一轮主文档导航中报 ready；commit 不算脚本运行成功。 */
    private volatile boolean pageReadySeen;
    private final String navigationSeed = java.util.UUID.randomUUID().toString();
    private long navigationSequence;
    private volatile WebCache.Navigation panelNavigation;
    private String documentStartedId = "";
    private volatile String visibleDocumentUrl = "";
    /** 遮罩只属于创建它的那轮导航，旧 ready/commit 不得撤掉新导航的错误。 */
    private String overlayNavigationId = "";
    private String watchdogNavigationId = "";

    private int lastInsetTop = -1;
    private int lastInsetBottom = -1;
    private int lastInsetLeft = -1;
    private int lastInsetRight = -1;
    /**
     * 350ms 只延迟受理，不在 Handler 上等身份锁。首次电量历史解密与小组件 Binder 可以很慢，
     * 放到进程级最新待办队列；暂停/快速返回后，旧 resume 任务不能再补启动服务。
     */
    private final Runnable backgroundWork = () -> {
        if (destroyed || !resumed) return;
        final long sequence = resumeWorkSequence;
        final Context app = getApplicationContext();
        final java.lang.ref.WeakReference<MainActivity> owner = new java.lang.ref.WeakReference<>(this);
        RESUME_IO.execute(() -> {
            MainActivity host = owner.get();
            if (host == null || host.destroyed || !host.resumed || host.resumeWorkSequence != sequence) return;
            // ⚠️ 2026-11-02：这里以前整段持 NativeStore.LOCK 调 MonitorService.start()。
            // 那条链会拉起前台服务 → onStartCommand → 读身份 → 首次 Keystore 解密，
            // 于是 Resume 期间这把锁被占很久，UI 线程和 JS 同步桥一起排队 = 用户说的
            // 「进去 1 秒后点一下整个卡住」。这些入口各自都会在内部做身份校验，
            // 不需要外层再拿一把全局锁。
            ShortcutHelper.ensure(app);
            if (!host.resumed || host.resumeWorkSequence != sequence) return;
            MonitorScheduler.ensure(app);
            if (!host.resumed || host.resumeWorkSequence != sequence) return;
            AutoTaskScheduler.ensure(app);
            if (host.destroyed || !host.resumed || host.resumeWorkSequence != sequence) return;
            MonitorService.start(app);
        });
        // 未知来源授权回来后继续安装是 UI 行为，不随调度/快捷方式移入后台线程。
        if (!destroyed && resumed && resumeWorkSequence == sequence) UpdateChecker.onResume(this);
    };

    private final Runnable idleTick = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !resumed) return;
            if (startupPrepared && cache != null && cache.hasPending() && !idleApplyInFlight
                && SystemClock.elapsedRealtime() - lastInteractionAt >= IDLE_MS) {
                checkPageIdleAndApply();
            }
            // 前台闲时的镜像测速（6h 节流）：后台轮询自己会挑测速时机，这里只补前台场景。
            // 交互中不打流量：跟上面的空闲应用同一道 5 秒空闲闸。
            // idleTick 是匿名 Runnable，this 不是 Activity，必须显式用 MainActivity.this。
            if (SystemClock.elapsedRealtime() - lastInteractionAt >= IDLE_MS) {
                UpdateChecker.maybeProbe(MainActivity.this);
            } else {
                // 用户又开始操作了：让在飞的测速立刻停下，别和前台请求抢带宽
                // （只判"启动那一刻"不够——测速要跑四个源，中途用户完全可以动起来）。
                UpdateChecker.abortProbe();
            }
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        acceptRideOpenIntent(getIntent());
        // 桌面、通知和组件入口都先留原生恢复出口；欢迎页不依赖网页资源。
        if (!getIntent().getBooleanExtra("from_recovery", false)) {
            // 普通入口只预检后进入，不强制停在欢迎页；健康记录由 Recovery 后台读取。
            RecoveryActivity.route(this, "");
            finish();
            return;
        }
        debugBuild = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        versionName = readVersionName();
        readDebugBaseUrl();

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        dark = sp.contains(K_DARK) ? sp.getBoolean(K_DARK, true) : isSystemDark();
        themeBackground = sp.contains(K_BACKGROUND) ? sp.getInt(K_BACKGROUND, 0) : null;
        // K_CHECK 里存的是**墙上时钟**（currentTimeMillis），不是 elapsedRealtime：
        // 后者是开机后的毫秒数，重启归零。以前把 elapsedRealtime 存进去，重启后读出来可能比
        // 当前值还大，`now - lastCheckAt` 变成负数 —— 30 秒的节流要么永久失效、要么永久挡住。
        lastWallCheckAt = sp.getLong(K_CHECK, 0L);
        // 壳升级过（versionCode 变了）→ 立刻重查一次远端面板，不等 30 秒节流：
        // 升级后页面跑不起来的场景里，用户往往打开就卡住，来不及等到那次常规检查。
        // 只清节流时间戳、**不预先丢 active**（弱网下丢缓存等于首屏白屏）。
        int lastVc = sp.getInt(K_SHELL_VC, 0);
        if (versionCode > 0 && lastVc != versionCode) {
            Log.i(TAG, "shell upgraded: vc " + lastVc + " -> " + versionCode + ", force panel re-check");
            lastWallCheckAt = 0L;
            sp.edit().putInt(K_SHELL_VC, versionCode).remove(K_CHECK).apply();
        }
        lastInteractionAt = SystemClock.elapsedRealtime();
        startAt = lastInteractionAt;

        setupWindow();
        root = new FrameLayout(this);
        root.setBackgroundColor(bgColor());
        setContentView(root);

        // 先查提供程序：须知取消/兜底只能放行兼容设备，不能先下载再让旧内核试跑。
        // 2026-11-06：UNKNOWN（版本号解析不了）不再直接劝离，交给网页闸门做实际能力检测
        //（见 WebViewCompatibility.blocksDownload 的说明）。
        WebViewCompatibility.Result engine = WebViewCompatibility.inspect();
        if (WebViewCompatibility.blocksDownload(engine)) {
            engineBlocked = true;
            returnToRecovery("engine");
            return;
        }
        // 阻止纯原生劝退页被 super.onResume 的全局回调唤起须知/ready 队列。
        DialogCoordinator.bind(this);
        if (!createWebView()) return;
        // 欢迎由原生恢复入口按安装记录处理；主页面不再重复叠加品牌启动图。

        cache = new WebCache(this, baseUrl);
        panelLine = new PanelLine(this);
        bridge = new ShellBridge(this);
        webView.addJavascriptInterface(bridge, "ZeehoShell");
        // 备用请求通道桥：白名单内（tapi/h5.zeehoev.com）代发页面签名好的请求。
        // 挂桥只是暴露能力，页面默认仍走网页直连，账号页里选「App 代发」才用它。
        txnBridge = new WebRequestBridge(this);
        webView.addJavascriptInterface(txnBridge, "ZeehoShellTxn");
        // 投屏桥（2026-10-30）：页面里的 window.ZeehoCast。挂桥本身不申请任何权限、不起服务，
        // 只是把方法暴露出去；真正开始投屏要等页面点“开始投屏”。
        castBridge = ZeehoCastShell.install(this, webView);
        // 权限**现在就申请一次**，别等用户点开始：Wi-Fi Direct 扫描和前台服务通知都要它，
        // 等点下去再弹窗会让第一次投屏必然失败一轮（这是 Motexa 那边的原始行为）。
        ZeehoCastShell.requestPermissions(this);
        applyBarAppearance(dark);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            applyInsets(insets);
            return insets;
        });
        root.requestApplyInsets();

        // 快照认证与启动健康检查异步串行完成后才加载；资源下载仍等软件须知放行。
        // 进程重启后如果还停在 vpn/waiting，但抓取服务已经不在了（同一进程，跟着一起死了），
        // 说明这一轮已经中断；留成 error 让页面提示，别让用户以为还在等。
        String capState = NativeStore.captureState(this);
        if (("vpn".equals(capState) || "waiting".equals(capState)) && !AutoCaptureService.isRunning()) {
            NativeStore.setCaptureState(this, "error", "抓取被中断（App 进程重启）");
        }
        // **「软件须知」挡在资源下载前面**（2026-11-04 用户要求：必须在下载资源之前发起）。
        // 以前它是等页面 ready 才弹——那会儿资源早下完了，属于"事后告知"。
        // 现在首次启动先只弹须知，点掉（或按返回）之后才继续 loadPage/startInitialization；
        // 已经看过这条提示的设备直接走原路径，不多一个字。
        if (StartupNotice.needsNotice(this)) {
            startAfterNotice();
        } else {
            startCachedPage();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        // 已通过恢复入口的宿主不能因另一条普通通知intent丢失标记而在onResume静默停摆。
        if (getIntent() != null && getIntent().getBooleanExtra("from_recovery", false)) intent.putExtra("from_recovery", true);
        setIntent(intent);
        acceptRideOpenIntent(intent);
        wakeRequestedRide();
    }

    private void acceptRideOpenIntent(Intent intent) {
        if (intent == null) return;
        String id = intent.getStringExtra("open_ride_recording");
        if (id == null || !id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) return;
        // 打开通知只能恢复已有记录；后续poll会匹配当前原生车辆与记录ID，不以intent创建连接。
        requestedRideId = id.toLowerCase(java.util.Locale.ROOT); requestedRideAt = SystemClock.elapsedRealtime();
        requestedRideWakePending = true;
        requestedRideWakeInFlight = false; requestedRideWakeRetries = 0; ++requestedRideWakeSequence;
        intent.removeExtra("open_ride_recording");
    }

    /** 通知只唤醒已有发现路径；未 ready/后台保留待办，不向脚本拼入 UUID 或扩大桥。 */
    private void wakeRequestedRide() {
        if (!requestedRideWakePending || requestedRideWakeInFlight) return;
        long age = SystemClock.elapsedRealtime() - requestedRideAt;
        if (requestedRideId.isEmpty() || age < 0 || age >= 120_000L) {
            requestedRideWakePending = false;
            return;
        }
        final WebCache.Navigation navigation = panelNavigation;
        final WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        if (!wallpaperForeground(frozen) || frozen.navigation != navigation || navigation == null
                || !inductiveDocumentCurrent(navigation, navigation.id)) return;
        final long sequence = requestedRideWakeSequence;
        requestedRideWakeInFlight = true;
        // 只传安全编码的当前导航，不传 UUID；脚本执行时再验文档自己的已确认 context。
        try {
            webView.evaluateJavascript("(function(nav){try{var a=window.APP;"
                + "if(document.hidden||document.readyState!=='complete'||!a||!a.inductiveUi"
                + "||typeof a.inductiveUi.resume!=='function'||typeof a.getInductiveUiContext!=='function')return false;"
                + "var c=a.getInductiveUiContext('twin');if(!c||c.navId!==nav||!c.isCurrent())return false;"
                + "a.inductiveUi.resume();return true;}catch(e){return false;}})("
                + JSONObject.quote(navigation.id) + ")", value -> main.post(() -> {
                    if (sequence != requestedRideWakeSequence) return;
                    requestedRideWakeInFlight = false;
                    long completedAge = SystemClock.elapsedRealtime() - requestedRideAt;
                    if (!requestedRideWakePending || completedAge < 0 || completedAge >= 120_000L) return;
                    if (!wallpaperForeground(frozen) || frozen.navigation != navigation
                            || !inductiveDocumentCurrent(navigation, navigation.id)) {
                        retryRequestedRideWake(sequence);
                        return;
                    }
                    if ("true".equals(value)) requestedRideWakePending = false;
                    else retryRequestedRideWake(sequence);
                }));
        } catch (RuntimeException unavailable) {
            requestedRideWakeInFlight = false;
            retryRequestedRideWake(sequence);
        }
    }

    /** 脚本/context 可能比原生 ready 慢一拍；每次通知最多补两次，仍失败留给下一次 ready/resume。 */
    private void retryRequestedRideWake(long sequence) {
        if (!requestedRideWakePending || sequence != requestedRideWakeSequence || requestedRideWakeRetries >= 2) return;
        requestedRideWakeRetries++;
        main.postDelayed(() -> {
            if (sequence == requestedRideWakeSequence) wakeRequestedRide();
        }, 250);
    }

    /** 同意/取消须知后只排后台准备；慢磁盘完成时不能唤醒已销毁或更换缓存的宿主。 */
    private boolean startupQueued;
    private boolean startupPrepared;
    private void startCachedPage() {
        if (destroyed || engineBlocked || cache == null || startupQueued) return;
        startupQueued = true;
        if (marketRoute == null) { marketRoute = new MarketRoute(this); marketRoute.start(); }
        final WebCache owner = cache;
        try { owner.prepareStartupAsync(() -> main.post(() -> {
            if (destroyed || isFinishing() || isDestroyed() || cache != owner) return;
            startupPrepared = true;
            if (owner.hasActive()) {
                owner.ensureOptionalAssetsAsync();
                loadPage();
            } else {
                startInitialization();
            }
        }), error -> main.post(() -> {
            if (destroyed || isFinishing() || isDestroyed() || cache != owner) return;
            startupQueued = false;
            showOverlayError(error);
        })); } catch (java.util.concurrent.RejectedExecutionException unavailable) {
            startupQueued = false;
            if (!destroyed) showOverlayError(getString(R.string.load_failed));
        }
    }

    /**
     * 首次启动：等「软件须知」被处理掉之后再进入正常的加载/初始化流程。
     *
     * <p>闸门由 {@link StartupNotice#onResolved} 回调放行，**同意和按返回都会放行**——
     * 只在同意时放行的话，用户连按返回就永远停在启动页。
     *
     * <p>兜底**不是定时强推**：用户可能就停在须知上慢慢读，那时把他推进下载页反而是错的。
     * 所以只在"弹窗根本没弹出来"（窗口不可用/Activity 提前销毁）时才放行，判据交给
     * {@link StartupNotice#noticeShown}；这里只做低频复查，最多查几轮就放弃。
     */
    private void startAfterNotice() {
        final boolean[] started = {false};
        Runnable proceed = () -> main.post(() -> {
            if (started[0] || destroyed) return;
            started[0] = true;
            startCachedPage();
        });
        StartupNotice.onResolved(this, proceed);
        // 弹窗要等宿主 resumed（onResume 里 maybeShowNotice 才会把它排进队列），
        // 这里不主动调 flush，避免同一帧两个唤醒。只做「窗口压根建不出来」的兜底复查。
        watchNoticeWindow(proceed, 0);
    }

    /** 须知窗口长时间没能显示出来时的兜底放行：最多等约 3 秒，避免 App 卡在启动页。 */
    private void watchNoticeWindow(Runnable proceed, int round) {
        main.postDelayed(() -> {
            if (destroyed) return;
            if (StartupNotice.noticeShown(this)) return; // 已显示时不定时催促确认。
            if (round >= 5) {
                StartupNotice.resolveWithoutNotice(this);
                // 尚未 resume 也不能卡死；回调先撤掉，确保迟到的旧生命周期不能续跑两次。
                StartupNotice.clearResolved(this);
                proceed.run();
                return;
            }
            watchNoticeWindow(proceed, round + 1);
        }, 500);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing() || recoveryLeaving || !getIntent().getBooleanExtra("from_recovery", false)) return;
        resumed = true;
        wakeRequestedRide();
        if (wallpaperJobs != null) wallpaperJobs.resumed();
        resumeWorkSequence++;
        if (engineBlocked) {
            applyBarAppearance(dark);
            AppState.foreground = true;
            return;
        }
        lastInteractionAt = SystemClock.elapsedRealtime();
        main.removeCallbacks(idleTick);
        main.post(idleTick);
        applyBarAppearance(dark);
        AppState.foreground = true;
        nearbyVehicle.resume();
        notifyNearbyResume();
        notifyDynamicColors();
        // 「软件须知」排在所有其他弹窗与网络拉取之前（2026-11-04 用户要求：它要最先发起）。
        // 没看过时这里把它排进队列并立刻 wake；看过的那条分支只负责放行启动闸门。
        StartupNotice.maybeShowNotice(this);
        // 公告拉取尽早起跑（2026-10-30）：只能等页面 ready 才发起的话，"首帧到了 → flush 白跑
        // → 数据才到"这段空窗必然存在（表现为进 App 不弹、切后台回来才弹）。放在 onResume：
        // 与首帧并行，多数情况下首帧时结果已到；真晚了也不要紧，applyFetched 会自己补一次 flush。
        // fetchAsync 内部有 fetched 闸门，重复调用不会重复请求。
        Notices.fetchAsync(this);
        // 拉取可能在本轮 onResume 之前就完成了（比如上次启动），这里补一次（flush 自己会判重）。
        Notices.flush(this);
        // 面板自己的 WebView 不在 VPN 允许列表里，回到前台不会受代理影响。
        // 早先这里一回到面板就停抓取，会把官方 App 正在返回的 baseInfo 请求一起掐掉；
        // 现在让服务继续跑到成功/120s 超时，用户可随时点「取消抓取」。
        if (AutoCaptureService.isRunning() && "waiting".equals(NativeStore.captureState(this))) {
            CaptureLog.add(this, "ui", "panel resumed while waiting; keep capture running");
        }
        // 首帧优先：这些系统调用（快捷方式、JobScheduler、前台服务、更新检查）全部后移。
        main.removeCallbacks(backgroundWork);
        main.postDelayed(backgroundWork, 350);
        // APK 更新检查**不依赖页面**：它只读远端清单。页面打不开（缓存损坏 + 网络差）时
        // 恰恰最需要更新，以前那句 `if (pageLoaded)` 会让这条链路彻底不跑。
        main.postDelayed(() -> UpdateChecker.check(this), 1200);
        // 面板更新检查**不看 pageLoaded**（2026-10-26）：页面卡在自己的失败态时恰恰最需要换一版面板，
        // 而 `if (pageLoaded)` 会让这条链路彻底不跑 —— 与上面 APK 更新检查同一个理由。
        // scheduleUpdateCheck 内部自己判 hasActive / updateRunning / 节流，安全。
        scheduleUpdateCheck(1500);
    }

    @Override
    protected void onPause() {
        resumed = false;
        nearbyVehicle.stop();
        // 序列号一起推进：已经排进 RESUME_IO 的旧任务因此立刻失效，不会再启动后台服务。
        // 以前这条门是靠「持 NativeStore.LOCK」顺带挡住的（暂停时任务拿不到锁），
        // 但那把锁会把 UI 线程一起拖进 Keystore 解密（2026-11-02 真机 ANR 根因）。
        resumeWorkSequence++;
        invalidateInductiveEntry();
        // 与 onStop 同一个理由（onPause 先到）：一失焦就不再采样，页面回来重新 begin 即可。
        // 一并覆盖"暂停期间在系统设置里撤了定位权限"的情况，回来时 begin 会如实回 permission_required。
        stopGpsListening();
        revokeAe4ControllerWrite("background");
        // 仪表常亮是前台限定：失焦就清掉，不能让后台或别的页面替我们钉住屏幕。
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        AppState.foreground = false;
        main.removeCallbacks(idleTick);
        main.removeCallbacks(backgroundWork);
        super.onPause();
        // 页面转到原生测试页也会 pause；不能在新页首帧前解密整份电量历史或等通知落盘。
        enqueueLifecycleWork(this, true);
    }

    private static void enqueueLifecycleWork(Context context, boolean reconcile) {
        final Context app = context.getApplicationContext();
        if (reconcile) PAUSE_RECONCILE.set(true);
        PAUSE_IO.execute(() -> {
            try {
                // 出队时按当前前台状态协调，内部跳页/快速返回不补发过期后台通知。
                if (PAUSE_RECONCILE.getAndSet(false)) StatusFeed.reconcileBackground(app);
            } finally {
                try { BatteryHistory.flush(app); }
                finally { PanelStore.flush(app); }
            }
        });
    }

    @Override
    protected void onStop() {
        revokeInductiveUserSession();
        revokeAe4ControllerWrite("background");
        // 定位是**前台限定**能力：Activity 不再可见就立刻注销监听器，不留在后台听 GPS。
        stopGpsListening();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        invalidatePageUpdate();
        // 先撤定位监听：listener 持 Activity 引用，漏掉就是一次泄漏 + 后台定位。
        stopGpsListening();
        trustWallpaperDocument(null);
        UpdateChecker.onHostDestroyed(this);
        if (panelLine != null) panelLine.leaving();
        StartupNotice.clearResolved(this);
        KeepaliveExport.onActivityDestroyed(this);
        if (bridge != null) bridge.invalidatePageSync();
        ImageExport.onActivityDestroyed(this);
        invalidateInductiveEntry();
        main.removeCallbacksAndMessages(null);
        // 页面没了还挂着的选图回调必须还掉，否则 WebView 端那个 file input 永远卡在"等待中"
        if (pendingFileUpload != null) {
            pendingFileUpload.onReceiveValue(null);
            pendingFileUpload = null;
        }
        // 挂着的摄像头请求同样必须 deny：否则页面里那句 await getUserMedia 永不 settle
        revokeCameraScanDocument();
        settleMediaRequest(false); settleAudioRequest(false);
        // 解绑投屏事件监听（不会停掉正在跑的投屏服务：那是前台服务，用户从通知里停）
        ZeehoCastShell.release(castBridge);
        castBridge = null;
        if (cache != null) cache.shutdown();
        if (marketRoute != null) marketRoute.close();
        // 生命周期不等磁盘；进程级队列不会随 Activity 销毁丢掉最后一份待办。
        enqueueLifecycleWork(this, false);
        if (webView != null) {
            if (root != null) root.removeView(webView);
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        // **只在"渲染进程崩过、新 WebView 还没 commit"时把页面重新载起来**：那种情况下
        // pageLoaded 被置成 false，直接走 super 会让用户以为"点一下 App 就没了"。
        // 不能对所有 !pageLoaded 都 reload：离线且没有快照时页面永远 commit 不了，
        // 那样每按一次返回都在重试，用户根本退不出去。
        if (rendererDied && !pageLoaded) {
            rendererDied = false;
            backInFlight = false;
            loadPage();
            return;
        }
        if (!pageLoaded) {
            super.onBackPressed();
            return;
        }
        // 系统侧滑先消费面板页面栈；WebView 历史可能只是同文档路由，不能先重载。
        if (!isCurrentPanelDocument(webView.getUrl())) {
            navigateBack();
            return;
        }
        if (backInFlight) return;
        backInFlight = true;
        final WebCache.Navigation navigation = panelNavigation;
        webView.evaluateJavascript(BACK_JS, value -> main.post(() -> {
            backInFlight = false;
            if (destroyed || webView == null || panelNavigation != navigation) return;
            String r = value == null ? "" : value.replace("\"", "");
            if (!"exit".equals(r)) return;
            navigateBack();
        }));
    }

    private void navigateBack() {
        // 从面板进过 vehicle-info.html（投屏资料页）时，先退回面板；
        // 主面板本身是单页，没有历史记录，不会影响原来的"连按两次退出"。
        if (webView.canGoBack()) {
            String previousUrl = webView.copyBackForwardList().getItemAtIndex(
                webView.copyBackForwardList().getCurrentIndex() - 1).getUrl();
            if (cache != null && cache.isPanelDocument(previousUrl)) {
                webView.clearHistory();
                loadPage();
            } else {
                leavePanelDocument();
                webView.goBack();
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastBackAt <= BACK_EXIT_MS) {
            finish();
        } else {
            lastBackAt = now;
            Toast.makeText(this, R.string.back_again, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        lastInteractionAt = SystemClock.elapsedRealtime();
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        lastInteractionAt = SystemClock.elapsedRealtime();
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyBarAppearance(dark);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (root != null) root.setBackgroundColor(bgColor());
        if (webView != null) webView.setBackgroundColor(bgColor());
        applyBarAppearance(dark);
        notifyDynamicColors();
    }

    private void notifyDynamicColors() {
        if (webView != null && !destroyed) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('zeeho-system-colors'))", null);
        }
    }

    // ---------------- 网页桥触发的原生动作 ----------------

    void postRequestNotifications() {
        main.post(this::requestNotificationsOnce);
    }

    void postSessionNotifications(java.util.function.BooleanSupplier current) {
        main.post(() -> {
            if (!destroyed && !isFinishing() && resumed && !inductiveEntryPending && !inductiveLaunching
                && current.getAsBoolean()) requestNotificationsOnce();
        });
    }

    /** 旧网页的主动「去开启」仍走这个桥：问过或系统总开关关闭时改开设置，不被一次性闸门吞掉。 */
    void postRequestNotificationsRepair() {
        main.post(() -> {
            if (destroyed || isFinishing() || Notify.allowed(this)) return;
            boolean asked = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("notify_asked", false);
            if (Build.VERSION.SDK_INT >= 33 && !asked
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestNotificationsOnce();
            } else {
                postOpenSettings("notifications");
            }
        });
    }

    private void requestNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (sp.getBoolean("notify_asked", false)) return;
        sp.edit().putBoolean("notify_asked", true).apply();
        try {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1001);
        } catch (Exception ignored) {
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasAudioPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    public final class AudioRecordingBridge {
        @JavascriptInterface
        public String beginAudioRecording(String navigationId, String generation) {
            final long gen;
            try { gen = Long.parseLong(generation); }
            catch (RuntimeException ignored) { return ""; }
            synchronized (cameraScanLock) {
                WebCache.Navigation navigation = trustedCameraNavigation;
                if (gen < 0 || navigation == null || !navigation.id.equals(navigationId) || activeAudioRecording != null) return "";
                // ticket 使用原生代次而非 JS 可复用的 gen，旧 stop 不会撤销后来的请求。
                activeAudioRecording = new CameraScanTicket(Long.toString(++cameraScanSequence), navigation, gen);
                return activeAudioRecording.id;
            }
        }

        @JavascriptInterface
        public void cancelAudioRecording(String navigationId, String ticketId) {
            final CameraScanTicket ticket;
            synchronized (cameraScanLock) {
                ticket = activeAudioRecording;
                if (!audioTicketCurrent(ticket) || !ticket.navigation.id.equals(navigationId) || !ticket.id.equals(ticketId)) return;
                // 不能只 post：旧 true 回调可能排在 post 之前，必须在桥返回前同步失效。
                activeAudioRecording = null;
            }
            main.post(() -> {
                if (pendingAudioTicket == ticket) settleAudioRequest(false);
            });
        }
    }

    private boolean audioTicketCurrent(CameraScanTicket ticket) {
        // 调用方必须持有 cameraScanLock；文档信任与 ticket 只在同一临界区核验。
        return ticket != null && activeAudioRecording == ticket && trustedCameraNavigation == ticket.navigation;
    }

    private void cancelAudioRequest(PermissionRequest request) {
        if (request != pendingAudioRequest) return;
        pendingAudioRequest = null;
        pendingAudioNavigation = null;
        pendingAudioTicket = null;
    }

    private void settleAudioRequest(boolean allow) {
        synchronized (cameraScanLock) {
            PermissionRequest request = pendingAudioRequest;
            WebCache.Navigation navigation = pendingAudioNavigation;
            CameraScanTicket ticket = pendingAudioTicket;
            pendingAudioRequest = null;
            pendingAudioNavigation = null;
            pendingAudioTicket = null;
            if (request == null) return;
            try {
                // grant 和同步 cancel 共用锁：取消已返回后，旧 true 无论怎么排队都不得 grant。
                if (allow && audioTicketCurrent(ticket) && hasAudioPermission() && mediaDocumentCurrent(request, navigation)) {
                    request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                } else request.deny();
            } catch (RuntimeException ignored) {
                // WebView 已撤销的请求可能抛出异常；不重复响应。
            }
        }
    }

    private void requestAudioMedia(PermissionRequest request) {
        if (request == null) return;
        WebCache.Navigation navigation = panelNavigation;
        String[] resources = request.getResources();
        if (!mediaDocumentCurrent(request, navigation) || resources == null || resources.length != 1
            || !PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resources[0])
            || pendingAudioRequest != null || audioPermissionInFlight || pendingMediaRequest != null || cameraPermissionInFlight) {
            try { request.deny(); } catch (RuntimeException ignored) { }
            return;
        }
        synchronized (cameraScanLock) {
            if (!audioTicketCurrent(activeAudioRecording) || activeAudioRecording.navigation != navigation) {
                try { request.deny(); } catch (RuntimeException ignored) { }
                return;
            }
            pendingAudioRequest = request;
            pendingAudioNavigation = navigation;
            pendingAudioTicket = activeAudioRecording;
        }
        verifyAudioRecording(request, navigation, () -> {
            if (hasAudioPermission()) { settleAudioRequest(true); return; }
            // 系统 RECORD_AUDIO 结果不能按「任意权限给了」放行。
            audioPermissionInFlight = true;
            try { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO); }
            catch (RuntimeException ignored) {
                audioPermissionInFlight = false;
                settleAudioRequest(false);
                Toast.makeText(this, R.string.audio_permission_denied, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void verifyAudioRecording(PermissionRequest request, WebCache.Navigation navigation, Runnable accept) {
        if (pendingAudioRequest != request || !mediaDocumentCurrent(request, navigation)) {
            if (pendingAudioRequest == request) settleAudioRequest(false);
            return;
        }
        final CameraScanTicket ticket = pendingAudioTicket;
        if (ticket == null) { settleAudioRequest(false); return; }
        webView.evaluateJavascript(AUDIO_RECORD_JS + "('" + ticket.id + "','" + ticket.generation + "')", value -> main.post(() -> {
            synchronized (cameraScanLock) {
                if (pendingAudioRequest != request || pendingAudioTicket != ticket) return;
                if (!"true".equals(value) || !audioTicketCurrent(ticket) || !mediaDocumentCurrent(request, navigation)) {
                    settleAudioRequest(false);
                    return;
                }
                // 原生申请 RECORD_AUDIO / grant 前核验同步撤销状态，不信任早已计算好的 JS true。
                accept.run();
            }
        }));
    }

    private void finishAudioPermission(String[] permissions, int[] grantResults) {
        if (!audioPermissionInFlight) return;
        audioPermissionInFlight = false;
        boolean allowed = false;
        if (permissions != null && grantResults != null) {
            for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
                if (Manifest.permission.RECORD_AUDIO.equals(permissions[i])) {
                    allowed = grantResults[i] == PackageManager.PERMISSION_GRANTED && hasAudioPermission();
                    break;
                }
            }
        }
        PermissionRequest request = pendingAudioRequest;
        WebCache.Navigation navigation = pendingAudioNavigation;
        if (request == null) return;
        if (!allowed) {
            boolean current = mediaDocumentCurrent(request, navigation);
            settleAudioRequest(false);
            if (current) Toast.makeText(this, R.string.audio_permission_denied, Toast.LENGTH_LONG).show();
            return;
        }
        // 权限对话框期间可能关掉录音/页面；再次确认后才把麦克风交回 WebView。
        verifyAudioRecording(request, navigation, () -> settleAudioRequest(true));
    }

    private boolean hasCameraPermission() {
        return Build.VERSION.SDK_INT < 23
            || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    /** 只服务扫码代次，不是通用 frame 授权；nav 来自原生创建并已 commit 的主面板。 */
    private static final class CameraScanTicket {
        final String id;
        final WebCache.Navigation navigation;
        final long generation;
        CameraScanTicket(String id, WebCache.Navigation navigation, long generation) {
            this.id = id; this.navigation = navigation; this.generation = generation;
        }
    }

    public final class CameraScanBridge {
        @JavascriptInterface
        public String beginCameraScan(String navigationId, String generation) {
            final long gen;
            try { gen = Long.parseLong(generation); }
            catch (RuntimeException ignored) { return ""; }
            synchronized (cameraScanLock) {
                WebCache.Navigation navigation = trustedCameraNavigation;
                if (gen < 0 || navigation == null || !navigation.id.equals(navigationId) || activeCameraScan != null) return "";
                // ticket 使用原生代次而非 JS 可复用的 gen，旧 stop 不会撤销后来的请求。
                activeCameraScan = new CameraScanTicket(Long.toString(++cameraScanSequence), navigation, gen);
                return activeCameraScan.id;
            }
        }

        @JavascriptInterface
        public void cancelCameraScan(String navigationId, String ticketId) {
            final CameraScanTicket ticket;
            synchronized (cameraScanLock) {
                ticket = activeCameraScan;
                if (!cameraTicketCurrent(ticket) || !ticket.navigation.id.equals(navigationId) || !ticket.id.equals(ticketId)) return;
                // 不能只 post：旧 true 回调可能排在 post 之前，必须在桥返回前同步失效。
                activeCameraScan = null;
            }
            main.post(() -> {
                if (pendingMediaTicket == ticket) settleMediaRequest(false);
            });
        }
    }

    private boolean cameraTicketCurrent(CameraScanTicket ticket) {
        // 调用方必须持有 cameraScanLock；文档信任与 ticket 只在同一临界区核验。
        return ticket != null && activeCameraScan == ticket && trustedCameraNavigation == ticket.navigation;
    }

    private void revokeCameraScanDocument() {
        synchronized (cameraScanLock) {
            trustedCameraNavigation = null;
            activeCameraScan = null;
            activeAudioRecording = null;
        }
    }

    private void trustCameraScanDocument(WebCache.Navigation navigation) {
        synchronized (cameraScanLock) {
            if (trustedCameraNavigation != navigation) { activeCameraScan = null; activeAudioRecording = null; }
            trustedCameraNavigation = navigation;
        }
    }

    /** 完整同源包含端口；同源辅助页面仍需另过主文档身份闸门。 */
    private boolean samePanelOrigin(Uri origin) {
        try { return ZeehoCastShell.sameOrigin(origin, Uri.parse(baseUrl)); }
        catch (RuntimeException ignored) { return false; }
    }

    private boolean mediaDocumentCurrent(PermissionRequest request, WebCache.Navigation navigation) {
        try {
            return request != null && navigation != null && navigation == panelNavigation
                && webView != null && pageLoaded && !destroyed && !isFinishing()
                && !(Build.VERSION.SDK_INT >= 17 && isDestroyed())
                && isCurrentPanelDocument(webView.getUrl())
                && documentStartedId.equals(navigation.id)
                && visibleDocumentUrl.equals(navigation.url)
                && samePanelOrigin(request.getOrigin()) && samePanelOrigin(Uri.parse(webView.getUrl()));
        } catch (RuntimeException ignored) { return false; }
    }

    /** 已取消的 WebView request 不再 deny；只清它自己，不能撤掉后来的请求。 */
    private void cancelMediaRequest(PermissionRequest request) {
        if (request != pendingMediaRequest) return;
        pendingMediaRequest = null;
        pendingMediaNavigation = null;
        pendingMediaTicket = null;
    }

    private void settleMediaRequest(boolean allow) {
        synchronized (cameraScanLock) {
            PermissionRequest request = pendingMediaRequest;
            WebCache.Navigation navigation = pendingMediaNavigation;
            CameraScanTicket ticket = pendingMediaTicket;
            pendingMediaRequest = null;
            pendingMediaNavigation = null;
            pendingMediaTicket = null;
            if (request == null) return;
            try {
                // grant 和同步 cancel 共用锁：取消已返回后，旧 true 无论怎么排队都不得 grant。
                if (allow && cameraTicketCurrent(ticket) && hasCameraPermission() && mediaDocumentCurrent(request, navigation)) {
                    request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                } else request.deny();
            } catch (RuntimeException ignored) {
                // WebView 已撤销的请求可能抛出异常；不重复响应。
            }
        }
    }

    private void requestCameraMedia(PermissionRequest request) {
        if (request == null) return;
        WebCache.Navigation navigation = panelNavigation;
        String[] resources = request.getResources();
        if (!mediaDocumentCurrent(request, navigation) || resources == null || resources.length != 1
            || !PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resources[0])
            || pendingMediaRequest != null || cameraPermissionInFlight || pendingAudioRequest != null || audioPermissionInFlight) {
            try { request.deny(); } catch (RuntimeException ignored) { }
            return;
        }
        synchronized (cameraScanLock) {
            if (!cameraTicketCurrent(activeCameraScan) || activeCameraScan.navigation != navigation) {
                try { request.deny(); } catch (RuntimeException ignored) { }
                return;
            }
            pendingMediaRequest = request;
            pendingMediaNavigation = navigation;
            pendingMediaTicket = activeCameraScan;
        }
        verifyCameraScan(request, navigation, () -> {
            if (hasCameraPermission()) { settleMediaRequest(true); return; }
            // 系统 CAMERA 结果不能按「任意权限给了」放行。
            cameraPermissionInFlight = true;
            try { requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA); }
            catch (RuntimeException ignored) {
                cameraPermissionInFlight = false;
                settleMediaRequest(false);
                Toast.makeText(this, R.string.camera_permission_denied, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** getUserMedia 来源不暴露 frame 身份；以可信主文档 + 顶层扫码动作双重收口。 */
    private void verifyCameraScan(PermissionRequest request, WebCache.Navigation navigation, Runnable accept) {
        if (pendingMediaRequest != request || !mediaDocumentCurrent(request, navigation)) {
            if (pendingMediaRequest == request) settleMediaRequest(false);
            return;
        }
        final CameraScanTicket ticket = pendingMediaTicket;
        if (ticket == null) { settleMediaRequest(false); return; }
        webView.evaluateJavascript(CAMERA_SCAN_JS + "('" + ticket.id + "','" + ticket.generation + "')", value -> main.post(() -> {
            synchronized (cameraScanLock) {
                if (pendingMediaRequest != request || pendingMediaTicket != ticket) return;
                if (!"true".equals(value) || !cameraTicketCurrent(ticket) || !mediaDocumentCurrent(request, navigation)) {
                    settleMediaRequest(false);
                    return;
                }
                // 原生申请 CAMERA / grant 前核验同步撤销状态，不信任早已计算好的 JS true。
                accept.run();
            }
        }));
    }

    private void finishCameraPermission(String[] permissions, int[] grantResults) {
        if (!cameraPermissionInFlight) return;
        cameraPermissionInFlight = false;
        boolean allowed = false;
        if (permissions != null && grantResults != null) {
            for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
                if (Manifest.permission.CAMERA.equals(permissions[i])) {
                    allowed = grantResults[i] == PackageManager.PERMISSION_GRANTED && hasCameraPermission();
                    break;
                }
            }
        }
        PermissionRequest request = pendingMediaRequest;
        WebCache.Navigation navigation = pendingMediaNavigation;
        if (request == null) return;
        if (!allowed) {
            boolean current = mediaDocumentCurrent(request, navigation);
            settleMediaRequest(false);
            if (current) Toast.makeText(this, R.string.camera_permission_denied, Toast.LENGTH_LONG).show();
            return;
        }
        // 权限对话框期间可能关掉扫码/页面；再次确认后才把相机交回 WebView。
        verifyCameraScan(request, navigation, () -> settleMediaRequest(true));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RIDE_PERMISSION) {
            String navId = ridePermissionNavigation;
            NativeStore.Session captured = ridePermissionSession;
            ridePermissionNavigation = null; ridePermissionSession = null;
            if (navId != null && rideSameScope(captured, rideReceipt(navId))) {
                boolean bluetooth = Build.VERSION.SDK_INT < 31
                    || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
                ridePermissionReason = !bluetooth || ridePermissionGps && !hasLocationPermission() ? "permission_denied" : "";
                if (!ridePermissionReason.isEmpty()) Toast.makeText(this, R.string.ride_gps_permission_denied, Toast.LENGTH_SHORT).show();
            }
            // 授权回执不重放先前动作；用户在当前页面重试或打开GPS后才继续。
            return;
        }
        if (requestCode == REQ_NEARBY_PERMISSION) {
            finishNearbyPermission();
            return;
        }
        if (requestCode == REQ_AE4_CONTROLLER_PERMISSION) {
            ae4PermissionPending = false;
            // 授权不重放写入；用户在当前页面重新发起，重新冻结车辆与参数。
            return;
        }
        if (requestCode == REQ_INDUCTIVE_USER_PERMISSION) {
            InductiveUserSession target = inductivePermissionSession;
            inductivePermissionSession = null;
            if (target != null) target.systemResult(checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (requestCode == REQ_WALLPAPER_PERMISSION) {
            boolean granted = wallpaperRequestedPermission != null
                && checkSelfPermission(wallpaperRequestedPermission) == PackageManager.PERMISSION_GRANTED;
            completeWallpaperPermission(granted);
            return;
        }
        // 投屏权限（NEARBY_WIFI_DEVICES / 定位）：回来就通知页面刷新按钮，别等 2 秒轮询
        if (ZeehoCastShell.forwardPermissionResult(castBridge, requestCode)) return;
        // 摄像头（投屏页扫码）：结果交给挂起的 getUserMedia
        if (requestCode == REQ_AUDIO) { finishAudioPermission(permissions, grantResults); return; }
        if (requestCode == REQ_CAMERA) {
            finishCameraPermission(permissions, grantResults);
            return;
        }
        if (requestCode != REQ_LOCATION) return;
        boolean granted = hasLocationPermission();
        // 用户在系统框里拒绝定位：已经在跑的 GPS 采样必须立刻停（不能靠下一次 fix 才发现）。
        if (!granted) stopGpsListening();
        String origin = pendingGeoOrigin;
        GeolocationPermissions.Callback cb = pendingGeoCallback;
        pendingGeoOrigin = null;
        pendingGeoCallback = null;
        if (cb != null) cb.invoke(origin, granted, false);
        if (!granted) {
            Toast.makeText(this, R.string.location_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // Android 8/9 的日志导出走 SAF；先交给专用结果处理，别被其它 requestCode 提前吞掉。
        if (KeepaliveExport.onActivityResult(requestCode, resultCode, data)) return;
        if (AppLogExport.onActivityResult(requestCode, resultCode, data)) return;
        if (ImageExport.onActivityResult(requestCode, resultCode, data)) return;
        if (requestCode == REQ_FILE_CHOOSER) {
            ValueCallback<Uri[]> cb = pendingFileUpload;
            pendingFileUpload = null;
            if (cb == null) return;
            Uri[] uris = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                uris = new Uri[]{ data.getData() };
            }
            // 取消（resultCode != OK）也要回调 null：WebView 在等这一次回话才恢复 file input
            cb.onReceiveValue(uris);
            return;
        }
        // 投屏的录屏授权（MediaProjection）：必须在 REQ_VPN 那个提前 return 之前拦下来，
        // 否则会被当成别的东西直接丢掉，表现就是“点允许了但一直说没授权”。
        if (ZeehoCastShell.forwardActivityResult(castBridge, requestCode, resultCode, data)) return;
        if (requestCode != REQ_VPN) return;
        CaptureLog.add(this, "ui", "vpn permission result="
            + (resultCode == RESULT_OK ? "ok" : "denied/cancel"));
        if (resultCode == RESULT_OK) {
            // 只记“已授权”；VPN 要等用户确认指引、点“启动极核 App”时才建立——
            // 避免本应用自己的 WebView 在用户眼前被 VPN 代理影响。
            NativeStore.setCaptureState(this, "ready", null);
        } else {
            NativeStore.setCaptureState(this, "denied", "你拒绝了 VPN 授权");
            Notify.captureFailed(this, "你拒绝了 VPN 授权");
        }
    }

    // ---------------- 方案 3：VPN 自动抓取 ----------------

    /** 页面按钮：先弹系统 VPN 授权；授权后进入 ready，等指引确认再起 VPN。 */
    void postStartCapture() {
        main.post(() -> {
            if (destroyed || isFinishing()) return;
            CaptureLog.begin(this, "start capture clicked");
            CaptureLog.add(this, "ui", "start capture clicked");
            NativeStore.setCaptureState(this, "vpn", null);
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                try {
                    startActivityForResult(prep, REQ_VPN);
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "vpn permission intent failed", e);
                    CaptureLog.add(this, "ui", "vpn permission intent failed: " + e.getMessage());
                    NativeStore.setCaptureState(this, "error", "无法打开 VPN 授权界面");
                    Notify.captureFailed(this, "无法打开 VPN 授权界面");
                    return;
                }
            }
            CaptureLog.add(this, "ui", "vpn already authorized");
            NativeStore.setCaptureState(this, "ready", null);
        });
    }

    private void startCaptureService() {
        if (getPackageManager().getLaunchIntentForPackage("com.cfmoto") == null) {
            CaptureLog.add(this, "ui", "com.cfmoto launch intent missing");
            NativeStore.setCaptureState(this, "error", "未安装极核 App（com.cfmoto）");
            Notify.captureFailed(this, "未安装极核 App（com.cfmoto）");
            return;
        }
        CaptureLog.add(this, "ui", "starting capture service");
        NativeStore.setCaptureState(this, "waiting", null);
        AutoCaptureService.start(this);
    }

    void postStopCapture() {
        main.post(() -> {
            CaptureLog.add(this, "ui", "stop capture clicked running="
                + AutoCaptureService.isRunning());
            if (AutoCaptureService.isRunning()) AutoCaptureService.stop(this);
            NativeStore.setCaptureState(this, "idle", null);
        });
    }

    /** 只打开官方 App：不开 VPN、不启动抓取，让用户先停在「我的」页。 */
    void postOpenOfficialApp() {
        main.post(this::launchOfficialNow);
    }

    /** 指引确认后：先起 VPN 让代理就绪，再跳官方 App。 */
    void postLaunchOfficialApp() {
        main.post(() -> {
            String state = NativeStore.captureState(this);
            CaptureLog.add(this, "ui", "launch official clicked state=" + state);
            if ("ready".equals(state) || "vpn".equals(state)) {
                startCaptureService();
                if ("error".equals(NativeStore.captureState(this))) return;
                main.postDelayed(this::launchOfficialNow, 700);
            } else {
                launchOfficialNow();
            }
        });
    }

    private void launchOfficialNow() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.cfmoto");
        if (i == null) {
            CaptureLog.add(this, "ui", "launch official: intent null");
            NativeStore.setCaptureState(this, "error", "未安装极核 App（com.cfmoto）");
            Notify.captureFailed(this, "未安装极核 App（com.cfmoto）");
            return;
        }
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            CaptureLog.add(this, "ui", "official app launched");
        } catch (Exception e) {
            Log.w(TAG, "launch cfmoto failed", e);
            CaptureLog.add(this, "ui", "launch official failed: " + e.getMessage());
            NativeStore.setCaptureState(this, "error", "无法启动极核 App");
        }
    }

    /** 页面取走抓取结果后清掉，避免下次开屏又弹一次。 */
    void postClearCapture() {
        main.post(() -> NativeStore.clearCapture(this));
    }

    private boolean captureActive() {
        String s = NativeStore.captureState(this);
        return "vpn".equals(s) || "ready".equals(s) || "waiting".equals(s)
            || "error".equals(s) || "denied".equals(s);
    }

    /** 给页面轮询的状态：state/token/uid/error + 官方 App 是否已安装。 */
    String captureJson() {
        try {
            JSONObject j = new JSONObject(NativeStore.captureJson(this));
            j.put("installed", getPackageManager().getLaunchIntentForPackage("com.cfmoto") != null);
            return j.toString();
        } catch (Exception e) {
            return NativeStore.captureJson(this);
        }
    }

    /**
     * 方案三的诊断日志：只包含连接主机、请求路径（query 值已打码）、响应结构和提取结果，
     * 不包含 token 原文。用户复制后发给开发者即可定位卡在哪一步。
     */
    String captureDiag() {
        String log = CaptureLog.read(this);
        if (log == null || log.trim().isEmpty()) {
            return "state=" + NativeStore.captureState(this)
                + "\n（还没有抓取日志。先点「开启自动抓取」，按指引进入极核「我的 → 签到」；"
                + "失败后回来点这个按钮复制。）";
        }
        return "state=" + NativeStore.captureState(this) + "\n" + log;
    }

    void postCopyCaptureDiag() {
        main.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(
                    ClipData.newPlainText("Zeeho capture diag", captureDiag()));
                Toast.makeText(this, "诊断日志已复制", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "复制失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    void postClearCaptureDiag() {
        main.post(() -> {
            CaptureLog.clear(this);
            Toast.makeText(this, "诊断日志已清空", Toast.LENGTH_SHORT).show();
        });
    }

    /** 无 accountId 沿用自动设置 patch；有 accountId 仅允许该账号的三个任务参数。 */
    void postSetAutoTask(String json) {
        final JSONObject j;
        final NativeStore.Session session;
        final AccountPool.Entry target;
        try {
            j = new JSONObject(json);
            synchronized (NativeStore.LOCK) {
                session = NativeStore.snapshot(this);
                target = j.has("accountId") ? NativeStore.autoTaskTarget(this, j.opt("accountId")) : null;
                if (j.has("accountId") && target == null) return;
            }
        } catch (Exception malformed) { return; }
        main.post(() -> {
            try {
                synchronized (NativeStore.LOCK) {
                    // 桥排队期间可能切号；A 的设置不能落进已经切到 B 的账号配置。
                    if (!NativeStore.sameAccount(this, session)) return;
                    if (j.has("accountId")) {
                        // 参数专用模式在自动开关/提醒/调度入口之前结束，不能替其它账号开启自动执行。
                        NativeStore.patchAutoTaskParams(this, session, target, j);
                        return;
                    }
                    boolean wasEnabled = NativeStore.autoEnabled(this);
                    String oldTime = NativeStore.autoTime(this);
                    // 所有入口都是 patch：只改时间、参数或提醒时不能关闭任务，也不能重置执行时间。
                    boolean enabled = j.has("enabled") ? j.optBoolean("enabled", wasEnabled) : wasEnabled;
                    String time = j.has("time") ? j.optString("time", oldTime) : oldTime;
                    String content = j.has("postContent") ? j.optString("postContent", "") : NativeStore.autoContent(this);
                    boolean delete = j.has("deleteAfterPost") ? j.optBoolean("deleteAfterPost", true) : NativeStore.autoDelete(this);
                    int gap = j.has("gapMs") ? j.optInt("gapMs", 2000) : NativeStore.autoGap(this);
                    NativeStore.setAlerts(this,
                        j.has("alertsLow") ? j.optBoolean("alertsLow") : NativeStore.alertLow(this),
                        j.has("alertsOffline") ? j.optBoolean("alertsOffline") : NativeStore.alertOffline(this),
                        j.has("alertsTire") ? j.optBoolean("alertsTire") : NativeStore.alertTire(this));
                    if (j.has("enabled") || j.has("time") || j.has("postContent")
                        || j.has("deleteAfterPost") || j.has("gapMs")) {
                        NativeStore.setAuto(this, enabled, time, content, delete, gap,
                            NativeStore.autoLastResult(this));
                    }
                    if (enabled) {
                        // schedule 会取消已有 Job；只在开关/规范化时间真改变时重排，参数 patch 不打断在途工作。
                        if (!wasEnabled || !oldTime.equals(NativeStore.autoTime(this))) AutoTaskScheduler.schedule(this);
                        else AutoTaskScheduler.ensure(this);
                        requestNotificationsOnce();
                    } else if (j.has("enabled") && !j.optBoolean("enabled", true)) {
                        AutoTaskScheduler.cancel(this);
                    }
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** 只改某个账号的自动范围（sign/tasks）：不碰全局自动开关、时间、提醒或调度。 */
    void postSetAutoTaskScope(String json) {
        final JSONObject j;
        final NativeStore.Session session;
        final AccountPool.Entry target;
        try {
            j = new JSONObject(json);
            synchronized (NativeStore.LOCK) {
                session = NativeStore.snapshot(this);
                target = NativeStore.autoTaskTarget(this, j.opt("accountId"));
                if (target == null) return;
            }
        } catch (Exception malformed) { return; }
        main.post(() -> {
            try {
                synchronized (NativeStore.LOCK) {
                    // 排队期间切号/删号/换凭据都作废整份 patch，别把 A 的开关写到 B。
                    if (!NativeStore.sameAccount(this, session)) return;
                    NativeStore.patchAutoScope(this, session, target, j);
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** 页面弹过盲盒庆祝了：置位后不再重复弹（不用等主线程，SharedPreferences 自带同步）。 */
    void postPrizeCelebrated() {
        NativeStore.setPrizeCelebrated(this);
    }

    /** 网页任务面板的后台同步开关。 */
    void postSetBackground(boolean on) {
        // 桥立即回读时应看到已接受的开关值；仅服务/通知操作排回主线程。
        NativeStore.setBackgroundEnabled(this, on);
        main.post(() -> {
            if (NativeStore.backgroundEnabled(this) != on) return;
            if (on) {
                MonitorScheduler.ensure(this);
                MonitorService.start(this);
                requestNotificationsOnce();
            } else {
                MonitorScheduler.cancel(this);
                MonitorService.stop(this);
                Notify.cancelAll(this);
            }
        });
    }

    /** 只接受固定设置类型；打开页面不代表自启动或后台权限已经设置成功。 */
    void postOpenSettings(String kind) {
        // 桥只接收 kind，不把网页传入的字符串当作 Intent、组件或路径。
        if (!("notifications".equals(kind) || "battery".equals(kind)
            || "autostart".equals(kind) || "app".equals(kind)
            || "exactalarm".equals(kind))) return;
        main.post(() -> {
            Uri appUri = Uri.parse("package:" + getPackageName());
            if ("autostart".equals(kind)) {
                boolean xiaomiFamily = "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
                    || "Redmi".equalsIgnoreCase(Build.MANUFACTURER) || "POCO".equalsIgnoreCase(Build.MANUFACTURER)
                    || "Xiaomi".equalsIgnoreCase(Build.BRAND)
                    || "Redmi".equalsIgnoreCase(Build.BRAND) || "POCO".equalsIgnoreCase(Build.BRAND);
                // 沿用已有 MIUI action，只在小米系设备尽力尝试；其他品牌不猜私有组件。
                if (xiaomiFamily && tryOpenBackgroundSettings(new Intent("miui.intent.action.OP_AUTO_START")
                    .putExtra("extra_pkgname", getPackageName()))) return;
            } else if ("notifications".equals(kind) && Build.VERSION.SDK_INT >= 26) {
                if (tryOpenBackgroundSettings(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))) return;
            } else if ("battery".equals(kind)) {
                // 已在白名单时打开标准列表；未加入时先请求豁免，打不开再退到列表。
                if (!batteryIgnoring() && tryOpenBackgroundSettings(new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri))) return;
                if (tryOpenBackgroundSettings(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return;
            } else if ("exactalarm".equals(kind) && Build.VERSION.SDK_INT >= 31) {
                // 自动任务的主触发通道靠 setAlarmClock（穿 Doze），需要「闹钟和提醒」权限。
                // ACTION_REQUEST_SCHEDULE_EXACT_ALARM 是官方给本应用的单应用授权页；
                // 打不开就退到应用详情（用户自己找「闹钟和提醒」）。
                if (tryOpenBackgroundSettings(new Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, appUri))) return;
            }
            if (!tryOpenBackgroundSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri))) {
                Toast.makeText(this, R.string.bg_settings_failed, Toast.LENGTH_LONG).show();
            }
        });
    }

    private boolean tryOpenBackgroundSettings(Intent intent) {
        try {
            // 不先 resolveActivity：包可见性会漏掉实际能打开的系统设置，不为此扩大查询清单。
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    void postOpenMeterOta(String navigationId) {
        main.post(() -> {
            if (!inductiveDocumentCurrent(panelNavigation, navigationId)) return;
            try { startActivity(new Intent(this, MeterOtaActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)); }
            catch (RuntimeException unavailable) {
                android.widget.Toast.makeText(this, "无法打开仪表升级页", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
    }

    String beginInductiveSession(String navId, String vin, long frame, String mode) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        if (navId.length() > 128 || !validSessionVin(vin) || frame <= 0
            || !("pair2".equals(mode) || "twin".equals(mode) || "debug".equals(mode))) {
            // 拒绝时把**是哪一项不合法**带回去：这一句是"点开调试台永远进不去"唯一能自证的信息，
            // 只回 invalid_arguments 的话，网页端和用户都只能看见一句"请稍后再试"。
            // 只回长度与布尔判据，不回原文（VIN 属于车辆标识，不进 UI 提示）。
            StringBuilder why = new StringBuilder();
            if (navId.length() > 128) why.append("navId_len=").append(navId.length()).append(' ');
            if (!validSessionVin(vin))
                why.append("vin_bad(len=").append(vin.length())
                   .append(",ascii=").append(vin.codePoints().allMatch(c -> c > 0x20 && c < 0x7f))
                   .append(",blank=").append(vin.trim().isEmpty()).append(") ");
            if (frame <= 0) why.append("frame=").append(frame).append(' ');
            if (!("pair2".equals(mode) || "twin".equals(mode) || "debug".equals(mode)))
                why.append("mode=").append(mode);
            return InductiveUserSession.result(false, "", "error",
                "invalid_arguments:" + why.toString().trim()).toString();
        }
        if (!wallpaperForeground(frozen) || !frozen.id.equals(navId))
            return InductiveUserSession.result(false, "", "stale_session", "stale_navigation").toString();
        NativeStore.Session receipt = NativeStore.receiptSnapshot();
        if (receipt == null || !receipt.vehicleReady() || !vin.equals(receipt.vin) || frame != receipt.vehicleEpoch)
            return InductiveUserSession.result(false, "", "stale_session", "stale_session").toString();
        // 调试模式额外要求一次入口许可：用户必须在界面里显式点开过调试台（长按标题/设置页小字）。
        // 这道闸门和身份校验是两个维度——身份证明"是这台车"，许可证明"用户此刻要进调试"。
        // 这里只 peek 不消费：会话真的建起来之后才 consume，这样一次失败不会烧掉许可。
        final boolean debugEntry = "debug".equals(mode);
        if (debugEntry && !peekBtDebugEntry(vin, frame))
            return InductiveUserSession.result(false, "", "error", "debug_entry_denied").toString();
        synchronized (inductiveUserLock) {
            if (!wallpaperForeground(frozen) || inductiveLaunching || inductiveEntryPending
                || InductiveKeyManager.transportBusy()
                || (inductiveUserSession != null && !inductiveUserSession.isClosed()) || !InductiveUserSession.acquire())
                return InductiveKeyManager.json("ok", false, "ticket", "", "state", "busy", "reason", "busy", "busy", true).toString();
            main.post(nearbyVehicle::stop);
            inductiveUserSession = new InductiveUserSession(this, frozen, vin, frame, mode);
            // 会话对象建好了才烧许可：前面任何一条拒绝都不消耗它，用户可以原地点重试。
            if (debugEntry) consumeBtDebugEntry();
            return InductiveUserSession.result(true, inductiveUserSession.ticket, "initializing", "").toString();
        }
    }

    String pollInductiveSession(String navId, String ticket) {
        InductiveUserSession current = inductiveUserSession;
        return current == null ? InductiveUserSession.result(false, ticket, "stale_session", "stale_ticket").toString()
            : current.poll(navId, ticket);
    }

    String inductiveSessionAction(String navId, String ticket, String action) {
        InductiveUserSession current = inductiveUserSession;
        String reply = current == null ? InductiveUserSession.accepted(ticket, false, "stale_ticket", false)
            : current.action(navId, ticket, action);
        if ("retry".equals(action) || "refresh".equals(action)) main.post(nearbyVehicle::recheck);
        return reply;
    }

    void cancelInductiveSession(String navId, String ticket) {
        InductiveUserSession current = inductiveUserSession;
        if (current != null && current.owns(navId, ticket)) current.close();
    }

    /**
     * 网页调试台：发一帧。
     *
     * <p>这里只做会话查找与转发，所有闸门（debug 模式、授权新鲜度、白名单、车速、
     * payload 内容规则、opcode 是否在表内）都在 {@link InductiveUserSession} 与
     * {@link InductiveKeyManager} 里，桥本身不加也不减任何一道。
     */
    String btDebugSend(String navId, String ticket, String opcode, String payloadHex, String fieldsJson) {
        InductiveUserSession current = inductiveUserSession;
        if (current == null) return InductiveUserSession.accepted(ticket, false, "stale_ticket", false);
        final int command;
        try { command = Integer.parseInt(opcode == null ? "" : opcode.trim()); }
        catch (NumberFormatException invalid) {
            return InductiveKeyManager.json("ok", false, "accepted", false, "ticket", ticket,
                "reason", "invalid_opcode", "busy", false).toString();
        }
        return current.debugSend(navId, ticket, command, payloadHex, fieldsJson);
    }

    /** 网页调试台：增量帧流（按 seq 过滤）与连接指标。 */
    String btDebugFrames(String navId, String ticket, String afterSeq) {
        InductiveUserSession current = inductiveUserSession;
        if (current == null) return "{\"ok\":false,\"reason\":\"stale_ticket\"}";
        long cursor;
        try { cursor = Long.parseLong(afterSeq == null ? "0" : afterSeq.trim()); }
        catch (NumberFormatException invalid) { cursor = 0L; }
        return current.debugFrames(navId, ticket, Math.max(0L, cursor));
    }

    /** 网页调试台：清空当前帧窗口（只清显示，不碰协议状态）。 */
    String btDebugClear(String navId, String ticket) {
        InductiveUserSession current = inductiveUserSession;
        return current == null ? InductiveUserSession.accepted(ticket, false, "stale_ticket", false)
            : current.action(navId, ticket, "debug_clear");
    }

    String beginAe4ControllerWrite(String navId, String vin, long frame, String bluetoothAddress, String requestJSON) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        byte[] command = Ae4ControllerWrite.command(requestJSON);
        String address = Ae4ControllerWrite.address(bluetoothAddress);
        if (navId == null || navId.isEmpty() || navId.length() > 128 || !validSessionVin(vin)
                || frame <= 0 || command == null || address.isEmpty()) {
            if (command != null) java.util.Arrays.fill(command, (byte) 0);
            return Ae4ControllerWrite.result(false, "", "error", "invalid_arguments");
        }
        if (!ae4ControllerDocumentCurrent(frozen) || !frozen.id.equals(navId))
            return Ae4ControllerWrite.result(false, "", "stale_session", "stale_navigation");
        NativeStore.Session receipt = NativeStore.receiptSnapshot();
        if (receipt == null || !receipt.vehicleReady() || !vin.equals(receipt.vin) || frame != receipt.vehicleEpoch)
            return Ae4ControllerWrite.result(false, "", "stale_session", "stale_session");
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            main.post(() -> {
                if (ae4PermissionPending || !ae4ControllerDocumentCurrent(frozen)
                        || !inductiveDocumentCurrent(frozen.navigation, navId) || NativeStore.receiptState(receipt) != 1) return;
                if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) return;
                ae4PermissionPending = true;
                try { requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT}, REQ_AE4_CONTROLLER_PERMISSION); }
                catch (RuntimeException unavailable) { ae4PermissionPending = false; }
            });
            return Ae4ControllerWrite.result(false, "", "error", "permission_required");
        }
        final Ae4ControllerWrite job;
        synchronized (inductiveUserLock) {
            if (!ae4ControllerDocumentCurrent(frozen) || NativeStore.receiptState(receipt) != 1)
                return Ae4ControllerWrite.result(false, "", "stale_session", "stale_session");
            if (inductiveLaunching || inductiveEntryPending || InductiveKeyManager.transportBusy()
                    || inductiveUserSession != null && !inductiveUserSession.isClosed()
                    || ae4ControllerWrite != null && !ae4ControllerWrite.isReleased()
                    || !InductiveKeyManager.reserveUserTransport())
                return Ae4ControllerWrite.result(false, "", "busy", "transport_busy");
            try {
                job = new Ae4ControllerWrite(this, frozen, receipt, address, command);
                ae4ControllerWrite = job;
            } catch (RuntimeException unavailable) {
                InductiveKeyManager.releaseUserTransport();
                return Ae4ControllerWrite.result(false, "", "error", "unavailable");
            } finally { java.util.Arrays.fill(command, (byte) 0); }
        }
        // WebView.getUrl 只能在 UI 线程读取；受理后、连接前再核对实际文档，不能信任迟到 JS。
        main.post(() -> {
            if (job != ae4ControllerWrite || !ae4ControllerDocumentCurrent(frozen)
                    || !inductiveDocumentCurrent(frozen.navigation, navId)) { job.close("stale_navigation"); return; }
            if (NativeStore.receiptState(receipt) != 1) { job.close("stale_session"); return; }
            nearbyVehicle.stop();
            job.start();
        });
        return Ae4ControllerWrite.result(true, job.ticket, "initializing", "");
    }

    String pollAe4ControllerWrite(String navId, String ticket) {
        Ae4ControllerWrite job = ae4ControllerWrite;
        return job == null ? Ae4ControllerWrite.result(false, "", "stale_session", "stale_ticket") : job.poll(navId, ticket);
    }

    String cancelAe4ControllerWrite(String navId, String ticket) {
        Ae4ControllerWrite job = ae4ControllerWrite;
        return job == null ? Ae4ControllerWrite.result(false, "", "stale_session", "stale_ticket") : job.cancel(navId, ticket);
    }

    boolean ae4ControllerDocumentCurrent(WallpaperTransferJobs.FrozenNavigation frozen) {
        // UI 发布的可信快照，供 JS/actor 复核；禁止在后台线程直接读取 WebView.getUrl。
        return wallpaperForeground(frozen) && frozen.navigation == panelNavigation && pageReadySeen
            && frozen.navigation.url.equals(visibleDocumentUrl);
    }

    private void revokeAe4ControllerWrite(String reason) {
        synchronized (inductiveUserLock) {
            if (ae4ControllerWrite != null) ae4ControllerWrite.close(reason);
        }
    }

    void revokeInductiveUserSession() {
        synchronized (inductiveUserLock) {
            if (inductiveUserSession != null) inductiveUserSession.close();
        }
    }

    void inductiveIdentityChanged() {
        main.post(nearbyVehicle::recheck);
        Ae4ControllerWrite job = ae4ControllerWrite;
        if (job != null) job.identityChanged();
        InductiveUserSession current = inductiveUserSession;
        if (current != null) current.identityChanged();
        RideService.identityChanged(getApplicationContext());
        NativeStore.Session captured = rideUiSession;
        if (captured != null && NativeStore.receiptState(captured) != 1) {
            rideUiSession = null; rideUiNavigation = ""; rideUiTicket = "";
        }
    }

    /** UI观察票据与服务生命周期分离：切页/后台不撤销已经由用户开启的只读录制。 */
    private NativeStore.Session rideReceipt(String navId) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        if (navId == null || navId.isEmpty() || navId.length() > 128 || !wallpaperForeground(frozen)
                || !navId.equals(frozen.id)) return null;
        NativeStore.Session captured = NativeStore.receiptSnapshot();
        return captured != null && captured.vehicleReady() && NativeStore.receiptState(captured) == 1 ? captured : null;
    }

    private boolean rideSameScope(NativeStore.Session first, NativeStore.Session second) {
        return first != null && second != null && first.epoch == second.epoch
            && first.vehicleEpoch == second.vehicleEpoch && first.accountId.equals(second.accountId)
            && first.vehicleAccountId.equals(second.vehicleAccountId) && first.vin.equals(second.vin)
            && first.token.equals(second.token) && first.uid.equals(second.uid)
            && first.vehicleToken.equals(second.vehicleToken) && first.vehicleUid.equals(second.vehicleUid);
    }

    long nearbyForeground(String navId) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        return wallpaperForeground(frozen) && frozen.id.equals(navId) && !recoveryLeaving ? resumeWorkSequence : 0;
    }

    boolean beginNearbyVehicle(String navId, String vin, long frame, String mac, String name, int requestId) {
        long foreground = resumeWorkSequence;
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        NativeStore.Session receipt = rideReceipt(navId);
        if (frozen == null || !frozen.id.equals(navId) || receipt == null || !receipt.vin.equals(vin)
                || frame <= 0 || frame != receipt.vehicleEpoch) return false;
        String address = NearbyVehicle.address(mac), broadcast = NearbyVehicle.broadcastName(name);
        if (address.isEmpty() && broadcast.isEmpty()) return false;
        return main.post(() -> nearbyVehicle.begin(navId, requestId, frame, address, broadcast,
            () -> foreground == resumeWorkSequence && nearbyDocumentCurrent(frozen)
                && nearbyPermissionNavigation == null && !nearbyTransportBusy()
                && NativeStore.receiptState(receipt) == 1,
            rssi -> evalNearby(frozen, "var a=window.APP;if(a&&typeof a.nearbyResult==='function')a.nearbyResult("
                + requestId + "," + rssi + ");")));
    }

    void cancelNearbyVehicle(String navId, int requestId) {
        if (navId != null && !navId.isEmpty() && navId.length() <= 128)
            main.post(() -> nearbyVehicle.cancel(navId, requestId));
    }

    private boolean nearbyTransportBusy() {
        return inductiveEntryPending || inductiveLaunching || InductiveKeyManager.userTransportBusy()
            || InductiveKeyManager.transportBusy();
    }

    private boolean nearbyDocumentCurrent(WallpaperTransferJobs.FrozenNavigation frozen) {
        return !recoveryLeaving && wallpaperForeground(frozen) && inductiveDocumentCurrent(frozen.navigation, frozen.id);
    }

    private void evalNearby(WallpaperTransferJobs.FrozenNavigation frozen, String script) {
        if (!nearbyDocumentCurrent(frozen)) return;
        // Check again in the renderer: evaluation may land after a native navigation.
        webView.evaluateJavascript("(function(){if(window!==window.top||document.hidden||location.href.split('#')[0]!=="
            + JSONObject.quote(frozen.navigation.url) + ")return;" + script + "})()", null);
    }

    void requestNearbyPermission(String navId) {
        long foreground = resumeWorkSequence;
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        if (!wallpaperForeground(frozen) || !frozen.id.equals(navId)) return;
        main.post(() -> {
            if (foreground != resumeWorkSequence || !nearbyDocumentCurrent(frozen) || nearbyTransportBusy()
                    || nearbyPermissionNavigation != null || NearbyVehicle.hasPermission(this)) return;
            nearbyVehicle.stop();
            nearbyPermissionNavigation = frozen;
            try { requestPermissions(new String[]{NearbyVehicle.permission()}, REQ_NEARBY_PERMISSION); }
            catch (RuntimeException unavailable) { nearbyPermissionNavigation = null; }
        });
    }

    private void finishNearbyPermission() {
        WallpaperTransferJobs.FrozenNavigation requested = nearbyPermissionNavigation;
        nearbyPermissionNavigation = null;
        if (requested == null || !wallpaperNavigationCurrent(requested)) return;
        nearbyPermissionResult = requested;
        if (resumed) notifyNearbyResume();
    }

    private void notifyNearbyResume() {
        if (nearbyPermissionNavigation != null) return; // Permission result replaces the resume while the dialog is open.
        WallpaperTransferJobs.FrozenNavigation permissionResult = nearbyPermissionResult;
        nearbyPermissionResult = null;
        if (permissionResult != null && permissionResult != wallpaperNavigation) return;
        String detail = "{foreground:" + resumeWorkSequence + (permissionResult != null ? ",permission:true" : "") + "}";
        evalNearby(wallpaperNavigation, "window.dispatchEvent(new CustomEvent('zeeho-nearby-resume',{detail:" + detail + "}));");
    }

    private String rideRejected(String ticket, String reason) {
        return InductiveKeyManager.json("ok", false, "accepted", false, "ticket", ticket == null ? "" : ticket,
            "state", "error", "reason", reason, "busy", false).toString();
    }

    String beginRideRecording(String navId, String vin, long frame, boolean gpsEnabled) {
        if (vin == null || !vin.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}") || frame <= 0)
            return rideRejected("", "invalid_arguments");
        NativeStore.Session captured = rideReceipt(navId);
        if (captured == null) return rideRejected("", "stale_navigation");
        if (!vin.equals(captured.vin) || frame != captured.vehicleEpoch) return rideRejected("", "stale_session");
        InductiveUserSession foreground = inductiveUserSession;
        if (inductiveLaunching || inductiveEntryPending || foreground != null && !foreground.isClosed())
            return rideRejected("", "busy");
        main.post(nearbyVehicle::stop);
        // 旧网页的GPS属于Activity，不能与录制服务各起一份。服务拥有自己的定位与GATT。
        stopGpsListening();
        rideUiSession = captured; rideUiNavigation = navId; rideUiTicket = "";
        ridePermissionGps = gpsEnabled; ridePermissionReason = "";
        String reply = RideService.begin(getApplicationContext(), captured, gpsEnabled);
        try { rideUiTicket = new JSONObject(reply).optString("ticket"); }
        catch (Exception ignored) { }
        return decorateRide(reply);
    }

    String pollRideRecording(String navId, String ticket) {
        if (ticket == null || ticket.length() > 256) return rideRejected(ticket, "invalid_arguments");
        NativeStore.Session captured = rideReceipt(navId);
        if (captured == null) return rideRejected(ticket, "stale_navigation");
        if (!ticket.isEmpty() && (!navId.equals(rideUiNavigation) || !ticket.equals(rideUiTicket)
                || !rideSameScope(captured, rideUiSession))) return rideRejected(ticket, "stale_ticket");
        String reply = RideService.poll(getApplicationContext(), captured, ticket);
        if (ticket.isEmpty()) {
            // 新主文档只观察同一原生车的录制；发现空闲不会自动新建记录或连接。
            rideUiSession = captured; rideUiNavigation = navId;
            try { rideUiTicket = new JSONObject(reply).optString("ticket"); }
            catch (Exception ignored) { rideUiTicket = ""; }
        }
        return decorateRide(reply);
    }

    private String decorateRide(String reply) {
        try {
            JSONObject value = new JSONObject(reply);
            value.put("permissionGranted", Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED);
            value.put("locationPermissionGranted", hasLocationPermission());
            value.put("notificationPermissionGranted", Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
            value.put("permissionBusy", ridePermissionNavigation != null);
            value.put("permissionReason", ridePermissionReason);
            String requested = requestedRideId;
            long age = SystemClock.elapsedRealtime() - requestedRideAt;
            if (!requested.isEmpty() && age >= 0 && age < 120_000L
                    && requested.equals(value.optString("recordingId")) && value.optBoolean("ok")) {
                value.put("openRequested", true); requestedRideId = "";
            }
            return value.toString();
        } catch (Exception invalid) { return rideRejected("", "invalid_snapshot"); }
    }

    String rideRecordingAction(String navId, String ticket, String action) {
        if (ticket == null || ticket.length() > 256 || action == null) return rideRejected(ticket, "invalid_arguments");
        NativeStore.Session captured = rideReceipt(navId);
        if (captured == null) return rideRejected(ticket, "stale_navigation");
        if (!navId.equals(rideUiNavigation) || !rideSameScope(captured, rideUiSession)
                || !ticket.equals(rideUiTicket)) return rideRejected(ticket, "stale_ticket");
        if ("permission".equals(action) || "location-permission".equals(action)) {
            boolean needGps = "location-permission".equals(action) || ridePermissionGps;
            postRidePermission(navId, captured, needGps);
            return InductiveKeyManager.json("ok", true, "accepted", true, "ticket", ticket,
                "busy", true, "reason", "").toString();
        }
        if ("location-settings".equals(action) || "bluetooth-settings".equals(action)
                || "notification-settings".equals(action)) {
            main.post(() -> {
                if (!rideSameScope(captured, rideReceipt(navId))) return;
                try {
                    Intent intent = "location-settings".equals(action) ? new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        : "bluetooth-settings".equals(action) ? new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        : new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    startActivity(intent);
                } catch (RuntimeException unavailable) {
                    Toast.makeText(this, R.string.ride_start_failed, Toast.LENGTH_SHORT).show();
                }
            });
            return InductiveKeyManager.json("ok", true, "accepted", true, "ticket", ticket,
                "busy", false, "reason", "").toString();
        }
        if ("gps_on".equals(action)) ridePermissionGps = true;
        else if ("gps_off".equals(action)) ridePermissionGps = false;
        if (ticket.isEmpty()) return rideRejected(ticket, "stale_ticket");
        return RideService.action(getApplicationContext(), captured, ticket, action);
    }

    private void postRidePermission(String navId, NativeStore.Session captured, boolean needGps) {
        main.post(() -> {
            if (!rideSameScope(captured, rideReceipt(navId))) return;
            if (ridePermissionNavigation != null) { ridePermissionReason = "busy"; return; }
            java.util.ArrayList<String> missing = new java.util.ArrayList<>();
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (needGps && !hasLocationPermission()) {
                missing.add(Manifest.permission.ACCESS_FINE_LOCATION); missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.POST_NOTIFICATIONS);
            if (missing.isEmpty()) { ridePermissionReason = ""; return; }
            ridePermissionNavigation = navId; ridePermissionSession = captured; ridePermissionGps = needGps;
            ridePermissionReason = "";
            try { requestPermissions(missing.toArray(new String[0]), REQ_RIDE_PERMISSION); }
            catch (RuntimeException unavailable) {
                ridePermissionNavigation = null; ridePermissionSession = null; ridePermissionReason = "permission_unavailable";
            }
        });
    }

    void detachRideRecording(String navId, String ticket) {
        if (navId != null && navId.equals(rideUiNavigation) && ticket != null && ticket.equals(rideUiTicket)) {
            rideUiSession = null; rideUiNavigation = ""; rideUiTicket = "";
        }
    }

    // ---------------- 前台限定的 GPS 速度（孪生仪表的第二速度源，2026-11-08） ----------------

    /** GPS 采样间隔 1 秒；页面自己决定显示频率，壳不再叠一层节流。 */
    private static final long GPS_FIX_MIN_MS = 1000L;
    /** 超过这个速度的 fix 一定不可信（真车与车机协议上限都远低于它），当坏点丢掉。 */
    private static final double GPS_MAX_KPH = 400d;

    /**
     * 开始（或确认）GPS 速度采样，只服务于**当前前台可信导航**。
     *
     * 身份门照抄 {@link #beginInductiveSession}：文档必须是当前可信且已 ready 的主文档
     * （wallpaperForeground），导航 id 与原生回执的车架代次（vehicleEpoch）都要对得上。
     * 这样演示模式、旧文档、残留页面都开不了定位；免得一个已经离开的页面让壳在后台继续听 GPS。
     *
     * 返回 JSON 形状与其它桥一致：{@code {"ok":bool,"reason":""}}，reason 非空即失败：
     *   - invalid_arguments 参数不合法；
     *   - stale_navigation  导航已不是当前可信文档；
     *   - stale_session     原生回执缺失或车架代次不符（身份已变）；
     *   - permission_required 没有定位权限（**此时不登记监听器**）；
     *   - unavailable       没有 LocationManager 或没有可用/已启用的提供者。
     *
     * **重复调用幂等**：同一导航已在听就只回报成功，不会重复登记监听器。
     * 本方法跑在 JS 桥线程上（requestLocationUpdates 是 IPC，不占主线程），回调则统一在 main。
     */
    String beginGpsSpeed(String navId, long frame) {
        if (RideService.isActive(getApplicationContext()))
            return InductiveKeyManager.json("ok", false, "reason", "ride_active").toString();
        if (navId == null || navId.isEmpty() || navId.length() > 128 || frame <= 0 || destroyed)
            return InductiveKeyManager.json("ok", false, "reason", "invalid_arguments").toString();
        if (!gpsNavigationTrusted(navId))
            return InductiveKeyManager.json("ok", false, "reason", "stale_navigation").toString();
        // 与 inductive 同一把尺：只认已发布、未在切换中的身份快照，且车架代次必须等于页面手里的 frame。
        NativeStore.Session receipt = NativeStore.receiptSnapshot();
        if (receipt == null || !receipt.vehicleReady() || frame != receipt.vehicleEpoch)
            return InductiveKeyManager.json("ok", false, "reason", "stale_session").toString();
        // 权限不够时**绝不**先登记再靠异常兜底：某些机型 coarse 能过 isProviderEnabled 但 fine 被撤，
        // 提前一次判断能把"半授权"直接变成可执行的提示。
        if (!hasLocationPermission())
            return InductiveKeyManager.json("ok", false, "reason", "permission_required").toString();
        LocationManager manager;
        try { manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE); }
        catch (RuntimeException unavailable) { manager = null; }
        if (manager == null)
            return InductiveKeyManager.json("ok", false, "reason", "unavailable").toString();
        // 提供者选择要问系统（isProviderEnabled 是 IPC），一律在锁外做。
        String provider = gpsUsableProvider(manager);
        if (provider == null)
            return InductiveKeyManager.json("ok", false, "reason", "unavailable").toString();
        long generation;
        LocationRegistration outdated;
        synchronized (gpsSpeedLock) {
            // 同一导航已经在听：幂等返回成功，不重复登记（也就不会有两个 listener 抢同一个会话）。
            if (navId.equals(gpsNavigationId) && gpsLocationListener != null)
                return InductiveKeyManager.json("ok", true, "reason", "").toString();
            // 拿到锁后**再核一次**：上面的检查与这里之间可能已经被 onPause / 导航切换插进来，
            // 那正是"页面已经走了，壳却刚登记好监听器"的唯一窗口。
            // 锁内只做 volatile 读，不放任何 IPC：否则主线程的 onPause 会被这次登记挡住。
            if (destroyed || !gpsNavigationTrusted(navId))
                return InductiveKeyManager.json("ok", false, "reason", "stale_navigation").toString();
            // 换导航/重进页面先摘旧监听，任何时候最多只有一个 LocationListener。
            // 旧 listener 的 removeUpdates 放到锁外做，见下面那行。
            outdated = detachGpsListenerFields();
            generation = gpsGeneration.incrementAndGet();
        }
        // 摘旧监听在锁外做：removeUpdates 是 Binder IPC，不能把主线程的 onPause 卡在这里。
        removeGpsUpdates(outdated);
        LocationListener listener = newGpsListener();
        try {
            // 显式传 main 的 Looper：fix 回调与生命周期撤权同线程，省掉跨线程竞态。
            manager.requestLocationUpdates(provider, GPS_FIX_MIN_MS, 0f, listener, main.getLooper());
        } catch (SecurityException denied) {
            return InductiveKeyManager.json("ok", false, "reason", "permission_required").toString();
        } catch (RuntimeException unavailable) {
            // 定位服务被关掉/系统模块异常时不能把异常抛回网页。
            return InductiveKeyManager.json("ok", false, "reason", "unavailable").toString();
        }
        boolean keep;
        synchronized (gpsSpeedLock) {
            // 登记期间被 stop 过（代次被推进）或页面已经不可信：绝不把它留在后台继续听。
            keep = !destroyed && gpsGeneration.get() == generation && gpsNavigationTrusted(navId);
            if (keep) {
                gpsLocationManager = manager;
                gpsLocationListener = listener;
                gpsProvider = provider;
                gpsNavigationId = navId;
                // 新一轮从"没有读数"开始：上一轮最后一次速度不能冒充本轮首帧。
                gpsSpeedKph = Double.NaN;
                gpsSpeedAt = 0L;
                gpsSpeedSequence.set(0L);
            }
            // 落败时不能顺手 detachGpsListenerFields()——那会清掉别人刚登记的新会话；
            // 本方法登记的 listener 从未写进字段，摘自己就够。
        }
        if (!keep) {
            removeGpsUpdates(manager, listener);
            return InductiveKeyManager.json("ok", false, "reason", "stale_navigation").toString();
        }
        return InductiveKeyManager.json("ok", true, "reason", "").toString();
    }

    /**
     * 读一次当前速度。**只读**：导航不再可信时返回 stale_navigation 但**不主动停**，
     * 由调用方走 {@link #endGpsSpeed}（spec：撤权动作只发生在明确的生命周期口，读接口不产生副作用）。
     *
     * 返回 {@code {"ok":bool,"speedKph":double|null,"at":millis|null,"seq":long,"provider":"gps"|"network"|"","reason":""}}：
     *   - 还没有通过校验的 fix 时 speedKph/at 为 null（页面显示占位，不编造 0）；
     *   - at 是该 fix 自己的 System.currentTimeMillis()，与速度成对，页面可以用它判新旧；
     *   - seq 每接受一条有效 fix 单调 +1（仅本会话内递增），用于识别"同值但新样本"；
     *   - provider 只是给页面提示精度等级用，**不能用来改显示数值**。
     */
    String pollGpsSpeed(String navId) {
        String active = gpsNavigationId;
        boolean trusted = active != null && !active.isEmpty() && active.equals(navId) && gpsNavigationTrusted(navId);
        if (!trusted)
            return InductiveKeyManager.json("ok", false, "speedKph", null, "at", null, "seq", 0L,
                "provider", "", "reason", "stale_navigation").toString();
        double kph;
        long at;
        long sequence;
        String provider;
        // 速度/时间戳/序号/提供者必须在同一个临界区读出：拆开读会出现"有新速度却没 provider"这种自相矛盾的一帧。
        synchronized (gpsSpeedLock) {
            kph = gpsSpeedKph; at = gpsSpeedAt; sequence = gpsSpeedSequence.get(); provider = gpsProvider;
        }
        // 入库时已经校验过；这里再挡一次，确保绝不把 NaN/越界值塞给 JSONObject（它会抛异常）。
        boolean valid = !Double.isNaN(kph) && kph >= 0d && kph <= GPS_MAX_KPH;
        return InductiveKeyManager.json("ok", true,
            "speedKph", valid ? (Object) kph : null,
            "at", valid ? (Object) Long.valueOf(at) : null,
            "seq", sequence,
            // 页面据此提示"当前用的是网络定位，精度较差"，但绝不拿它改显示数值。
            "provider", provider,
            "reason", "").toString();
    }

    /**
     * 停止采样；**幂等**，重复调用/从未开启都是 no-op。
     *
     * 导航 id 为空时也照停：桥上参数不可信，多撤一次最多损失一次读数，
     * 而漏撤会让监听器在页面走后继续存在（定位是前台限定能力，不能这样留）。
     */
    void endGpsSpeed(String navId) {
        stopGpsListening(navId);
    }

    /**
     * 撤监听（生命周期口统一走这里）。可在任意线程调用；不抛异常。
     *
     * @param navId 非空时只撤这个导航自己的监听器（别的文档的 end 不能打断当前会话）；
     *              空/null 表示无条件撤——生命周期口都传空，宁可多撤一次也不能漏。
     */
    private void stopGpsListening(String navId) {
        LocationRegistration old;
        synchronized (gpsSpeedLock) {
            if (navId != null && !navId.isEmpty() && !navId.equals(gpsNavigationId)) return;
            old = detachGpsListenerFields();
            // 代次一起推进：并发中的 beginGpsSpeed 登记回来会发现代次不符，自己摘掉刚登记的监听器。
            gpsGeneration.incrementAndGet();
        }
        // removeUpdates 是 Binder IPC，放在锁外：主线程 onPause/onStop 不能被它挡住。
        removeGpsUpdates(old);
    }

    private void stopGpsListening() { stopGpsListening(""); }

    /** 清字段并返回"要摘掉的那一份登记"。调用方须持 {@link #gpsSpeedLock}。 */
    private LocationRegistration detachGpsListenerFields() {
        LocationRegistration old = new LocationRegistration(gpsLocationManager, gpsLocationListener);
        gpsLocationListener = null;
        gpsLocationManager = null;
        gpsProvider = "";
        gpsNavigationId = "";
        gpsSpeedKph = Double.NaN;
        gpsSpeedAt = 0L;
        gpsSpeedSequence.set(0L);
        return old;
    }

    private void removeGpsUpdates(LocationRegistration registration) {
        if (registration == null) return;
        removeGpsUpdates(registration.manager, registration.listener);
    }

    private void removeGpsUpdates(LocationManager manager, LocationListener listener) {
        if (manager == null || listener == null) return;
        try { manager.removeUpdates(listener); }
        catch (RuntimeException ignored) {
            // 系统定位服务在注销途中可能已经不可用；字段已清空，没有残留需要处理。
        }
    }

    /** 一次登记（manager + listener）的不可变快照，用它在锁外做 removeUpdates。 */
    private static final class LocationRegistration {
        final LocationManager manager;
        final LocationListener listener;
        LocationRegistration(LocationManager manager, LocationListener listener) {
            this.manager = manager; this.listener = listener;
        }
    }

    /**
     * GPS 优先、网络定位兜底；两者都不可用时返回 null（调用方回 unavailable，不猜）。
     *
     * 不用 {@code hasProvider()}（API 31 才加，minSdk 26 会 NoSuchMethodError）：
     * {@code isProviderEnabled} 对不存在的 provider 抛 IllegalArgumentException，正好一起兜住。
     */
    private String gpsUsableProvider(LocationManager manager) {
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                if (manager.isProviderEnabled(provider)) return provider;
            } catch (RuntimeException unavailable) {
                // 该机型没有这个 provider（IllegalArgumentException）或定位服务异常：试下一个。
            }
        }
        return null;
    }

    /**
     * 监听器每次都新建：注销后再复用同一个实例会让"已经 removeUpdates 的旧回调"和
     * "新一轮回调"难以区分，新建实例让每次登记相互独立。
     * 四个旧方法全部实现是给 minSdk 26 用的（那份 LocationListener 里它们是抽象方法）。
     */
    private LocationListener newGpsListener() {
        return new LocationListener() {
            @Override public void onLocationChanged(Location location) { acceptGpsFix(location); }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) {
                // 提供者被用户关掉：直接停，避免页面一直读到上一次的旧速度。
                stopGpsListening();
            }
        };
    }

    /**
     * 收一条 fix。只认 {@code hasSpeed()}：不用位移/时间自己算速度（那样会在隧道、漂移时造假数据）。
     * 过滤 NaN、负值、超过 {@link #GPS_MAX_KPH} 的坏点；被丢掉的坏点**不覆盖**上一条有效读数。
     */
    private void acceptGpsFix(Location location) {
        if (location == null) return;
        // 权限被撤（AppOps/系统设置）后回调可能还会来几次；发现没权限立刻撤监听，不靠异常。
        if (!hasLocationPermission()) { stopGpsListening(); return; }
        String active = gpsNavigationId;
        if (active == null || active.isEmpty()) return;
        if (!gpsNavigationTrusted(active)) { stopGpsListening(); return; }
        if (!location.hasSpeed()) return;
        double metersPerSecond = location.getSpeed();
        // 用取反比较而不是 ">= 0"：NaN 与任何数比较都是 false，写 !(x >= 0) 才能把 NaN 一起挡掉。
        if (!(metersPerSecond >= 0d)) return;
        double kph = metersPerSecond * 3.6d;
        if (!(kph <= GPS_MAX_KPH)) return;
        // 与 pollGpsSpeed 的读取共用同一把锁：保证"速度 + 时间戳 + 序号"三者永远一起更新、一起被看到。
        synchronized (gpsSpeedLock) {
            gpsSpeedKph = kph;
            gpsSpeedAt = System.currentTimeMillis();
            gpsSpeedSequence.incrementAndGet();
        }
    }

    /** 导航可信度判定与 inductive 完全一致：当前冻结导航 + 前台 + 页面已 ready。 */
    private boolean gpsNavigationTrusted(String navId) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        return navId != null && frozen != null && navId.equals(frozen.id) && wallpaperForeground(frozen);
    }

    String marketRouteControl(String navId, String action, String choice) {
        MarketRoute route = marketRoute;
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        if (route == null || frozen == null || navId == null || !navId.equals(frozen.id) || !wallpaperForeground(frozen)) return "{}";
        if (!"info".equals(action) && !"measure".equals(action) && !"select".equals(action)) return "{}";
        if ("measure".equals(action) && !route.measure()) return "{}";
        if ("select".equals(action) && !route.select(choice)) return "{}";
        return route.info();
    }

    void postInductiveSystemAction(InductiveUserSession target, String action) {
        main.post(() -> {
            if (target != inductiveUserSession || target.isClosed() || !wallpaperForeground(target.navigation)) { target.systemResult(false); return; }
            if ("settings".equals(action)) {
                try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)); target.systemResult(true); }
                catch (RuntimeException unavailable) { target.systemResult(false); }
                return;
            }
            if (inductivePermissionSession != null) { target.systemResult(false); return; }
            if (android.os.Build.VERSION.SDK_INT < 31 || checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                target.systemResult(true); return;
            }
            inductivePermissionSession = target;
            try { requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT}, REQ_INDUCTIVE_USER_PERMISSION); }
            catch (RuntimeException unavailable) { inductivePermissionSession = null; target.systemResult(false); }
        });
    }

    String beginWallpaperTransfer(String navId, String vin, long frame, String specJson) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        WallpaperTransferJobs jobs = wallpaperJobs;
        if (jobs == null || !wallpaperForeground(frozen) || !frozen.id.equals(navId)) return "";
        return jobs.begin(frozen, vin, frame, specJson);
    }

    String beginWallpaperTransferLocal(String navId, String vin, long frame, String specJson,
            String mainPng, String speedPng) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperNavigation;
        WallpaperTransferJobs jobs = wallpaperJobs;
        if (jobs == null || !wallpaperForeground(frozen) || !frozen.id.equals(navId)) return "";
        return jobs.beginLocal(frozen, vin, frame, specJson, mainPng, speedPng);
    }

    String pollWallpaperTransfer(String navId, String ticket) {
        WallpaperTransferJobs jobs = wallpaperJobs;
        return jobs == null ? "{}" : jobs.poll(navId, ticket);
    }

    String wallpaperTransferAction(String navId, String ticket, String action) {
        WallpaperTransferJobs jobs = wallpaperJobs;
        return jobs == null ? "{\"accepted\":false,\"error\":\"unavailable\"}" : jobs.action(navId, ticket, action);
    }

    void cancelWallpaperTransfer(String navId, String ticket) {
        WallpaperTransferJobs jobs = wallpaperJobs;
        if (jobs != null) jobs.cancel(navId, ticket);
    }

    // 老网页入口保留无副作用兼容；正常流程只通过票据由 HTML 展示，不启动原生 Activity。
    void postOpenWallpaperTransfer(String navId, String vin, long frame, String specJson) { }

    boolean wallpaperNavigationCurrent(WallpaperTransferJobs.FrozenNavigation frozen) {
        return frozen != null && frozen == wallpaperNavigation && !destroyed && !engineBlocked;
    }

    boolean wallpaperForeground(WallpaperTransferJobs.FrozenNavigation frozen) {
        return wallpaperNavigationCurrent(frozen) && resumed && wallpaperReady;
    }

    private void trustWallpaperDocument(WebCache.Navigation navigation) {
        if (navigation == null || wallpaperNavigation == null || wallpaperNavigation.navigation != navigation) {
            nearbyVehicle.stop();
            nearbyPermissionResult = null;
            revokeInductiveUserSession();
            revokeAe4ControllerWrite("stale_navigation");
            rideUiSession = null; rideUiNavigation = ""; rideUiTicket = "";
            // 只解绑旧文档；录制服务拥有独立身份作用域，不因WebView导航变化被一起关闭。
            // 文档失信任 = 导航变了/页面走了：GPS 采样与 inductive 会话同寿，必须一起撤。
            stopGpsListening();
            if (wallpaperJobs != null) wallpaperJobs.close();
            wallpaperJobs = null; wallpaperNavigation = null; wallpaperReady = false;
            // 系统权限框仍可返回；清 callback 但保留 in-flight 身份，不能让旧结果授权新请求。
            wallpaperPermissionCallback = null;
        }
        if (navigation != null && wallpaperNavigation == null) {
            wallpaperNavigation = new WallpaperTransferJobs.FrozenNavigation(navigation);
            wallpaperJobs = new WallpaperTransferJobs(this);
        }
        wallpaperReady = navigation != null && pageReadySeen;
    }

    void requestWallpaperPermission(WallpaperTransferJobs.FrozenNavigation frozen, String ticket,
            boolean manual, java.util.function.Consumer<Boolean> callback) {
        if (!wallpaperForeground(frozen) || wallpaperPermissionNavigation != null) { callback.accept(false); return; }
        String permission = manual ? android.Manifest.permission.ACCESS_FINE_LOCATION : VehicleP2pConnection.permission(this);
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) { callback.accept(true); return; }
        wallpaperPermissionNavigation = frozen; wallpaperPermissionTicket = ticket;
        wallpaperRequestedPermission = permission; wallpaperPermissionCallback = callback;
        String[] permissions = Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
            ? new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}
            : new String[]{permission};
        try { requestPermissions(permissions, REQ_WALLPAPER_PERMISSION); }
        catch (RuntimeException unavailable) { completeWallpaperPermission(false); }
    }

    private void completeWallpaperPermission(boolean granted) {
        WallpaperTransferJobs.FrozenNavigation frozen = wallpaperPermissionNavigation;
        java.util.function.Consumer<Boolean> callback = wallpaperPermissionCallback;
        wallpaperPermissionNavigation = null; wallpaperPermissionTicket = null;
        wallpaperRequestedPermission = null; wallpaperPermissionCallback = null;
        if (callback != null) callback.accept(granted && wallpaperForeground(frozen));
    }

    boolean openWallpaperWifiSettings(WallpaperTransferJobs.FrozenNavigation frozen) {
        if (!wallpaperForeground(frozen)) return false;
        try { startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)); return true; }
        catch (RuntimeException unavailable) { return false; }
    }

    void postOpenInductive(String vin, long frame, String navigationId) {
        postOpenKeyPage(vin, frame, navigationId, "");
    }

    /**
     * 调试台的**入口闸门**：只验证这次请求是否属于当前真实车辆，不再跳原生页。
     *
     * <p>2026-11-13 起调试台搬进网页（MD3，安卓与 iOS 同一套界面），所以这里只做两件事：
     * ① 复用原来那套身份校验（文档/前台/pageReady/身份/transport 忙碌）确认调用方可信；
     * ② 确认后把 {@link #btDebugEntryAllowed} 置成一次性许可，网页下一次
     * {@code beginInductiveSession(mode="debug")} 才能通过。
     *
     * <p>为什么需要这个一次性许可：{@code beginInductiveSession} 只校验 frame 与账号，
     * 而「打开调试台」这个动作必须由用户在界面里显式发起（长按标题 3 秒 / 设置页小字），
     * 不能让任意被篡改的页面直接凭一个 frame 就申请全放行白名单。
     */
    void postOpenBtDebug(String vin, long frame, String navigationId) {
        postOpenKeyPage(vin, frame, navigationId, InductiveKeyActivity.TAB_DEBUG);
    }

    /**
     * 网页侧 {@code beginInductiveSession(mode="debug")} 的额外闸门：只看不消费。
     *
     * <p>为什么拆成 peek + consume：原来一次调用就把它清零，于是**只要第一次 begin 失败**
     * （transport 忙、身份刚好在刷新、或壳回推与页面同步撞在一起），许可就已经烧掉，
     * 用户再点一次入口就只能拿到拒绝。现在许可只在**会话真的建起来**之后才消费；
     * 失败的那次不消耗，用户可以直接重试。
     */
    boolean peekBtDebugEntry(String vin, long frame) {
        synchronized (inductiveUserLock) {
            long allowedAt = btDebugEntryAllowedAt;
            if (allowedAt <= 0 || SystemClock.elapsedRealtime() - allowedAt > 60_000L) return false;
            return vin.equals(btDebugEntryVin) && frame == btDebugEntryFrame;
        }
    }

    /** 会话创建成功后调用：清掉许可，避免一次入口授权被反复用来重开白名单。 */
    private void consumeBtDebugEntry() { btDebugEntryAllowedAt = 0L; }

    private void postOpenKeyPage(String vin, long frame, String navigationId, String initialTab) {
        main.post(() -> {
            final WebCache.Navigation navigation = panelNavigation;
            if (inductiveEntryNavigation != navigation) invalidateInductiveEntry();
            // 先拒绝旧文档/无效请求，再碰身份存储；UI 不拿 NativeStore 的磁盘/长 IO 锁。
            if (vin == null || vin.isEmpty() || frame <= 0 || inductiveEntryPending || inductiveLaunching
                || !inductiveDocumentCurrent(navigation, navigationId)) return;
            nearbyVehicle.stop();
            revokeInductiveUserSession();
            final long ticket = ++inductiveEntrySequence;
            inductiveEntryDeadline = SystemClock.elapsedRealtime() + 5000;
            inductiveEntryNavigation = navigation;
            final Context app = getApplicationContext();
            final java.lang.ref.WeakReference<MainActivity> owner = new java.lang.ref.WeakReference<>(this);
            inductiveEntryPending = true;
            INDUCTIVE_ENTRY_IO.execute(() -> {
                NativeStore.Session selected = null;
                try {
                    synchronized (NativeStore.LOCK) {
                        NativeStore.Session candidate = NativeStore.vehicleSession(app, vin);
                        if (candidate != null && candidate.vehicleReady() && candidate.vehicleEpoch == frame
                            && vin.equals(candidate.vin) && vin.equals(NativeStore.vin(app))) selected = candidate;
                    }
                } catch (RuntimeException unavailable) {
                    // 身份不可读就拒绝；不把异常/凭据回传给网页，也不拿裸 VIN 兜底。
                }
                final NativeStore.Session session = selected;
                MainActivity host = owner.get();
                if (host != null) host.completeInductiveEntry(ticket, navigation, navigationId, session, initialTab);
            });
        });
    }

    private void completeInductiveEntry(long ticket, WebCache.Navigation navigation, String navigationId,
            NativeStore.Session session, String initialTab) {
        main.post(() -> {
            if (ticket != inductiveEntrySequence) return;
            inductiveEntryPending = false;
            if (session == null || !inductiveDocumentCurrent(navigation, navigationId)) return;
            if (InductiveUserSession.transportBusy()) {
                if (SystemClock.elapsedRealtime() >= inductiveEntryDeadline) return;
                inductiveEntryPending = true;
                main.postDelayed(() -> completeInductiveEntry(ticket, navigation, navigationId, session, initialTab), 50);
                return;
            }
            if (InductiveKeyActivity.TAB_DEBUG.equals(initialTab)) {
                // 调试台已在网页里（两端同一套 MD3 界面），这里不跳原生页：
                // 只给网页一次性的入口许可，让它能申请 debug 模式会话。
                btDebugEntryVin = session.vin;
                btDebugEntryFrame = session.vehicleEpoch;
                btDebugEntryAllowedAt = SystemClock.elapsedRealtime();
                syncBtDebugEntryToPage(session.vin, session.vehicleEpoch);
                return;
            }
            // 这里只打开原生管理页，不授权车端操作；新页在 actor 再核对完整身份与资料。
            inductiveLaunching = true;
            try {
                Intent entry = new Intent(this, InductiveKeyActivity.class)
                    .putExtra(InductiveKeyActivity.EXTRA_VIN, session.vin)
                    .putExtra(InductiveKeyActivity.EXTRA_EPOCH, session.epoch)
                    .putExtra(InductiveKeyActivity.EXTRA_FRAME, session.vehicleEpoch);
                // 普通配对入口不带这个 extra，启动载荷仍是原来的三个字段；
                // 只有隐藏调试入口才额外声明初始 Tab。
                if (initialTab != null && !initialTab.isEmpty()) {
                    entry.putExtra(InductiveKeyActivity.EXTRA_TAB, initialTab);
                }
                startActivity(entry);
            } catch (RuntimeException unavailable) {
                inductiveLaunching = false;
            }
        });
    }

    /**
     * 会话入参的 VIN 校验。
     *
     * <p>为什么放宽到"可打印 ASCII"：这是**查找键**，不拼 shell、不拼路径、不进日志原文，
     * 唯一用途是和 {@code NativeStore.receiptSnapshot().vin} 做 equals。原来钉的是
     * {@code [A-Za-z0-9][A-Za-z0-9_-]{0,127}}，但真车号由云端下发，出现过带其它可打印字符
     * 或前后空白的样本，结果整条 {@code beginInductiveSession} 直接判 invalid_arguments，
     * 用户看到的只是"进不去"。放宽后仍然拒绝控制字符、空白开头、超长和多行，
     * 注入面没有变化（VIN 从不进入命令或 URL）。
     */
    private static boolean validSessionVin(String vin) {
        if (vin == null || vin.isEmpty() || vin.length() > 128) return false;
        if (vin.charAt(0) <= ' ') return false;
        for (int i = 0; i < vin.length(); i++) {
            char c = vin.charAt(i);
            if (c < 0x20 || c > 0x7e) return false;   // 控制字符与中文一律拒绝（云端 VIN 是 ASCII）
        }
        return true;
    }

    private boolean inductiveDocumentCurrent(WebCache.Navigation navigation, String navigationId) {
        return !destroyed && !isFinishing() && !isDestroyed() && resumed && pageReadySeen && webView != null
            && navigation != null && panelNavigation == navigation && navigation.id.equals(navigationId)
            && navigation.url.equals(WebCache.documentUrl(webView.getUrl()));
    }

    /**
     * 告诉网页「调试入口已批准」，让它自己去开调试台。
     *
     * <p>参数只带 VIN 与车架代次，不带任何凭据或物料；网页拿到后先弹自己的风险确认，
     * 再走 {@code beginInductiveSession(navId, vin, frame, "debug")}——那次调用会消费
     * {@link #peekBtDebugEntry} 的一次性许可（会话建起来后才 {@link #consumeBtDebugEntry} 消费）。
     *
     * <p>不能用 VIN 拼进 JS 字符串：VIN 受 {@code [A-Za-z0-9_-]} 约束，这里仍用 JSON 序列化
     * 再注入，避免将来放宽校验时变成脚本注入面。
     */
    private void syncBtDebugEntryToPage(String vin, long frame) {
        WebView view = webView;
        if (view == null) return;
        // 必须**展开成两个实参**：JSONArray 的 toString 是 `["vin",7]`（一个数组字面量），
        // 直接拼在 `(function(v,f){...})(` 后面就变成"只传一个数组参数"，于是形参 v 吃到整个数组、
        // f 恒为 undefined——这正是"vin ok / frame undefined"的直接来源。
        // 用 apply(null, [vin, frame]) 展开；VIN 仍走 JSON 序列化，不拼裸字符串。
        final String arguments;
        try {
            arguments = new org.json.JSONArray().put(vin).put(frame).toString();
        } catch (Exception impossible) { return; }
        view.post(() -> {
            if (webView != view || destroyed) return;
            view.evaluateJavascript("(function(v,f){try{window.APP&&window.APP.btDebug&&window.APP.btDebug.entryReady(v,f);}catch(e){}}).apply(null,"
                + arguments + ")", null);
        });
    }

    private void invalidateInductiveEntry() {
        ++inductiveEntrySequence;
        inductiveEntryNavigation = null;
        inductiveEntryPending = false;
        inductiveLaunching = false;
    }

    // ---------------- 提供给 ShellBridge ----------------

    boolean postOpenRecovery(String navigationId) {
        final WebCache.Navigation navigation = panelNavigation;
        if (navigation == null || !navigation.id.equals(navigationId) || destroyed || !resumed
                || !pageReadySeen || recoveryLeaving) return false;
        return main.post(() -> {
            // 投递后重新核对实际文档，旧页或迟到调用不能带走下一轮导航。
            if (!inductiveDocumentCurrent(navigation, navigationId) || recoveryLeaving) return;
            returnToRecovery("", false);
        });
    }

    WebCache panelLineCache() { return cache; }
    WebCache.Navigation panelLineNavigation() { return panelNavigation; }
    PanelLine panelLineController() { return panelLine; }
    void postPanelLine(Runnable work) { main.post(work); }

    boolean panelLineDocumentCurrent(WebCache.Navigation navigation) {
        // JS/worker 线程不能 getUrl；只用由 UI 发布的不可变导航和 ready 状态。
        return !destroyed && resumed && pageReadySeen && navigation != null && panelNavigation == navigation
            && "snapshot".equals(navigation.source) && navigation.snapshot != null
            && navigation.snapshot.structurallyValid && navigation.url.startsWith(WebCache.LOGICAL_ORIGIN);
    }

    boolean panelLineRecoveryCurrent(WebCache.Navigation navigation) {
        // 只由重试按钮/其 UI 回调调用：失败页面不要求 ready，但不能恢复别的文档或旧 Activity。
        return !destroyed && resumed && webView != null && navigation != null && panelNavigation == navigation
            && navigation.url.equals(WebCache.documentUrl(webView.getUrl()));
    }

    boolean retryPanelLineRollback() { return panelLine != null && panelLine.retryRollbackCaptured(); }

    private long releaseLineEpoch = -1;
    private String releaseLine = "";

    synchronized void refreshReleaseLine() {
        long epoch = RemoteSources.lineEpoch();
        String line = WebCache.panelLine(this);
        if (releaseLineEpoch == epoch && line.equals(releaseLine)) return;
        releaseLineEpoch = epoch;
        releaseLine = line;
        // 线路已在磁盘提交后才清旧结果；失败回退也走同一入口，不让旧源公告/检查迟到上屏。
        if (pageQueryEpoch != epoch || !line.equals(pageQueryLine)) invalidatePageUpdate();
        UpdateChecker.lineChanged(this);
        Notices.lineChanged(this);
    }

    void openPanelLine() {
        refreshReleaseLine();
        loadPanelDocument(PROD_BASE_FOR_CACHE, false);
    }
    void panelLineRestoreFailed() {
        refreshReleaseLine();
        showOverlayError(getString(R.string.panel_line_restore_failed));
    }
    void restorePanelLine() {
        refreshReleaseLine();
        loadPage();
        Toast.makeText(this, R.string.panel_line_restored, Toast.LENGTH_LONG).show();
    }

    /** 是否已加入电池优化白名单（HyperOS 上后台存活的关键一项）。 */
    /**
     * 更新状态汇总（页面「数据与调试」的状态块 + 爱车页横条用）。
     *
     * - app：APK 更新（UpdateChecker 查到的结果）
     * - panel：面板快照（WebCache 的 active / pending / 远端 build）
     *
     * 为什么需要它：后台静默检查跑在 MonitorService 里，结果原来只进 Log，
     * 用户不点进「软件版本 / 面板版本」根本不知道有没有更新。
     */
    String updateStatusJson() {
        JSONObject out = new JSONObject();
        try {
            // ⚠️ 两个子状态都是 **JSON 字符串**（各自的 statusJson() 返回 String）。
            // 必须用 `new JSONObject(...)` 转成对象再 put —— 直接 put(String, String) 会让
            // org.json 把它当普通字符串**再转义一层**，页面拿到的是
            //   { app: "{\"state\":\"latest\"}" }   ← 字符串，不是对象
            // 于是 o.state 读不到、退回 idle，状态块永远显示「未检查」（2026-10-20 真机/模拟器复现）。
            out.put("app", new JSONObject(UpdateChecker.statusJson(this)));
            out.put("panel", cache == null
                ? new JSONObject().put("state", "idle")
                : new JSONObject(cache.statusJson()));
        } catch (Exception e) {
            try { out.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) { }
        }
        return out.toString();
    }
    boolean batteryIgnoring() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /** 「后台自检」卡的数据：让用户看到后台到底还活着没有，而不是靠微件时间猜。 */
    String backgroundStatusJson() {
        JSONObject j = new JSONObject();
        try {
            // 仅提供指引分流所需的设备信息；不冒充 OEM 自启动或锁卡检测结果。
            j.put("manufacturer", Build.MANUFACTURER);
            j.put("brand", Build.BRAND);
            j.put("appLabel", getString(R.string.app_name));
            j.put("settingsGuideVersion", 1);
            NativeStore.Status s = NativeStore.status(this);
            boolean serviceRunning = MonitorService.isRunning();
            boolean foreground = MonitorService.isForeground();
            j.put("enabled", NativeStore.backgroundEnabled(this));
            // 老页面的 service 原本标注「前台服务」，必须回真实前台保障而不是普通服务存活。
            j.put("service", foreground);
            j.put("serviceRunning", serviceRunning);
            j.put("foreground", foreground);
            j.put("job", MonitorScheduler.isScheduled(this));
            j.put("notifications", Notify.allowed(this));
            j.put("batteryIgnoring", batteryIgnoring());
            j.put("lastPoll", NativeStore.lastPoll(this));
            j.put("lastPage", NativeStore.lastPageSync(this));
            j.put("updatedAt", s.updatedAt);
            boolean accountAuthFailed = NativeStore.authFailed(this);
            boolean vehicleAuthFailed = NativeStore.vehicleAuthFailed(this);
            j.put("authFailed", accountAuthFailed);
            j.put("accountAuthFailed", accountAuthFailed);
            j.put("vehicleAuthFailed", vehicleAuthFailed);
            // 微件是否挂在桌面上：挂了的时候常驻通知会被直接取消（见 MonitorService），
            // 网页通知设置里「后台常驻通知」那一行要据此屏蔽。
            j.put("widgetBound", WidgetProviders.anyBound(this));
            NativeStore.Session session = NativeStore.snapshot(this);
            j.put("hasToken", !session.token.isEmpty());
            j.put("configured", session.vehicleReady());
            j.put("hasUid", !session.uid.isEmpty());
            j.put("vin", session.vin);
            j.put("epoch", session.epoch);
            j.put("sessionId", session.vehicleEpoch);
            j.put("autoConfigured", NativeStore.autoTaskRunnable(this));
            // 精确闹钟权限：自动任务的**主触发通道**（AlarmManager.setAlarmClock）。
            // Android 12+ 用户可随时撤销；没授权时 AlarmScheduler 会逐级降级、任务仍会跑，
            // 只是不再穿 Doze（夜间可能被推迟到白天）。设置页据此给一行授权入口。
            j.put("exactAlarm", AlarmScheduler.exactAllowed(this));
            // 只认 root 对端的实时握手，不把旧模块标记当作新监督器。
            JSONObject rootEnhance = new JSONObject(RootSupervisor.status(this));
            j.put("rootEnhance", rootEnhance);
            boolean enabled = NativeStore.backgroundEnabled(this);
            j.put("state", !enabled ? "disabled" : !session.vehicleReady() ? "unconfigured"
                : vehicleAuthFailed ? "auth_failed" : foreground ? "running"
                : serviceRunning ? "background_service"
                : MonitorScheduler.isScheduled(this) ? "scheduled" : "stopped");
        } catch (Exception e) {
            Log.w(TAG, "backgroundStatus failed", e);
        }
        return j.toString();
    }

    /** 旧无参桥不能直接冒认当前导航：到实际 DOM 探测它自己的 URL/build/已渲染标记再回报。 */
    void postHideSplash() {
        main.post(() -> {
            final WebCache.Navigation n = panelNavigation;
            if (destroyed || webView == null || n == null) return;
            webView.evaluateJavascript(
                "(function(){try{var u=new URL(location.href);var m=document.querySelector('meta[name=build]');"
                    + "if(document.getElementById('bootfallback')||!document.querySelector('#scroll .page')||!m)return '';"
                    + "return JSON.stringify({navigationId:u.searchParams.get('_shellNav')||'',url:location.href,build:m.content});"
                    + "}catch(e){return '';}})()",
                value -> {
                    try {
                        Object decoded = new org.json.JSONTokener(value == null ? "null" : value).nextValue();
                        if (!(decoded instanceof String) || ((String) decoded).isEmpty()) return;
                        JSONObject ready = new JSONObject((String) decoded);
                        main.post(() -> {
                            if (panelNavigation == n) acceptPageReady(ready);
                        });
                    } catch (Exception ignored) { }
                });
        });
    }

    /** 新桥的身份来自文档自身不可变 URL，不能 ready 时再向原生读取新的 live navigationId。 */
    void postPageReadyV2(String json) {
        try {
            final JSONObject ready = new JSONObject(json);
            main.post(() -> acceptPageReady(ready));
        } catch (Exception ignored) { }
    }

    private void acceptPageReady(JSONObject ready) {
        WebCache.Navigation n = panelNavigation;
        if (destroyed || engineBlocked || webView == null || n == null || pageReadySeen
            || !n.matchesReady(ready.optString("navigationId", ""), ready.optString("url", ""),
                ready.optString("build", ""))
            || !n.url.equals(WebCache.documentUrl(webView.getUrl()))) return;
        Log.i(TAG, "page ready nav=" + n.id + " source=" + n.source + " in "
            + (SystemClock.elapsedRealtime() - startAt) + "ms");
        main.removeCallbacks(bootWatchdog);
        pageReadySeen = true;
        BootHealth.ready(this, n.id);
        wallpaperReady = wallpaperNavigation != null;
        wakeRequestedRide();
        notifyNearbyResume();
        if (panelLine != null) panelLine.ready(n);
        String build = ready.optString("build", "");
        if (cache != null) {
            if ("snapshot".equals(n.source)) cache.markBootHealthy(n, build);
            else if ("network".equals(n.source)) cache.repairAfterNetworkReady(build);
        }
        // 20 秒以后才来的 ready 也能解围，但只撤属于自己这轮的遮罩。
        if (n.id.equals(overlayNavigationId)) hideOverlay();
        hideSplash();
        UpdateChecker.markPageReady(this);
        // 公告/引导：本进程只拉一次，页面 ready 后才允许弹出。
        Notices.markPageReady(this);
        Notices.fetchAsync(this);
        Notices.flush(this);
        main.postDelayed(() -> {
            if (!destroyed && panelNavigation == n && pageReadySeen) UpdateChecker.check(this);
        }, 3000);
    }

    /** 一键修复后台：重排 15 分钟兜底任务并拉起前台服务（已有实例时只会重开 tick）。 */
    void postRestartBackground() {
        main.post(() -> {
            try {
                MonitorScheduler.ensure(this);
                MonitorService.start(this);
                Toast.makeText(this, R.string.bg_restarted, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Log.w(TAG, "restart background failed", e);
            }
        });
    }

    /** 「root 增强模式」导出内嵌模块 zip 的展示文案（版本/目录）。 */
    String keepaliveModuleInfo() {
        return KeepaliveModule.info(this);
    }

    /** root 保活模块检测（属性 + 外部私有目录标记，按新鲜度判定）。 */
    String keepaliveStatusJson() {
        return KeepaliveModule.detect(this).toString();
    }

    String insetsJson() {
        return "{\"top\":" + insetTop + ",\"bottom\":" + insetBottom
            + ",\"left\":" + insetLeft + ",\"right\":" + insetRight + "}";
    }

    String appVersionName() {
        return versionCode > 0 ? versionName + " (" + versionCode + ")" : versionName;
    }

    /**
     * 页面「面板版本」的手动检查：**异步版**（2026-10-19）。
     * 旧的 checkPageUpdate() 在 JavaBridge 线程同步抓远端 version.json（20 秒读超时）——
     * JS 主线程会停在调用行等返回，弱网下整页点击最长冻 20 秒。现在改成：
     * beginPageUpdate() 起后台任务（只查 build，不下载），pollPageUpdate() 轮询取果。
     */
    private volatile String pageQueryResult = "";
    private final java.util.concurrent.atomic.AtomicInteger pageQueryState =
        new java.util.concurrent.atomic.AtomicInteger(0);   // 0=空闲 1=进行中 2=完成
    private volatile long pageQueryEpoch = -1;
    private volatile String pageQueryLine = "";
    private long pageQueryTicket;
    private Thread pageQueryWorker;
    private Runnable pageQueryTimeout;

    private synchronized void invalidatePageUpdate() {
        ++pageQueryTicket;
        if (pageQueryWorker != null) pageQueryWorker.interrupt();
        pageQueryWorker = null;
        if (pageQueryTimeout != null) main.removeCallbacks(pageQueryTimeout);
        pageQueryTimeout = null;
        pageQueryResult = "";
        pageQueryState.set(0);
        pageQueryEpoch = RemoteSources.lineEpoch();
        pageQueryLine = WebCache.panelLine(this);
    }

    private synchronized void finishPageUpdate(long ticket, long epoch, String line, String result) {
        if (ticket != pageQueryTicket || pageQueryState.get() != 1 || epoch != RemoteSources.lineEpoch()
            || !line.equals(WebCache.panelLine(this))) return;
        if (pageQueryTimeout != null) main.removeCallbacks(pageQueryTimeout);
        pageQueryTimeout = null;
        pageQueryWorker = null;
        pageQueryResult = result;
        pageQueryState.set(2);
    }

    synchronized void beginPageUpdate() {
        long epoch = RemoteSources.lineEpoch();
        String line = WebCache.panelLine(this);
        invalidatePageUpdate();
        pageQueryState.set(1);
        final long ticket = ++pageQueryTicket;
        pageQueryEpoch = epoch;
        pageQueryLine = line;
        pageQueryResult = "";
        if (cache == null) {
            finishPageUpdate(ticket, epoch, line, "{\"ok\":false,\"error\":\"缓存未就绪\"}");
            return;
        }
        final WebCache queryCache = cache;
        // 版本查询独立于快照下载队列，资源下载留给更新流程。
        pageQueryWorker = new Thread(() -> {
            try {
                String build = queryCache.remoteBuild();
                finishPageUpdate(ticket, epoch, line, resultJson(true, build));
            } catch (Exception error) {
                finishPageUpdate(ticket, epoch, line, "{\"ok\":false,\"error\":"
                    + JSONObject.quote(error.getMessage() == null ? "网络不可用" : error.getMessage()) + "}");
            }
        }, "panel-version-query");
        pageQueryWorker.setDaemon(true);
        pageQueryTimeout = () -> {
            synchronized (MainActivity.this) {
                if (ticket != pageQueryTicket || pageQueryState.get() != 1) return;
                if (pageQueryWorker != null) pageQueryWorker.interrupt();
                finishPageUpdate(ticket, epoch, line, "{\"ok\":false,\"error\":\"检查超时，请更换通道重试\"}");
            }
        };
        main.postDelayed(pageQueryTimeout, 15000);
        pageQueryWorker.start();
    }

    private String resultJson(boolean ok, String remote) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", ok);
            out.put("current", currentBuild());
            out.put("remote", remote == null ? "" : remote);
            out.put("pending", cache != null && cache.pendingBuild() != null ? cache.pendingBuild() : "");
            out.put("hasUpdate", remote != null && !remote.isEmpty() && !remote.equals(currentBuild()));
        } catch (Exception ignored) { }
        return out.toString();
    }

    private String currentBuild() {
        return cache != null && cache.active() != null ? cache.active().build : "";
    }

    /** 取一次异步面板检查的结果：done=true 时带 json，取走即复位。 */
    synchronized String pollPageUpdate() {
        JSONObject out = new JSONObject();
        try {
            if (pageQueryEpoch != RemoteSources.lineEpoch()
                || !pageQueryLine.equals(WebCache.panelLine(this))) {
                invalidatePageUpdate();
                return "{\"done\":true,\"json\":\"{\\\"ok\\\":false,\\\"error\\\":\\\"线路已变更，请重新检查\\\"}\"}";
            }
            int s = pageQueryState.get();
            out.put("done", s == 2);
            if (s == 2) {
                pageQueryState.set(0);
                out.put("json", pageQueryResult);
            }
        } catch (Exception ignored) { }
        return out.toString();
    }

    /**
     * 同步版面板检查：只留给旧页面兜底，新页面不再调用（会冻 JS 主线程最长 20 秒）。
     */
    @Deprecated
    String checkPageUpdate() {
        JSONObject out = new JSONObject();
        try {
            String current = cache != null && cache.active() != null ? cache.active().build : "";
            String remote = cache == null ? "" : cache.remoteBuild();
            String pending = cache == null ? "" : cache.pendingBuild();
            out.put("ok", true);
            out.put("current", current);
            out.put("remote", remote == null ? "" : remote);
            out.put("pending", pending);
            out.put("hasUpdate", !remote.isEmpty() && !remote.equals(current));
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    /** 手动「重启页面」：有 pending 就应用；否则先检查/下载远端页面，完成后再 reload。 */
    void postRestartPage() {
        main.post(() -> {
            if (destroyed || webView == null) return;
            // 连点「重启面板」（横条 + 版本行都可能触发）不能被当成两轮更新：
            // 两轮会各起一次 checkForUpdateAsync，重复下载同一份快照。
            if (restartQueued) return;
            if (cache != null && cache.hasPending()) {
                restartQueued = true;
                // 应用失败（pending 结构不可用、缓存正在重置）不能只 reload：那样页面换回旧构建，
                // 「待重启」提示却还在，用户会以为点击没生效而反复点。这里显式报错并如实收尾。
                if (cache.promotePendingNow() == null) {
                    restartQueued = false;
                    Toast.makeText(this, R.string.page_update_apply_failed, Toast.LENGTH_LONG).show();
                    loadPage();
                    return;
                }
                restartQueued = false;
                loadPage();
                return;
            }
            if (cache == null || !cache.hasActive()) {
                loadPage();
                return;
            }
            // 后台检查正在跑：不能直接 reload 了事（那样等于把这次点击吞掉，页面还是旧的、
            // 状态也还是「有更新/待重启」）。等这一轮检查/下载结束后再按 pending 决定。
            restartQueued = true;
            if (updateRunning) { awaitRunningThenApply(0); return; }
            startApplyCheck();
        });
    }

    /** updateRunning 期间最多等 30 秒，随后按 pending 是否就绪决定应用还是如实报错。 */
    private void awaitRunningThenApply(int attempt) {
        main.postDelayed(() -> {
            if (destroyed || webView == null) { restartQueued = false; return; }
            if (updateRunning && attempt < 60) { awaitRunningThenApply(attempt + 1); return; }
            restartQueued = false;
            if (cache != null && cache.hasPending()) {
                if (cache.promotePendingNow() == null) {
                    Toast.makeText(this, R.string.page_update_apply_failed, Toast.LENGTH_LONG).show();
                    loadPage();
                    return;
                }
                Toast.makeText(this, R.string.updated, Toast.LENGTH_SHORT).show();
                loadPage();
                return;
            }
            Toast.makeText(this, R.string.page_update_nothing_new, Toast.LENGTH_SHORT).show();
            loadPage();
        }, 500);
    }

    private void startApplyCheck() {
        if (cache == null) { restartQueued = false; loadPage(); return; }
        updateRunning = true;
        Toast.makeText(this, R.string.page_update_checking, Toast.LENGTH_SHORT).show();
        cache.checkForUpdateAsync(new WebCache.UpdateCallback() {
            @Override
            public void onUpdateReady(String build) {
                main.post(() -> {
                    updateRunning = false;
                    restartQueued = false;
                    if (destroyed || webView == null) return;
                    // onUpdateReady 只代表「下好了」，还要 promote 成功才算真的切到新快照。
                    // 以前这里无条件弹「已更新」再 reload，promote 失败时页面回旧版、
                    // 原生状态却已经清空，界面上就只剩一句对不上的成功提示。
                    boolean applied = cache != null && cache.promotePendingNow() != null;
                    Toast.makeText(MainActivity.this,
                        applied ? R.string.updated : R.string.page_update_apply_failed,
                        applied ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
                    loadPage();
                });
            }

            @Override
            public void onNoUpdate() {
                main.post(() -> {
                    updateRunning = false;
                    restartQueued = false;
                    if (!destroyed && webView != null) {
                        Toast.makeText(MainActivity.this, R.string.page_update_nothing_new, Toast.LENGTH_SHORT).show();
                        loadPage();
                    }
                });
            }

            @Override
            public void onError(String message) {
                main.post(() -> {
                    updateRunning = false;
                    restartQueued = false;
                    if (!destroyed && webView != null) {
                        Toast.makeText(MainActivity.this,
                            getString(R.string.page_update_failed, message),
                            Toast.LENGTH_LONG).show();
                        loadPage();
                    }
                });
            }
        });
    }

    void postInductiveTheme(String json) {
        if (json == null || json.length() > 2048) return;
        try {
            JSONObject request = new JSONObject(json);
            Object id = request.opt("navigationId");
            JSONObject colors = request.optJSONObject("colors");
            if (request.length() != 2 || !(id instanceof String) || ((String) id).isEmpty()
                || ((String) id).length() > 160 || colors == null || colors.length() != INDUCTIVE_THEME_KEYS.length) return;
            final String navigationId = (String) id;
            final int[] values = new int[INDUCTIVE_THEME_KEYS.length];
            for (int i = 0; i < INDUCTIVE_THEME_KEYS.length; i++) {
                Object color = colors.opt(INDUCTIVE_THEME_KEYS[i]);
                if (!(color instanceof String) || !((String) color).matches("#[0-9a-fA-F]{6}")) return;
                values[i] = Color.parseColor((String) color);
            }
            main.post(() -> {
                // 只接受已经 ready 的当前主文档，辅助页/旧导航不能改原生测试页配色。
                if (!inductiveDocumentCurrent(panelNavigation, navigationId)) return;
                SharedPreferences.Editor prefs = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                for (int i = 0; i < INDUCTIVE_THEME_KEYS.length; i++) {
                    prefs.putInt("last_theme_" + INDUCTIVE_THEME_KEYS[i], values[i]);
                }
                prefs.apply();
            });
        } catch (Exception malformed) {
            // 任一槽位非法就拒绝整包，不留深浅/强调色混合的半份主题。
        }
    }

    void postSetDark(boolean d) {
        postThemeColors(d, null);
    }

    // ---------------- 屏幕常亮（孪生仪表） ----------------

    /**
     * 页面要求/撤销「屏幕常亮」：只切窗口标志，不申请 WAKE_LOCK。
     *
     * 仪表要一直看，靠系统超时熄屏就断了读数；窗口标志随 Activity 生命周期自动失效，
     * 所以这里不持锁、也不写偏好——页面重新打开会自己再点一次，原生 pause/stop 兜底清。
     */
    void postKeepScreenOn(boolean on) {
        main.post(() -> {
            if (destroyed) return;
            if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    void postThemeColors(boolean d, String background) {
        main.post(() -> {
            if (destroyed) return;
            dark = d;
            themeBackground = background == null ? null : Color.parseColor(background);
            SharedPreferences.Editor prefs = getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(K_DARK, d);
            if (themeBackground == null) prefs.remove(K_BACKGROUND);
            else prefs.putInt(K_BACKGROUND, themeBackground);
            prefs.apply();
            if (root != null) root.setBackgroundColor(bgColor());
            if (webView != null) webView.setBackgroundColor(bgColor());
            applyBarAppearance(d);
        });
    }

    // ---------------- 窗口 / 系统栏 ----------------

    private void setupWindow() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 28) {
            w.setNavigationBarDividerColor(Color.TRANSPARENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.setNavigationBarContrastEnforced(false);
        }
    }

    private void applyBarAppearance(boolean isDark) {
        boolean light = !isDark;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light ? mask : 0, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (light) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
    }

    private void applyInsets(WindowInsets insets) {
        int top;
        int bottom;
        int left;
        int right;
        int ime;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top = bars.top;
            bottom = bars.bottom;
            left = bars.left;
            right = bars.right;
            ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
        } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getSystemWindowInsetBottom();
            left = insets.getSystemWindowInsetLeft();
            right = insets.getSystemWindowInsetRight();
            if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                android.view.DisplayCutout cutout = insets.getDisplayCutout();
                top = Math.max(top, cutout.getSafeInsetTop());
                bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                left = Math.max(left, cutout.getSafeInsetLeft());
                right = Math.max(right, cutout.getSafeInsetRight());
            }
            int stable = insets.getStableInsetBottom();
            ime = Math.max(0, insets.getSystemWindowInsetBottom() - stable);
            if (ime > 0) bottom = stable;
        }

        float density = getResources().getDisplayMetrics().density;
        int topDp = Math.round(top / density);
        int bottomDp = Math.round(bottom / density);
        int leftDp = Math.round(left / density);
        int rightDp = Math.round(right / density);
        boolean changed = topDp != lastInsetTop || bottomDp != lastInsetBottom
            || leftDp != lastInsetLeft || rightDp != lastInsetRight;
        insetTop = topDp;
        insetBottom = bottomDp;
        insetLeft = leftDp;
        insetRight = rightDp;
        lastInsetTop = topDp;
        lastInsetBottom = bottomDp;
        lastInsetLeft = leftDp;
        lastInsetRight = rightDp;
        if (changed) {
            Log.i(TAG, "insets dp=" + topDp + "," + bottomDp + " imePx=" + ime);
        }

        setWebViewBottomMargin(ime);

        if (changed && webView != null) {
            webView.post(() -> webView.evaluateJavascript(
                "window.dispatchEvent(new Event('resize'))", null));
        }
    }

    private void setWebViewBottomMargin(int px) {
        if (webView == null) return;
        ViewGroup.LayoutParams lp = webView.getLayoutParams();
        if (!(lp instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) lp;
        if (f.bottomMargin != px) {
            f.bottomMargin = px;
            webView.setLayoutParams(f);
        }
    }

    private boolean isSystemDark() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    // ---------------- WebView ----------------

    /** 只调公开 HTTP cache API；不清 WebStorage、Cookie 或账号，不重载页面。 */
    void clearWebHttpCache(java.util.function.Consumer<Boolean> callback) {
        final long deadline = SystemClock.elapsedRealtime() + 10_000L;
        runOnUiThread(() -> {
            boolean ok = false;
            if (!destroyed && webView != null && SystemClock.elapsedRealtime() <= deadline) {
                try { webView.clearCache(true); ok = true; }
                catch (RuntimeException failure) { Log.w(TAG, "WebView cache clear failed", failure); }
            }
            callback.accept(ok);
        });
    }

    void managePageSnapshots(boolean clear, java.util.function.Consumer<String> callback) {
        WebCache current = cache;
        if (destroyed || current == null) { callback.accept("cache_unavailable"); return; }
        current.manageSnapshots(clear, callback);
    }

    private boolean createWebView() {
        try {
            // 等启动时的缓存修剪跑完（最多 400ms）：它必须在 WebView 创建前完成，
            // 否则可能删到 Chromium 正在打开的 HTTP Cache。
            long t0 = SystemClock.elapsedRealtime();
            // 一周才扫一次（见 WebViewCache.trimAsync）；绝大多数启动这里立即返回。
            WebViewCache.awaitTrim(400);
            long t1 = SystemClock.elapsedRealtime();
            webView = new WebView(this);
            Log.i(TAG, "webview ready: trimWait=" + (t1 - t0) + "ms create="
                + (SystemClock.elapsedRealtime() - t1) + "ms total=" + (SystemClock.elapsedRealtime() - startAt) + "ms");
        } catch (RuntimeException | LinkageError t) {
            Log.e(TAG, "webview unavailable", t);
            showFatal(getString(R.string.webview_unavailable), false);
            return false;
        }

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setGeolocationEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSaveFormData(false);
        s.setSavePassword(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " ZeehoWebNext/" + versionName);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);
        if (debugBuild) WebView.setWebContentsDebuggingEnabled(true);

        webView.setBackgroundColor(bgColor());
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.setWebViewClient(new Client());
        webView.setWebChromeClient(new Chrome());
        webView.addJavascriptInterface(cameraScanBridge, "ZeehoCamera");
        webView.addJavascriptInterface(audioRecordingBridge, "ZeehoAudio");
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
            Log.i(TAG, "download ignored in shell: " + url));
        root.addView(webView);
        return true;
    }

    private void loadPage() {
        boolean network = cache == null || !cache.hasActive();
        loadPanelDocument(baseUrl, network);
    }

    /** 所有主面板加载/重启/热更新/网页 fallback 共用这里，不能直接 reload 绕过身份和看门狗。 */
    private void loadPanelDocument(String requestedUrl, boolean network) {
        if (destroyed || engineBlocked || webView == null) return;
        refreshReleaseLine();
        if (panelLine != null) panelLine.leaving();
        // 等身份锁的旧页面任务也要撤销；不能依赖新 JS 已经启动并发送下一张票据。
        if (bridge != null) bridge.invalidatePageSync();
        webView.stopLoading();
        String id = navigationSeed + "-" + (++navigationSequence);
        Uri requested = Uri.parse(requestedUrl);
        // 正式面板永远用旧 origin；线路只影响发布资源下载，localStorage 无需跨源迁移。
        if (PanelSites.isAllowedPage(requested)) {
            String suffix = requestedUrl.indexOf('?') >= 0 ? requestedUrl.substring(requestedUrl.indexOf('?'))
                : requestedUrl.indexOf('#') >= 0 ? requestedUrl.substring(requestedUrl.indexOf('#')) : "";
            requested = Uri.parse(PROD_BASE_FOR_CACHE + suffix);
        }
        Uri.Builder target = requested.buildUpon().clearQuery();
        for (String key : requested.getQueryParameterNames()) {
            if ("_shellNav".equals(key) || "b".equals(key) || "fallback".equals(key)) continue;
            for (String value : requested.getQueryParameters(key)) target.appendQueryParameter(key, value);
        }
        if (network) target.appendQueryParameter("fallback", "1");
        else if (cache != null && cache.active() != null) target.appendQueryParameter("b", cache.active().build);
        target.appendQueryParameter("_shellNav", id);
        String url = target.build().toString();
        if (castBridge != null) castBridge.setDocumentTrusted(false);
        revokeCameraScanDocument();
        settleMediaRequest(false); settleAudioRequest(false);
        trustWallpaperDocument(null);
        panelNavigation = cache == null ? new WebCache.Navigation(id, url, null) : cache.prepareNavigation(id, url);
        documentStartedId = "";
        visibleDocumentUrl = "";
        pageLoaded = false;
        pageReadySeen = false;
        DialogCoordinator.pageStarted(this);
        // 重试时可以收走旧遮罩；随后新错误有自己的 id，迟到的旧 ready 无法操作它。
        hideOverlay();
        Log.i(TAG, "load page nav=" + id + " source=" + panelNavigation.source + " active="
            + (panelNavigation.snapshot == null ? "none" : panelNavigation.snapshot.build));
        AppLog.event(this, "lifecycle", "面板导航开始", "start", "info", "source=" + panelNavigation.source);
        armBootWatchdog();
        BootHealth.started(this, id);
        long t = SystemClock.elapsedRealtime();
        webView.loadUrl(url);
        main.postDelayed(this::hideSplash, 650);
        Log.i(TAG, "loadUrl returned in " + (SystemClock.elapsedRealtime() - t) + "ms, since start="
            + (SystemClock.elapsedRealtime() - startAt) + "ms");
    }

    /** 同源辅助页不运行主面板 ready 协议；进入它时旧面板的 watchdog 也必须失效。 */
    private void leavePanelDocument() {
        if (panelLine != null) panelLine.leaving();
        if (bridge != null) bridge.invalidatePageSync();
        if (castBridge != null) castBridge.setDocumentTrusted(false);
        revokeCameraScanDocument();
        settleMediaRequest(false); settleAudioRequest(false);
        trustWallpaperDocument(null);
        panelNavigation = null;
        documentStartedId = "";
        main.removeCallbacks(bootWatchdog);
        if (cache != null) cache.clearNavigation();
        pageReadySeen = false;
        pageLoaded = false;
        DialogCoordinator.pageStarted(this);
    }

    private boolean isCurrentPanelDocument(String url) {
        WebCache.Navigation n = panelNavigation;
        return n != null && n.url.equals(WebCache.documentUrl(url));
    }

    private void showDocumentError(String url, String message) {
        if (destroyed || webView == null
            || !WebCache.documentUrl(url).equals(WebCache.documentUrl(webView.getUrl()))) return;
        if (cache != null && cache.isPanelDocument(url) && !isCurrentPanelDocument(url)) return;
        showOverlayError(message);
    }

    private void startInitialization() {
        if (destroyed || engineBlocked || initRunning || cache == null) return;
        initRunning = true;
        showOverlayForInit();
        cache.initializeAsync(
            (percent, done, total) -> main.post(() -> {
                if (!destroyed) updateOverlayProgress(percent, done, total);
            }),
            new WebCache.Callback() {
                @Override
                public void onSuccess() {
                    main.post(() -> {
                        if (destroyed) return;
                        initRunning = false;
                        lastCheckAt = SystemClock.elapsedRealtime();
                        lastWallCheckAt = System.currentTimeMillis();
                        getSharedPreferences(PREFS, MODE_PRIVATE)
                            .edit().putLong(K_CHECK, lastWallCheckAt).apply();
                        updateOverlayOpening();
                        loadPage();
                    });
                }

                @Override
                public void onError(String message) {
                    main.post(() -> {
                        if (destroyed) return;
                        initRunning = false;
                        // 原生初始化失败不能绕过资源检查加载在线页；保留独立恢复出口供手动重试。
                        returnToRecovery(message != null && message.contains("unsafe_path") ? "unsafe" : "resources");
                    });
                }
            });
    }

    private void scheduleUpdateCheck(long delay) {
        if (engineBlocked || !startupPrepared || cache == null || !cache.hasActive() || updateRunning) return;
        // 节流要看**墙上时钟**：lastWallCheckAt 来自 prefs（跨重启可比），
        // lastCheckAt 只反映本进程内上次检查（重启后为 0，不该用来挡）。
        long since = Math.min(
            SystemClock.elapsedRealtime() - lastCheckAt,
            System.currentTimeMillis() - lastWallCheckAt);
        if (since < UPDATE_CHECK_GAP_MS) return;
        main.postDelayed(() -> {
            if (destroyed || !resumed || updateRunning || cache == null || !cache.hasActive()) return;
            updateRunning = true;
            lastCheckAt = SystemClock.elapsedRealtime();
            lastWallCheckAt = System.currentTimeMillis();
            getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit().putLong(K_CHECK, lastWallCheckAt).apply();
            cache.checkForUpdateAsync(new WebCache.UpdateCallback() {
                @Override
                public void onUpdateReady(String build) {
                    main.post(() -> {
                        updateRunning = false;
                        if (!destroyed) Log.i(TAG, "update pending: " + build);
                    });
                }

                @Override
                public void onNoUpdate() {
                    main.post(() -> updateRunning = false);
                }

                @Override
                public void onError(String message) {
                    main.post(() -> {
                        updateRunning = false;
                        if (!destroyed) Log.w(TAG, "update check failed: " + message);
                    });
                }
            });
        }, delay);
    }

    private void checkPageIdleAndApply() {
        if (UpdateChecker.downloadInProgress() || webView == null || cache == null || !cache.hasPending()) return;
        if (webView.getUrl() == null) return;
        idleApplyInFlight = true;
        webView.evaluateJavascript(IDLE_JS, value -> main.post(() -> {
            idleApplyInFlight = false;
            if (destroyed || !"\"idle\"".equals(value)) return;
            if (UpdateChecker.downloadInProgress() || !resumed || cache == null || !cache.hasPending()) return;
            if (SystemClock.elapsedRealtime() - lastInteractionAt < IDLE_MS) return;
            WebCache.Snapshot s = cache.promotePendingNow();
            if (s == null) return;
            Toast.makeText(this, R.string.updated, Toast.LENGTH_SHORT).show();
            lastInteractionAt = SystemClock.elapsedRealtime();
            loadPage();
        }));
    }

    // ---------------- 启动图 ----------------

    /**
     * 极轻的原生启动图：只画图标 + 名称，不做动画、不读网络/缓存。
     * 目的是把"WebView 还没 commit"的那 300~600ms 从纯色块变成品牌画面；
     * 页面 commit / 首启遮罩 / 错误页出现时立刻淡出。
     */
    private void showSplash() {
        if (splash != null || destroyed || root == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(bgColor());

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        int size = dp(76);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(size, size);
        ip.bottomMargin = dp(14);
        box.addView(icon, ip);

        TextView name = new TextView(this);
        name.setText(R.string.app_name);
        name.setTextSize(16);
        name.setTextColor(dark ? 0xFFE6E0E9 : 0xFF1D1B20);
        name.setGravity(Gravity.CENTER);
        box.addView(name);

        root.addView(box, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        splash = box;
    }

    private void hideSplash() {
        final View s = splash;
        if (s == null) return;
        splash = null;
        s.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (s.getParent() != null) root.removeView(s);
        }).start();
    }

    // ---------------- 原生遮罩 ----------------

    private void showOverlayForInit() {
        hideSplash();
        ensureOverlay();
        overlayError = false;
        overlayNavigationId = "";
        overlay.setAlpha(1f);
        overlayStatus.setText(R.string.init_preparing);
        overlayDetail.setText(R.string.init_hint);
        overlayProgress.setVisibility(View.VISIBLE);
        overlayProgress.setProgress(0);
        overlayRetry.setVisibility(View.GONE);
        overlayRetry.setText(R.string.init_retry);
    }

    private void updateOverlayProgress(int percent, long done, long total) {
        if (overlay == null || overlayError) return;
        overlayStatus.setText(R.string.init_downloading);
        int p = Math.max(0, Math.min(100, percent));
        overlayProgress.setProgress(p * 10);
        if (total > 0) {
            overlayDetail.setText(getString(R.string.init_bytes, mb(done), mb(total)));
        } else {
            overlayDetail.setText(getString(R.string.init_hint));
        }
    }

    private void updateOverlayOpening() {
        if (overlay == null || overlayError) return;
        overlayStatus.setText(R.string.init_opening);
        overlayDetail.setText("");
        overlayProgress.setProgress(1000);
    }

    private boolean recoveryLeaving;
    private void returnToRecovery(String reason) { returnToRecovery(reason, true); }

    private void returnToRecovery(String reason, boolean failure) {
        if (destroyed || recoveryLeaving) return;
        recoveryLeaving = true;
        if (failure) BootHealth.failed(this, reason);
        // 手动离开不等于主文档 ready，不能替未验收页面写健康记录。
        if (webView != null) webView.stopLoading();
        leavePanelDocument();
        RecoveryActivity.open(this, reason);
        finish();
    }

    private void showOverlayError(String message) {
        returnToRecovery(message != null && message.contains("unsafe_path") ? "unsafe" : "load_failed");
    }

    private void showLegacyOverlayError(String message) {
        hideSplash();
        ensureOverlay();
        overlayError = true;
        overlayNavigationId = panelNavigation == null ? "" : panelNavigation.id;
        overlay.setAlpha(1f);
        overlayStatus.setText(message);
        overlayDetail.setText(cache != null && cache.hasActive()
            ? R.string.network_hint_cached : R.string.network_hint);
        overlayProgress.setVisibility(View.GONE);
        overlayRetry.setVisibility(View.VISIBLE);
        overlayRetry.setText(captureActive() ? R.string.capture_stop_retry
            : (cache != null && cache.hasActive() ? R.string.reload : R.string.init_retry));
        showOverlayReset();
    }

    /** 每轮主文档都重新排表；commit 不代表脚本成功，只有对应文档 ready 可以撤表。 */
    private void armBootWatchdog() {
        main.removeCallbacks(bootWatchdog);
        if (engineBlocked) { watchdogNavigationId = ""; return; }
        watchdogNavigationId = panelNavigation == null ? "" : panelNavigation.id;
        if (!watchdogNavigationId.isEmpty()) main.postDelayed(bootWatchdog, BOOT_READY_TIMEOUT_MS);
    }

    private final Runnable bootWatchdog = () -> {
        WebCache.Navigation n = panelNavigation;
        if (destroyed || engineBlocked || pageReadySeen || n == null || !n.id.equals(watchdogNavigationId)) return;
        Log.w(TAG, "page not ready nav=" + n.id + " after " + BOOT_READY_TIMEOUT_MS + "ms, showing recovery overlay");
        if (panelLine != null && panelLine.failed(n)) return;
        returnToRecovery("ready_timeout");
    };

    /** 覆盖层里的第二个出口：丢掉本地快照重新下载（不动账号数据）。 */
    private void showOverlayReset() {
        if (overlayReset == null) return;
        overlayReset.setVisibility(cache != null && cache.hasActive() ? View.VISIBLE : View.GONE);
    }

    /** 清掉本地快照并重新初始化。账号在 panel_store.json，不受影响。 */
    private void resetCacheAndReinit() {
        if (cache == null) { recreate(); return; }
        Log.w(TAG, "user requested: discard cached panel and re-download");
        hideOverlay();
        leavePanelDocument();
        webView.stopLoading();
        cache.discardActive();
        startInitialization();
    }

    /** 兼容性错误不是网络故障；只原地劝离，不重试、不打开设置、也不清缓存重新下载。 */
    private void showEngineBlocked(WebViewCompatibility.Result engine) {
        hideSplash();
        ensureOverlay();
        overlayError = true;
        overlayNavigationId = "";
        main.removeCallbacks(bootWatchdog);
        watchdogNavigationId = "";
        overlay.setAlpha(1f);
        int message = engine.state == WebViewCompatibility.State.TOO_OLD ? R.string.webview_too_old
            : engine.state == WebViewCompatibility.State.UNAVAILABLE ? R.string.webview_provider_missing
            : R.string.webview_provider_unknown;
        overlayStatus.setText(message);
        // 2026-11-06 用户要求：劝离之后要告诉用户「他当前是什么环境」和「最低要求是什么」，
        // 反馈截图本身就是诊断信息。这里只在本 App 自己的界面里显示，不涉及隐私数据。
        overlayDetail.setText(getString(R.string.webview_engine_blocked,
            engine.describe(), WebViewCompatibility.MIN_MAJOR));
        overlayProgress.setVisibility(View.GONE);
        overlayRetry.setVisibility(View.GONE);
        overlayReset.setVisibility(View.GONE);
    }

    private void showFatal(String message, boolean retry) {
        returnToRecovery("webview");
    }

    private void showLegacyFatal(String message, boolean retry) {
        hideSplash();
        ensureOverlay();
        overlayError = true;
        overlay.setAlpha(1f);
        overlayStatus.setText(message);
        overlayDetail.setText("");
        overlayProgress.setVisibility(View.GONE);
        overlayRetry.setVisibility(retry ? View.VISIBLE : View.GONE);
    }

    private void hideOverlay() {
        final View o = overlay;
        overlayError = false;
        overlayNavigationId = "";
        if (o == null) return;
        overlay = null;
        o.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            if (o.getParent() != null) root.removeView(o);
        }).start();
    }

    private void ensureOverlay() {
        if (overlay != null) return;
        buildOverlay();
    }

    private void buildOverlay() {
        FrameLayout o = new FrameLayout(this);
        o.setBackgroundColor(bgColor());
        o.setClickable(true);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(28);
        box.setPadding(pad, pad, pad, pad);
        box.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(72), dp(72));
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(icon, ilp);

        overlayTitle = text(getString(R.string.app_name), 26, textColor(), true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER_HORIZONTAL;
        tlp.topMargin = dp(18);
        box.addView(overlayTitle, tlp);

        overlayStatus = text(getString(R.string.init_preparing), 14, textColor(), false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.CENTER_HORIZONTAL;
        slp.topMargin = dp(10);
        box.addView(overlayStatus, slp);

        overlayProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        overlayProgress.setMax(1000);
        overlayProgress.setProgress(0);
        overlayProgress.setProgressTintList(ColorStateList.valueOf(accentColor()));
        overlayProgress.setProgressBackgroundTintList(ColorStateList.valueOf(
            dark ? 0x22FFFFFF : 0x22000000));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(240), dp(4));
        plp.gravity = Gravity.CENTER_HORIZONTAL;
        plp.topMargin = dp(20);
        box.addView(overlayProgress, plp);

        overlayDetail = text(getString(R.string.init_hint), 12, mutedColor(), false);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.gravity = Gravity.CENTER_HORIZONTAL;
        dlp.topMargin = dp(10);
        box.addView(overlayDetail, dlp);

        overlayRetry = new Button(this);
        overlayRetry.setText(R.string.init_retry);
        overlayRetry.setAllCaps(false);
        overlayRetry.setBackgroundTintList(ColorStateList.valueOf(accentColor()));
        overlayRetry.setTextColor(bgColor());
        overlayRetry.setVisibility(View.GONE);
        overlayRetry.setOnClickListener(v -> {
            if (retryPanelLineRollback()) return;
            if (!startupPrepared) {
                startCachedPage();
                return;
            }
            // 页面打不开又刚好有抓取/VPN 挂着：先停 VPN 再重载，别让用户被困在代理里。
            if (captureActive()) {
                if (AutoCaptureService.isRunning()) AutoCaptureService.stop(this);
                NativeStore.setCaptureState(this, "idle", null);
                hideOverlay();
                main.postDelayed(this::loadPage, 800);
                return;
            }
            if (cache != null && cache.hasActive()) {
                hideOverlay();
                loadPage();
            } else if (webView == null) {
                recreate();
            } else {
                startInitialization();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.CENTER_HORIZONTAL;
        blp.topMargin = dp(18);
        box.addView(overlayRetry, blp);

        // 第二个出口：丢掉本地快照重新下载。只清 webcache（页面资源），不碰账号。
        overlayReset = new Button(this);
        overlayReset.setText(R.string.cache_reset);
        overlayReset.setAllCaps(false);
        overlayReset.setBackgroundTintList(ColorStateList.valueOf(mutedColor()));
        overlayReset.setTextColor(bgColor());
        overlayReset.setVisibility(View.GONE);
        overlayReset.setOnClickListener(v -> resetCacheAndReinit());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.CENTER_HORIZONTAL;
        rlp.topMargin = dp(10);
        box.addView(overlayReset, rlp);

        o.addView(box);
        root.addView(o, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = o;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    // ---------------- 颜色 / 尺寸 ----------------

    private int bgColor() {
        return themeBackground != null ? themeBackground : getColor(dark ? R.color.page_dark : R.color.page_light);
    }

    private int textColor() {
        return getColor(dark ? R.color.text_dark : R.color.text_light);
    }

    private int mutedColor() {
        return getColor(dark ? R.color.muted_dark : R.color.muted_light);
    }

    private int accentColor() {
        return getColor(dark ? R.color.accent_dark : R.color.accent_light);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024.0));
    }

    private String readVersionName() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                .getPackageInfo(getPackageName(), 0);
            versionCode = pi.versionCode;
            String v = pi.versionName;
            return v == null ? "1.0" : v;
        } catch (Exception e) {
            return "1.0";
        }
    }

    private void readDebugBaseUrl() {
        if (!debugBuild) return;
        Intent intent = getIntent();
        String extra = intent == null ? null : intent.getStringExtra("base_url");
        if (extra == null) return;
        if (!extra.startsWith("http://") && !extra.startsWith("https://")) return;
        if (!extra.endsWith("/")) extra += "/";
        baseUrl = extra;
        Log.i(TAG, "debug base url: " + baseUrl);
    }

    // ---------------- WebView 回调 ----------------

    private final class Client extends WebViewClient {

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            MarketRoute route = marketRoute;
            if (wallpaperReady && !destroyed && route != null) {
                WebResourceResponse response = route.intercept(request);
                if (response != null) return response;
            }
            WebCache c = cache;
            return c == null ? null : c.intercept(request);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (request != null && !request.isForMainFrame()) return false;
            Uri u = request == null ? null : request.getUrl();
            return handleDocumentNavigation(view, u == null ? null : u.toString());
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleDocumentNavigation(view, url);
        }

        private boolean handleDocumentNavigation(WebView view, String url) {
            if (cache != null && cache.isPanelDocument(url)) {
                // hash 变化不建新文档；其余页面发起的重载（含未带 token 的 fallback）都装新身份。
                if (url != null && url.contains("#")
                    && WebCache.documentUrl(url).equals(WebCache.documentUrl(view.getUrl()))) return false;
                loadPanelDocument(url, "1".equals(Uri.parse(url).getQueryParameter("fallback")));
                return true;
            }
            if (UrlPolicy.isAllowedPage(url, baseUrl)) {
                leavePanelDocument();
                visibleDocumentUrl = WebCache.documentUrl(url);
            }
            return UrlPolicy.handleNavigation(MainActivity.this, view, url, baseUrl);
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (destroyed || view != webView) return;
            String callbackId = url == null ? null : Uri.parse(url).getQueryParameter("_shellNav");
            if (callbackId != null && panelNavigation != null && !panelNavigation.id.equals(callbackId)) return;
            if (wallpaperNavigation != null) trustWallpaperDocument(null);
            revokeCameraScanDocument();
            revokeAe4ControllerWrite("stale_navigation");
            settleMediaRequest(false); settleAudioRequest(false);
            if (cache != null && cache.isPanelDocument(url)) {
                // 某些 WebView 的 reload/重定向不走 override；没有本轮新 token 时仍统一重开。
                if (!isCurrentPanelDocument(url) || panelNavigation.id.equals(documentStartedId)) {
                    loadPanelDocument(url, "1".equals(Uri.parse(url).getQueryParameter("fallback")));
                    return;
                }
                if (castBridge != null) castBridge.setDocumentTrusted(false);
                documentStartedId = panelNavigation.id;
                visibleDocumentUrl = WebCache.documentUrl(url);
                pageLoaded = false;
                return;
            }
            if (UrlPolicy.isAllowedPage(url, baseUrl)) {
                leavePanelDocument();
                visibleDocumentUrl = WebCache.documentUrl(url);
                hideOverlay();
                hideSplash();
            } else if (url != null && !url.startsWith("about:") && !url.startsWith("data:")) {
                view.stopLoading();
                loadPage();
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (destroyed || view != webView
                || !WebCache.documentUrl(url).equals(WebCache.documentUrl(view.getUrl()))
                || (cache != null && cache.isPanelDocument(url) && !isCurrentPanelDocument(url))) return;
            Log.i(TAG, "page finished in " + (SystemClock.elapsedRealtime() - startAt) + "ms");
            hideSplash();
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            if (destroyed || view != webView
                || !WebCache.documentUrl(url).equals(WebCache.documentUrl(view.getUrl()))
                || (cache != null && cache.isPanelDocument(url) && !isCurrentPanelDocument(url))) return;
            boolean documentCurrent = isCurrentPanelDocument(url) && panelNavigation.snapshot != null
                && panelNavigation.snapshot.structurallyValid && "snapshot".equals(panelNavigation.source);
            if (castBridge != null) castBridge.setDocumentTrusted(documentCurrent);
            trustCameraScanDocument(documentCurrent ? panelNavigation : null);
            trustWallpaperDocument(documentCurrent ? panelNavigation : null);
            if (wallpaperReady) notifyNearbyResume();
            final WebCache.Navigation committed = panelNavigation;
            pageLoaded = true;
            rendererDied = false;
            lastInteractionAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "page commit in " + (lastInteractionAt - startAt) + "ms");
            // ⚠️ 这里**不撤启动看门狗、也不算快照健康**。commit 只说明 HTML 解析到了；
            // 坏快照的典型表现正是"HTML 正常 commit、app.js 随后抛错、页面停在自己的失败态"——
            // 在 commit 就撤看门狗，那种情况又变成没有任何出口。健康与撤表都只认
            // 页面主动报的 pageReady（postHideSplash）。
            hideSplash();
            // 首屏性能时间线：DOMContentLoaded / load / FCP / 首数据 mark。留着，改启动链路时对比用。
            view.evaluateJavascript("(function(){try{var n=(performance.getEntriesByType('navigation')||[])[0]||{};"
                + "var p=(performance.getEntriesByType('paint')||[]).map(function(x){return x.name+'='+Math.round(x.startTime)});"
                + "var f=performance.getEntriesByName('zeeho-first-data')[0];"
                + "return JSON.stringify({dcl:Math.round(n.domContentLoadedEventEnd||0),load:Math.round(n.loadEventEnd||0),"
                + "paint:p,firstData:f?Math.round(f.startTime):null,now:Math.round(performance.now())});}catch(e){return ''}})()",
                v -> Log.i(TAG, "page timing " + v));
            // 首数据通常晚于 FCP：2.5 秒后再取一次 mark，才知道"数据真正上屏"的时刻。
            main.postDelayed(() -> {
                if (destroyed || webView == null || panelNavigation != committed) return;
                webView.evaluateJavascript(
                    "(function(){try{var f=performance.getEntriesByName('zeeho-first-data')[0];"
                        + "var c=performance.getEntriesByName('zeeho-cached-data')[0];"
                        + "return JSON.stringify({cached:c?Math.round(c.startTime):null,"
                        + "firstData:f?Math.round(f.startTime):null,now:Math.round(performance.now())});"
                        + "}catch(e){return ''}})()",
                    v -> Log.i(TAG, "page timing late " + v));
            }, 2500);
            if (committed == null) hideOverlay();
            scheduleUpdateCheck(3000);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (marketRoute != null && request != null && error != null)
                marketRoute.webFailure(request.getUrl().toString(), "transport", error.getErrorCode());
            if (request != null && request.isForMainFrame()
                && error != null && error.getErrorCode() != ERROR_UNKNOWN) {
                Log.w(TAG, "main frame error: " + error.getDescription());
                AppLog.event(MainActivity.this, "lifecycle", "面板页面加载失败", "failed", "err", "errorCode=" + error.getErrorCode());
                showDocumentError(request.getUrl().toString(), getString(R.string.load_failed));
            }
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                        WebResourceResponse response) {
            if (marketRoute != null && request != null && response != null)
                marketRoute.webFailure(request.getUrl().toString(), "http", response.getStatusCode());
            if (request != null && request.isForMainFrame()
                && response != null && response.getStatusCode() >= 400) {
                Log.w(TAG, "main frame http " + response.getStatusCode());
                AppLog.event(MainActivity.this, "lifecycle", "面板页面 HTTP 错误", "failed", "err", "HTTP " + response.getStatusCode());
                showDocumentError(request.getUrl().toString(), getString(R.string.load_failed)
                    + " (HTTP " + response.getStatusCode() + ")");
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            // 绝不放过证书错误；主文档失败才弹原生提示，子资源失败让页面自己兜底
            handler.cancel();
            AppLog.event(MainActivity.this, "lifecycle", "网页证书校验失败", "blocked", "err", "已拒绝不可信证书，未绕过 TLS 校验");
            String url = error == null ? null : error.getUrl();
            if (marketRoute != null && error != null) marketRoute.webFailure(url, "tls", error.getPrimaryError());
            if (url != null && UrlPolicy.isAllowedPage(url, baseUrl)) {
                showDocumentError(url, getString(R.string.load_failed));
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view != webView) return true;
            leavePanelDocument();
            Log.e(TAG, "render process gone, crashed=" + (detail != null && detail.didCrash()));
            AppLog.event(MainActivity.this, "lifecycle", "网页渲染进程退出", "failed", "err", "crashed=" + (detail != null && detail.didCrash()));
            // 旧的渲染进程已经不在了，任何挂起的网页回调都不可能再回来
            settleMediaRequest(false); settleAudioRequest(false);
            if (pendingFileUpload != null) {
                pendingFileUpload.onReceiveValue(null);
                pendingFileUpload = null;
            }
            if (root != null) root.removeView(view);
            view.destroy();
            webView = null;
            pageLoaded = false;
            rendererDied = true;
            returnToRecovery("renderer");
            return true;
        }
    }

    private final class Chrome extends WebChromeClient {

        /**
         * 网页 <input type=file> 的落地：抓取账号 id 要从相册选二维码图。
         * 不实现这个回调时点击无反应（WebView 默认丢弃）；返回 false = "不支持"，
         * 网页的 change 事件永远不会来。
         */
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (pendingFileUpload != null) {
                // 上一次还没回来又点了一次：先把旧的回调干净地还掉（回调一次是契约，不能扣着）
                pendingFileUpload.onReceiveValue(null);
            }
            pendingFileUpload = callback;
            try {
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                String[] accepts = params == null ? null : params.getAcceptTypes();
                java.util.LinkedHashSet<String> types = new java.util.LinkedHashSet<>();
                if (accepts != null) for (String accept : accepts) for (String type : accept.split(",")) {
                    type = type.trim();
                    if (type.matches("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+*-]+")) types.add(type);
                }
                pick.setType(types.size() == 1 ? types.iterator().next() : "*/*");
                if (types.size() > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
                Intent chooser = Intent.createChooser(pick, null);
                startActivityForResult(chooser, REQ_FILE_CHOOSER);
                return true;
            } catch (Exception e) {
                Log.w(TAG, "file chooser failed", e);
                pendingFileUpload = null;
                callback.onReceiveValue(null);
                Toast.makeText(MainActivity.this, R.string.file_chooser_failed, Toast.LENGTH_LONG).show();
                return true;
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                      Message resultMsg) {
            return false;
        }

        /**
         * 网页 getUserMedia 的落地：投屏页要用摄像头扫车机二维码。
         *
         * <p>不实现这个回调时 {@code navigator.mediaDevices.getUserMedia} 会直接 reject
         * （表现为「摄像头被拒绝了」），所以投屏页虽然有扫码按钮但永远扫不了。这里只放行
         * 视频采集请求；录音页使用独立的一次性 ticket 放行麦克风，其它资源拒绝。
         *
         * <p>只对本站放行：页面自身的 origin 与 baseUrl 同源才处理，防止被拼进来的第三方
         * iframe 或者劫持导航骗走摄像头。
         */
        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            String[] resources = request == null ? null : request.getResources();
            if (resources != null && resources.length == 1 && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resources[0])) requestAudioMedia(request);
            else requestCameraMedia(request);
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            cancelMediaRequest(request);
            cancelAudioRequest(request);
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin,
                                                       GeolocationPermissions.Callback callback) {
            // 只有页面真的调用 navigator.geolocation（点「我的位置」/「两个都看」）才会走到这里，
            // 不在启动时申请定位，避免一打开 App 就弹权限。
            if (hasLocationPermission()) {
                callback.invoke(origin, true, false);
                return;
            }
            if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) {
                callback.invoke(origin, false, false);
                return;
            }
            pendingGeoOrigin = origin;
            pendingGeoCallback = callback;
            requestPermissions(new String[] {
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_LOCATION);
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage m) {
            if (m != null && (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                || m.messageLevel() == ConsoleMessage.MessageLevel.WARNING)) {
                // 只给出错误等级/行号，控制台正文可能含 token 或账号原始返回，不写入应用日志。
                AppLog.event(MainActivity.this, "lifecycle", "网页脚本诊断", "failed",
                    m.messageLevel() == ConsoleMessage.MessageLevel.ERROR ? "err" : "warn", "line=" + m.lineNumber());
            }
            if (debugBuild && m != null) {
                Log.d(TAG, "console: " + AppLog.sanitize(m.message()) + " @"
                    + AppLog.sanitize(m.sourceId()) + ":" + m.lineNumber());
            }
            return true;
        }
    }
}
