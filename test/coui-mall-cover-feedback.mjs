import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const uiPath = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaMall.kt');
const sessionPath = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/MallSession.kt');
const ui = readFileSync(uiPath, 'utf8');
const session = readFileSync(sessionPath, 'utf8');

function block(source, start, end, label) {
  const from = source.indexOf(start);
  assert.notEqual(from, -1, label + ' start not found');
  const to = source.indexOf(end, from + start.length);
  assert.notEqual(to, -1, label + ' end not found');
  return source.slice(from, to);
}

const image = block(ui, 'private fun MallImage(', 'private fun MallProductTile(', 'mall image');
const tile = block(ui, 'private fun MallProductTile(', 'private fun MallOrderCard(', 'product tile');
const sessionImage = block(session, 'suspend fun image(url: String)', 'private suspend fun totals()', 'mall image session');

assert.match(image, /LaunchedEffect\(session, url\)/, 'image loading remains scoped to its current session and URL');
assert.match(image, /session\.image\(url\)/, 'images come from the verified mall session');
assert.match(image, /catch \(cancelled: CancellationException\) \{ throw cancelled \}/, 'image request cancellation propagates');
assert.match(image, /Image\(picture, name, Modifier\.fillMaxSize\(\), contentScale = ContentScale\.Crop\)/, 'decoded image fills its container with crop scaling');
assert.doesNotMatch(image, /ContentScale\.FillBounds|\bcrop\s*:/, 'image rendering cannot stretch to bounds');
assert.match(image, /\.clip\(RoundedCornerShape\(COUIRoundCorner\.Normal\.L\)\)/, 'cover retains the card corner clip');
assert.match(image, /height != null -> Modifier\.height\(height\); ratio != null -> Modifier\.aspectRatio\(ratio\)/, 'detail images preserve their aspect ratio');
assert.match(image, /else if \(!thumbnail\) Text\(stringResource\(Res\.string\.media_cmall_image_unavailable\)/, 'missing images keep the text fallback without stretching a placeholder');

assert.match(tile, /Card\(modifier\.height\(244\.dp\)\.clickable/, 'product tiles have equal fixed height');
assert.match(tile, /Column\(Modifier\.padding\(10\.dp\)\.fillMaxWidth\(\)\)/, 'tile image keeps normal card inner padding');
assert.match(tile, /MallImage\(product\.image, product\.name, session\)/, 'tile uses the shared cropped cover container');
assert.match(tile, /maxLines = 2, overflow = TextOverflow\.Ellipsis/, 'product title has a bounded two-line slot');
assert.match(tile, /mallPrice\(product\.price\)[\s\S]*?maxLines = 1, overflow = TextOverflow\.Ellipsis/, 'price stays on one line for consistent tile geometry');
assert.doesNotMatch(ui, /ContentScale\.FillBounds/, 'no mall image is stretched');

assert.match(sessionImage, /guard\(\); if \(url !in images\) return null/, 'image URLs remain authorized by a mall response');
assert.match(sessionImage, /val bitmap = host\.image\(url\); guard\(\); return bitmap/, 'identity is rechecked after image loading');
console.log('PASS mall cover crop, clipping, equal-height tile, cancellation and image identity contracts');
