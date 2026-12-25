import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const shared = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const sources = Object.fromEntries(await Promise.all(['CouiPage.kt', 'CouiBlur.kt', 'MediaHomeSurface.kt', 'VehicleLinkEntry.kt'].map(async name =>
  [name, await readFile(new URL(name, shared), 'utf8')])));
const native = await readFile(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPage.kt', import.meta.url), 'utf8');
const theme = await readFile(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/CouiTheme.kt', import.meta.url), 'utf8');

test('shared scaffold, bars and backdrop use COUI grouped-page surface like native', () => {
  const page = sources['CouiPage.kt'];
  assert.match(page, /containerColor = if \(transparentBackground\) Color\.Transparent else COUITheme\.colorScheme\.backgroundWithCard/);
  assert.match(page, /else colors\.backgroundWithCard/);
  assert.match(page, /baseColor = if \(artworkBackgroundActive\) Color\.Transparent else colors\.backgroundWithCard/);
  assert.doesNotMatch(page, /artworkBackgroundActive[\s\S]*progressiveTextureBlur/,
    'Artwork top bars use the COUI glow and do not sample an incomplete full-size progressive layer');
  assert.match(sources['CouiBlur.kt'], /!LocalMediaRootWallpaper\.current[\s\S]*progressiveTextureBlur/,
    'Wallpaper navigation bars skip the incomplete bottom progressive layer');
  assert.match(sources['CouiBlur.kt'], /val background = COUITheme\.colorScheme\.backgroundWithCard/);
  assert.match(native, /else colors\.backgroundWithCard/);
});

test('wallpaper and translucent home cards resolve against COUI grouped-page/card tokens', () => {
  const media = sources['MediaHomeSurface.kt'];
  assert.match(media, /background\(COUITheme\.colorScheme\.backgroundWithCard\)/);
  assert.match(media, /defaultColor\.compositeOver\(COUITheme\.colorScheme\.backgroundWithCard\)/);
  assert.match(media, /CardDefaults\.defaultColors\(\)/);
  assert.doesNotMatch(media, /Color\(0x[0-9A-Fa-f]{6,8}\)/);
  const vehicleLink = sources['VehicleLinkEntry.kt'];
  assert.match(vehicleLink, /mediaHomeSurfaceBackground\([\s\S]*surfaceAlpha = if \(LocalMediaRootWallpaper\.current\) 0\.42f else null/,
    'vehicle link tiles use the wallpaper surface instead of an opaque theme card');
});

test('shared controller retains independent COUI dark and Monet palettes', () => {
  assert.match(theme, /CouiThemeMode\.Light -> ColorSchemeMode\.Light/);
  assert.match(theme, /CouiThemeMode\.Dark -> ColorSchemeMode\.Dark/);
  assert.match(theme, /if \(!preferences\.monetEnabled\)/);
  assert.match(theme, /ColorSchemeMode\.MonetDark/);
});
