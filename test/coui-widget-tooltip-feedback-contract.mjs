import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");
const page = read("../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidSystemWidgetPage.kt");
const en = read("../app-shell/composeApp/src/commonMain/composeResources/values/strings_feedback_widget_tips.xml");
const zh = read("../app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_feedback_widget_tips.xml");

test("localized tooltip icons expose an accessible tap and long-press target", () => {
  const keys = Array.from(en.matchAll(/<string name="([^"]+)"/g), (m) => m[1]);
  assert.deepEqual(Array.from(zh.matchAll(/<string name="([^"]+)"/g), (m) => m[1]), keys);
  assert.ok(page.includes("TooltipBox("));
  assert.ok(page.includes("enableUserInput = true"));
  assert.ok(page.includes("Modifier.semantics { contentDescription = description }"));
  assert.ok(page.includes("Icon(COUIIcons.Info, null"));
  for (const key of ["asp_cws_scope_help", "feedback_widget_tips_preview_help", "asp_cws_stats_help", "asp_cws_vehicle_help"]) {
    assert.ok(page.includes("WidgetInfoTooltip(Res.string." + key + ")"));
  }
});

test("widget studio keeps privacy, unknown values and simulated data visible without retired groups", () => {
  assert.doesNotMatch(page, /widget\.pin|asp_cws_(?:add|pin|wallpaper)|feedback_widget_tips_wallpaper/);
  assert.ok(page.includes("feedback_widget_tips_preview_summary"));
  assert.ok(page.includes("feedback_widget_tips_unknown_summary"));
  assert.ok(page.includes('session.run("widget.reset"'));
  assert.ok(page.includes('when (result.systemText("source"))'));
  assert.match(page, /"sample" -> true\s+"snapshot" -> false\s+else -> return@protect/);
  for (const key of ["sys_panel_preview_sample", "asp_cws_snapshot_at", "asp_cws_preview_charging", "asp_cws_preview_daily", "asp_cws_preview_stale"]) {
    assert.ok(page.includes("Res.string." + key));
  }
  assert.ok(page.includes("systemTime(preview.updatedAt)"));
});

test("focus and configuration gate preview reads; stale work cannot finish a newer request", () => {
  assert.ok(page.includes("remember(session, widget) { mutableStateOf(WidgetPreviewState<NativePreview>()) }"));
  assert.ok(page.includes("LaunchedEffect(session, widget, previewKey, windowFocused, ready, refresh)"));
  assert.ok(page.includes("if (!windowFocused || !ready || session.busy) return@LaunchedEffect"));
  assert.match(page, /fun refreshStudio\(\) \{\s*if \(session.busy\) return\s*session.refresh\(\)\s*refresh\+\+/);
  assert.ok(page.includes("if (windowFocused && session.loaded) refreshStudio()"));
  assert.ok(page.includes("val request = ++generation"));
  assert.match(page, /currentCoroutineContext\(\).ensureActive\(\)[\s\S]*?request == generation && session.identity.matches[\s\S]*?previewState.acceptRead\(id, previewKey/);
  assert.match(page, /finally \{\s*if \(request == generation\) \{[\s\S]*?previewState.finishRead\(id, previewKey\)/);
  assert.ok(page.includes("previewState.snapshotFor(id, previewKey)"));
  assert.ok(page.includes("CircularProgressIndicator(size = 22.dp)"));
  assert.ok(!page.includes("preview = null"));
});
