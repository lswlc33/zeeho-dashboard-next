import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const read = (relative) => readFileSync(path.join(root, relative), 'utf8');
const visual = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaVisual.kt');
const market = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaWallpaperMarket.kt');
const nativeMarket = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperMarket.kt');

function bodyAfter(source, anchor) {
  const anchorAt = source.indexOf(anchor);
  assert.notEqual(anchorAt, -1, 'Production source must contain: ' + anchor);
  const openAt = source.indexOf('{', anchorAt);
  assert.notEqual(openAt, -1, 'Production block must open after: ' + anchor);
  let depth = 0;
  let state = 'code';
  let blockCommentDepth = 0;
  for (let index = openAt; index < source.length; index++) {
    const char = source[index];
    const next = source[index + 1];
    if (state === 'line-comment') {
      if (char === '\n') state = 'code';
      continue;
    }
    if (state === 'block-comment') {
      if (char === '/' && next === '*') { blockCommentDepth++; index++; }
      else if (char === '*' && next === '/') {
        blockCommentDepth--;
        index++;
        if (blockCommentDepth === 0) state = 'code';
      }
      continue;
    }
    if (state === 'string') {
      if (char === '\\') index++;
      else if (char === '"') state = 'code';
      continue;
    }
    if (state === 'triple-string') {
      if (char === '"' && source.slice(index, index + 3) === '"""') { state = 'code'; index += 2; }
      continue;
    }
    if (state === 'char') {
      if (char === '\\') index++;
      else if (char === "'") state = 'code';
      continue;
    }
    if (char === '/' && next === '/') { state = 'line-comment'; index++; continue; }
    if (char === '/' && next === '*') { state = 'block-comment'; blockCommentDepth = 1; index++; continue; }
    if (char === '"' && source.slice(index, index + 3) === '"""') { state = 'triple-string'; index += 2; continue; }
    if (char === '"') { state = 'string'; continue; }
    if (char === "'") { state = 'char'; continue; }
    if (char === '{') depth++;
    else if (char === '}' && --depth === 0) return source.slice(openAt + 1, index);
  }
  assert.fail('Production block is not closed after: ' + anchor);
}

const wallpaperPage = bodyAfter(visual, 'internal fun AndroidMediaWallpaperPage(');
const gridDefaults = bodyAfter(visual, 'internal object AndroidMediaWallpaperGridDefaults');
const gridTile = bodyAfter(visual, 'internal fun AndroidMediaWallpaperGridTile(');
const marketContent = bodyAfter(market, 'private fun AndroidMediaWallpaperMarketContent(');
const marketCounts = bodyAfter(market, 'private fun AndroidMediaMarketCounts(');
const marketCountValue = bodyAfter(market, 'internal fun androidMediaMarketCount(');
const nativeCard = bodyAfter(nativeMarket, 'private fun MarketCard(');

 test('my wallpapers keep stable three-column rows and weighted placeholders', () => {
  assert.match(wallpaperPage, /items\s*\(\s*count\s*=\s*\(rows\.size\s*\+\s*2\)\s*\/\s*3\s*,\s*key\s*=\s*\{\s*rowIndex\s*->\s*"wall-grid:"\s*\+\s*mediaId\(rows\[rowIndex\s*\*\s*3\]\)/,
    'each lazy wallpaper row is keyed by its first wallpaper id');
  assert.match(wallpaperPage, /rows\.subList\(rowIndex\s*\*\s*3\s*,\s*minOf\(rowIndex\s*\*\s*3\s*\+\s*3\s*,\s*rows\.size\)\)/,
    'my wallpapers groups consecutive items into rows of three');
  assert.match(wallpaperPage, /group\.forEach\s*\{\s*row\s*->[\s\S]*?AndroidMediaWallpaperGridTile\([\s\S]*?modifier=Modifier\.weight\(1f\)/,
    'each tile receives equal width in its own row');
  assert.match(wallpaperPage, /repeat\(3-group\.size\)\s*\{\s*Spacer\(Modifier\.weight\(1f\)\)\s*\}/,
    'an incomplete final row reserves every missing column');
});

test('wallpaper market keeps stable three-column rows and weighted placeholders', () => {
  assert.match(marketContent, /rows\.chunked\(3\)\.forEach\s*\{\s*group\s*->\s*key\("market-grid:"\s*\+\s*mediaId\(group\.first\(\)\)\)/,
    'each market row uses the first wallpaper id as a stable key');
  assert.match(marketContent, /group\.forEach\s*\{\s*row\s*->[\s\S]*?AndroidMediaWallpaperGridTile\([\s\S]*?modifier=Modifier\.weight\(1f\)/,
    'market tiles share the available width equally');
  assert.match(marketContent, /repeat\(3-group\.size\)\s*\{\s*Spacer\(Modifier\.weight\(1f\)\)\s*\}/,
    'the market fills missing columns in its final row');
});

test('both grids share a fixed-height, zero-inset 72dp cropped preview tile', () => {
  assert.match(gridDefaults, /TileHeight\s*=\s*136\.dp/);
  assert.match(gridDefaults, /PreviewHeight\s*=\s*72\.dp/);
  assert.match(gridTile, /Card\(modifier=modifier\.height\(AndroidMediaWallpaperGridDefaults\.TileHeight\),insideMargin=PaddingValues\(0\.dp\)/,
    'every tile has the same fixed height and no card inner margin');
  const previewStart = gridTile.indexOf('Box(Modifier.fillMaxWidth().height(previewHeight)');
  assert.notEqual(previewStart, -1, 'preview is given its own fixed-height image box');
  const cropEnd = gridTile.indexOf('contentScale=ContentScale.Crop)', previewStart);
  assert.notEqual(cropEnd, -1, 'preview uses crop scaling');
  const preview = gridTile.slice(previewStart, cropEnd + 'contentScale=ContentScale.Crop)'.length);
  assert.match(preview, /\.height\(previewHeight\)/);
  assert.match(preview, /AndroidMediaRemoteImage\(session,url,title,Modifier\.fillMaxSize\(\),contentScale=ContentScale\.Crop\)/);
  assert.doesNotMatch(preview, /\.padding\s*\(/, 'image preview has no inset or surrounding padding');
});

test('tile titles ellipsize on one line and my-wallpaper notes stop at two', () => {
  assert.match(gridTile, /Text\(title\.ifBlank\s*\{[\s\S]*?maxLines=1,softWrap=false,overflow=TextOverflow\.Ellipsis\)/,
    'every wallpaper title remains a single ellipsized line');
  assert.match(wallpaperPage, /Text\(row\.text\("reason"\)[\s\S]*?maxLines=2,overflow=TextOverflow\.Ellipsis\)/,
    'my-wallpaper explanation is capped at two ellipsized lines');
});

test('market cards show actual favorites and dislikes together without a fake zero', () => {
  assert.match(marketCounts, /Row\(Modifier\.fillMaxWidth\(\)\.height\(18\.dp\)/,
    'market counts occupy a single compact row');
  assert.match(marketCounts, /AndroidMediaMarketCount\(row,"favorites_count"/);
  assert.match(marketCounts, /AndroidMediaMarketCount\(row,"dislikes_count"/);
  assert.match(marketContent, /AndroidMediaMarketCounts\(row\)/,
    'each listed wallpaper passes its actual response object to the count row');
  assert.match(marketCountValue, /row\[key\][\s\S]*?toLongOrNull\(\)[\s\S]*?\?:\s*return\s*"(?:\\u2014|—)"[\s\S]*?number\.toString\(\)/,
    'valid response counts are displayed, while missing or invalid values render an em dash');
  assert.doesNotMatch(marketCountValue, /\?:\s*(?:"0"|0L?)\b|if\s*\([^)]*\)\s*"0"/,
    'missing response counts are never substituted with zero');
  assert.match(market, /Text\(count,/,
    'the rendered label is the parsed response count');
});

test('native wallpaper market reference also keeps three-column rows and real social counts', () => {
  assert.match(nativeMarket, /count\s*=\s*\(visible\.size\s*\+\s*2\)\s*\/\s*3,[\s\S]*?key\s*=\s*\{\s*rowIndex\s*->\s*"grid:\$\{visible\[rowIndex\s*\*\s*3\]\.id\}"\s*\}/,
    'the native market uses stable first-item row keys');
  assert.match(nativeMarket, /repeat\(3\s*-\s*trio\.size\)\s*\{\s*Spacer\(Modifier\.weight\(1f\)\)\s*\}/,
    'the native market fills its incomplete final row');
  assert.match(nativeCard, /MarketStat\(if\s*\(item\.favorited\)[\s\S]*?favorites,[\s\S]*?MarketStat\(COUIIcons\.Close,\s*dislikes/,
    'native reference keeps favorites and dislikes together in the card stats row');
});

console.log('Wallpaper card layout static contracts: six scoped source checks passed; device screenshots remain separate.');
