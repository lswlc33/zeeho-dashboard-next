package io.github.lswlc33.zeehowebnext

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import java.net.URLEncoder
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError

/**
 * 壁纸市场发布的人机验证（Cloudflare Turnstile）。
 *
 * 为什么要内嵌 WebView：服务端 `POST /wallpapers` 要求一个由 Cloudflare 签发的 `challenge` token，
 * 这个 token 只能由 Turnstile 控件在真实浏览器环境里生成（网页版就是加载
 * `https://challenges.cloudflare.com/turnstile/v0/api.js` 再 render）。原生端没有等价 SDK，
 * 所以这里内嵌一个最小 WebView 只做这件事——不是把整站塞进来，也不伪造 token。
 *
 * 安全边界：禁用文件与内容访问、禁止弹窗、拦截一切导航（只允许 about:blank 文档）、
 * 不做 JS 之外的能力暴露；token 通过单一 JS 桥回调传回，长度和字符集都要校验。
 */
internal object MarketChallenge {
    /** siteKey 只接受 Cloudflare 的固定形态，避免被配到任意站点。 */
    private val SITE_KEY = Regex("0x[A-Za-z0-9_-]{8,64}")
    private val TOKEN = Regex("[A-Za-z0-9._-]{16,2048}")

    /**
     * Turnstile 的 sitekey 只允许服务端 `TURNSTILE_HOSTNAMES` 里那几个 origin
     * （lswlc33.github.io / zhb.xn--fiqz59cpva341l.top / 192.168.2.108），市场本身那个域名
     * 不在清单里。文档 origin 必须落在清单内，否则 Cloudflare 直接回 110200。
     */
    const val origin: String = "https://lswlc33.github.io"

    fun siteKey(config: JSONObject?): String? {
        if (config == null) return null
        if (config.optBoolean("localTest", false)) return ""   // 本地测试由服务端放行，不需要 token
        val key = config.optString("siteKey").trim()
        return key.takeIf { SITE_KEY.matches(it) }
    }

    fun validToken(value: String?): String? = value?.trim()?.takeIf { TOKEN.matches(it) }

    /** 只允许 about:blank：Turnstile 用 iframe 通信，主文档不需要跳转。 */
    fun allowedNavigation(url: String?): Boolean = url == null || url == "about:blank"

    /**
     * Turnstile 页面的最小 HTML。渲染模式显式（render=explicit）+ interaction-only，
     * 与网页版一致：无感时不出控件，需要交互时才显示。
     */
    fun html(siteKey: String, origin: String): String = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
          html,body{margin:0;height:100%;background:transparent;color:#fff;
            font-family:sans-serif;display:flex;align-items:center;justify-content:center}
          #box{min-height:70px}
          #msg{font-size:13px;opacity:.7}
        </style></head>
        <body><div id="box"></div><div id="msg">正在准备人机验证…</div>
        <script src="https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit" async defer></script>
        <script>
          var done = false;
          function finish(value, reason) {
            if (done) return; done = true;
            try { ZeehoMarket.challenge(value == null ? null : String(value), reason == null ? '' : String(reason)); } catch (e) {}
          }
          function boot() {
            if (!window.turnstile) { setTimeout(boot, 120); return; }
            try {
              turnstile.render('#box', {
                sitekey: '${siteKey.replace("'", "")}',
                action: 'publish',
                appearance: 'interaction-only',
                callback: function (token) { finish(token, ''); },
                'error-callback': function () { finish(null, 'error'); },
                'expired-callback': function () { finish(null, 'expired'); },
                'timeout-callback': function () { finish(null, 'timeout'); }
              });
            } catch (e) { finish(null, 'render'); }
          }
          setTimeout(function () { if (!done) finish(null, 'timeout'); }, 90000);
          boot();
        </script></body></html>
    """.trimIndent()
}

/** 平台 WebView 仅登记确定的实例阶段；不把资源请求当作本应用 HTTP 请求。 */
internal class CouiPlatformWebViewLog(private val alias: String) {
    private var started = false
    private var stopped = false
    private var readyReported = false
    private var errorReported = false

    @Synchronized fun start() {
        if (started || stopped) return
        started = true
        emit("start")
    }

    @Synchronized fun ready() {
        if (!started || stopped || readyReported) return
        readyReported = true
        emit("ready")
    }

    @Synchronized fun error() {
        if (!started || stopped || errorReported) return
        errorReported = true
        emit("error")
    }

    @Synchronized fun stop() {
        if (stopped) return
        stopped = true
        if (started) emit("stop")
    }

    private fun emit(stage: String) {
        runCatching { AppLog.networkPlatform(null, alias, stage) }
    }
}

/**
 * 渲染人机验证 WebView，验证通过后回调 token。
 *
 * @param siteKey 服务端 `/config` 下发的 siteKey（空串表示本地测试，直接回调空 token）。
 * @param onToken 拿到 token（或失败原因）时回调，只在主线程调用。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MarketChallengeView(
    siteKey: String,
    modifier: Modifier = Modifier,
    onToken: (token: String?, reason: String) -> Unit,
) {
    var ready by remember(siteKey) { mutableStateOf(false) }
    val handler = remember { Handler(Looper.getMainLooper()) }
    // WebView 是重资源（独立渲染进程 + Activity Context）。旧实现没有任何销毁路径，
    // 每打开一次发布面板就残留一个，属于确定性的泄漏。
    // 用 remember 持引用，onDispose 时统一停载/清桥/销毁。
    val webViewRef = remember { arrayOfNulls<WebView>(1) }
    val platformLogRef = remember { arrayOfNulls<CouiPlatformWebViewLog>(1) }
    DisposableEffect(siteKey) {
        // 本地测试不需要控件，立刻回调空 token。
        if (siteKey.isEmpty()) onToken("", "local")
        onDispose {
            platformLogRef[0]?.stop()
            platformLogRef[0] = null
            webViewRef[0]?.let { view ->
                runCatching { view.stopLoading() }
                runCatching { view.loadUrl("about:blank") }
                runCatching { view.removeJavascriptInterface("ZeehoMarket") }
                runCatching { (view.parent as? android.view.ViewGroup)?.removeView(view) }
                runCatching { view.destroy() }
            }
            webViewRef[0] = null
            handler.removeCallbacksAndMessages(null)
        }
    }
    Box(modifier = modifier.fillMaxWidth().height(92.dp), contentAlignment = Alignment.Center) {
        if (!ready) {
            io.github.suqi8.coui.kmp.basic.CompProgressIndicator(
                type = io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType.Small,
            )
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(92.dp),
            factory = { ctx ->
                val platformLog = CouiPlatformWebViewLog("market_challenge")
                platformLogRef[0] = platformLog
                challengeWebView(ctx, siteKey, platformLog) { token, reason -> handler.post { onToken(token, reason) } }
                    .also { webViewRef[0] = it }
            },
            update = { view ->
                val page = view.tag as? String
                if (page != siteKey) {
                    view.tag = siteKey
                    ready = true
                }
            },
        )
    }
}

private fun challengeWebView(
    context: Context,
    siteKey: String,
    platformLog: CouiPlatformWebViewLog,
    done: (String?, String) -> Unit,
): WebView {
    val bridge = object {
        // 桥可能被任意线程调用，参数必须可空；任何异常都在这里吞掉，不穿回 WebView。
        @JavascriptInterface
        fun challenge(value: String?, reason: String?) {
            val token = MarketChallenge.validToken(value)
            if (token != null) platformLog.ready() else platformLog.error()
            runCatching { done(token, reason.orEmpty().take(32)) }
        }
    }
    return WebView(context).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(false)
            builtInZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        addJavascriptInterface(bridge, "ZeehoMarket")
        webViewClient = object : WebViewClient() {
            // 这一页不需要离开文档：任何真实导航都拦下，避免变成任意网页浏览器。
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !MarketChallenge.allowedNavigation(request.url?.toString())

            // 加载失败时把原因打到日志：Turnstile 依赖外部脚本，失败原因（DNS/证书/混合内容）
            // 只有 WebView 自己知道，界面只能显示「验证未完成」。
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                android.util.Log.w("CouiMarketChallenge", "load error code=" + error.errorCode + " mainFrame=" + request.isForMainFrame)
                if (request.isForMainFrame) platformLog.error()
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                android.util.Log.w("CouiMarketChallenge", "ssl error primary=" + error.primaryError)
                platformLog.error()
                handler.cancel()
            }
        }
        tag = siteKey
        // 关键：Turnstile 会校验 sitekey 是否允许当前页面 origin。用 null 作为 base URL 时
        // origin 是 "null"，Cloudflare 直接回 110200（domain not allowed）。所以把市场站点
        // 作为 base URL，让页面 origin 是真实域名。
        if (siteKey.isNotEmpty()) {
            platformLog.start()
            loadDataWithBaseURL(MarketChallenge.origin, MarketChallenge.html(siteKey, MarketChallenge.origin), "text/html", "utf-8", null)
        }
    }
}