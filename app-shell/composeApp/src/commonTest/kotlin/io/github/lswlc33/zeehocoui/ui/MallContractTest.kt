package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.MallHostPort
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic contracts only: these tests never contact the service or create real orders. */
@OptIn(ExperimentalCoroutinesApi::class)
class MallContractTest {
    private fun json(value: String) = Json.parseToJsonElement(value)
    private fun address() = MallAddress("", "Synthetic recipient", "12345678901", "110000", "110100", "110101", "Synthetic street", false)
    private fun fixture(platform: SyntheticPlatform, wire: SyntheticTransport) =
        AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(true))), platform, wire)
    private class Journal : MallHostPort {
        override val durableWrites = true
        val values = mutableMapOf<Pair<String, String>, String>()
        var reservations = 0
        override suspend fun pending(owner: String, slot: String) = values[owner to slot]
        override suspend fun reserve(owner: String, slot: String, expected: String): Boolean {
            if (values.keys.any { it.first == owner }) return false
            values[owner to slot] = expected; reservations++; return true
        }
        override suspend fun clear(owner: String, slot: String): Boolean { values.remove(owner to slot); return true }
    }
    @Test fun missingPricesAndLimitsNeverAuthorizePurchaseOrBecomeZero() {
        val price = MallContract.price(json("{}") as JsonObject)
        assertNull(price.cash); assertNull(price.integral)
        assertNull(MallContract.maximum(10, null, null, null))
        assertNull(MallContract.maximum(10, 1, 2, null))
        assertEquals(2, MallContract.maximum(10, 1, 2, 3))
        assertEquals(10, MallContract.maximum(10, 0, null, null))
        assertEquals("9007199254740993.01", MallContract.number("9007199254740993.0100").content)
        assertNull(MallContract.decimal("NaN")); assertNull(MallContract.decimal("-1"))
    }
    @Test fun quoteRejectsDifferentSkuAndQuantityAndPreservesDecimalAmounts() {
        val lines = listOf(MallOrderLine("11", "Synthetic product", "22", 2))
        val quote = """{"cashTotalAmount":0.10,"integralTotalAmount":20,"cashAmount":0.01,"integralAmount":20,"shippingCost":0,"couponDiscount":0,"integralDiscount":0,"orderDetail":[{"productId":"11","skuId":"22","productQuantity":2}]}"""
        assertEquals("0.01", MallContract.quote(json(quote), lines).cash)
        assertFails { MallContract.quote(json(quote.replace("\"productQuantity\":2", "\"productQuantity\":1")), lines) }
        assertFails { MallContract.quote(json(quote.replace("\"skuId\":\"22\"", "\"skuId\":\"99\"")), lines) }
        val body = MallContract.createOrder(lines, address().copy(id = "33"), MallContract.quote(json(quote), lines))
        assertEquals("0.01", body["cashAmount"]?.jsonPrimitive?.content)
        assertFalse(body["cashAmount"]!!.jsonPrimitive.isString)
    }
    @Test fun addressPayloadUsesNumericUuidAndServiceRegionCodes() {
        val body = MallContract.addressBody(address())
        assertEquals(JsonPrimitive(0), body["uuid"])
        assertEquals(JsonPrimitive("110101"), body["region"])
        assertFails { MallContract.addressBody(address().copy(region = "District name")) }
        assertFails { MallContract.addressBody(address().copy(id = "not-numeric")) }
        assertEquals(MallOrderState.Uncommented, MallContract.orderState("3", receipt = "synthetic-time"))
    }
    @Test fun addressReviewDoesNotWriteAndDismissalConsumesNoTicket() = runTest {
        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
        repository.load()
        wire.handler = { request -> if (request.endpointId == "mall_addresses") AppReply(true, "10000", data = JsonArray(emptyList()), http = 200) else wire.reply(request) }
        val journal = Journal(); val session = MallSession(repository, journal, this)
        session.offerSave(address()); advanceUntilIdle()
        assertNotNull(session.review)
        assertTrue(wire.requests.all { it.endpointId == "mall_addresses" })
        assertEquals(0, journal.reservations)
        session.dismissReview(); session.confirmReview(); advanceUntilIdle()
        assertTrue(wire.requests.none { it.endpointId == "mall_address_save" })
        session.close()
    }
    @Test fun uncertainAddressWriteRemainsReservedAndCannotRepeatAcrossSessionReopen() = runTest {
        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
        repository.load()
        wire.handler = { request -> when (request.endpointId) {
            "mall_addresses" -> AppReply(true, "10000", data = JsonArray(emptyList()), http = 200)
            "mall_address_save" -> AppReply(false, "", http = 0)
            else -> wire.reply(request)
        } }
        val journal = Journal(); val session = MallSession(repository, journal, this)
        session.offerSave(address()); advanceUntilIdle(); session.confirmReview(); advanceUntilIdle()
        assertEquals(1, wire.requests.count { it.endpointId == "mall_address_save" })
        assertTrue(session.writeUncertain); assertNotNull(journal.pending(syntheticA.id, "address")); session.close()
        val reopened = MallSession(repository, journal, this)
        reopened.offerSave(address()); advanceUntilIdle()
        assertNull(reopened.review); assertEquals(1, wire.requests.count { it.endpointId == "mall_address_save" })
        reopened.close()
    }
    @Test fun expiredConfirmationNeverSendsOrLeavesPendingWriteBlock() = runTest {
        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
        repository.load()
        wire.handler = { request -> if (request.endpointId == "mall_addresses") AppReply(true, "10000", data = JsonArray(emptyList()), http = 200) else wire.reply(request) }
        val journal = Journal(); val session = MallSession(repository, journal, this)
        session.offerSave(address()); advanceUntilIdle(); assertNotNull(session.review)
        platform.now += 120_000
        session.confirmReview(); advanceUntilIdle()
        assertTrue(wire.requests.none { it.endpointId == "mall_address_save" })
        assertNull(journal.pending(syntheticA.id, "address")); assertFalse(session.writeUncertain)
        session.offerSave(address()); advanceUntilIdle(); assertNotNull(session.review)
        session.close()
    }
    @Test fun lateReadAfterIdentityChangeCannotPublishOldAddresses() = runTest {
        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
        repository.load()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        wire.handler = { request -> if (request.endpointId == "mall_addresses") {
            entered.complete(Unit); release.await(); AppReply(true, "10000", data = JsonArray(emptyList()), http = 200)
        } else wire.reply(request) }
        val session = MallSession(repository, Journal(), this)
        session.addresses(); entered.await(); repository.selectAccount(syntheticB.id); release.complete(Unit); advanceUntilIdle()
        assertNull(session.addresses); assertFalse(session.current()); session.close()
    }

    private fun orderFixtureReply(request: AppRequest, rejected: AppReply): AppReply {
        val data = when (request.endpointId) {
            "mall_order_create" -> return rejected
            "mall_addresses" -> json("""[{"uuid":"33","receiveName":"Synthetic recipient","receivePhone":"12345678901","province":"110000","city":"110100","region":"110101","detailAddress":"Synthetic street","defaultFlag":"1"}]""")
            "integral_total" -> json("""{"availableIntegralTotal":100,"uuid":"44"}""")
            "mall_cart_count" -> JsonPrimitive(0)
            "mall_detail" -> json("""{"uuid":"11","productName":"Synthetic product"}""")
            "mall_skus" -> json("""{"productId":"11","saleFlag":"1","buyLimitType":0,"voList":[{"uuid":"22","stock":10}]}""")
            "mall_order_discount" -> json("""{"cashTotalAmount":0,"integralTotalAmount":20,"cashAmount":0,"integralAmount":20,"shippingCost":0,"couponDiscount":0,"integralDiscount":0,"orderDetail":[{"productId":"11","skuId":"22","productQuantity":2}]}""")
            "mall_order_check" -> JsonPrimitive(true)
            else -> error("Unexpected synthetic mall endpoint: " + request.endpointId)
        }
        return AppReply(true, "10000", data = data, http = 200)
    }
    private fun ambiguousReplies() = listOf(
        AppReply(false, "RESPONSE_JSON", http = 200),
        AppReply(false, "RESPONSE_SIZE", http = 200),
        AppReply(false, "SERVER_REJECTED", http = 200),
        // A body false alone does not prove the response carried a valid business envelope.
        AppReply(false, "SERVER_REJECTED", data = JsonPrimitive(false), http = 200),
        AppReply(false, "HTTP_REDIRECT", http = 302),
        AppReply(false, "", http = 200),
        AppReply(false, "10001", http = 200),
        AppReply(true, "SERVER_REJECTED", data = JsonPrimitive(false), http = 200),
    )
    @Test fun http200UnparseableAddressResultsRemainPendingAcrossSessionReopen() = runTest {
        for (reply in ambiguousReplies()) {
            val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
            repository.load()
            wire.handler = { request -> when (request.endpointId) {
                "mall_addresses" -> AppReply(true, "10000", data = JsonArray(emptyList()), http = 200)
                "mall_address_save" -> reply
                else -> error("Unexpected synthetic mall endpoint")
            } }
            val journal = Journal(); val session = MallSession(repository, journal, this)
            session.offerSave(address()); advanceUntilIdle(); assertNotNull(session.review)
            session.confirmReview(); advanceUntilIdle()
            assertEquals(1, wire.requests.count { it.endpointId == "mall_address_save" }, reply.code)
            assertTrue(session.writeUncertain, reply.code); assertNotNull(journal.pending(syntheticA.id, "address"), reply.code)
            session.close()
            val reopened = MallSession(repository, journal, this)
            reopened.offerSave(address()); advanceUntilIdle(); reopened.confirmReview(); advanceUntilIdle()
            assertNull(reopened.review, reply.code); assertTrue(reopened.writeUncertain, reply.code)
            assertEquals(1, wire.requests.count { it.endpointId == "mall_address_save" }, reply.code)
            reopened.close()
        }
    }
    @Test fun http200UnparseableOrderResultsRemainPendingAcrossSessionReopen() = runTest {
        for (reply in ambiguousReplies()) {
            val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
            repository.load(); wire.handler = { orderFixtureReply(it, reply) }
            val journal = Journal(); val session = MallSession(repository, journal, this)
            val lines = listOf(MallOrderLine("11", "Synthetic product", "22", 2))
            session.checkout(lines); advanceUntilIdle(); session.calculateOrder(); advanceUntilIdle(); assertNotNull(session.quote)
            session.offerOrder(); advanceUntilIdle(); assertNotNull(session.review)
            session.confirmReview(); advanceUntilIdle()
            assertEquals(1, wire.requests.count { it.endpointId == "mall_order_create" }, reply.code)
            assertTrue(session.orderUncertain, reply.code); assertNotNull(journal.pending(syntheticA.id, "order"), reply.code)
            session.close()
            val reopened = MallSession(repository, journal, this)
            reopened.checkout(lines); advanceUntilIdle(); reopened.offerOrder(); advanceUntilIdle(); reopened.confirmReview(); advanceUntilIdle()
            assertNull(reopened.review, reply.code); assertTrue(reopened.orderUncertain, reply.code)
            assertEquals(1, wire.requests.count { it.endpointId == "mall_order_create" }, reply.code)
            reopened.close()
        }
    }
    @Test fun validBusinessFalseReleasesAddressAndOrderReservations() = runTest {
        val rejected = AppReply(true, "10000", data = JsonPrimitive(false), http = 200)
        val addressPlatform = SyntheticPlatform(); val addressWire = SyntheticTransport(addressPlatform)
        val addressRepository = fixture(addressPlatform, addressWire); addressRepository.load()
        addressWire.handler = { request -> when (request.endpointId) {
            "mall_addresses" -> AppReply(true, "10000", data = JsonArray(emptyList()), http = 200)
            "mall_address_save" -> rejected
            else -> error("Unexpected synthetic mall endpoint")
        } }
        val addressJournal = Journal(); val addressSession = MallSession(addressRepository, addressJournal, this)
        addressSession.offerSave(address()); advanceUntilIdle(); addressSession.confirmReview(); advanceUntilIdle()
        assertEquals(1, addressWire.requests.count { it.endpointId == "mall_address_save" })
        assertNull(addressJournal.pending(syntheticA.id, "address")); assertFalse(addressSession.writeUncertain)
        addressSession.offerSave(address()); advanceUntilIdle(); assertNotNull(addressSession.review); addressSession.close()

        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val repository = fixture(platform, wire)
        repository.load(); wire.handler = { orderFixtureReply(it, rejected) }
        val journal = Journal(); val session = MallSession(repository, journal, this)
        session.checkout(listOf(MallOrderLine("11", "Synthetic product", "22", 2))); advanceUntilIdle()
        session.calculateOrder(); advanceUntilIdle(); session.offerOrder(); advanceUntilIdle(); assertNotNull(session.review)
        session.confirmReview(); advanceUntilIdle()
        assertEquals(1, wire.requests.count { it.endpointId == "mall_order_create" })
        assertNull(journal.pending(syntheticA.id, "order")); assertFalse(session.orderUncertain)
        session.offerOrder(); advanceUntilIdle(); assertNotNull(session.review); session.close()
    }
}
