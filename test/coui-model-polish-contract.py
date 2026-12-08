"""离线执行车模清单缓存契约，并用缓存 Android/COUI 2.1.0 依赖独立编译页面；不运行 Gradle。"""
import json
import os
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
SOURCE = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'
RES = ROOT / 'app-shell/webnext/src/main/res'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1' if os.name == 'nt' else '/usr/lib/jvm/java-21-openjdk-arm64')) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')

def version_key(text):
    return tuple(int(part) if part.isdigit() else part for part in re.split(r'(\d+)', text))

def jar(group, artifact, version=None):
    base = CACHE / group / artifact
    versions = [base / version] if version else sorted(base.iterdir(), key=lambda p: version_key(p.name), reverse=True)
    for folder in versions:
        candidates = list(folder.glob('*/' + artifact + '-' + folder.name + '.jar'))
        if candidates:
            return candidates[0]
    raise RuntimeError('Missing cached jar: ' + artifact)

def run(args):
    # Keep the launcher command bounded when the cached Android classpath is long.
    with tempfile.TemporaryDirectory(prefix='coui-model-java-args-') as folder:
        argfile = Path(folder) / 'java.args'
        java_args = ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', *args]
        argfile.write_text('\n'.join(json.dumps(str(arg), ensure_ascii=False) for arg in java_args),
                           encoding='utf-8')
        result = subprocess.run([str(JAVA), '@' + str(argfile)],
                                capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end='')
    print(result.stderr, end='')
    assert result.returncode == 0, 'Independent Kotlin contract or compile failed'

stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
annotations = jar('org.jetbrains', 'annotations')
coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), stdlib, annotations, coroutines,
            jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
plugin = jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20')
compiler_args = ['-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                 '-no-stdlib', '-no-reflect', '-jvm-target', '17']

zh = ET.parse(RES / 'values/strings_coui_model_polish.xml').getroot()
en = ET.parse(RES / 'values-en/strings_coui_model_polish.xml').getroot()
assert {r.attrib['name'] for r in zh} == {r.attrib['name'] for r in en}, 'Bilingual keys differ'
assert all((row.text or '').strip() for root in (zh, en) for row in root), 'Empty localized text'
page = (SOURCE / 'CouiVehicleModelPage.kt').read_text(encoding='utf-8')
assert 'vm_repo_bg_note' not in page and 'repo-bg-note' not in page, 'Obsolete white-background note still visible'
assert 'RadioButtonPreference(' in page and 'repoItems.take(24)' not in page, 'Radio/current selection contract missing'
assert 'rememberCouiPullRefresh(repoLoading)' in page and 'key(selectionScope)' in page, 'Scoped shared refresh lifecycle missing'
assert 'repoRefreshHandled = repoReload' in page and 'repoReload++' in page, 'Manual refresh request must be consumed'
assert 'val selectionTicket = selectionPolicy.capture()' in page and 'Ticket = selectionTicket' in page, 'Callbacks must retain their composition ticket'
print('Page wiring and bilingual resources checked.')

with tempfile.TemporaryDirectory(prefix='coui-model-polish-compile-') as folder:
    temp = Path(folder)
    runtime = temp / 'runtime'
    pure = ['CouiVehicleModelRepoCache.kt', 'CouiVehicleModelRepoPolicy.kt']
    run(compiler_args + ['-classpath', os.pathsep.join(map(str, [stdlib, annotations])), '-d', str(runtime)] +
        [str(SOURCE / name) for name in pure] + [str(ROOT / 'test/CouiModelPolishContract.kt')])
    run(['-cp', os.pathsep.join(map(str, [runtime, stdlib])), 'io.github.lswlc33.zeehowebnext.CouiModelPolishContractKt'])

    android = Path(os.environ.get('ANDROID_HOME', 'E:/Android/Sdk' if os.name == 'nt' else '/opt/android-sdk')) / 'platforms/android-37.0/android.jar'
    assert android.exists(), android
    classpath = [android, stdlib, annotations, coroutines]
    for group in CACHE.iterdir():
        if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
            continue
        for artifact in group.iterdir():
            versions = sorted(artifact.iterdir(), key=lambda p: version_key(p.name), reverse=True)
            for version in versions:
                if group.name == 'io.github.suqi8.coui.kmp' and version.name != '2.1.0':
                    continue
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
    keys = sorted(set(re.findall(r'R\.string\.(\w+)', page)))
    available = {row.attrib.get('name') for resource in (RES / 'values').glob('*.xml') for row in ET.parse(resource).getroot()}
    assert set(keys) <= available, 'Missing resource key: ' + str(set(keys) - available)
    stubs = temp / 'ModelBoundaries.kt'
    stubs.write_text('''package io.github.lswlc33.zeehowebnext
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListScope
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
@Composable fun CouiPage(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier, snackbarHostState: SnackbarHostState? = null,
    refreshing: Boolean = false, onRefresh: (() -> Unit)? = null, content: LazyListScope.() -> Unit) {}
@Composable internal fun rememberCouiPullRefresh(busy: Boolean, trigger: () -> Unit): Pair<Boolean, () -> Unit> = false to trigger
@Composable internal fun styleStatusText(style: CouiVehicleStyle.Style): String = ""
internal suspend fun syncCouiWidgetCar(context: Context, state: CouiState, provider: () -> CouiState) {}
internal object CouiAccountRetention { fun vehicleKey(context: Context, vin: String): String? = null }
object R { object string {
''' + '\n'.join('const val ' + key + ' = ' + str(index + 1) for index, key in enumerate(keys)) + '\n} }\n', encoding='utf-8')
    files = ['CouiModels.kt', 'CouiRangePolicy.kt', 'CouiVehicleModelPage.kt', 'CouiVehicleModelPageStyle.kt', 'CouiVehicleRepo.kt',
             'CouiVehicleArtStore.kt', 'CouiVehicleAssetCache.kt', 'CouiVehicleAssetDiskCache.kt',
             'CouiVehicleAssetValidation.kt', 'CouiVehicleModelAsset.kt', 'CouiVehicleModelBody.kt', *pure]
    run(compiler_args + ['-Xplugin=' + str(plugin), '-classpath', os.pathsep.join(map(str, classpath)),
                        '-d', str(temp / 'ui'), str(stubs)] + [str(SOURCE / name) for name in files] +
        [str(ROOT / 'test/CouiKotlinHttpLogStub.java'), str(SOURCE / 'NetworkHttp.java')])
    print('Model page/style/cache/policy compiled against Android 37 and COUI 2.1.0 with the Compose compiler.')
    print('Only scaffold/refresh helper/widget projection/stage status boundaries stubbed; no APK, device or network test.')
