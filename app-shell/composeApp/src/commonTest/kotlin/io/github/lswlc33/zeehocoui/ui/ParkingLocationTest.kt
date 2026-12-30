package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*
import kotlin.test.*
import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ParkingLocationTest {
    private fun home(lat: JsonElement = JsonPrimitive(30.25), lon: JsonElement = JsonPrimitive(120.125)) = buildJsonObject {
        put("location", buildJsonObject {
            put("latitude",lat); put("longitude",lon); put("locationAddress","Synthetic parking address")
            put("locationTime","2026-12-08 18:20:00"); put("altitude",0)
        })
    }
    @Test fun cardVisitExpiresAcrossHideAndShowWhileMapAndRideStayIndependent() = runTest {
        val clock = SyntheticPlatform()
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, SyntheticTransport(clock))
        repo.load()
        val id = repo.captureFeatureIdentity()
        val detail = HistoryMapRequest(id, visible = true, parkingVisit = repo.parkingMapVisit(id) { true })
        val track = HistoryMapRequest(id, visible = true, track = listOf(HistoryMapPoint(30.25, 120.125)))
        assertTrue(detail.canDisplay())
        assertFalse(detail.copy(visible = false).canDisplay())
        assertFalse(track.canDisplay())
        assertTrue(track.copy(rideVisible = true).canDisplay())
        repo.setMapVisible(true)
        val card = detail.copy(parkingVisit = repo.homeParkingVisit(id), interactive = false)
        assertTrue(card.canDisplay())
        assertFalse(track.canDisplay())
        repo.setMapVisible(false)
        assertFalse(card.canDisplay())
        assertTrue(detail.canDisplay())
        repo.setMapVisible(true)
        assertFalse(card.canDisplay())
        assertTrue(card.copy(parkingVisit = repo.homeParkingVisit(id)).canDisplay())
        assertTrue(detail.canDisplay())
    }

    @Test fun hiddenLocationNeverProducesPositionOrMetadata() {
        assertNull(parkingPositionForDisplay(false,home()))
        assertNull(parkingPositionForDisplay(false,buildJsonObject { put("location",JsonPrimitive("not a location")) }))
    }
    @Test fun nestedPositionPreservesReportedAddressTimeAndSeaLevel() {
        val p=assertNotNull(parkingPositionForDisplay(true,home()))
        assertEquals(30.25,p.latitude); assertEquals(120.125,p.longitude)
        assertEquals("Synthetic parking address",p.address)
        assertEquals("2026-12-08 18:20:00",p.reportedAt); assertEquals(0.0,p.altitudeMeters)
    }
    @Test fun serviceParkingPointKeepsLatitudeLongitudeOrderWithoutInventedOffset() {
        val point=assertNotNull(parkingMapPoint(30.25,120.125))
        assertEquals(30.25,point.latitude)
        assertEquals(120.125,point.longitude)
        assertEquals(HistoryMapPoint(30.25,120.125),point)
    }

    @Test fun supportsReportedAliasesWithoutInventingAnAddress() {
        val p=assertNotNull(parkingPositionForDisplay(true,buildJsonObject { put("lat","30.25");put("lng","120.125") }))
        assertEquals("",p.address); assertNull(p.reportedAt);assertNull(p.altitudeMeters)
    }
    @Test fun currentGeocodeWinsAndReportedAddressRemainsFallback() {
        assertEquals("Current address",parkingDisplayAddress(" Current address ","Older address"))
        assertEquals("Reported address",parkingDisplayAddress(" "," Reported address "))
    }
    @Test fun distanceUsesBothRealPointsAndDoesNotInventMissingPositions() {
        val a=HistoryMapPoint(30.25,120.125)
        assertEquals(0.0,parkingDistanceMeters(a,a),0.0001)
        assertTrue(parkingDistanceMeters(a,HistoryMapPoint(30.251,120.125)) in 110.0..112.0)
    }
    @Test fun hideStopsDisplayBeforeSlowDurableWriteAndRemainsHiddenAfterFailure() = runTest {
        val initial=syntheticState(false).copy(mapVisible=true)
        val original=AppSnapshotCodec.encode(initial)
        val store=SyntheticStore(original)
        val platform=SyntheticPlatform()
        val repository=AppRepository(store,platform,SyntheticTransport(platform))
        repository.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        store.beforeWrite={entered.complete(Unit);release.await()}
        store.failWrite=true
        val task=launch { assertFailsWith<AppFailure> { repository.setMapVisible(false) } }
        entered.await()
        assertFalse(repository.state.value.mapVisible)
        assertEquals(original,store.value)
        release.complete(Unit);task.join()
        assertFalse(repository.state.value.mapVisible)
        assertEquals("STORAGE_WRITE",repository.state.value.error)
    }
    @Test fun aLateShowWriteCannotLiftNewerHideConsent() = runTest {
        val platform=SyntheticPlatform()
        val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository=AppRepository(store,platform,SyntheticTransport(platform));repository.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        store.beforeWrite={entered.complete(Unit);release.await()}
        val show=launch {repository.setMapVisible(true)}
        entered.await()
        val hide=launch {repository.setMapVisible(false)}
        runCurrent()
        assertFalse(repository.state.value.mapVisible)
        release.complete(Unit);show.join();hide.join()
        assertFalse(repository.state.value.mapVisible)
        assertFalse(AppSnapshotCodec.decode(checkNotNull(store.value)).mapVisible)
    }
    @Test fun parkingMapPointRejectsInvalidAndNullIslandCoordinates() {
        assertNull(parkingMapPoint(Double.NaN,120.0))
        assertNull(parkingMapPoint(30.0,Double.POSITIVE_INFINITY))
        assertNull(parkingMapPoint(86.0,120.0))
        assertNull(parkingMapPoint(30.0,181.0))
        assertNull(parkingMapPoint(0.0,0.0))
    }

    @Test fun rejectsAbsentInvalidAndNullIslandCoordinates() {
        assertNull(parkingPositionForDisplay(true,null))
        assertNull(parkingPositionForDisplay(true,home(JsonNull)))
        assertNull(parkingPositionForDisplay(true,home(JsonPrimitive(86))))
        assertNull(parkingPositionForDisplay(true,home(lon=JsonPrimitive(181))))
        assertNull(parkingPositionForDisplay(true,home(JsonPrimitive(0),JsonPrimitive(0))))
    }
    @Test fun focusLossPausesRequestsWithoutChangingVisibleMapSession() {
        val focused = parkingSessionPolicy(mapVisible=true, identityCurrent=true, windowFocused=true)
        val unfocused = parkingSessionPolicy(mapVisible=true, identityCurrent=true, windowFocused=false)
        assertTrue(focused.display)
        assertTrue(focused.requestsActive)
        assertEquals(focused.display, unfocused.display)
        assertFalse(unfocused.requestsActive)
        assertFalse(parkingSessionPolicy(mapVisible=false, identityCurrent=true, windowFocused=true).display)
        assertFalse(parkingSessionPolicy(mapVisible=true, identityCurrent=false, windowFocused=true).display)
    }
    @Test fun trailingAddressOffsetKeepsTheRightEndAndHandlesNarrowConstraints() {
        assertEquals(-60, parkingAddressTrailingOffset(40, 100))
        assertEquals(10, parkingAddressTrailingOffset(30, 20))
        assertEquals(0, parkingAddressTrailingOffset(0, 0))
        assertEquals(0, parkingAddressTrailingOffset(-1, 100))
    }
}
