// 首装入口静态装配约束；验证当前共享 Dashboard/Profile 接线，不依赖已删除的旧页面。
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('..', import.meta.url));
const read = relative => readFileSync(new URL(relative, import.meta.url), 'utf8');
const dashboard = read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/DashboardPages.kt');
const host = read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt');
const avatar = read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileAvatar.kt');
const topBar = read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedCommonTopBar.kt');
const checks = [
  [dashboard, 'val emptyAccount = state.accountsLoaded && state.accounts.isEmpty()'],
  [dashboard, 'if (emptyAccount) {'],
  [dashboard, 'IconButton(onClick = { bar.settings = true })'],
  [dashboard, 'SharedProfileHost(state = state'],
  [dashboard, 'onAppSettings = { bar.settings = true }'],
  [host, 'val preview = profileFirstRunPreview('],
  [host, 'val model = preview ?: profileModelFromResponses('],
  [host, 'avatar = avatar ?: { avatarModifier -> ProfileRemoteAvatar(identity, account != null,'],
  [host, 'androidFeaturesAvailable = androidFeaturesAvailable'],
  [host, 'onRefresh = if (onRefresh != null || repository != null)'],
  [avatar, 'identityCurrent = rememberUpdatedState(hasAccount && repository?.featureIdentityCurrent(identity) == true)'],
  [avatar, 'shouldRequest = !hasImage && focused && identityCurrent && url.isNotBlank()'],
  [avatar, 'if (!requestPolicy.shouldRequest || client == null) return@LaunchedEffect'],
  [avatar, 'fun current() = requestActive.value && repository?.featureIdentityCurrent(identity) == true'],
  [avatar, 'bytes.fill(0)'],
  [topBar, 'show = bar.settings'],
  [topBar, 'onDismissFinished = {'],
  [topBar, 'pendingRoute = "accounts"; onDismiss()'],
];
for (const [source, expected] of checks) assert.ok(source.includes(expected), 'Missing current shared wiring: ' + expected);
assert.doesNotMatch(dashboard + host + avatar, /CouiDashboard|CouiAppSettingsSheet|LocalCouiMarketInbox/);
console.log('First-run shared Dashboard/Profile wiring: ' + checks.length + ' checks passed');
