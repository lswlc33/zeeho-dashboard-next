"""Compile and execute production repository probing with synthetic HTTP streams, offline."""
import os
import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext'
CACHE = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
JAVA = Path(os.environ.get('JAVA_HOME', 'E:/Java/jdk-21.0.12.1+1')) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')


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
    result = subprocess.run([str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', *map(str, args)],
                            capture_output=True, encoding='utf-8', timeout=60)
    print(result.stdout, end='')
    print(result.stderr, end='')
    if result.returncode:
        raise SystemExit(result.returncode)


stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20')
annotations = jar('org.jetbrains', 'annotations')
compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), stdlib, annotations,
            jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'),
            jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')]
compiler_args = ['-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                 '-no-stdlib', '-no-reflect', '-jvm-target', '17']

with tempfile.TemporaryDirectory(prefix='coui-vehicle-repo-probe-') as folder:
    temp = Path(folder)
    # Only Android logging and the uncalled list-parser boundary are replaced.
    # Production reachable(), connection setup, size/status checks, and stream reads run unchanged.
    log = temp / 'Log.kt'
    log.write_text('''package android.util
object Log { @JvmStatic fun i(tag: String, message: String): Int = 0 }
''', encoding='utf-8')
    json = temp / 'Json.kt'
    json.write_text('''package org.json
class JSONObject(text: String) {
    fun optJSONArray(name: String): JSONArray? = error("JSON parsing is outside this probe contract")
    fun optString(name: String): String = error("JSON parsing is outside this probe contract")
    fun optLong(name: String, fallback: Long): Long = error("JSON parsing is outside this probe contract")
}
class JSONArray {
    fun length(): Int = error("JSON parsing is outside this probe contract")
    fun optJSONObject(index: Int): JSONObject? = error("JSON parsing is outside this probe contract")
}
''', encoding='utf-8')
    classes = temp / 'classes'
    classes.mkdir()
    javac = JAVA.with_name('javac.exe' if os.name == 'nt' else 'javac')
    subprocess.run([str(javac), '-encoding', 'UTF-8', '-d', str(classes),
                    str(ROOT / 'test/CouiKotlinHttpLogStub.java'), str(SOURCE / 'NetworkHttp.java')],
                   check=True, timeout=60)
    run(compiler_args + ['-classpath', os.pathsep.join(map(str, [classes, stdlib, annotations])), '-d', classes,
                         log, json, SOURCE / 'CouiVehicleRepo.kt', ROOT / 'test/CouiVehicleRepoProbeContract.kt'])
    run(['-cp', os.pathsep.join(map(str, [classes, stdlib])),
         'io.github.lswlc33.zeehowebnext.CouiVehicleRepoProbeContractKt'])
