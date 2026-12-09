package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import com.example.carwithin.CarLifeKeyAction
import com.example.carwithin.CarLifeKeyBinding
import com.example.carwithin.DisplayArea
import com.example.carwithin.ProjectionService
import com.example.carwithin.ProjectionState
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

class CouiCarLifeActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            projection = (binder as ProjectionService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) { projection = null }
    }
    private val wifiPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) projection?.scan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        val prefs = getSharedPreferences("coui_ui", MODE_PRIVATE)
        setContent {
            COUITheme(controller = rememberCouiThemeController(
                prefs.getString("theme_mode", "system").orEmpty(),
                prefs.getString("accent", DEFAULT_COUI_ACCENT).orEmpty(),
                prefs.getBoolean("monet_enabled", false),
            )) {
                val service = projection
                val state = service?.state?.collectAsState()?.value ?: ProjectionState()
                // 服务绑定后从首项开始，避免列表继续锚定加载时唯一的尾部占位项。
                val listState = remember(service != null) { LazyListState() }
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                var fullScreen by rememberSaveable { mutableStateOf(false) }
                val activity = LocalContext.current as ComponentActivity
                BackHandler(fullScreen || settingsOpen) {
                    if (fullScreen) fullScreen = false else settingsOpen = false
                }
                androidx.compose.runtime.SideEffect {
                    if (fullScreen) {
                        activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        activity.window.decorView.systemUiVisibility =
                            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    } else {
                        activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
                    }
                }
                if (fullScreen) {
                    Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard)) {
                        if (service != null && state.carLifeRunning) AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { PreviewView(it, service) },
                        )
                        IconButton(onClick = { fullScreen = false }, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)) {
                            Icon(COUIIcons.Back, stringResource(R.string.cl_exit_fullscreen),
                                Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)
                        }
                    }
                    return@COUITheme
                }
                CouiPage(
                    title = stringResource(if (settingsOpen) R.string.cl_keys_settings else R.string.cl_title),
                    listState = listState,
                    onBack = { if (settingsOpen) settingsOpen = false else finish() },
                    actions = {
                        if (!settingsOpen && state.highRateSupported) IconButton(onClick = { settingsOpen = true }) {
                            Icon(CouiMaterialSymbols.Settings, stringResource(R.string.cl_keys_settings),
                                Modifier.size(20.dp), tint = COUITheme.colorScheme.labelPrimary)
                        }
                    },
                ) {
                    if (service == null) return@CouiPage
                    if (settingsOpen) {
                        item(key = "projection-settings") { CarLifeSettings(service, state) }
                        return@CouiPage
                    }
                    item(key = "connection") {
                        PreferenceCategory(title = stringResource(R.string.cl_instrument))
                        Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            CardListGroup {
                                item { BasicComponent(title = state.model.title, summary = state.connection) }
                                if (state.connected || state.connecting) {
                                    item { BasicComponent(title = stringResource(R.string.cl_disconnect), onClick = service::disconnect) }
                                } else {
                                    item { BasicComponent(title = stringResource(R.string.cl_connect), onClick = ::scan) }
                                    state.peers.filter { state.model.matches(it.deviceName) }.forEach { device ->
                                        item { BasicComponent(title = device.deviceName.orEmpty(), onClick = { service.connect(device) }) }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "source") {
                        Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            CardListGroup {
                                item {
                                    BasicComponent(
                                        title = stringResource(if (state.carLifeRunning) R.string.cl_stop_source else R.string.cl_start_source),
                                        summary = state.source,
                                        onClick = {
                                            if (state.carLifeRunning) service.stopCarLife() else startSource(service)
                                        },
                                    )
                                }
                                item {
                                    BasicComponent(
                                        title = stringResource(if (state.outputRunning) R.string.cl_stop_output else R.string.cl_send_output),
                                        summary = state.output,
                                        enabled = state.outputRunning || (state.connected && state.carLifeRunning),
                                        onClick = { if (state.outputRunning) service.pauseOutput() else service.startOutput(false) },
                                    )
                                }
                                item {
                                    BasicComponent(
                                        title = stringResource(R.string.cl_test_pattern),
                                        enabled = state.connected && !state.outputRunning,
                                        onClick = { service.startOutput(true) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "display-area") { DisplayAreaCard(service, state) { fullScreen = true } }
                }
            }
        }
    }

    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
            else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun scan() {
        if (hasWifiPermission()) projection?.scan()
        else wifiPermission.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    private fun startSource(service: ProjectionService) {
        service.startCarLife(withInstrument = true, canReconnect = hasWifiPermission())
        val carPlus = "com.oplus.ocar"
        val direct = Intent().setComponent(ComponentName(carPlus, "$carPlus.CarlifeActivity"))
        if (runCatching { startActivity(direct) }.isSuccess) return
        val launcher = packageManager.getLaunchIntentForPackage(carPlus)
        if (launcher == null || runCatching { startActivity(launcher) }.isFailure) {
            service.record(getString(R.string.cl_open_car_plus))
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}

@Composable
private fun CarLifeSettings(service: ProjectionService, state: ProjectionState) {
    Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            item {
                CarLifeChoice(
                    stringResource(R.string.cl_fps), stringResource(R.string.cl_fps_value, state.fps),
                    !state.carLifeRunning && !state.outputRunning, stringResource(R.string.cl_keys_rate_help),
                    listOf(20, 25, 30, 60).map { rate ->
                        DropdownItem(text = stringResource(R.string.cl_fps_value, rate),
                            selected = state.fps == rate, enabled = rate != 60 || state.highRateSupported, onClick = { service.selectFps(rate) })
                    },
                )
            }
        }
    }
    PreferenceCategory(title = stringResource(R.string.cl_keys_group))
    Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            item {
                BasicComponent(title = stringResource(R.string.cl_keys_exit),
                    summary = stringResource(R.string.cl_keys_exit_fixed))
            }
            CarLifeKeyBinding.entries.forEach { binding ->
                item {
                    val selected = state.keyActions[binding] ?: binding.defaultAction
                    CarLifeChoice(
                        stringResource(binding.label), stringResource(selected.label), true, null,
                        CarLifeKeyAction.entries.map { action ->
                            DropdownItem(text = stringResource(action.label),
                                selected = selected == action, onClick = { service.selectKeyAction(binding, action) })
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CarLifeChoice(title: String, value: String, enabled: Boolean, summary: String?, items: List<DropdownItem>) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    val colors = COUITheme.colorScheme
    val thumbColor = if (enabled) colors.primary else colors.labelTertiary
    BasicComponent(
        title = title,
        summary = summary,
        enabled = enabled,
        onClick = { expanded = true },
        endActions = {
            Box {
                Row(
                    modifier = Modifier.background(thumbColor.copy(alpha = if (expanded) 0.18f else 0.10f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(value, color = thumbColor,
                        style = COUITheme.textStyles.bodyM, fontWeight = FontWeight.SemiBold)
                    Icon(COUIIcons.ExpandMore, null, Modifier.size(16.dp).rotate(if (expanded) 180f else 0f), tint = thumbColor)
                }
                CouiOverlayLifetime {
                    OverlayDropdownPopup(
                        entry = DropdownEntry(items = items),
                        show = expanded,
                        onDismiss = { expanded = false },
                        onDismissFinished = {},
                        maxHeight = null,
                        dropdownColors = DropdownDefaults.dropdownColors(
                            selectedContentColor = colors.labelPrimary,
                            selectedContainerColor = colors.primary.copy(alpha = 0.13f),
                            selectedIndicatorColor = colors.primary,
                        ),
                        renderInRootScaffold = true,
                        collapseOnSelection = true,
                    )
                }
            }
        },
    )
}

@Composable
private fun DisplayAreaCard(service: ProjectionService, state: ProjectionState, onPreviewClick: () -> Unit) {
    var area by remember(state.displayArea, state.outputRunning) { mutableStateOf(state.displayArea) }
    var showFullscreenButton by remember { mutableStateOf(false) }
    val profile = state.model.profile
    val width = profile.width()
    val height = profile.height()
    val innerWidth = width - area.left() - area.right()
    val innerHeight = height - area.top() - area.bottom()
    val previewColor = COUITheme.colorScheme.primary
    val frame = Modifier.fillMaxWidth().aspectRatio(width.toFloat() / height)
        .clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.backgroundWithCard)
    PreferenceCategory(title = stringResource(R.string.cl_display))
    Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        BoxWithConstraints(Modifier.padding(16.dp).then(frame)) {
            if (state.carLifeRunning) {
                val bounds = profile.rect(state.width, state.height, area)
                val unit = maxWidth / width
                AndroidView(
                    modifier = Modifier.absoluteOffset(unit * bounds[0], unit * bounds[1])
                        .size(unit * (bounds[2] - bounds[0]), unit * (bounds[3] - bounds[1])),
                    factory = { context -> PreviewView(context, service).apply { setOnClickListener { showFullscreenButton = true } } },
                )
                if (showFullscreenButton) {
                    TextButton(
                        text = stringResource(R.string.cl_fullscreen),
                        onClick = onPreviewClick,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    )
                }
            } else {
                Canvas(Modifier.fillMaxWidth().aspectRatio(width.toFloat() / height)) {
                    val scale = size.width / width
                    drawRect(previewColor, Offset(area.left() * scale, area.top() * scale),
                        Size(innerWidth * scale, innerHeight * scale))
                }
            }
        }
        val save = { service.setDisplayArea(area) }
        CardListGroup {
            item { BasicComponent(title = stringResource(R.string.cl_area_size, innerWidth, innerHeight)) }
            item { Margin(R.string.cl_left, area.left(), width - area.right(), state, save) { area = DisplayArea(it, area.right(), area.top(), area.bottom()) } }
            item { Margin(R.string.cl_right, area.right(), width - area.left(), state, save) { area = DisplayArea(area.left(), it, area.top(), area.bottom()) } }
            item { Margin(R.string.cl_top, area.top(), height - area.bottom(), state, save) { area = DisplayArea(area.left(), area.right(), it, area.bottom()) } }
            item { Margin(R.string.cl_bottom, area.bottom(), height - area.top(), state, save) { area = DisplayArea(area.left(), area.right(), area.top(), it) } }
            item {
                BasicComponent(title = stringResource(R.string.cl_reset), enabled = !state.outputRunning,
                    onClick = { area = DisplayArea.FULL; save() })
            }
        }
    }
}

@Composable
private fun Margin(title: Int, value: Int, remaining: Int, state: ProjectionState, onFinish: () -> Unit, onChange: (Int) -> Unit) {
    val limit = remaining - DisplayArea.MIN_SIZE
    SliderPreference(
        title = stringResource(title), value = value.toFloat(),
        onValueChange = { onChange(it.roundToInt()) }, valueRange = 0f..limit.coerceAtLeast(1).toFloat(),
        onValueChangeFinished = onFinish, valueText = stringResource(R.string.cl_margin_size, value), enabled = !state.outputRunning && limit > 0,
    )
}

private class PreviewView(context: Context, private val service: ProjectionService) :
    SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = context.getString(R.string.cl_touch)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE -> if (dragging) send(event, MotionEvent.ACTION_MOVE)
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}
