// Read-only contract for the profile/social, sign-in, mall and vehicle-picker polish requested after the 0.26.2 log-card build.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const common = 'app-shell/composeApp/src/commonMain/';
const read = relative => readFileSync(source(relative), 'utf8');
const profile = read(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfilePage.kt');
const sheet = read(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt');
const mall = read(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaMall.kt');
const home = read(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/HomePageHost.kt');
const strings = (file, locale) => Object.fromEntries([...read(common + 'composeResources/' + locale + '/' + file).matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)].map(m => [m[1], m[2]]));

// 我的页：标题保持“SVIP：昵称”纯文字；等级标签 + 成长值 + 签名整块可点进成长中心。
const card = profile.slice(profile.indexOf('private fun ProfileUserCard('), profile.indexOf('private fun ProfileRideCard('));
assert.match(card, /TagView\(stringResource\(Res\.string\.profile_shared_level_tag, growth\.level\)[\s\S]*?textSize = 11\.dp/);
assert.match(card, /Text\(stringResource\(Res\.string\.profile_shared_svip_name, nickname\), style = COUITheme\.textStyles\.headlineS/);
assert.match(card, /Column\(Modifier\.fillMaxWidth\(\)\.clickable\(enabled = !readOnly, onClick = onGrowthClick\)[\s\S]*?profile_shared_level_tag[\s\S]*?profile_shared_growth_points, growth\.value[\s\S]*?user\.signature/);
assert.doesNotMatch(profile, /profile_shared_svip_tag|profile_shared_growth_summary/);
for (const [key, zh, en] of [
  ['profile_shared_points', '积分商城', 'Points mall'], ['profile_shared_sign_days', '签到日历', 'Sign-in calendar'],
  ['profile_shared_badges', '我的徽章', 'My badges'], ['profile_shared_svip_name', 'SVIP：%1$s', 'SVIP: %1$s'],
  ['profile_shared_level_tag', 'LV%1$s', 'LV%1$s'], ['profile_shared_growth_points', '成长值 %1$s', 'Growth %1$s'],
]) {
  assert.equal(strings('strings_profile_shared.xml', 'values-zh')[key], zh, key);
  assert.equal(strings('strings_profile_shared.xml', 'values')[key], en, key);
}
assert.match(card, /ProfileCell\(stringResource\(Res\.string\.profile_shared_points\), user\.points/);

// 帖子/文章：头像与图片走有界的媒体解码器（CDN URL 没有扩展名），单图放大，详情按原图比例通栏。
assert.doesNotMatch(sheet, /ProfileSocialImageHost|loadProfileSocialImage|HomeVehicleImageCache/);
assert.match(sheet, /val single = pictures\.size == 1/);
assert.match(sheet, /if \(single\) Modifier\.fillMaxWidth\(0\.72f\) else Modifier\.size\(72\.dp\)/);
assert.match(sheet, /ContentScale\.Crop, fitWidth = true\)/);
assert.match(sheet, /Modifier\.aspectRatio\(ratio\)/);
assert.doesNotMatch(sheet, /height\(300\.dp\)|ContentScale\.Fit\)/);

// 签到页：紧凑统计、按周色带和内嵌图例。
const signin = sheet.slice(sheet.indexOf('private fun ProfileSigninSection('), sheet.indexOf('private fun ProfileGreenSection('));
assert.match(signin, /profile_social_signin_streak[\s\S]*profile_social_signin_signed_days[\s\S]*profile_social_signin_month_points/);
assert.equal((signin.match(/Card\(Modifier\.fillMaxWidth\(\)\.padding\(horizontal = 12\.dp\)\)/g) || []).length, 2, 'summary and calendar only');
assert.match(signin, /profile_social_signin_weekdays[\s\S]*weeks\.forEach[\s\S]*FlowRow/);
assert.match(signin, /cell\.joinsStart[\s\S]*cell\.joinsEnd[\s\S]*drawRoundRect[\s\S]*CornerRadius\(radius\)/);
assert.match(signin, /drawCircle\(colors\.containerYellow, radius, center\)/);
assert.match(signin, /drawCircle\(colors\.labelTheme, outer - stroke \/ 2, center/);
assert.match(signin, /clearAndSetSemantics \{ contentDescription = description \}/);
assert.doesNotMatch(sheet, /padding\(bottom = 16\.dp\)\) \{/);

// 积分商城：页面内不再有购物车入口，分类栏去掉左右留白。
assert.doesNotMatch(mall, /ArrowPreference\(title = stringResource\(Res\.string\.media_cmall_cart\)/);
assert.match(mall, /FloatingEditToolbarItem\(onClick = \{ push\(MallScreen\.Cart\) \}[\s\S]*?media_cmall_cart/);
assert.match(mall, /modifier = Modifier\.fillMaxWidth\(\)\.padding\(bottom = 10\.dp\)\)\n                \}\n                if \(current\.screen == MallScreen\.MyOrders\)/);

// 选择车辆：固件模式作为独立设置组，按车辆记住（wsVehicles）。
assert.match(home, /PreferenceCategory\(title = stringResource\(Res\.string\.home_firmware_mode\)\)/);
assert.match(home, /SegmentButton\(items = listOf\(stringResource\(Res\.string\.home_stock\), stringResource\(Res\.string\.home_ws\)\),\n\s*selectedIndex = if \(ws\) 1 else 0, modifier = Modifier\.fillMaxWidth\(\)\.padding\(horizontal = 20\.dp\)/);
assert.doesNotMatch(home, /home_firmware,/);
const homeZh = strings('strings_home_firmware.xml', 'values-zh'), homeEn = strings('strings_home_firmware.xml', 'values');
assert.equal(homeZh.home_firmware_mode, '固件模式切换');
assert.equal(homeZh.home_ws_hint, '适配第三方定制固件，启用附加功能。');
assert.ok(homeEn.home_firmware_mode && homeEn.home_ws_hint && !('home_firmware' in homeZh) && !('home_firmware' in homeEn));
assert.deepEqual(Object.keys(homeZh), Object.keys(homeEn));
console.log('PASS profile polish: membership tags, CDN social images, merged sign-in card, mall cart entry removed, firmware mode group');