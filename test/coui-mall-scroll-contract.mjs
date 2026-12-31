import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const uiPath = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaMall.kt');
const sessionPath = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/MallSession.kt');
const hostPath = path.join(root, 'app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMallHostPort.kt');
const mainPath = path.join(root, 'app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');
const ui = readFileSync(uiPath, 'utf8');
const session = readFileSync(sessionPath, 'utf8');
const host = readFileSync(hostPath, 'utf8');
const main = readFileSync(mainPath, 'utf8');

function block(source, start, end, label) {
  const from = source.indexOf(start);
  assert.notEqual(from, -1, label + ' start not found');
  const to = source.indexOf(end, from + start.length);
  assert.notEqual(to, -1, label + ' end not found');
  return source.slice(from, to);
}

const page = block(ui, 'internal fun AndroidMediaMallPage(', 'private enum class MallPurchase', 'mall page');
const list = block(ui, 'LazyColumn(state = listState', '            Box(Modifier.fillMaxSize())', 'mall lazy list');
const image = block(ui, 'private fun MallImage(', 'private fun MallProductTile(', 'mall image');

// The scroll path must keep item identity independent of row position. This catches
// list-key jitter separately from image loading and recomposition.
assert.match(list, /items\(session\.products\.orEmpty\(\)\.chunked\(2\), key = \{ "products_" \+ it\.first\(\)\.id \}/,
  'product rows use a stable product identity key');
assert.match(list, /items\(rows\.orEmpty\(\), key = \{ "cart_" \+ it\.id \}/,
  'cart rows use a stable cart identity key');
assert.match(list, /items\(session\.addresses\.orEmpty\(\), key = \{ "address_" \+ it\.id \}/,
  'address rows use a stable address identity key');
assert.match(list, /items\(session\.orderList\.orEmpty\(\), key = \{ "order_" \+ it\.id \}/,
  'order rows use a stable order identity key');
assert.match(list, /items\(detail\.images, key = \{ it \}/,
  'detail gallery items use their URL identity key');

// A scroll only disposes/re-enters lazy items. It must not change the request key
// or recreate the mall session, so this signal distinguishes recomposition from IO.
assert.match(image, /remember\(session, url\)/,
  'image state is scoped to the stable mall session and URL');
assert.match(image, /LaunchedEffect\(session, url\)/,
  'image loading is keyed only by the stable mall session and URL');
assert.match(image, /session\.image\(url\)/,
  'image loading delegates to the session cache and request merger');
assert.doesNotMatch(image, /listState|session\.busy/,
  'image loading is independent of scroll state and busy recomposition');

// A lazy item may be disposed and recreated during a scroll. The successful bitmap
// must live with the identity-scoped session, and concurrent re-entry must share one
// host request instead of clearing or resetting the image state.
assert.match(session, /mutableStateMapOf<String, androidx\.compose\.ui\.graphics\.ImageBitmap>/,
  'session owns observable successful image bitmaps');
assert.match(session, /fun cachedImage\(url: String\)/,
  'session exposes cached images for immediate re-entry rendering');
assert.match(session, /imageLoads = mutableMapOf<String, Deferred<androidx\.compose\.ui\.graphics\.ImageBitmap\?>>\(\)/,
  'session tracks one in-flight load per URL');
assert.match(session, /imageLoads\[url\] \?: run \{/,
  'same URL requests share one in-flight load');
assert.match(session, /imageCache\.clear\(\)/,
  'session clears image state only when its page lifetime closes');
assert.match(session, /imageLoads\.values\.forEach \{ it\.cancel\(\) \}/,
  'closing the session cancels in-flight image work');
assert.match(page, /val identity = repository\.captureFeatureIdentity\(\)/,
  'mall session captures the feature identity once per page');
assert.match(page, /key\(identity\) \{[\s\S]*remember\(repository, host, identity\) \{ MallSession\(repository, host, scope\) \}/,
  'mall session lifetime is scoped to identity instead of scroll recomposition');
assert.match(main, /val mallPort = remember\(repository, client\) \{ IosMallHostPort\(repository, client\) \}/,
  'iOS host port survives page recomposition');

// A product page can contain 20 items. Keep a full page plus nearby rows
// and use access order, otherwise scrolling back deterministically refetches images.
assert.match(host, /cache\.remove\(trimmed\)\?\.also \{ cache\[trimmed\] = it \}/,
  'iOS image cache touches hits to keep a least-recently-used order');
const capacity = host.match(/maxCacheEntries = (\d+)/);
assert.ok(capacity && Number(capacity[1]) >= 20,
  'iOS image cache keeps a full product page plus nearby rows');
assert.match(host, /val bitmap = withContext\(Dispatchers\.Default\)/,
  'iOS image decode runs off the UI dispatcher');
assert.doesNotMatch(host, /cache\.clear\(\)/,
  'image cache is not cleared during an image request lifecycle');

console.log('PASS mall scroll keys, image request lifecycle, stable iOS host and access-ordered image cache contracts');
