import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");
const page = read("../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidSystemWidgetPage.kt");
const editor = read("../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SystemSurfaceStudio.kt");
const apple = read("../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SystemSurfacesPage.kt");

test("both editors use one grouped picker with no tooltip or retired settings", () => {
  for (const source of [page, editor, apple]) {
    assert.doesNotMatch(source, /WidgetInfoTooltip|COUIIcons[.]Info|TooltipBox|feedback_widget_tips_|asp_cws_\w+_help/);
    assert.doesNotMatch(source, /statsHidden|showTime|showName|timeMode|widget_show_|asp_cws_time_/);
  }
  for (const source of [page, apple]) assert.ok(source.includes("WidgetTargetPicker("));
  assert.match(editor, /OverlayDropdownPreference[(]title = stringResource[(]Res.string.asp_cws_target[)].*?entries = listOf[(].*?DropdownEntry[(]title = stringResource[(]Res.string.asp_cws_global[)].*?DropdownEntry[(]title = stringResource[(]Res.string.widget_studio_added[)]/s);
  assert.ok(editor.includes("widget_studio_added_unknown"));
  assert.ok(editor.includes("widget_studio_added_empty"));
  assert.ok(editor.includes("widget_studio_shared_size"));
  assert.ok(apple.includes("controller.installedWidgetFamilies()"));
  assert.ok(apple.includes("it.family in active"));
});

test("widget studio keeps stale and simulated data visible without retired groups", () => {
  assert.doesNotMatch(page, /widget[.]pin|asp_cws_(?:add|pin|wallpaper)/);
  assert.ok(page.includes('session.run("widget.reset"'));
  assert.ok(page.includes('when (result.systemText("source"))'));
  assert.match(page, /"sample" -> true\s+"snapshot" -> false\s+else -> return@protect/);
  for (const key of ["sys_panel_preview_sample", "asp_cws_snapshot_at", "asp_cws_preview_charging", "asp_cws_preview_daily", "asp_cws_preview_stale"]) {
    assert.ok((page + editor).includes("Res.string." + key));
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
