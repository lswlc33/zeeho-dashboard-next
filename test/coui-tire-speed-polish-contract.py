"""独立执行极速/设置身份策略与本地快捷键存储契约；--ui 用缓存依赖编译整个车辆设置文件。"""
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'
RES = ROOT / 'app-shell/webnext/src/main/res'
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1')) / 'bin/java.exe'

def version_key(text):
    return tuple(int(part) if part.isdigit() else part for part in re.split(r'(\d+)', text))

def jar(group, artifact, version=None):
    base = CACHE / group / artifact
    versions = [base / version] if version else sorted(base.iterdir(), key=lambda p: version_key(p.name), reverse=True)
    for folder in versions:
        files = list(folder.glob('*/' + artifact + '-' + folder.name + '.jar'))
        if files:
            return files[0]
    raise RuntimeError('Missing cached jar: ' + artifact)

stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
annotations = jar('org.jetbrains', 'annotations')
coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), stdlib, annotations, coroutines,
    jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
SETTINGS = SOURCE / 'vehicle/settings'
PAGE_SOURCE = SETTINGS / 'ui/CouiVehicleSettingsPage.kt'
SHARED_UI = ROOT / 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui'
SHARED_PRESENTATION = SHARED_UI / 'VehicleSettingsPresentation.kt'
SHARED_READ_ONLY_EDITORS = SHARED_UI / 'VehicleSettingsReadOnlyEditors.kt'
DOMAIN_SOURCES = [SETTINGS / name for name in [
    'CouiVehicleSettingModels.kt', 'CouiVehicleSettingCatalog.kt', 'CouiVehicleSettingPolicy.kt',
    'CouiVehicleSettingResolver.kt', 'CouiVehicleSettingActions.kt', 'CouiVehicleSettingsService.kt']]
PAGE = PAGE_SOURCE.read_text(encoding='utf-8')
CATALOG_ADAPTER = (SETTINGS / 'CouiVehicleSettingCatalog.kt').read_text(encoding='utf-8')
RESOLVER_ADAPTER = (SETTINGS / 'CouiVehicleSettingResolver.kt').read_text(encoding='utf-8')
CATALOG = (SHARED_UI / 'VehicleSettingsCatalog.kt').read_text(encoding='utf-8')
RESOLVER = (SHARED_UI / 'VehicleSettingsResolver.kt').read_text(encoding='utf-8')
assert 'val entries = SharedCatalog.entries.map { it.android() }' in CATALOG_ADAPTER
assert 'fun valueOf(spec:VehicleSetting,snapshot:VehicleSettingsSnapshot) = SharedResolver.valueOf(spec.shared(),snapshot.shared())' in RESOLVER_ADAPTER
assert 'fun resolvePage(context:VehicleSettingsContext,snapshot:VehicleSettingsSnapshot,text:(Int,List<Any>)->String) = SharedResolver.resolvePage(context.shared(),snapshot.shared(),settingsText(text)).android()' in RESOLVER_ADAPTER
POLICIES = [SHARED_UI / 'VehicleSettingsPolicy.kt', SETTINGS / 'CouiVehicleSettingPolicy.kt', SOURCE / 'CouiTireSpeedPolicy.kt']

def compile_kotlin(temp, sources, classpath, compose=False, friends=None):
    args = ['-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', os.pathsep.join(map(str, classpath)),
        '-d', str(temp / 'classes')]
    if compose:
        args += ['-Xplugin=' + str(jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'))]
    if friends:
        args += ['-Xfriend-paths=' + ','.join(map(str, friends if isinstance(friends, list) else [friends]))]
    args += list(map(str, sources))
    argfile = temp / 'compiler.args'
    argfile.write_text('\n'.join('"' + arg.replace('\\', '/').replace('"', '\\"') + '"' for arg in args), encoding='utf-8')
    run([str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp',
        os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)])

def run(command):
    result = subprocess.run(command, capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end='')
    print(result.stderr, end='')
    assert result.returncode == 0, 'Offline Kotlin command failed'

# 双语键和格式参数一一对应，页面每个新增文案都必须已定义。
resources = []
for locale in ['values', 'values-en']:
    file = RES / locale / 'strings_coui_tire_speed_polish.xml'
    items = ET.parse(file).getroot().findall('string')
    keys = [item.attrib['name'] for item in items]
    assert len(keys) == len(set(keys)), 'Duplicate localized key'
    resources.append({item.attrib['name']: item.text or '' for item in items})
assert resources[0].keys() == resources[1].keys(), 'Bilingual keys differ'
for key in resources[0]:
    assert re.findall(r'%[0-9]+\$[.0-9]*[sdf]', resources[0][key]) == re.findall(r'%[0-9]+\$[.0-9]*[sdf]', resources[1][key]), key
assert set(re.findall(r'R.string.(ctsp_\w+)', PAGE)) <= resources[0].keys()
SHARED_EDITORS = SHARED_READ_ONLY_EDITORS.read_text(encoding='utf-8')
assert 'RangeSliderPreference(' in SHARED_EDITORS, 'Range slider implementation must stay in the shared Android-parity body'
assert 'VehicleSettingsTireBandSlider(title, range, allowedRange, enabled, onRangeChange' in PAGE, 'Android must delegate its cloud draft to the shared tire slider body'
sheet = PAGE[PAGE.index('            val tireEdit = tireBandEdit'):PAGE.index('            CouiCommonTopBarSheets(')]
assert not re.search(r'navigationBars|WindowInsets|36\.dp', sheet), 'Shared bottom padding must not be duplicated'
assert 'tireService.save(edit, bands)' in sheet, 'Save must use captured cloud draft'
assert 'TireBandStore' not in PAGE and 'CouiTireSpeedPolicy.saveBands' not in PAGE, 'Tire thresholds must never use local storage'
assert 'allowedRange = setting.minimum.toFloat()..setting.maximum.toFloat()' in sheet, 'Slider bounds must come from cloud config'
assert 'valueRange = allowedRange' in SHARED_EDITORS
assert 'tireSettingsLoaded = tireSettings?.identity == localIdentity' in PAGE
assert 'remember(tireEdit, tireBandSheet)' in sheet, 'Reopening must discard cancelled drafts'
assert 'if (repository.state.value.tireBandIdentity() != edit.identity) return@launch' in sheet
assert ('CouiTireSpeedPolicy.currentSpeed(values?.opt(spec.key))' in RESOLVER and
    'CouiVehicleSettingResolver.valueOf(spec, settingSnapshot())' in PAGE), 'Per-mode raw typed readback must gate rows'
assert ('if (speedReadValid)' in RESOLVER and 'speedReadValid = false' in PAGE and
    re.search(r'fun settingSnapshot\(\) = VehicleSettingsSnapshot\([\s\S]*?\bspeedReadValid[,)]', PAGE)), 'Read failures cannot reuse an old speed'
controller = (SOURCE / 'CouiControllerPage.kt').read_text(encoding='utf-8')
assert ('CouiControllerEntry(supported = row.enabled' in PAGE and
    '"local-controller" -> CouiVehicleSettingPolicy.controllerSupported(rowContext.model)' in RESOLVER)
assert (re.search(r'VehicleEntryDefinition\("local-controller", VehicleGroup\.Ride, VehicleSettingsText\.cc_title,\s*'
    r'kind = VehicleEntryKind\.Navigation, slot = VehicleEntrySlot\.Append, destination = "controller"\)', CATALOG) and
    CATALOG.count('VehicleEntryDefinition("local-controller",') == 1 and 'definition.destination?.let(onOpen)' in PAGE)
assert 'confirmed.session.send(confirmed.voltage, confirmed.current)' in controller
assert 'pending.target == controllerTarget(projection)' in controller
assert 'modifier.alpha(if (supported) 1f else 0.45f)' in controller
with_session = controller[controller.index('    fun withSession('):controller.index('    fun offerSend(')]
assert 'session?.let {' in with_session and 'phase != \"error\"' not in with_session, 'Retries must preserve native K1/K2 evidence'
assert 'if (retired) stop()' in controller and 'else -> retryConnection()' in controller, 'Retired identity must allow explicit recovery'
assert controller.count('SliderPreference(') == 2 and 'OverlayDropdownPreference' not in controller
assert 'onNitro = { offerSend(2, 7, nitro = true) }' in controller, 'Nitro opens the exact preset confirmation'
assert 'it.connectAutomatically()' in controller and 'connectReview' not in controller
assert 'InputPreference' not in controller and 'cc_characteristics' not in controller, 'Main UI must not expose BLE setup'
control_strings = []
for locale in ('values', 'values-en'):
    # Row-scoped copy lives in its own resource file; Android merges the whole locale.
    items = [item for file in sorted((RES / locale).glob('strings*.xml'))
        for item in ET.parse(file).getroot().findall('string')
        if item.attrib['name'].startswith('cvs_')]
    keys = [item.attrib['name'] for item in items]
    assert len(keys) == len(set(keys)), 'Duplicate vehicle control resource key'
    control_strings.append({item.attrib['name']: item.text or '' for item in items})
assert control_strings[0].keys() == control_strings[1].keys()
assert set(re.findall(r'R[.]string[.](cvs_[a-z0-9_]+)', PAGE + RESOLVER + controller)) <= control_strings[0].keys()
assert control_strings[0]['cvs_speed_not_applicable'] == '不适用于该车型'
assert control_strings[0]['cvs_speed_ae7_only'] == '暂只支持AE7'
assert [strings['cvs_save_local'] for strings in control_strings] == ['保存', 'Save']
seat_sheet = PAGE[PAGE.index('private fun CouiSeatVisibilitySheet('):]
assert 'VehicleSettingsSeatVisibilitySheet(' in seat_sheet, 'Android seat sheet must delegate its actual controls to the common body'
assert re.search(r'positive = DialogButtonBarAction\(string\(VehicleSettingsText.cvs_save_local\),[\s\S]*?recommended = true', SHARED_EDITORS), 'Shared seat body retains the native Save action'
list_start = PAGE[PAGE.index('if (state.vehicle == null) item('):PAGE.index('        sharedContent()')]
assert 'pageHost = { sharedContent, sharedOverlays ->' in PAGE and 'sharedOverlays()' in PAGE, 'Native host must render the shared list and overlay bodies'
assert list_start.count('item("no-vehicle")') == 1 and 'stringResource(R.string.cv_no_vehicle)' in list_start
assert not re.search(r'R.string.cv_loading|item\("(?:loading|status)"\)', PAGE), 'Refresh and status must not insert top rows'
assert 'snackbar.showSnackbar(status)' in PAGE and 'snackbarHostState = snackbar' in PAGE
assert 'rememberCouiPullRefresh(loading || writing)' in PAGE
assert re.search(r'spec.bodyKind.startsWith\("speed:"\) -> if \(usable\) settingValueLabel\(spec, raw, context\)\s*'
    r'else context.getString\(R.string.cvs_speed_not_applicable\)', PAGE), 'Three speed rows must have a single fallback'
assert PAGE.count('R.string.cvs_speed_ae7_only') == 1
assert '!resolved.modelAllowed && confirmedModel.isNotBlank() -> context.getString(R.string.cvs_speed_ae7_only)' in PAGE
ck_mode = PAGE[PAGE.index('} else if (spec.bodyKind == "ck_mode")'):PAGE.index('        pageHost = { sharedContent, sharedOverlays ->')]
assert 'enabled = resolved.canEdit && !ckModeSaving' in ck_mode
assert re.search(r'if \(!current\(\)\) return@launch\s+if \(saved\) ckModeCombo = combo', ck_mode)
for locale in ('values', 'values-en'):
    assert ET.parse(RES / locale / 'strings_coui_vehicle.xml').getroot().findtext('string[@name="cv_ck_mode_save_failed"]')
print('PASS bilingual resources, production UI wiring and shared bottom spacing')

with tempfile.TemporaryDirectory(prefix='coui-tire-speed-policy-') as folder:
    temp = Path(folder)
    context = temp / 'Context.kt'
    context.write_text("""package android.content
open class Context {
    companion object { const val MODE_PRIVATE = 0 }
    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences = error("synthetic boundary")
}
interface SharedPreferences {
    fun getString(key: String, fallback: String?): String?
    fun edit(): Editor
    interface Editor { fun putString(key: String, value: String): Editor; fun commit(): Boolean }
}
""", encoding='utf-8')
    store = temp / 'ProductionCkModeStore.kt'
    ck_start = PAGE.index('internal object CkModeStore {')
    ck_end = PAGE.index('/** Capability-gated COUI settings', ck_start)
    store.write_text('package io.github.lswlc33.zeehowebnext\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.withContext\n'
        + PAGE[ck_start:ck_end], encoding='utf-8')
    compile_kotlin(temp, POLICIES + [context, store, ROOT / 'test/CouiTireSpeedPolishContract.kt'], [stdlib, annotations, coroutines])
    run([str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp',
        os.pathsep.join(map(str, [temp / 'classes', stdlib, coroutines])), 'io.github.lswlc33.zeehowebnext.CouiTireSpeedPolishContractKt'])

if '--ui' in sys.argv:
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or 'E:/Android/Sdk')
    platforms = [folder for folder in (sdk / 'platforms').iterdir() if re.fullmatch(r'android-[\d.-]+', folder.name) and (folder / 'android.jar').exists()]
    android = max(platforms, key=lambda folder: version_key(folder.name)) / 'android.jar'
    kotlin_classes = ROOT / 'app-shell/webnext/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
    java_classes = ROOT / 'app-shell/webnext/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
    legacy_jar = ROOT / 'app-shell/webnext/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar'
    project_classes = [kotlin_classes, java_classes] if kotlin_classes.is_dir() else [legacy_jar]
    assert android.exists() and all(path.exists() for path in project_classes), 'UI compile needs a cached Android SDK and existing debug class inputs'
    common_jar = ROOT / 'app-shell/composeApp/build/intermediates/compile_library_classes_jar/androidMain/bundleAndroidMainClassesToCompileJar/classes.jar'
    assert common_jar.is_file(), 'UI compile needs cached common Android boundary classes'
    common_sources = sorted(SHARED_UI.glob('VehicleSettings*.kt'))
    native_sources = DOMAIN_SOURCES + [SETTINGS / 'CouiVehicleSettingsBridge.kt', SETTINGS / 'CouiVehicleSettingsResources.kt',
        SETTINGS / 'CouiVehicleSettingPreview.kt', SETTINGS / 'ui/CouiReadOnlyVehicleSettings.kt', SETTINGS / 'ui/CouiMeterBatteryEditor.kt',
        SOURCE / 'CouiTireSpeedPolicy.kt', SOURCE / 'CouiVehicleSettingsSync.kt', PAGE_SOURCE]
    with tempfile.TemporaryDirectory(prefix='coui-tire-speed-ui-') as folder:
        temp = Path(folder)
        native = temp / 'native'
        run([str(JAVA.with_name('javac.exe')), '--release', '17', '-encoding', 'UTF-8',
            '-classpath', os.pathsep.join(map(str, [android, stdlib, annotations, *project_classes])),
            '-d', str(native), str(SOURCE / 'NativeStore.java')])
        classpath = [android, stdlib, annotations, coroutines,
            jar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
            jar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm'), native, *project_classes, common_jar]
        for group in CACHE.iterdir():
            if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
                continue
            for artifact in group.iterdir():
                for version in sorted(artifact.iterdir(), key=lambda p: version_key(p.name), reverse=True):
                    files = list(version.glob('*/*.aar')) + list(version.glob('*/*.jar'))
                    if not files:
                        continue
                    for file in files:
                        if file.name.endswith(('-sources.jar', '-javadoc.jar')):
                            continue
                        if file.suffix == '.jar':
                            classpath.append(file)
                        else:
                            with zipfile.ZipFile(file) as archive:
                                if 'classes.jar' in archive.namelist():
                                    output = temp / (group.name + '-' + artifact.name + '-' + file.stem + '.jar')
                                    output.write_bytes(archive.read('classes.jar'))
                                    classpath.append(output)
                    break
        keys = set()
        for file in (RES / 'values').glob('*.xml'):
            for child in ET.parse(file).getroot():
                if child.tag in ['string', 'plurals', 'string-array']:
                    keys.add(child.attrib['name'])
        r = temp / 'R.kt'
        r.write_text('package io.github.lswlc33.zeehowebnext\nobject R { object string {\n' +
            '\n'.join('const val ' + key + ' = ' + str(index + 1) for index, key in enumerate(sorted(keys))) + '\n} }', encoding='utf-8')
        compile_kotlin(temp, common_sources + [SHARED_UI / 'CouiMaterialSymbols.kt'] + native_sources + [r],
            classpath, compose=True, friends=[*project_classes, common_jar])
        print('PASS actual shared settings sources, Android adapters, settings page and synchronization helper compiled with ' + android.parent.name + ', cached COUI 2.1.0 and Compose compiler 2.4.20; app boundaries use existing debug classes; no Gradle')
