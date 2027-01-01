// Compile the production skip, artwork and widget decisions against synthetic OS inputs.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = 'app-shell/webnext/src/main/';
const android = root + 'java/io/github/lswlc33/zeehowebnext/';
const widget = readFileSync(android + 'BaseWidget.java', 'utf8');
const media = readFileSync(android + 'AndroidCurrentMediaHostPort.kt', 'utf8');
const gauge = readFileSync('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt', 'utf8');
function between(text, from, to) {
  const start = text.indexOf(from), end = text.indexOf(to, start + from.length);
  assert.ok(start >= 0 && end > start, from);
  return text.slice(start, end);
}

assert.match(gauge, /skipCurrentMedia\(host, action\)\s*} finally \{\s*skipping = false/);
assert.ok(gauge.includes("showContent = isActivePage,"));
assert.ok(widget.includes("label == R.string.widget_online ? View.VISIBLE : View.GONE"));
assert.ok(widget.includes("config.showTime && config.timeMode != 2"));

const java = `import java.util.*; import java.text.SimpleDateFormat;
public class WidgetProbe {
    static class NativeStore { static class Status { int online; long updatedAt; } }
    static class R {
        static class string {
            static int widget_state_unknown=-1, widget_offline=0, widget_online=1;
            static int widget_updated=2, widget_updated_stale=3, home_charge_just_now=4;
        }
        static class plurals { static int home_charge_minutes_ago=5; }
    }
    static class Context {
        Context getResources() { return this; }
        String getQuantityString(int id, int n, int value) { return id + ":" + n + ":" + value; }
        String getString(int id, Object... args) { return id + ":" + (args.length == 0 ? "" : args[0]); }
    }
    ${between(widget, 'private static int onlineLabel(', 'private static String state(')}
    ${between(widget, 'private static String updatedForMode(', 'static PendingIntent openApp(')}
    public static int online(int value, boolean hasData) {
        NativeStore.Status s = new NativeStore.Status(); s.online = value;
        return onlineLabel(s, hasData);
    }
    public static String time(long age, int mode) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        NativeStore.Status s = new NativeStore.Status(); s.updatedAt = 3600000L;
        return updatedForMode(new Context(), s, mode, false, s.updatedAt + age);
    }
}`;

const kotlin = `import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
data class CurrentMediaSnapshot(val title: String, val artist: String = "", val album: String = "", val durationMs: Long = 123L, val artworkUrl: String = "")
enum class CurrentMediaAction { Next, Previous }
class CurrentMediaHostPort {
    val snapshot = MutableStateFlow<CurrentMediaSnapshot?>(CurrentMediaSnapshot("track"))
    var accepted = false
    suspend fun control(action: CurrentMediaAction) = accepted
}
${between(gauge, 'private fun currentMediaTrackKey(', '@Composable')}
class MediaSession { class Token }
class ImageBitmap(val generationId: Int) {
    fun scaleForArtwork() = this
    fun asImageBitmap() = this
}
class MediaMetadata(var image: ImageBitmap? = null) {
    companion object { const val METADATA_KEY_ALBUM_ART=1; const val METADATA_KEY_ART=2; const val METADATA_KEY_MEDIA_ID=3 }
    fun getBitmap(key: Int) = image
    fun getString(key: Int): String? = null
}
${between(media, 'private data class ArtworkKey(', 'override val supported:')}
${between(media, 'private fun artworkOf(', 'private fun decodeArtworkUri(')}
private var uriImage: ImageBitmap? = null
private fun decodeArtworkUri(uri: String) = uriImage
fun main() = runTest {
    val host = CurrentMediaHostPort()
    fun swipe() = launch(start = CoroutineStart.UNDISPATCHED) { skipCurrentMedia(host, CurrentMediaAction.Next) }
    check(swipe().isCompleted) // rejected
    host.accepted = true
    val ignored = swipe()
    host.snapshot.value = CurrentMediaSnapshot("track", artworkUrl = "late")
    yield()
    check(ignored.isActive)
    withTimeout(3000L) { ignored.join() }
    val retry = swipe()
    host.snapshot.value = CurrentMediaSnapshot("next")
    withTimeout(100L) { retry.join() }

    val session = MediaSession.Token()
    val metadata = MediaMetadata()
    fun art(source: MediaSession.Token = session, artist: String = "a") = artworkOf(source, metadata, "uri", "same", artist, "album")
    check(art() == null)
    uriImage = ImageBitmap(1)
    check(art() === uriImage)
    metadata.image = ImageBitmap(2)
    check(art() === metadata.image)
    metadata.image = ImageBitmap(3)
    check(art() === metadata.image)
    metadata.image = null
    check(art() === uriImage)
    uriImage = ImageBitmap(4)
    check(art(artist = "b") === uriImage)
    uriImage = ImageBitmap(5)
    check(art(MediaSession.Token(), "b") === uriImage)

    check(WidgetProbe.online(1, false) == -1)
    for (value in -1..1) check(WidgetProbe.online(value, true) == value)
    check(WidgetProbe.online(2, true) == -1)
    check(WidgetProbe.time(59999, 0) == "4:")
    check(WidgetProbe.time(300000, 0) == "5:5:5")
    check(WidgetProbe.time(300000, 1) == "2:01:00")
    check(WidgetProbe.time(1800000, 0) == "5:30:30")
    for (mode in 0..1) check(WidgetProbe.time(1800001, mode) == "3:01-01 01:00")
    println("PASS skip rejection, timeout, retry, late/replaced artwork, online states and widget freshness")
}`;

const run = compileKotlinOffline({
  sources: [], generated: { 'CurrentMediaProbe.kt': kotlin }, javaSources: { 'WidgetProbe.java': java },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-coroutines-test-jvm')],
  mainClass: 'CurrentMediaProbeKt', prefix: 'coui-current-media-widget-',
});
try { console.log(run.run().trim()); } finally { run.dispose(); }
