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

    @Test fun wallpaperMultipartUsesOrderedFilesThenTextPlainTypesAndNoNamePart() {
        val files=listOf(
            AppFeatureUploadFile("files","main.png","image/png",byteArrayOf(1)),
            AppFeatureUploadFile("files","speed.jpg","image/jpeg",byteArrayOf(2)))
        val multipart=appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,1"),files,SYNTHETIC_VEHICLE)
        val text=appFeatureMultipartBody("wallpaper_save",multipart,"----SyntheticBoundary1234").bytes.decodeToString()
        assertFalse(text.contains("name=\"wallpaperName\""))
        val mainFile=text.indexOf("filename=\"main.png\"")
        val speedFile=text.indexOf("filename=\"speed.jpg\"")
        val firstType=text.indexOf("name=\"types\"")
        val secondType=text.indexOf("name=\"types\"",firstType+1)
        assertTrue(mainFile>=0 && speedFile>mainFile && firstType>speedFile && secondType>firstType)
        assertTrue(text.contains("name=\"files\"; filename=\"main.png\"\r\nContent-Type: image/png"))
        assertTrue(text.contains("types\"\r\nContent-Type: text/plain\r\n\r\n2\r\n"))
        assertTrue(text.contains("types\"\r\nContent-Type: text/plain\r\n\r\n1\r\n"))
        assertEquals("image/webp",wallpaperUploadMime("x.WEBP"))
        assertEquals("image/*",wallpaperUploadMime("x.bmp"))
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "1"),files,SYNTHETIC_VEHICLE)
        }.code)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,2"),files,SYNTHETIC_VEHICLE)
        }.code)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,5"),files,SYNTHETIC_VEHICLE)
        }.code)
    }

    @Test fun wallpaperNameIsLimitedToOfficialFifteenCharactersAndMimeMatchesExtension() {
        val files=listOf(AppFeatureUploadFile("files","main.png","image/png",byteArrayOf(1)))
        appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic测试名", "types" to "2"),files,SYNTHETIC_VEHICLE)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "1234567890123456","types" to "2"),files,SYNTHETIC_VEHICLE)
        }.code)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2"),
                listOf(AppFeatureUploadFile("files","main.png","image/jpeg",byteArrayOf(1))),SYNTHETIC_VEHICLE)
        }.code)
    }

    @Test fun mainOnlyWallpaperUploadKeepsTheFixedTwoSlotOrder() {
        val main=AppFeatureUploadFile("files","main.png","image/png",byteArrayOf(1))
        val speed=AppFeatureUploadFile("files","speed.png","image/png",byteArrayOf(2))
        assertNotNull(appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2"),listOf(main),SYNTHETIC_VEHICLE))
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "1"),listOf(main),SYNTHETIC_VEHICLE)
        }.code)
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,1"),listOf(main),SYNTHETIC_VEHICLE)
        }.code)
        // 速度卡不能单独上传，顺序固定为主页在前。
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "1,2"),listOf(main,speed),SYNTHETIC_VEHICLE)
        }.code)
        // 第三个文件在进入槽位校验前就被总大小/数量上限拒绝。
        assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,1"),listOf(main,speed,speed),SYNTHETIC_VEHICLE)
        }
    }

    @Test fun wallpaperSaveSendsOfficialQueryAndTwoSlotTypes() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val files=listOf(
            AppFeatureUploadFile("files","main.png","image/png",byteArrayOf(1)),
            AppFeatureUploadFile("files","speed.png","image/png",byteArrayOf(2)))
        val ticket=repo.prepareFeatureUpload(repo.captureFeatureIdentity(),"wallpaper_save",
            mapOf("wallpaperName" to " Synthetic ","types" to "2,1"),files)
        assertTrue(wire.requests.isEmpty())
        assertTrue(repo.confirmFeatureWrite(ticket.id).ok)
        val request=wire.requests.single { it.endpointId=="wallpaper_save" }
        assertEquals(mapOf("vinNo" to SYNTHETIC_VEHICLE,"wallpaperName" to "Synthetic"),request.query)
        assertNotNull(request.multipart)
        val body=appFeatureMultipartBody("wallpaper_save",request.multipart!!,"----SyntheticBoundary1234").bytes.decodeToString()
        assertFalse(body.contains("name=\"wallpaperName\""))
        assertTrue(body.indexOf("filename=\"speed.png\"")<body.indexOf("name=\"types\""))
        assertEquals("FEATURE_UPLOAD_FIELDS",assertFailsWith<AppFailure> {
            appFeaturePrepareMultipart("wallpaper_save",mapOf("wallpaperName" to "Synthetic","types" to "2,3"),
                listOf(AppFeatureUploadFile("files","main.png","image/png",byteArrayOf(1)),
                    AppFeatureUploadFile("files","small.png","image/png",byteArrayOf(2))),SYNTHETIC_VEHICLE)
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
