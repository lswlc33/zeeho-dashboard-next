package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.vehicle.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppVehicleSettingsPrefetchTest {
    private class Fixture(scope: CoroutineScope) {
        val clock = SyntheticPlatform()
        val transport = SyntheticTransport(clock)
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, transport)
        val port = repository.vehicleSettingsPort(scope) {}
        init {
            transport.handler = { request -> transport.reply(request).let { reply -> when (request.endpointId) {
                "vehicle_list" -> reply.copy(data = buildJsonArray { add(buildJsonObject {
                    put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic vehicle"); put("model", "AE3")
                }) })
                "vehicle_set_items" -> reply.copy(data = buildJsonArray { add(JsonPrimitive("cruiseControlHold")) })
                "vehicle_set_info" -> reply.copy(data = buildJsonObject { put("cruiseControlHold", 0) })
                "vehicle_home" -> reply.copy(data = buildJsonObject { put("vinNo", SYNTHETIC_VEHICLE); put("vehicleType", "AE3") })
                "charge_power_options" -> reply.copy(data = JsonArray(emptyList()))
                else -> reply
            } } }
        }
        suspend fun ready() { repository.load(); repository.refresh(); transport.requests.clear() }
    }

    @Test fun cachedReadIsImmediatelySharedAcrossPortsAndExplicitRefreshIsFresh() = runTest {
        val f = Fixture(backgroundScope); f.ready(); runCurrent()
        val identity = f.port.state.value.identity
        assertNull(f.port.cachedRead(identity))
        val first = f.port.read(identity)
        assertTrue(first.items.ok); assertEquals(4, f.transport.requests.size)
        assertTrue(f.transport.requests.all { AppEndpoints.all.getValue(it.endpointId).method == "GET" })
        val otherPort = f.repository.vehicleSettingsPort(backgroundScope) {}; runCurrent()
        assertSame(first, otherPort.cachedRead(identity))
        assertSame(first, otherPort.read(identity)); assertEquals(4, f.transport.requests.size)
        f.port.read(identity, force = true); assertEquals(8, f.transport.requests.size)
    }

    @Test fun concurrentPrefetchAndPageReadShareOneReadThenExpire() = runTest {
        val f = Fixture(backgroundScope); f.ready(); runCurrent()
        val identity = f.port.state.value.identity
        val entry = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val original = f.transport.handler!!
        f.transport.handler = { request ->
            if (request.endpointId == "vehicle_set_items") { entry.complete(Unit); release.await() }
            original(request)
        }
        val first = async { f.port.read(identity) }; entry.await()
        val second = async { f.port.read(identity) }; runCurrent(); release.complete(Unit)
        assertSame(first.await(), second.await()); assertEquals(4, f.transport.requests.size)
        f.transport.handler = original; f.clock.now += 300_001L
        f.port.read(identity); assertEquals(8, f.transport.requests.size)
    }

    @Test fun failedRefreshRetainsTheLastGoodSnapshotAndIdentityChangeCannotReuseIt() = runTest {
        val f = Fixture(backgroundScope); f.ready(); runCurrent()
        val identity = f.port.state.value.identity
        val good = f.port.read(identity)
        val original = f.transport.handler!!
        f.transport.handler = { request -> if (request.endpointId == "vehicle_set_info") AppReply(code = "TIMEOUT") else original(request) }
        val failed = f.port.read(identity, force = true)
        assertFalse(failed.info.ok); assertSame(good, f.port.cachedRead(identity))
        f.repository.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE); runCurrent()
        assertNull(f.port.cachedRead(identity))
        assertFailsWith<AppFailure> { f.port.read(identity) }
    }

    @Test fun latePrefetchCannotPopulateAnotherVehicleEpoch() = runTest {
        val f = Fixture(backgroundScope); f.ready(); runCurrent()
        val identity = f.port.state.value.identity
        val entry = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val original = f.transport.handler!!
        f.transport.handler = { request ->
            if (request.endpointId == "vehicle_set_info") { entry.complete(Unit); release.await() }
            original(request)
        }
        val pending = async { runCatching { f.port.read(identity) } }; entry.await()
        f.repository.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE); runCurrent(); release.complete(Unit)
        assertTrue(pending.await().isFailure)
        assertNull(f.port.cachedRead(identity)); assertNull(f.port.cachedRead(f.port.state.value.identity))
    }
}
