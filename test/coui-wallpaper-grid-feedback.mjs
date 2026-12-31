import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const uiRoot = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const legacyRoot = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const visual = readFileSync(new URL('AndroidMediaVisual.kt', uiRoot), 'utf8');
const market = readFileSync(new URL('AndroidMediaWallpaperMarket.kt', uiRoot), 'utf8');
const loader = readFileSync(new URL('AndroidMediaWallpaperFlow.kt', uiRoot), 'utf8');
const oldMarket = readFileSync(new URL('CouiWallpaperMarket.kt', legacyRoot), 'utf8');
let checks = 0;
function verify(source, pattern, message) {
  assert.match(source, pattern, message);
  checks++;
}
function reject(source, pattern, message) {
  assert.doesNotMatch(source, pattern, message);
  checks++;
}

const remoteImage = loader.slice(loader.indexOf('internal fun AndroidMediaRemoteImage'), loader.indexOf('/** A prepared package'));
verify(remoteImage, /contentScale:ContentScale=ContentScale\.Fit/, 'Shared loader defaults to its existing fit behavior');
verify(remoteImage, /Image\(it,label,modifier\.fillMaxWidth\(\)\.heightIn\(max=360\.dp\),contentScale=contentScale\)/, 'Callers control only the image presentation scale');
verify(remoteImage, /session\.requireCurrent\(\);image=session\.host\.decodeImage\(bytes\)/, 'Image results remain guarded by the captured session identity');

verify(visual, /items\(count=\(rows\.size\+2\)\/3,key=\{ rowIndex -> "wall-grid:"\+mediaId\(rows\[rowIndex\*3\]\)/, 'Owned wallpaper rows use stable keys and exactly three slots');
verify(visual, /rows\.subList\(rowIndex\*3,minOf\(rowIndex\*3\+3,rows\.size\)\)/, 'Owned rows slice at most three entries');
verify(visual, /repeat\(3-group\.size\) \{ Spacer\(Modifier\.weight\(1f\)\) \}/, 'A partial owned row retains all three equal-width columns');
verify(visual, /AndroidMediaWallpaperGridTile\(session,mediaWallpaperThumbnail\(row\),mediaName\(row\)/, 'Owned cards use the actual official thumbnail fields');

const tile = visual.slice(visual.indexOf('internal fun AndroidMediaWallpaperGridTile'), visual.indexOf('internal fun AndroidMediaWallpaperLayer'));
verify(visual, /TileHeight=136\.dp[\s\S]*PreviewHeight=72\.dp[\s\S]*FooterHeight=TileHeight-PreviewHeight/, 'All wallpaper tiles use the shared 136dp total height');
verify(tile, /Card\(modifier=modifier\.height\(AndroidMediaWallpaperGridDefaults\.TileHeight\),insideMargin=PaddingValues\(0\.dp\)/, 'Cards share one exact height with no internal image inset');
verify(visual, /PreviewHeight=72\.dp[\s\S]*FooterHeight=TileHeight-PreviewHeight/, 'All cards use fixed previews and footers within the shared 136dp height');
verify(tile, /val previewHeight=AndroidMediaWallpaperGridDefaults\.PreviewHeight/, 'All three-column previews use the same fixed crop frame');
verify(tile, /clip\(RoundedCornerShape\(topStart=CardDefaults\.CornerRadius,topEnd=CardDefaults\.CornerRadius\)\)/, 'The image clips to the card top corners');
verify(tile, /AndroidMediaRemoteImage\(session,url,title,Modifier\.fillMaxSize\(\),contentScale=ContentScale\.Crop\)/, 'Each tile fills its preview frame with cropped image content');
verify(tile, /height\(20\.dp\)[\s\S]*maxLines=1[\s\S]*Column\(Modifier\.fillMaxWidth\(\)\.heightIn\(max=30\.dp\)/, 'Footer is one title line and naturally measures at most two support lines');
reject(tile, /Modifier\.padding\(12\.dp\)|TextButton\(/, 'Grid previews have no inner image inset or nested action button');

const preview = market.slice(market.indexOf('internal fun androidMediaMarketPreview'), market.indexOf('@Composable', market.indexOf('internal fun androidMediaMarketPreview')));
verify(preview, /row\.text\("thumbnail"\)[\s\S]*row\.text\("preview"\)[\s\S]*previews\?\.text\("main"\)[\s\S]*images\?\.text\("main"\)[\s\S]*mediaWallpaperThumbnail\(row\)/, 'Market tiles use only real API preview fields and the official fallback');
const count = market.slice(market.indexOf('internal fun androidMediaMarketCount'), market.indexOf('@Composable', market.indexOf('internal fun androidMediaMarketCount')));
verify(oldMarket, /favorites = marketLong\(raw, "favorites_count"\)/, 'Legacy server contract confirms favorites_count');
verify(oldMarket, /dislikes = marketLong\(raw, "dislikes_count"\)/, 'Legacy server contract confirms dislikes_count');
verify(market, /AndroidMediaMarketCount\(row,"favorites_count",Res\.string\.media_mk_stat_favorites/, 'Favorites render from the verified response field');
verify(market, /AndroidMediaMarketCount\(row,"dislikes_count",Res\.string\.media_mk_stat_dislikes/, 'Dislikes render from the verified response field');
verify(market, /Row\(Modifier\.fillMaxWidth\(\)\.height\(18\.dp\)[\s\S]*favorites_count[\s\S]*dislikes_count/, 'Real like/dislike counts share one compact footer row');
verify(count, /toLongOrNull\(\)[\s\S]*return "\\u2014"/, 'Missing or invalid counts remain explicitly unknown');
reject(count, /\?:\s*0(?:L)?/, 'A missing count is never replaced with zero');

const marketGrid = market.slice(market.indexOf('rows.chunked(3)'), market.indexOf('if(next.isNotBlank())'));
verify(marketGrid, /key\("market-grid:"\+mediaId\(group\.first\(\)\)\)/, 'Market rows have stable first-item keys');
verify(marketGrid, /AndroidMediaWallpaperGridTile\([\s\S]*androidMediaMarketPreview\(row\)/, 'Market grid uses the actual server preview');
verify(market, /private fun AndroidMediaMarketCounts\(row:JsonObject\)[\s\S]*Row\(Modifier\.fillMaxWidth\(\)\.height\(18\.dp\)[\s\S]*favorites_count[\s\S]*dislikes_count/, 'Market counts share one horizontal row');
verify(marketGrid, /repeat\(3-group\.size\)/, 'A partial market row retains three equal-width columns');
verify(market, /cloud\.json\("\/wallpapers\/"\+id\+"\/favorite",if\(target\) HttpMethod\.Put else HttpMethod\.Delete/, 'Favorite actions retain their official endpoint and method');
verify(market, /cloud\.json\("\/wallpapers\/"\+id\+"\/dislike",if\(target\) HttpMethod\.Put else HttpMethod\.Delete/, 'Dislike actions retain their official endpoint and method');
verify(market, /session\.offer\(review,mediaName\(row\)/, 'Mutating actions remain behind the existing explicit confirmation');
verify(market, /marketToken\(\)[\s\S]*cloud\.json\("\/wallpapers\/"\+id,marketToken=token\)/, 'Details continue through the cached market session and official GET');

console.log('Wallpaper grid and feedback contract: ' + checks + ' checks passed (static; no network or device).');
