package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

class AppFeatureUploadTest {
    private fun file(bytes: ByteArray = byteArrayOf(1,2,3)) = AppFeatureUploadFile("file","synthetic.mp3","audio/mpeg",bytes)
    private fun frozen(wire: SyntheticTransport): ByteArray = wire.requests.last { it.endpointId=="custom_audio_add" }.multipart!!.files.single().bytes

    @Test fun multipartAudioUsesExactLegacyOrderAndFixedFileHeaders() {
        val source=byteArrayOf(1,2,3)
        val multipart=appFeaturePrepareMultipart("custom_audio_add",mapOf("name" to "Synthetic"),listOf(file(source)),SYNTHETIC_VEHICLE)
        source[0]=9
        val body=appFeatureMultipartBody("custom_audio_add",multipart,"----SyntheticBoundary1234")
        val text=body.bytes.decodeToString()
        assertTrue(body.contentType.startsWith("multipart/form-data; boundary="))
        assertTrue(text.indexOf("name=\"file\"")<text.indexOf("name=\"vinNo\""))
        assertTrue(text.indexOf("name=\"vinNo\"")<text.indexOf("name=\"name\""))
        assertTrue(text.contains("filename=\"soundEffect.mp3\"")); assertTrue(text.contains("Content-Transfer-Encoding: binary"))
        assertContentEquals(byteArrayOf(1,2,3),multipart.files.single().bytes)
    }

    @Test fun wallpaperMultipartPairsEachFileWithTheCapturedMainAndSpeedTypes() {
        val multipart=appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic"),listOf(
            AppFeatureUploadFile("files","main.jpg","image/jpeg",byteArrayOf(1)),
            AppFeatureUploadFile("files","speed.jpg","image/jpeg",byteArrayOf(2))),SYNTHETIC_VEHICLE)
        val text=appFeatureMultipartBody("wallpaper_save",multipart,"----SyntheticBoundary1234").bytes.decodeToString()
        assertTrue(text.indexOf("wallpaperName")<text.indexOf("main.jpg"))
        val firstType=text.indexOf("name=\"types\"\r\n\r\n2")
        val secondType=text.indexOf("name=\"types\"\r\n\r\n1")
        assertTrue(firstType>text.indexOf("main.jpg")); assertTrue(secondType>text.indexOf("speed.jpg")); assertTrue(secondType>firstType)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "1"),multipart.files,SYNTHETIC_VEHICLE)
        }.code)
    }

    @Test fun uploadFreezesBytesReservesBeforeDispatchAndNeverReplaysUnknownResultAcrossRestart() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val original=byteArrayOf(1,2,3); val id=repo.captureFeatureIdentity()
        val ticket=repo.prepareFeatureUpload(id,"custom_audio_add",mapOf("name" to "Synthetic"),listOf(file(original)))
        assertTrue(wire.requests.isEmpty()); original[0]=9
        var observed: ByteArray?=null
        wire.handler={ req ->
            if (req.endpointId=="custom_audio_add") {
                assertEquals(1,AppFeatureUploadJournal.decode(store.value).size)
                observed=req.multipart!!.files.single().bytes.copyOf()
                AppReply(code="NETWORK")
            } else wire.reply(req)
        }
        assertFalse(repo.confirmFeatureWrite(ticket.id).ok)
        assertContentEquals(byteArrayOf(1,2,3),observed); assertTrue(frozen(wire).all { it==0.toByte() })
        val again=AppRepository(store,p,wire); again.load(); again.refresh(); wire.requests.clear()
        val duplicate=again.prepareFeatureUpload(again.captureFeatureIdentity(),"custom_audio_add",mapOf("name" to "Synthetic"),listOf(file()))
        assertEquals("FEATURE_UPLOAD_ALREADY_ATTEMPTED",assertFailsWith<AppFailure> { again.confirmFeatureWrite(duplicate.id) }.code)
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun failedJournalWriteNeverDispatchesOrPoisonsFutureExplicitAttempt() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); repo.refresh(); wire.requests.clear(); store.failWrite=true
        val ticket=repo.prepareFeatureUpload(repo.captureFeatureIdentity(),"custom_audio_add",mapOf("name" to "Synthetic"),listOf(file()))
        assertEquals("STORAGE_WRITE",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(ticket.id) }.code)
        assertTrue(wire.requests.isEmpty()); assertTrue(AppFeatureUploadJournal.decode(store.value).isEmpty())
        store.failWrite=false
        val retry=repo.prepareFeatureUpload(repo.captureFeatureIdentity(),"custom_audio_add",mapOf("name" to "Synthetic"),listOf(file()))
        assertTrue(repo.confirmFeatureWrite(retry.id).ok); assertEquals(1,wire.requests.size)
    }

    @Test fun confirmedUploadCancellationKeepsTombstoneAndWipesTransportBytes() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val entered=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="custom_audio_add") { entered.complete(Unit); awaitCancellation() }; wire.reply(req) }
        val ticket=repo.prepareFeatureUpload(repo.captureFeatureIdentity(),"custom_audio_add",mapOf("name" to "Synthetic"),listOf(file()))
        val task=launch { repo.confirmFeatureWrite(ticket.id) }; entered.await(); task.cancelAndJoin()
        assertEquals(1,wire.requests.size); assertTrue(frozen(wire).all { it==0.toByte() }); assertEquals(1,AppFeatureUploadJournal.decode(store.value).size)
    }

    @Test fun cancelledExpiredAndStaleUploadTicketsNeverCreateAnAttempt() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState()))
        val repo=AppRepository(store,p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        fun fields()=mapOf("name" to "Synthetic")
        val identity=repo.captureFeatureIdentity()
        val cancelled=repo.prepareFeatureUpload(identity,"custom_audio_add",fields(),listOf(file())); repo.cancelFeatureWrite(cancelled.id)
        assertFailsWith<AppFailure> { repo.confirmFeatureWrite(cancelled.id) }
        val expired=repo.prepareFeatureUpload(identity,"custom_audio_add",fields(),listOf(file())); p.now=expired.expiresAt
        assertEquals("CONFIRMATION_EXPIRED",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(expired.id) }.code)
        val stale=repo.prepareFeatureUpload(identity,"custom_audio_add",fields(),listOf(file())); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE)
        assertFailsWith<AppFailure> { repo.confirmFeatureWrite(stale.id) }
        assertTrue(wire.requests.isEmpty()); assertTrue(AppFeatureUploadJournal.decode(store.value).isEmpty())
    }

    @Test fun marketReservationIsBoundToIdentityAndPersistsOnlyADigest() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); val id=repo.captureFeatureIdentity(); val hash=repo.featureSha256(byteArrayOf(7,8,9))
        assertTrue(repo.reserveFeatureAttempt(id,"wallpaper_market",hash)); assertFalse(repo.reserveFeatureAttempt(id,"wallpaper_market",hash))
        assertTrue(wire.requests.isEmpty()); assertEquals(1,AppFeatureUploadJournal.decode(store.value).size)
        val restart=AppRepository(store,p,wire); restart.load()
        assertFalse(restart.reserveFeatureAttempt(restart.captureFeatureIdentity(),"wallpaper_market",hash))
        assertEquals("FEATURE_ATTEMPT_INVALID",assertFailsWith<AppFailure> { restart.reserveFeatureAttempt(restart.captureFeatureIdentity(),"arbitrary",hash) }.code)
    }
}
