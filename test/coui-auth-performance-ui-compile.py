"""用已缓存 Android/COUI 依赖独立编译账号页面；只替换仓库与导航边界，不运行 Gradle。"""
import os
import re
import subprocess
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
SOURCE = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1')) / 'bin/java.exe'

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

stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
annotations = jar('org.jetbrains', 'annotations')
coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), stdlib, annotations, coroutines,
            jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
plugin = jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20')
android = Path('E:/Android/Sdk/platforms/android-35/android.jar')
assert android.exists(), android

resource_base = ROOT / 'app-shell/webnext/src/main/res'
zh_strings = {item.attrib['name']: item.text or '' for item in ET.parse(resource_base / 'values/strings_coui_auth_performance.xml').getroot()}
en_strings = {item.attrib['name']: item.text or '' for item in ET.parse(resource_base / 'values-en/strings_coui_auth_performance.xml').getroot()}
assert zh_strings.keys() == en_strings.keys(), '账号性能资源双语键不一致'
assert all(zh_strings.values()) and all(en_strings.values()), '账号性能文案不能为空'
for key in zh_strings:
    assert re.findall(r'%[0-9]+\$[sd]', zh_strings[key]) == re.findall(r'%[0-9]+\$[sd]', en_strings[key]), key
print('Auth performance resources: ' + str(len(zh_strings)) + ' bilingual keys matched.')

with tempfile.TemporaryDirectory(prefix='coui-auth-ui-') as folder:
    temp = Path(folder)
    classpath = [android, stdlib, annotations, coroutines]
    for group in CACHE.iterdir():
        if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
            continue
        for artifact in group.iterdir():
            versions = sorted(artifact.iterdir(), key=lambda p: version_key(p.name), reverse=True)
            for version in versions:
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
    resource_keys = set()
    for resource in (ROOT / 'app-shell/webnext/src/main/res/values').glob('*.xml'):
        resource_keys.update(re.findall(r'<string name="([^"]+)"', resource.read_text(encoding='utf-8')))
    keys = sorted(resource_keys)
    stubs = temp / 'AuthBoundaries.kt'
    stubs.write_text('''package io.github.lswlc33.zeehowebnext
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListScope
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
class CouiRepository {
    val state = MutableStateFlow(CouiState())
    internal suspend fun addToken(text: String, name: String = "", isCurrent: (() -> Boolean)? = null,
        onProgress: (CouiAuthProgress) -> Unit = {}) {}
    suspend fun call(id: String, values: Map<String,String> = emptyMap(), body: JSONObject? = null,
        isCurrent: (() -> Boolean)? = null) = CouiReply()
}
@Composable fun isWideWindow() = false
@Composable fun CouiPage(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null,
    wide: Boolean = false, snackbarHostState: SnackbarHostState? = null,
    topBarBottomContent: (@Composable () -> Unit)? = null,
    overlays: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {}
@Composable fun CouiOverlayDialog(show: Boolean, title: String? = null, summary: String? = null,
    onDismissRequest: (() -> Unit)? = null, content: @Composable () -> Unit) {}
internal object CouiCredentials { fun normalizeUid(value: Any?) = value as? String }
object R { object string {
''' + '\n'.join('const val ' + key + ' = ' + str(index + 1) for index, key in enumerate(keys)) + '\n} }\n', encoding='utf-8')
    command = [str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin),
        '-classpath', os.pathsep.join(map(str, classpath)), '-d', str(temp / 'classes'), str(stubs)]
    command += [str(SOURCE / name) for name in ['CouiModels.kt', 'CouiRangePolicy.kt', 'CouiAuthVerificationPolicy.kt', 'CouiCaptchaAdjustment.kt', 'CouiAddAccountPage.kt', 'CouiPhoneLoginPage.kt']]
    command += [str(ROOT / 'test/CouiKotlinHttpLogStub.java'), str(SOURCE / 'NetworkHttp.java')]
    result = subprocess.run(command, capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end='')
    print(result.stderr, end='')
    assert result.returncode == 0, '账号页面独立编译失败'
    print('Auth pages compiled against cached COUI 2.1.0 with the Compose compiler; repository/navigation boundaries stubbed.')
