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
  for (const suffix of ["global_help", "preview_help", "stats_help", "wallpaper_help"]) {
    assert.ok(page.includes("WidgetInfoTooltip(Res.string.feedback_widget_tips_" + suffix + ")"));
  }
});

test("required launcher, privacy, and unknown-data responsibility stays visible", () => {
  assert.ok(page.includes("summary = stringResource(Res.string.asp_cws_pin_hint)"));
  assert.ok(page.includes("feedback_widget_tips_preview_summary"));
  assert.ok(page.includes("feedback_widget_tips_unknown_summary"));
  assert.ok(page.includes("feedback_widget_tips_wallpaper_summary"));
  assert.ok(page.includes('session.run("widget.pin"'));
  assert.ok(page.includes('session.run("widget.reset"'));
});

test("focus gates preview reads without clearing the retained snapshot", () => {
  assert.ok(page.includes("if (windowFocused) requestPreview() else previewJob?.cancel()"));
  assert.ok(page.includes("previewState = previewState.finishRead(target, requested)"));
  assert.ok(page.includes("CircularProgressIndicator(size = 22.dp)"));
  assert.ok(!page.includes("preview = null"));
});
