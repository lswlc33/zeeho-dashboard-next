// Synthetic observations only. Pure algorithm/source contract; no Android, device, or Gradle.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const javaRoot = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const smoothing = readFileSync(path.join(javaRoot, 'CouiChartSmoothing.kt'), 'utf8');
const charts = readFileSync(path.join(javaRoot, 'CouiCharts.kt'), 'utf8');
const ride = readFileSync(path.join(javaRoot, 'CouiRideCharts.kt'), 'utf8');
const battery = readFileSync(path.join(javaRoot, 'CouiBatteryPage.kt'), 'utf8');
assert.doesNotMatch(smoothing, /import android|import androidx/);
assert.match(charts, /prepareHistoryChartFit\(primarySegments, from, to, budget\)/);
assert.match(charts, /prepareHistoryChartFit\(secondarySegments, from, to, budget\)/);
assert.match(charts, /val paths = remember\(fits, ranges, leftPad, plotRight, plotTop, plotBottom\)/);
assert.match(ride, /prepareHistoryChartFit\(speedSegments, from, to, budget\)/);
assert.match(ride, /prepareHistoryChartFit\(socSegments, from, to, budget\)/);
assert.match(battery, /val ocvPath = remember\(ocvRuns, canvasSize, lo, hi, markerInsetPx\)/);
for (const [name, text] of [['history', charts.slice(charts.indexOf('            Canvas('), charts.indexOf('            // 读数块常显'))], ['ride', ride.slice(ride.indexOf('            Canvas(Modifier.fillMaxWidth().height(230.dp)'), ride.indexOf('        val time = selectedTime'))]]) {
  assert.doesNotMatch(text, /downsample\(|prepareChartPath\(|cubicTo\(/, name + ' draws only cached geometry');
  assert.match(text, /drawChartFit\(/);
}
const kotlin = String.raw`package io.github.lswlc33.zeehowebnext
import kotlin.math.*
import kotlin.random.Random

private fun close(a: Double, b: Double) = abs(a - b) <= 1e-8 * max(1.0, max(abs(a), abs(b)))
private var cubicCount = 0
private fun verify(points: List<CouiCurvePoint>): CouiCurveRun {
    val run = couiShapePreservingRuns(points).single()
    check(run.points == points)
    check(run.cubics.size == max(0, points.size - 1))
    for (point in points) check(run.valueAt(point.x) == point.y)
    check(run.valueAt(points.first().x - 1.0) == null)
    check(run.valueAt(points.last().x + 1.0) == null)
    for (cubic in run.cubics) {
        cubicCount++
        val low = min(cubic.start.y, cubic.end.y)
        val high = max(cubic.start.y, cubic.end.y)
        check(cubic.control1.y in low..high && cubic.control2.y in low..high)
        var previous = cubic.start.y
        for (step in 0..99) {
            val x = cubic.start.x + (cubic.end.x - cubic.start.x) * step / 100.0
            val value = cubic.valueAt(x) ?: error("null curve value")
            check(value.isFinite() && value in (low - 1e-9)..(high + 1e-9))
            if (cubic.end.y >= cubic.start.y) check(value >= previous - 1e-9)
            else check(value <= previous + 1e-9)
            previous = value
        }
        check(cubic.valueAt(cubic.end.x) == cubic.end.y)
    }
    for ((a, b) in run.cubics.zipWithNext()) {
        val left = 3.0 * (a.end.y - a.control2.y) / (a.end.x - a.start.x)
        val right = 3.0 * (b.control1.y - b.start.y) / (b.end.x - b.start.x)
        check(close(left, right))
    }
    return run
}
fun main() {
    check(couiShapePreservingRuns(emptyList()).isEmpty())
    verify(listOf(CouiCurvePoint(0.5, 7.0)))
    val two = verify(listOf(CouiCurvePoint(0.0, 2.0), CouiCurvePoint(10.0, 12.0)))
    check(close(two.valueAt(2.5)!!, 4.5))
    val plateau = verify(listOf(0.0 to 0.0, 1.0 to 10.0, 20.0 to 10.0, 21.0 to -2.0, 100.0 to 0.0).map { CouiCurvePoint(it.first, it.second) })
    check(plateau.cubics[1].control1.y == 10.0 && plateau.cubics[1].control2.y == 10.0)
    val uneven = verify(listOf(0.0 to 0.0, 1.0 to 1.0, 10.0 to 10.0, 10.25 to 10.5).map { CouiCurvePoint(it.first, it.second) })
    check(close(3.0 * (uneven.cubics[1].control1.y - 1.0) / 9.0, 1.0))
    val broken = couiShapePreservingRuns(listOf(CouiCurvePoint(0.0, 1.0), CouiCurvePoint(1.0, 2.0), CouiCurvePoint(Double.NaN, 4.0), CouiCurvePoint(2.0, 3.0), CouiCurvePoint(2.0, 4.0), CouiCurvePoint(1.0, 5.0), CouiCurvePoint(3.0, Double.POSITIVE_INFINITY), CouiCurvePoint(4.0, 6.0)))
    check(broken.map { it.points.size } == listOf(2, 1, 1, 1, 1))
    val random = Random(917103)
    repeat(300) {
        var x = 0.0
        verify(List(3 + random.nextInt(36)) {
            x += random.nextDouble(0.02, 20.0)
            CouiCurvePoint(x, if (it % 9 == 0) 0.0 else random.nextDouble(-50.0, 100.0))
        })
    }
    println("Chart smoothing fixtures PASS: " + cubicCount + " cubics, C1 joins, irregular spacing, extrema/plateaus, invalid/gap run splitting")
}
`
const fixture = kotlin
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) for (const hash of readdirSync(path.join(directory,candidate))) {
    const file = path.join(directory,candidate,hash,artifact + '-' + candidate + '.jar');
    if (existsSync(file)) return file;
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1','bin',process.platform === 'win32' ? 'java.exe' : 'java');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-chart-smoothing-'));
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const fixturePath = path.join(temp,'ChartSmoothingFixtures.kt'); writeFileSync(fixturePath, fixture);
  for (const args of [['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',std + path.delimiter + annotations + path.delimiter + coroutines,'-d',classes,path.join(javaRoot,'CouiChartSmoothing.kt'),fixturePath],['-cp',classes + path.delimiter + std + path.delimiter + coroutines,'io.github.lswlc33.zeehowebnext.ChartSmoothingFixturesKt']]) {
    const result = spawnSync(java,['-Dfile.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
    if (result.stdout) process.stdout.write(result.stdout); if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status,0,'Production chart Kotlin fixtures failed');
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
console.log('Chart cache/rendering contract PASS (source contract; not device acceptance)');
