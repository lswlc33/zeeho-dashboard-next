"""用已缓存 Android/COUI 依赖独立编译材质组件与专属探针；只替换五个 R id，不运行 Gradle。"""
import os
import hashlib
import re
import subprocess
import tempfile
import zipfile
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

with tempfile.TemporaryDirectory(prefix='coui-material-abi-') as folder:
    temp = Path(folder)
    pure = [ROOT / 'test/coui-material/shared' / name for name in ['CouiMaterialProbeSignal.kt', 'CouiMaterialProbeSignalContract.kt']]
    pure_out = temp / 'pure'
    pure_command = [str(JAVA), '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join(map(str, compiler)),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
        '-classpath', os.pathsep.join(map(str, [stdlib, annotations])), '-d', str(pure_out)]
    subprocess.run(pure_command + list(map(str, pure)), check=True, timeout=45)
    subprocess.run([str(JAVA), '-cp', os.pathsep.join(map(str, [pure_out, stdlib])),
        'io.github.lswlc33.zeehowebnext.CouiMaterialProbeSignalContractKt'], check=True, timeout=15)
    for artifact in ['coui-ui-android', 'coui-blur-android', 'coui-shader-android']:
        aar = next((CACHE / 'io.github.suqi8.coui.kmp' / artifact / '2.1.0').glob('*/*.aar'))
        print(artifact, '2.1.0', 'sha256=' + hashlib.sha256(aar.read_bytes()).hexdigest())
    classpath = [android, stdlib, annotations, coroutines]
    for group in CACHE.iterdir():
        if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
            continue
        for artifact in group.iterdir():
            versions = [artifact / '2.1.0'] if group.name == 'io.github.suqi8.coui.kmp' else sorted(artifact.iterdir(), key=lambda p: version_key(p.name), reverse=True)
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
    stubs = temp / 'MaterialResources.kt'
    stubs.write_text("""package io.github.lswlc33.zeehowebnext
object R { object string {
const val coui_pull_down = 1
const val coui_pull_release = 2
const val coui_pull_refreshing = 3
const val coui_pull_done = 4
const val coui_back = 5
} }
""", encoding='utf-8')
    files = [SOURCE / name for name in ['CouiBlur.kt', 'CouiTheme.kt', 'CouiSystemPalette.kt', 'CouiPage.kt', 'CouiDialogs.kt', 'CouiOverlayLifetime.kt']]
    files += list((ROOT / 'test/coui-material').rglob('*.kt'))
    files += [stubs]
    command = [str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin),
        '-classpath', os.pathsep.join(map(str, classpath)), '-d', str(temp / 'classes')]
    result = subprocess.run(command + list(map(str, files)), capture_output=True, encoding='utf-8', timeout=90)
    print(result.stdout, end='')
    print(result.stderr, end='')
    assert result.returncode == 0, 'COUI material ABI compile failed'
    print('PASS: real COUI 2.1.0 / Android / Compose ABI; production blur/page/dialog/theme + isolated probe/runner. Only five R ids stubbed. No Gradle/APK/device action.')
