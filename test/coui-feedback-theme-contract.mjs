import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const shared = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const sources = Object.fromEntries(await Promise.all(['CouiPage.kt', 'CouiBlur.kt', 'MediaHomeSurface.kt'].map(async name =>
  [name, await readFile(new URL(name, shared), 'utf8')])));
const native = await readFile(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPage.kt', import.meta.url), 'utf8');
const theme = await readFile(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/CouiTheme.kt', import.meta.url), 'utf8');

test('shared scaffold, bars and backdrop use COUI grouped-page surface like native', () => {
  const page = sources['CouiPage.kt'];
  assert.match(page, /containerColor = if \(transparentBackground\) Color\.Transparent else COUITheme\.colorScheme\.backgroundWithCard/);
  assert.match(page, /else colors\.backgroundWithCard/);
  assert.match(page, /val barColor = if \(backdrop != null \|\| artworkBackgroundActive\) Color\.Transparent else colors\.backgroundWithCard/);
  assert.match(page, /progressiveTextureBlur\(/);
  assert.match(page, /colors = PureProgressiveBlurColors/);
  assert.doesNotMatch(page, /\bTopAppBarGlow\(/,
    'Shared top bars use the colorless progressive blur instead of the COUI tinted glow');
  assert.match(sources['CouiBlur.kt'], /rememberPageBackdropPair\(LocalMediaWallpaperBackdrop\.current\)/);
  assert.match(sources['CouiBlur.kt'], /progressiveTextureBlur\([\s\S]*colors = PureProgressiveBlurColors/,
    'Shared bottom bars use the colorless progressive blur over the wallpaper/artwork backdrop');
  assert.match(sources['CouiBlur.kt'], /backgroundColor = if \(underlay != null\) Color\.Transparent else COUITheme\.colorScheme\.backgroundWithCard/);
  assert.match(sources['CouiBlur.kt'], /\.height\(68\.dp \+ navBottom\)/,
    'Bottom progressive blur ends near the floating navigation bar instead of towering above it');
  assert.match(sources['MediaHomeSurface.kt'], /layerBackdrop\(artworkBackdrop\)[\s\S]*Color\.Black\.copy\(alpha = 0\.45f\)/,
    'Artwork readability scrim stays inside the recorded backdrop sampled by top and bottom bars');
  assert.match(native, /else colors\.backgroundWithCard/);
});

test('wallpaper and translucent home cards resolve against COUI grouped-page/card tokens', () => {
  const media = sources['MediaHomeSurface.kt'];
  assert.match(media, /background\(COUITheme\.colorScheme\.backgroundWithCard\)/);
  assert.match(media, /defaultColor\.compositeOver\(COUITheme\.colorScheme\.backgroundWithCard\)/);
  assert.match(media, /CardDefaults\.defaultColors\(\)/);
  assert.doesNotMatch(media, /Color\(0x[0-9A-Fa-f]{6,8}\)/);
  // The three projection entries are catalog rows in the Meter group now; the old
  // wallpaper-surface entry card was removed with the legacy pages.
});

test('album artwork background crossfades between covers and back to the wallpaper', () => {
  const media = sources['MediaHomeSurface.kt'];
  assert.match(media, /private const val MEDIA_ARTWORK_FADE_MS = 450/);
  assert.match(media, /val artworkPresence = remember \{ Animatable\(0f\) \}/,
    'Artwork layer fades instead of appearing or disappearing in one frame');
  assert.match(media, /graphicsLayer \{ alpha = artworkPresence\.value \}/,
    'The whole artwork layer including its scrim fades so the wallpaper shows through');
  assert.match(media, /fadingArtwork\?\.let[\s\S]*shownArtwork\?\.let[\s\S]*Color\.Black\.copy\(alpha = 0\.45f\)/,
    'Outgoing and incoming covers stay layered under the same readability scrim while crossfading');
  assert.match(media, /1f - artworkSwap\.value/);
  assert.match(media, /artworkSwap\.value else 1f/);
  assert.match(media, /artworkPresence\.animateTo\(if \(next == null\) 0f else 1f, tween\(MEDIA_ARTWORK_FADE_MS\)\)/,
    'Restoring the original wallpaper fades the artwork layer out instead of cutting');
  assert.match(media, /val active = shownArtwork != null \|\| fadingArtwork != null/,
    'Root wallpaper locals stay active until the fade-out finishes');
  assert.match(media, /if \(shownArtwork == null && next != null\) \{\n\s+shownArtwork = next\n\s+artworkPresence\.snapTo\(1f\)/,
    'Entering a page shows the current cover at once; only cover changes crossfade');
});

test('floating edit toolbar stays opaque so press motion cannot scale page blur', () => {
  for (const [name, page] of [['shared', sources['CouiPage.kt']], ['native', native]]) {
    const slot = page.slice(page.indexOf('floatingToolbar = {'), page.indexOf('floatingToolbarPosition ='));
    assert.ok(slot.length > 0, name + ' floatingToolbar slot missing');
    assert.match(slot, /LocalMaterialBackdrop provides null/,
      name + ' floating edit toolbar must not blur the page under press scale');
  }
});

test('shared controller retains independent COUI dark and Monet palettes', () => {
  assert.match(theme, /CouiThemeMode\.Light -> ColorSchemeMode\.Light/);
  assert.match(theme, /CouiThemeMode\.Dark -> ColorSchemeMode\.Dark/);
  assert.match(theme, /if \(!preferences\.monetEnabled\)/);
  assert.match(theme, /ColorSchemeMode\.MonetDark/);
});
