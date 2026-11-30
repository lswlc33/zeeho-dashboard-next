package io.github.lswlc33.zeehowebnext

// Synthetic in-memory identities only. No Android runtime, account store or network.
fun main() {
    val prefix = CouiShortcutCommands.PREFIX
    for (name in listOf("find", "horn", "lock_control", "seat", "lock", "unlock")) check(CouiShortcutCommands.parse(prefix + name) == name)
    for (bad in listOf(null, "", "lock", prefix + "seat?vin=synthetic", prefix + "unknown")) check(CouiShortcutCommands.parse(bad) == null)
    check(CouiShortcutCommands.control("find") == "horn")
    check(CouiShortcutCommands.control("horn") == "loud")
    check(CouiShortcutCommands.control("lock_control") == null)
    check(CouiShortcutCommands.lockAction() == null)
    for (v in listOf(null, "", "unknown", "null", "2", "offline")) check(CouiShortcutCommands.lockAction(v) == null)
    for (v in listOf("1", "true", "TRUE")) check(CouiShortcutCommands.lockAction(v) == "unlock")
    for (v in listOf("0", "false", "FALSE")) check(CouiShortcutCommands.lockAction(v) == "lock")
    check(CouiShortcutCommands.lockAction("1", "0") == null)
    check(CouiShortcutCommands.lockAction("true", "false") == null)
    check(CouiShortcutCommands.lockAction("1", "true") == "unlock")
    check(CouiShortcutCommands.lockObservationFresh(100, 60_100))
    check(!CouiShortcutCommands.lockObservationFresh(100, 60_101))
    check(!CouiShortcutCommands.lockObservationFresh(100, 99))
    check(!CouiShortcutCommands.lockObservationFresh(0, 100))
    val identity = listOf("synthetic-account-epoch", "synthetic-owner", "synthetic-vehicle")
    val changed = listOf("new-epoch", "synthetic-owner", "other-vehicle")
    val cold = CouiShortcutRequest("find")
    check(!cold.confirm("horn", identity)) // Cold request cannot act until account/vehicle binding.
    check(cold.bind(identity)); check(cold.confirm("horn", identity))
    check(!cold.confirm("horn", identity)) // Double click is one-use.
    check(cold.matches(identity)); cold.cancel(); check(!cold.matches(identity))
    check(!cold.bind(identity)); check(!cold.confirm("horn", identity)) // Background/re-entry cannot revive.
    val warm = CouiShortcutRequest("seat")
    check(warm.bind(identity)); check(!warm.confirm("seat", changed)); check(!warm.confirm("lock", identity))
    check(warm.confirm("seat", identity)); warm.cancel()
    val switched = CouiShortcutRequest("horn")
    check(switched.bind(identity)); check(!switched.bind(changed)); check(!switched.confirm("loud", identity))
    val replaced = CouiShortcutRequest("lock_control")
    var cancellations = 0; replaced.onCancel = { cancellations++ }
    check(replaced.bind(identity)); replaced.cancel(); replaced.cancel()
    check(cancellations == 1); check(!replaced.confirm("unlock", identity))
    for (command in listOf("lock", "unlock")) {
        val toggle = CouiShortcutRequest("lock_control")
        check(toggle.bind(identity)); check(!toggle.confirm("horn", identity))
        check(toggle.confirm(command, identity)); check(!toggle.confirm(command, identity))
    }
    println("PASS shortcut allowlist, exact existing semantics, unknown lock, cold/warm binding, identity switch, cancellation and one-use confirmation")
}
