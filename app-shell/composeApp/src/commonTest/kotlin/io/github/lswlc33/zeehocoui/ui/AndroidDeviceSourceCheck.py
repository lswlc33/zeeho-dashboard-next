"""Compile production device sources with cached dependencies, then run synthetic common tests.
Repository and generated-resource boundaries are isolated; native APIs use existing compiled classes.
No Gradle, network, emulator, account, or vehicle is started.
"""
import os
import re
import subprocess
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = next(parent for parent in Path(__file__).resolve().parents if (parent / 'app-shell').is_dir())
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1')) / 'bin/java.exe'
COMMON = ROOT / 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui'
HOST = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'

def key(text):
    return tuple(int(part) if part.isdigit() else part for part in re.split(r'(\d+)', text))

def jar(group, artifact, version=None):
    base = CACHE / group / artifact
    versions = [base / version] if version else sorted(base.iterdir(), key=lambda p: key(p.name), reverse=True)
    for folder in versions:
        values = list(folder.glob('*/' + artifact + '-' + folder.name + '.jar'))
        if values:
            return values[0]
    raise RuntimeError('Missing cached dependency: ' + artifact)

std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.11.0')
annotations = jar('org.jetbrains', 'annotations')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations, coroutines,
    jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
plugin = jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20')
shared = ROOT / 'app-shell/composeApp/build/libs/composeApp-jvm.jar'
native_kotlin = ROOT / 'app-shell/webnext/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
native_java = ROOT / 'app-shell/webnext/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
android = Path(os.environ.get('ANDROID_HOME', 'E:/Android/Sdk')) / 'platforms/android-35/android.jar'
assert JAVA.is_file() and shared.is_file() and android.is_file()
resources_root = ROOT / 'app-shell/composeApp/src/commonMain/composeResources'
def resource_names(locale):
    tree = ET.parse(resources_root / locale / 'strings_device_wiring.xml')
    names = [item.attrib['name'] for item in tree.getroot() if item.tag == 'string']
    assert len(names) == len(set(names)), 'Duplicate device resources'
    return set(names)
assert resource_names('values') == resource_names('values-zh'), 'Device resource locales differ'
production = '\n'.join(file.read_text(encoding='utf-8') for file in (COMMON / 'ui').glob('AndroidDevice*.kt'))
known = set()
for file in (resources_root / 'values').glob('*.xml'):
    known.update(item.attrib.get('name') for item in ET.parse(file).getroot() if item.tag == 'string')
assert set(re.findall(r'Res\.string\.(device_[A-Za-z0-9_]+)', production)) <= known, 'Missing device string'
adapter_text = (HOST / 'AndroidDeviceHostPort.kt').read_text(encoding='utf-8')
for forbidden in ['CouiRepository(', 'CouiControllerPage(', 'CouiNfcPage(', 'CouiGaugePage(', 'CouiMeterOtaPage(', 'DEVICE_NOT_MIGRATED']:
    assert forbidden not in adapter_text, forbidden
assert 'feedback.unavailable' not in production and 'onUnavailable' not in production
for action in re.findall(r'DeviceHostAction\.([A-Za-z]+)', production):
    assert 'DeviceHostAction.' + action in adapter_text, 'Unwired hardware action: ' + action
print('PASS device source wiring, real host dispatch, and bilingual resources')

with tempfile.TemporaryDirectory(prefix='shared-device-source-') as folder:
    temp = Path(folder)
    cp = [android, std, annotations, coroutines, shared, native_kotlin, native_java,
        jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-test-jvm', '1.11.0'),
        jar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm', '1.12.0'),
        jar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm', '1.12.0'),
        jar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-test-junit', '2.4.20'),
        jar('junit', 'junit'), jar('org.hamcrest', 'hamcrest-core')]
    for group in CACHE.iterdir():
        if not group.name.startswith(('androidx.', 'org.jetbrains.androidx.', 'io.github.suqi8.coui.kmp', 'org.jetbrains.compose.')):
            continue
        for artifact in group.iterdir():
            for version in sorted(artifact.iterdir(), key=lambda p: key(p.name), reverse=True):
                files = list(version.glob('*/*.aar')) + list(version.glob('*/*.jar'))
                if not files:
                    continue
                for file in files:
                    if file.name.endswith(('-sources.jar', '-javadoc.jar')):
                        continue
                    if file.suffix == '.jar':
                        cp.append(file)
                    else:
                        with zipfile.ZipFile(file) as archive:
                            if 'classes.jar' in archive.namelist():
                                target = temp / (group.name + '-' + artifact.name + '-' + file.stem + '.jar')
                                target.write_bytes(archive.read('classes.jar')); cp.append(target)
                break
    cp += list((ROOT / 'native-shared/build/libs').glob('*.jar'))
    repository = temp / 'RepositoryBoundary.kt'
    repository.write_text('''package io.github.lswlc33.zeehocoui.data
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
class AppRepository {
 val state = MutableStateFlow(AppState())
 fun captureFeatureIdentity() = AppFeatureIdentity("", "", "", 0, 0)
 fun featureIdentityCurrent(identity: AppFeatureIdentity) = false
 suspend fun callFeature(identity: AppFeatureIdentity, endpointId: String, params: Map<String,String> = emptyMap(), body: JsonObject? = null): AppReply = error("isolated boundary")
 suspend fun prepareFeatureWrite(identity: AppFeatureIdentity, endpointId: String, params: Map<String,String> = emptyMap(), body: JsonObject? = null): AppFeatureWriteTicket = error("isolated boundary")
 suspend fun confirmFeatureWrite(ticketId: String): AppReply = error("isolated boundary")
 fun cancelFeatureWrite(ticketId: String) {}
}
''', encoding='utf-8')
    resources = temp / 'DeviceResourceBoundary.kt'
    xml = ROOT / 'app-shell/composeApp/src/commonMain/composeResources/values/strings_device_wiring.xml'
    names = re.findall(r'<string name="([^\"]+)"', xml.read_text(encoding='utf-8'))
    resources.write_text('package io.github.lswlc33.zeehocoui.resources\nimport org.jetbrains.compose.resources.StringResource\n' + '\n'.join(
        'val Res.string.' + name + ': StringResource get() = error("generated resource boundary")' for name in names), encoding='utf-8')
    output = temp / 'classes'
    sources = list((COMMON / 'ui').glob('AndroidDevice*.kt')) + [COMMON / 'platform/DeviceHostPort.kt',
        COMMON / 'data/AppModels.kt', COMMON / 'data/AppFeatureModels.kt', HOST / 'AndroidDeviceHostPort.kt',
        Path(__file__).with_name('AndroidDeviceCloudTest.kt'), repository, resources]
    command = [str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
        '-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin),
        '-Xfriend-paths=' + ','.join(map(str,[shared, native_kotlin, native_java])),
        '-classpath', os.pathsep.join(map(str, cp)), '-d', str(output)] + list(map(str, sources))
    arguments = temp / 'compiler.args'
    arguments.write_text('\n'.join(chr(34) + value.replace(chr(92), '/') + chr(34) for value in command[1:]), encoding='utf-8')
    result = subprocess.run([str(JAVA), '@' + str(arguments)], capture_output=True, encoding='utf-8', timeout=90)
    print(result.stdout, end=''); print(result.stderr, end='')
    assert result.returncode == 0, 'Device standalone source compilation failed'
    runtime = [output] + cp
    runtime_arguments = temp / 'runtime.args'
    runtime_arguments.write_text('\n'.join(chr(34) + value.replace(chr(92), '/') + chr(34) for value in ['-cp', os.pathsep.join(map(str, runtime)), 'org.junit.runner.JUnitCore', 'io.github.lswlc33.zeehocoui.ui.AndroidDeviceCloudTest']), encoding='utf-8')
    result = subprocess.run([str(JAVA), '@' + str(runtime_arguments)], capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end=''); print(result.stderr, end='')
    assert result.returncode == 0, 'Device synthetic safety tests failed'
    print('PASS device production sources compiled against cached Android/COUI APIs; cloud client tests synthetic, repository/resource boundaries isolated.')
