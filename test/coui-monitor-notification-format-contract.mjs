// Compile the production notification formatter with offline Android/range boundaries.
// All vehicle names and identities are synthetic; this does not validate Android notification rendering.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const res = path.join(root, 'app-shell/webnext/src/main/res');
const production = readFileSync(path.join(source, 'CouiMonitorNotification.kt'), 'utf8');
const keys = [...new Set([...production.matchAll(/R\.string\.(\w+)/g)].map(match => match[1]))].sort();
const quote = value => JSON.stringify(value).replaceAll('$', '\\$');
function strings(directory) {
  const result = new Map();
  for (const file of ['strings_monitor_status.xml', 'strings_coui_home.xml', 'strings_coui_battery.xml']) {
    const xml = readFileSync(path.join(res, directory, file), 'utf8');
    for (const [, name, text] of xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
      result.set(name, text.replaceAll('&amp;', '&').replaceAll('&lt;', '<').replaceAll('&gt;', '>')
        .replaceAll('&quot;', '"').replaceAll('&apos;', "'").replaceAll("\\'", "'"));
    }
  }
  for (const key of keys) assert.ok(result.has(key), directory + ': missing ' + key);
  assert.equal(result.get('monitor_status_values'), '%1$s · %2$s · %3$s · %4$s');
  assert.ok(result.get('monitor_status_no_vehicle'));
  assert.ok(!result.has('monitor_status_title'), 'Remove the old vehicle-title wrapper');
  return result;
}
const locales = { zh: strings('values'), en: strings('values-en') };
assert.equal(locales.en.get('monitor_status_no_vehicle'), 'Syncing in the background');
assert.equal(locales.zh.get('monitor_status_no_vehicle'), '几何面板正在后台同步');
const resourceMap = resources => keys.map((key, index) => (index + 1) + ' to ' + quote(resources.get(key))).join(',\n');
const homeSource = readFileSync(path.join(source, 'CouiHomePage.kt'), 'utf8');
const homeFormat = homeSource.match(/^internal fun homeFormat\([^\n]+/m)?.[0];
assert.ok(homeFormat, 'Use the production number formatter');
const compiled = compileKotlinOffline({
  sources: [path.join(source, 'CouiMonitorNotification.kt')],
  prefix: 'coui-monitor-notification-format-',
  mainClass: 'io.github.lswlc33.zeehowebnext.MonitorNotificationFormatContractKt',
  generated: {
    'android/content/Context.kt': String.raw`package android.content
import java.util.Locale
class Context(private val strings: Map<Int, String>, private val locale: Locale) {
    fun getString(id: Int): String = strings.getValue(id)
    fun getString(id: Int, vararg args: Any): String = String.format(locale, getString(id), *args)
}
`,
    'Boundary.kt': 'package io.github.lswlc33.zeehowebnext\n' +
      'import android.content.Context\nimport java.text.NumberFormat\n' +
      'internal object R { object string {\n' + keys.map((key, index) => 'const val ' + key + ' = ' + (index + 1)).join('\n') + '\n} }\n' +
      String.raw`internal object NativeStore {
    data class Session(val name: String = "Synthetic scooter", val vin: String = "synthetic-vin-a", val ready: Boolean = true) {
        fun vehicleReady() = ready
    }
    data class Status(val vin: String = "synthetic-vin-a", val soc: Int = 72, val voltage: Double = 79.4,
        val updatedAt: Long = 1577873700000L, val batteryAt: Long = 0)
}
internal data class ChargeLedger(val sessions: List<String>)
internal data class RangePrefs(val mode: String)
internal data class RangeDisplay(val value: Double? = 63.0, val low: Boolean = false, val empty: Boolean = false)
internal object CouiRangeStore {
    var reads = 0
    var ledgerReads = 0
    var mode = "default"
    var display = RangeDisplay()
    fun read(context: Context, session: NativeStore.Session): RangePrefs { reads++; return RangePrefs(mode) }
    fun statusDisplay(status: NativeStore.Status, ledger: ChargeLedger, prefs: RangePrefs, now: Long) = display
}
internal fun readChargeLedger(context: Context, session: NativeStore.Session): ChargeLedger {
    CouiRangeStore.ledgerReads++
    return ChargeLedger(emptyList())
}
` + homeFormat + '\n',
    'MonitorNotificationFormatContract.kt': 'package io.github.lswlc33.zeehowebnext\n' +
      'import android.content.Context\nimport java.util.Locale\nimport java.util.TimeZone\n' +
      'private val zh = mapOf(' + resourceMap(locales.zh) + ')\n' +
      'private val en = mapOf(' + resourceMap(locales.en) + ')\n' +
      String.raw`
private var checks = 0
private fun equal(actual: Any?, expected: Any?, label: String) {
    check(actual == expected) { label + ": expected <" + expected + ">, got <" + actual + ">" }
    checks++
}
fun main() {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    for ((language, resources) in listOf("zh" to zh, "en" to en)) {
        val locale = Locale.forLanguageTag(language)
        Locale.setDefault(locale)
        val context = Context(resources, locale)
        val session = NativeStore.Session(name = "  Synthetic scooter  ")
        val status = NativeStore.Status()
        CouiRangeStore.mode = "default"
        CouiRangeStore.display = RangeDisplay()
        CouiRangeStore.reads = 0
        CouiRangeStore.ledgerReads = 0
        fun content(s: NativeStore.Session = session, v: NativeStore.Status = status) =
            CouiMonitorNotification.content(context, s, v)
        val normal = content()
        equal(normal.title, "Synthetic scooter", language + " vehicle-only trimmed title")
        equal(normal.text, "72% · 79.4V · 63km · 10:15", language + " ordered, separated values")
        equal(content(session.copy(name = "  ")).title, resources.getValue(R.string.home_vehicle), language + " empty name")
        equal(content(session.copy(name = " " + session.vin + " ")).title,
            resources.getValue(R.string.home_vehicle), language + " VIN must not become title")
        val reads = CouiRangeStore.reads
        val unknown = "— · — · — · —"
        val noVehicle = content(session.copy(ready = false))
        equal(noVehicle.title, resources.getValue(R.string.monitor_status_no_vehicle), language + " no vehicle title")
        equal(noVehicle.text, unknown, language + " no vehicle unknown values")
        val otherVehicle = content(v = status.copy(vin = "synthetic-vin-b"))
        equal(otherVehicle.title, "Synthetic scooter", language + " title uses captured vehicle")
        equal(otherVehicle.text, unknown, language + " reject other vehicle status")
        equal(CouiRangeStore.reads, reads, language + " unknown identity avoids range storage")
        CouiRangeStore.display = RangeDisplay(value = null)
        equal(content(v = status.copy(soc = -1, voltage = Double.NaN, updatedAt = 0)).text,
            unknown, language + " unavailable values")
        equal(content(v = status.copy(soc = 101, voltage = 0.0, updatedAt = Long.MAX_VALUE)).text,
            unknown, language + " invalid and future values")
        CouiRangeStore.display = RangeDisplay(low = true)
        equal(content().text, "72% · 79.4V · " + resources.getValue(R.string.cb_reserve) + " · 10:15",
            language + " localized reserve text")
        CouiRangeStore.display = RangeDisplay(low = true, empty = true)
        equal(content().text, "72% · 79.4V · " + resources.getValue(R.string.cb_depleted) + " · 10:15",
            language + " localized depleted text takes precedence")
        equal(CouiRangeStore.ledgerReads, 0, language + " ordinary display does not read charge ledger")
        CouiRangeStore.mode = "estimated"
        content()
        equal(CouiRangeStore.ledgerReads, 1, language + " estimated display retains ledger lookup")
        equal(content(v = status.copy(updatedAt = 0, batteryAt = status.updatedAt)).text,
            "72% · 79.4V · " + resources.getValue(R.string.cb_depleted) + " · 10:15",
            language + " battery timestamp remains available")
    }
    println("PASS monitor notification format: " + checks + " production Kotlin checks across zh/en")
}
`,
  },
});
try { process.stdout.write(compiled.run()); } finally { compiled.dispose(); }
