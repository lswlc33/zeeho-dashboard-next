"""验证当前共享账号页面与 Android 宿主接线；不再引用已删除的旧 Android 页面。"""
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SHARED = ROOT / "app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui"
ANDROID = ROOT / "app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext"

def read(path):
    assert path.exists(), path
    return path.read_text(encoding="utf-8")

account = read(SHARED / "AccountPages.kt")
login_page = read(SHARED / "AndroidSecondaryAccountPage.kt")
phone_form = read(SHARED / "PhoneLoginForm.kt")
phone_session = read(SHARED / "PhoneLoginSession.kt")
host = read(ANDROID / "CouiMainActivity.kt")
phone_host = read(ANDROID / "AndroidPhoneLoginHostPort.kt")

# The account UI is commonMain and must remain platform neutral.
for name, source in [("AccountPages.kt", account), ("AndroidSecondaryAccountPage.kt", login_page), ("PhoneLoginForm.kt", phone_form), ("PhoneLoginSession.kt", phone_session)]:
    assert not re.search(r"^import (?:android|java)\.", source, re.MULTILINE), name + " must stay platform neutral"
for source_name, source in [("AccountPages.kt", account), ("AndroidSecondaryAccountPage.kt", login_page), ("PhoneLoginForm.kt", phone_form), ("PhoneLoginSession.kt", phone_session)]:
    assert source.count("{") == source.count("}"), source_name + " has unbalanced Kotlin braces"

assert "internal fun AccountsPage(" in account
assert "internal fun AddTokenPage(" in account and "AndroidSecondaryAddAccountPage(repository" in account
assert "rememberPhoneLoginSession(repository)" in login_page
assert "PhoneLoginForm(phoneLogin)" in login_page
assert "task.cancel(); phoneLogin.setActive(it == 1); tab = it" in login_page
assert "withTimeout(20_000)" in login_page
assert "KeyboardType.Phone" in phone_form
assert "onClick = session::fetchCaptcha" in phone_form
assert "PhoneLoginCaptchaWidget(picture, session.port, !session.busy, session::sendSms)" in phone_form
assert "onClick = session::login" in phone_form
assert "pageActive && !disposed && run == generation && phone == capturedPhone" in phone_session
assert "localCurrent() && identityCurrent(identity)" in phone_session
assert "request?.cancel()" in phone_session
assert "LocalPhoneLoginHostPort provides phoneLogin" in host
assert "class AndroidPhoneLoginHostPort" in phone_host
assert "suspend fun fetchCaptcha" in phone_host and "suspend fun sendSms" in phone_host and "suspend fun login" in phone_host
assert "private fun guard(owner: AppFeatureIdentity, isCurrent: () -> Boolean)" in phone_host
assert "if (!isCurrent() || !repository.featureIdentityCurrent(owner))" in phone_host
assert "isCurrent = { isCurrent() && repository.featureIdentityCurrent(owner) }" in phone_host
assert "val images = pool(2, 8, \"PhoneLoginImage\")" in phone_host

# Run the existing offline pure Kotlin contract against production strategy code.
result = subprocess.run(["node", str(ROOT / "test/coui-profile-shared-contract.mjs")], cwd=ROOT, text=True, capture_output=True, timeout=120)
print(result.stdout, end="")
print(result.stderr, end="")
assert result.returncode == 0, "共享 Kotlin 账号/资料策略契约失败"
print("Auth shared pages and Android host wiring: static checks passed; shared Kotlin contract executed.")
