"""共享 Android system/background/notification contract; static source and bilingual resource checks."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
UI = ROOT / "app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui"
RES = ROOT / "app-shell/composeApp/src/commonMain/composeResources"
page = (UI / "AndroidSystemPage.kt").read_text(encoding="utf-8")
background = (UI / "BackgroundProtectionPage.kt").read_text(encoding="utf-8")
widgets = (UI / "AndroidSystemWidgetPage.kt").read_text(encoding="utf-8")
history = (UI / "NotificationHistoryPage.kt").read_text(encoding="utf-8")

assert "androidSystemRoutes" in page and "background" in page and "notifications" in page
assert "route == \"background\" -> BackgroundProtectionPage" in page
assert "route == \"notifications\" -> AndroidNotificationsPage" in page
assert "route == \"notification_history\" -> AndroidNotificationHistoryPage" in page
assert "route == \"widgets\" -> AndroidSystemWidgetsPage" in page
assert "notification_permission" in page and "notification_history" in page and "notification_groups" in page
assert "androidNotificationGroups.forEach" in page
assert "session.run(\"notification.set\"" in page and "settings.notifications" in page
assert "BackgroundProtectionPage(" in background and "AndroidSystemSession(port, identity, \"background\"" in background
assert "LocalWindowInfo.current.isWindowFocused" in background and "LaunchedEffect(session, focused)" in background
assert "while (isActive)" in background and "delay(3_000)" in background
assert "session.run(\"background.set\"" in background and "session.run(\"settings.battery\"" in background
assert "session.run(\"settings.notifications\"" in background and "session.run(\"settings.autostart\"" in background
assert "confirmation = \"root.request\"" in background and "session.run(action" in background
assert "requestPermissions" not in background and "permission.launch" not in background
assert "AndroidSystemWidgetsPage(" in widgets and "rememberAndroidSystemSession(\"widgets\"" in widgets
assert "listOf(Res.string.asp_cs_widget_dark_system" in widgets
assert "widget_preview" in widgets and "widget.reset" in widgets and "widget.set" in widgets
assert "AndroidNotificationHistoryPage(" in history and "projectNotificationHistory" in history
assert "NotificationHistoryLoadState.Loading" in history and "NotificationHistoryLoadState.Error" in history
assert "NotificationHistoryLoadState.Empty" in history and "NotificationHistoryLoadState.Content" in history
assert "entry.reason" in history and "formatHomeLocalDateTime" in history
for locale in ("values", "values-zh"):
    files = list((RES / locale).glob("*.xml"))
    assert files, f"missing shared resources: {locale}"
    keys = []
    for resource in files:
        root = ET.parse(resource).getroot()
        keys.extend(row.attrib["name"] for row in root if row.tag == "string")
    assert len(keys) == len(set(keys)), f"duplicate shared resource key: {locale}"
assert (RES / "values" / "strings_system_parity.xml").exists() and (RES / "values-zh" / "strings_system_parity.xml").exists()
assert "asp_cbs_notifications_title" in (RES / "values" / "strings_system_parity.xml").read_text(encoding="utf-8")
assert "bg_feedback_title" in (RES / "values" / "strings_background_feedback.xml").read_text(encoding="utf-8")
print("PASS shared system routes, separated background/notifications, widget route, history projection, and bilingual resources")
print("Boundary: static commonMain contract; host capability/permission behavior requires platform/device validation.")
