// 闪屏 / 加载期重组回归的源码契约；不覆盖真机渲染或帧统计。
// 运行：node --test test/coui-flash-free-ui-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const android = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const res = 'app-shell/webnext/src/main/res/';

test('launcher window background follows the resolved lightness instead of the light default', async () => {
  const [light, night, host] = await Promise.all([
    read(res + 'values/coui_theme.xml'),
    read(res + 'values-night/coui_theme.xml'),
    read(android + 'CouiMainActivity.kt'),
  ]);
  // 启动窗口在首帧之前由系统主题绘制；缺少 windowBackground 时 Theme.Material.Light 会先画浅底。
  assert.match(light, /Theme\.ZeehoCoui[\s\S]*android:windowBackground">@color\/page_light/,
    '浅色启动窗口必须显式使用页面底色');
  assert.ok(night.includes('<style name="Theme.ZeehoCoui" parent="android:style/Theme.Material.NoActionBar">'),
    '深色系统必须有 Theme.ZeehoCoui 的 night 覆盖，否则深色主题仍白闪');
  assert.match(night, /android:windowBackground">@color\/page_dark/, '深色启动窗口用深底色');
  // 应用内固定主题可以跟系统相反，XML 的 night 资源兜不住，必须跟随已解析主题改写窗口底色。
  assert.match(host, /window\.setBackgroundDrawable\([\s\S]{0,160}page_dark[\s\S]{0,40}page_light/,
    '宿主必须在主题解析后把窗口底色换成对应深浅，避免返回子页时闪浅底');
});

test('the resolved lightness callback is not an effect key', async () => {
  const app = await read(ui + 'ZeehoCouiApp.kt');
  // onDarkChanged 通常是方法引用，每次宿主内容重组都会换身份；当成 key 会反复 enableEdgeToEdge。
  assert.doesNotMatch(app, /DisposableEffect\(theme, onDarkChanged, dark\)/,
    '不能把不稳定回调当作 DisposableEffect 的 key');
  assert.ok(app.includes('DisposableEffect(theme, dark)') && app.includes('rememberUpdatedState(onDarkChanged)'),
    '只按主题与深浅重跑，回调用 rememberUpdatedState 读取最新值');
});

test('skeleton pulses are read in the draw pass, not in composition', async () => {
  const [home, port] = await Promise.all([read(ui + 'HomePageHost.kt'), read(ui + 'VehicleSettingsPortPage.kt')]);
  for (const [name, source] of [['HomePageHost.kt', home], ['VehicleSettingsPortPage.kt', port]]) {
    assert.doesNotMatch(source, /val alpha by transition\.animateFloat/,
      name + ' 的骨架呼吸不能在组合里读，否则整块骨架每帧重组');
    assert.ok(source.includes('drawBehind { drawRect('), name + ' 必须在绘制阶段取透明度');
  }
  assert.ok(home.includes('skeletonFill(shimmerAlpha)'), '首页骨架复用绘制期透明度');
  assert.ok(port.includes('settingsSkeletonFill(shimmerAlpha)'), '设置页骨架复用绘制期透明度');
});

test('the settings catalogue projection is remembered over its real inputs', async () => {
  const port = await read(ui + 'VehicleSettingsPortPage.kt');
  assert.match(port, /remember\(settingsContext, liveSnapshot, text\)\s*\{\s*CouiVehicleSettingResolver\.resolvePage\(/,
    '常驻 pager 的设置页必须缓存目录投影，避免每次无关重组重新过滤排序整本目录');
});
