"""后台/通知分支与首装授权契约；用缓存依赖独立编译真实 Compose 页面，不运行 Gradle。"""
import os
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'
RES = ROOT / 'app-shell/webnext/src/main/res'
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1')) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
page = (SOURCE / 'CouiSystemPage.kt').read_text(encoding='utf-8')
protection = (SOURCE / 'CouiBackgroundProtection.kt').read_text(encoding='utf-8')

# 只检查页面正文的互斥分支，不把公共回调和 overlays 误认成跨页入口。
body = page[page.index('        if (id == "background") {\n            item("background")'):]
background, notifications = body.split('        } else if (id == "notifications") {', 1)
for entry in ['item("background")', 'item("background_protection")', 'item("runtime")', 'item("system")',
              'cs_battery_optimization', 'cs_exact_alarm', 'cbg_autostart', 'cbg_recents']:
    assert entry in background, '后台保护入口缺失: ' + entry
for entry in ['notification_permission', 'notify_history_entry', 'cs_notification_groups',
              'POST_NOTIFICATIONS', 'couiNotifyGroups.forEach']:
    assert entry in notifications and entry not in background, '通知入口没有隔离: ' + entry
for entry in ['cs_background_enabled', 'CouiBackgroundProtectionCards', 'openBatterySettings()',
              'openExactAlarmSettings()', 'openAutostart()', 'onRootRequest', 'onOverlay']:
    assert entry not in notifications, '通知页包含后台保护操作: ' + entry
assert 'if (id == "widgets")' in page and 'CouiWidgetSettingsPage(' in page, '小组件分支丢失'
assert '"notifications" -> R.string.cbs_notifications_title' in page
assert 'else -> R.string.cbs_background_title' in page
assert 'coui_background' not in page, '仍复用后台与通知混合标题'
assert 'if (state.demo)' in page and page.index('if (state.demo)') < page.index('rememberCoroutineScope()')
assert 'var snapshot by remember(id)' in page and 'var confirmRoot by remember(id)' in page
assert 'var notifyHistory by remember(id)' in page, '页面切换后不能继承弹窗状态'

# 首装不自动授权；后台轮询保持唯一且仅可见时执行，通知页只读取已有事实。
assert page.count('permission.launch(') == 1 and 'permission.launch(' in notifications
assert 'enabled = snapshot.loaded && !busy' in notifications
assert 'if (Build.VERSION.SDK_INT >= 33 && !snapshot.notificationsAllowed)' in notifications
assert 'else openNotificationSettings()' in notifications
assert 'ActivityResultContracts.RequestPermission()) { revision++ }' in page
assert 'DisposableEffect(lifecycleOwner, id)' in page
assert 'if (id == "background") BackgroundProtection.refresh(context)' in page
assert page.count('while (true)') == 1
assert 'if (id == "background" && resumed) while (true)' in page
assert page.count('LaunchedEffect(id, revision, state.currentAccountId, state.selectedVin)') == 1
notify_read = page.split('if (id == "notifications") return@withContext SystemSnapshot(', 1)[1].split('\n            )', 1)[0]
for reader in ['NativeStore.notifyOn(context, it)', 'Notify.allowed(context)', 'WidgetProviders.anyBound(context)']:
    assert reader in notify_read
assert 'RootSupervisor' not in notify_read and 'BackgroundProtection' not in notify_read
assert page.count('NativeStore.notifyOn(context, it)') == 1, '后台轮询仍重复读取通知分类'
assert 'onCheckedChange = { if (it) confirmBackground = true else background(false) }' in background
assert 'onRootRequest = { confirmRoot = true }' in background
assert page.count('RootSupervisor.request(context)') == 1
root_confirm = page.split('CouiOverlayDialog(show = confirmRoot', 1)[1].split('CouiOverlayDialog(show = showRecentsHelp', 1)[0]
assert 'positive = DialogButtonBarAction' in root_confirm and 'RootSupervisor.request(context)' in root_confirm
assert 'onOverlay = { if (it) confirmOverlay = true' in background
assert 'if (!on) Notify.cancelGroup(context, group)' in notifications
assert 'StatusFeed.reconcileBackground(context)' in notifications
assert 'snapshot.widgetBound' not in notifications and '&& !blocked' not in notifications
assert 'group == NativeStore.N_SERVICE && NativeStore.backgroundEnabled(context)' in notifications
dashboard = (SOURCE / 'CouiDashboard.kt').read_text(encoding='utf-8')
for key, route in [('ride_analyse', 'ride'), ('battery_card', 'battery_history')]:
    card = dashboard.split(f'item("{key}")', 1)[1].split('        item(', 1)[0]
    assert f'.clickable(enabled = !readOnly) {{ onOpen("{route}") }}.padding(16.dp)' in card
    assert 'COUIIcons.ChevronForward' in card and 'SmallSecondaryButton' not in card

# 历史保持原生日志来源与失败原因，未读完不显示零条；记录只在用户打开时读取。
system_page = page.split('fun CouiSystemPage(', 1)[1]
assert system_page.count('NotifyLog.read(context)') == 1
assert 'if (id != "notifications" || !notifyHistory) return@LaunchedEffect' in page
assert 'historyRows = withContext(Dispatchers.IO) { NotifyLog.read(context) }' in page
assert 'if (!historyLoaded)' in page and 'else if (historyRows.isEmpty())' in page
assert 'if (historyLoaded) stringResource(R.string.cs_notify_history_hint' in notifications
assert 'onClick = { historyLoaded = false; notifyHistory = true }' in notifications
assert 'show = id == "notifications" && notifyHistory' in page
assert 'row.optString("reason")' in page and 'couiSystemTime(row.optLong("at"), never)' in page

zh = ET.parse(RES / 'values/strings_coui_background_split.xml').getroot()
en = ET.parse(RES / 'values-en/strings_coui_background_split.xml').getroot()
for locale in [zh, en]:
    keys = [row.attrib['name'] for row in locale]
    assert len(keys) == len(set(keys)), '重复资源键'
    assert all((row.text or '').strip() for row in locale), '空白资源'
assert {row.attrib['name'] for row in zh} == {row.attrib['name'] for row in en}, '双语键不一致'
status_zh = {row.attrib['name']: row.text for row in ET.parse(RES / 'values/strings_monitor_status.xml').getroot()}
status_en = {row.attrib['name']: row.text for row in ET.parse(RES / 'values-en/strings_monitor_status.xml').getroot()}
assert status_zh.keys() == status_en.keys()
assert status_zh['monitor_status_title'] == '我的小车「%1$s」'
assert status_zh['monitor_status_values'] == '%1$s %2$s %3$s %4$s'
assert status_zh['monitor_status_soc'] == '%1$d%%'
assert status_zh['monitor_status_voltage'] == '%1$sV' and status_zh['monitor_status_range'] == '%1$skm'
for folder in ['values', 'values-en']:
    counts = {}
    for resource in (RES / folder).glob('*.xml'):
        for row in ET.parse(resource).getroot():
            if row.tag == 'string':
                name = row.attrib['name']
                counts[name] = counts.get(name, 0) + 1
    assert all(counts[row.attrib['name']] == 1 for row in zh), '新增资源与现有资源重名'
print('PASS: 页面互斥、首装确认、单一轮询、权限回读、分类撤销、历史加载与双语资源契约。')

# 编译真实页面及后台卡片；桥接层使用已有 Java 编译缓存，脚手架/仓库仅替换边界。
def version_key(text):
    return tuple(int(part) if part.isdigit() else part for part in re.split(r'(\d+)', text))

def jar(group, artifact, version=None):
    base = CACHE / group / artifact
    versions = [base / version] if version else sorted(base.iterdir(), key=lambda p: version_key(p.name), reverse=True)
    for folder in versions:
        candidates = list(folder.glob('*/' + artifact + '-' + folder.name + '.jar'))
        if candidates:
            return candidates[0]
    raise RuntimeError('缺少缓存依赖: ' + artifact)

stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
annotations = jar('org.jetbrains', 'annotations')
coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), stdlib, annotations, coroutines,
            jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
plugin = jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20')
android = Path(os.environ.get('ANDROID_HOME', 'E:/Android/Sdk')) / 'platforms/android-37.0/android.jar'
bridge = ROOT / 'app-shell/webnext/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
assert android.exists(), '缺少本机 Android 37 SDK'
assert (bridge / 'io/github/lswlc33/zeehowebnext/NativeStore.class').exists(), '需要既有 Java 桥接编译缓存，本测试不启动 Gradle'
with tempfile.TemporaryDirectory(prefix='coui-background-split-') as folder:
    temp = Path(folder)
    classpath = [android, stdlib, annotations, coroutines, bridge]
    for group in CACHE.iterdir():
        if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
            continue
        for artifact in group.iterdir():
            for version in sorted(artifact.iterdir(), key=lambda p: version_key(p.name), reverse=True):
                if group.name == 'io.github.suqi8.coui.kmp' and version.name != '2.1.0':
                    continue
                files = [file for file in [*version.glob('*/*.aar'), *version.glob('*/*.jar')]
                         if not file.name.endswith(('-sources.jar', '-javadoc.jar'))]
                if not files:
                    continue
                for file in files:
                    if file.suffix == '.jar':
                        classpath.append(file)
                    else:
                        with zipfile.ZipFile(file) as archive:
                            if 'classes.jar' in archive.namelist():
                                output = temp / (group.name + '-' + artifact.name + '-' + file.stem + '.jar')
                                output.write_bytes(archive.read('classes.jar'))
                                classpath.append(output)
                break
    keys = sorted(set(re.findall(r'R\.string\.(\w+)', page + protection)))
    available = {row.attrib.get('name') for resource in (RES / 'values').glob('*.xml') for row in ET.parse(resource).getroot()}
    assert set(keys) <= available, '页面引用不存在的资源: ' + str(set(keys) - available)
    stubs = temp / 'SystemPageBoundaries.kt'
    stubs.write_text('''package io.github.lswlc33.zeehowebnext
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListScope
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.flow.MutableStateFlow
class CouiRepository { val state = MutableStateFlow(CouiState()) }
@Composable fun CouiWidgetSettingsPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier) {}
@Composable fun CouiPage(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null, overlays: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit) {}
@Composable fun CouiBottomSheet(show: Boolean, title: String? = null, subtitle: String? = null,
    onDismiss: () -> Unit, onDismissFinished: (() -> Unit)? = null, content: @Composable () -> Unit) {}
@Composable fun CouiOverlayDialog(show: Boolean, modifier: Modifier = Modifier, title: String? = null,
    summary: String? = null, onDismissRequest: (() -> Unit)? = null,
    customContent: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {}
object R { object string {
''' + '\n'.join('const val ' + key + ' = ' + str(index + 1) for index, key in enumerate(keys)) +
        '\n} object drawable { const val ic_background_sync = 1 } }\n', encoding='utf-8')
    args = [str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
            '-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin),
            '-classpath', os.pathsep.join(map(str, classpath)), '-d', str(temp / 'ui'), str(stubs),
            str(SOURCE / 'CouiModels.kt'), str(SOURCE / 'CouiRangePolicy.kt'), str(SOURCE / 'CouiSystemPage.kt'), str(SOURCE / 'CouiBackgroundProtection.kt')]
    result = subprocess.run(args, capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end='')
    print(result.stderr, end='')
    assert result.returncode == 0, '独立 Compose 编译失败'
print('PASS: 真实 SystemPage/BackgroundProtectionCards 已用 Android 37、COUI 2.1.0 和 Compose 编译器独立编译。')
print('边界: 使用既有 Java 桥接缓存与页面脚手架/仓库替身；未构建 APK，未验证设备授权、厂商电池策略或实车。')
