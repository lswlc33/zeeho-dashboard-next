package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppAccount
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountLabelTest {
    private val account = AppAccount("fixture-account", "synthetic-token", "fixture-user")

    private fun reply(json: String) = AppReply(ok = true, data = Json.parseToJsonElement(json))

    @Test
    fun settingsAccountLabelUsesVerifiedCurrentProfileNicknameWhenStoredNamesAreBlank() {
        val state = AppState(
            accounts = listOf(account),
            currentAccountId = account.id,
            responses = mapOf("profile:user_info" to reply("""{"data":{"userInfo":{"userId":"fixture-user","nickName":"清风"}}}""")),
        )

        assertEquals("清风", accountNameForLabel(state, account.id))
    }

    @Test
    fun confirmedNicknameOverridesLegacyAccountNumberAndStoredName() {
        val response = reply("""{"uid":"fixture-user","nickName":"云舟"}""")
        val state = AppState(
            accounts = listOf(account.copy(name = "账号1", confirmedName = "已确认名称")),
            currentAccountId = account.id,
            responses = mapOf("profile:user_info" to response),
        )

        assertEquals("已确认名称", accountNameForLabel(state, account.id))
        assertEquals("旧备注", accountNameForLabel(state.copy(accounts = listOf(account.copy(name = "旧备注", confirmedName = "")), responses = emptyMap()), account.id))
        assertEquals("云舟", accountNameForLabel(state.copy(accounts = listOf(account.copy(name = "账号1", confirmedName = ""))), account.id))
    }

    @Test
    fun profileNicknameIsNotBorrowedAcrossAccountOrUid() {
        val other = AppAccount("fixture-other", "other-token", "other-user")
        val state = AppState(
            accounts = listOf(account, other),
            currentAccountId = account.id,
            responses = mapOf("profile:user_info" to reply("""{"uid":"fixture-user","nickname":"当前昵称"}""")),
        )

        assertNull(accountNameForLabel(state.copy(currentAccountId = other.id), other.id))
        assertNull(accountNameForLabel(state.copy(responses = mapOf("profile:user_info" to reply("""{"uid":"other-user","nickname":"错配昵称"}"""))), account.id))
    }
}
