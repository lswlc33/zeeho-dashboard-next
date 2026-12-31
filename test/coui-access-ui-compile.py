"""验证当前共享设备访问页面与 Android host wiring；不引用已删除的旧页面。"""
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SHARED = ROOT / "app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui"
ANDROID = ROOT / "app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext"

def read(path):
    assert path.exists(), path
    return path.read_text(encoding="utf-8")

access = read(SHARED / "AndroidDeviceAccessPages.kt")
routes = read(SHARED / "SharedAndroidRoutes.kt")
catalog = read(SHARED / "AndroidSecondaryCatalogPage.kt")
host = read(ANDROID / "CouiMainActivity.kt")
device_host = read(ANDROID / "AndroidDeviceHostPort.kt") if (ANDROID / "AndroidDeviceHostPort.kt").exists() else ""

for name, source in [("AndroidDeviceAccessPages.kt", access), ("SharedAndroidRoutes.kt", routes), ("AndroidSecondaryCatalogPage.kt", catalog)]:
    assert not re.search(r"^import (?:android|java)\.", source, re.MULTILINE), name + " must stay platform neutral"
    assert source.count("{") == source.count("}"), name + " has unbalanced Kotlin braces"

assert "AndroidDeviceSharePage(" in access
assert "AndroidDeviceNfcPage(" in access
assert "AndroidDevicePage(" in routes
assert "vehicle_share" in routes and "vehicle_nfc" in routes
assert "LocalAndroidDeviceCloud.current" in access
assert "Phone" in access and "positioning" in access and "rideHistory" in access
assert "LocalDeviceHostPort provides device" in host or "rememberAndroidDeviceHostPort" in host
if device_host:
    assert "DeviceHostPort" in device_host
    assert "featureIdentityCurrent" in device_host or "captureFeatureIdentity" in device_host

result = subprocess.run(["node", str(ROOT / "test/coui-profile-shared-contract.mjs")], cwd=ROOT, text=True, capture_output=True, timeout=120)
print(result.stdout, end="")
print(result.stderr, end="")
assert result.returncode == 0, "共享 Kotlin 契约失败"
print("Access shared pages and Android host wiring: static checks passed; shared Kotlin contract executed.")
