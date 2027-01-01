package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppRepositoryTest {
    @Test fun profileSocialReadsUseNativeGetRoutesAndIdentityScopedReplies() = runTest {
        val platform = SyntheticPlatform()
        val wire = SyntheticTransport(platform)
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), platform, wire)
        repository.load()

        repository.refreshProfileSocial("fans")
        val fans = wire.requests.last()
        assertEquals("mine_fans", fans.endpointId)
        assertEquals(SYNTHETIC_TOKEN_A, fans.token)
        assertEquals(SYNTHETIC_UID_A, fans.query["userId"])
        assertEquals("1", fans.query["page"])
        assertEquals("20", fans.query["pageSize"])
        assertTrue(repository.state.value.responses[profileSocialResponseKey(repository.state.value, "fans", 1)]?.ok == true)
        assertFalse(repository.state.value.responses.containsKey("mine_fans"))

        repository.refreshProfileSocial("follows", page = 2)
        assertEquals("mine_follows", wire.requests.last().endpointId)
        assertEquals("2", wire.requests.last().query["page"])
        assertEquals("20", wire.requests.last().query["pageSize"])

        repository.refreshProfileSocial("posts", page = 2, cursor = "synthetic-cursor")
        assertEquals("mine_article_more", wire.requests.last().endpointId)
        assertEquals("synthetic-cursor", wire.requests.last().query["dateTime"])
        assertEquals(SYNTHETIC_UID_A, wire.requests.last().query["userId"])
        assertTrue(repository.state.value.responses.containsKey(profileSocialResponseKey(repository.state.value, "posts", 2)))
    }

    @Test fun profileSocialLateReplyIsDiscardedOnAccountSwitch() = runTest {
        val platform = SyntheticPlatform()
        val wire = SyntheticTransport(platform)
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), platform, wire)
        repository.load()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "mine_fans") {
                entered.complete(Unit)
                release.await()
            }
            wire.reply(request)
        }
        val pending = async { runCatching { repository.refreshProfileSocial("fans") } }
        entered.await()
        repository.selectAccount(syntheticB.id)
        release.complete(Unit)
        assertEquals("STALE_RESULT", (pending.await().exceptionOrNull() as? AppFailure)?.code)
        assertEquals(syntheticB.id, repository.state.value.currentAccountId)
        assertTrue(repository.state.value.responses.keys.none { it.startsWith("profile:social:") })
    }

    @Test fun snapshotReadAndDurableWriteUseTheConfiguredDispatcher() = runTest {
        val worker = StandardTestDispatcher(testScheduler, name = "snapshot")
        val platform = SyntheticPlatform()
        val store = object : SecureAppStore {
            var snapshot = AppSnapshotCodec.encode(syntheticState())
            override suspend fun read(): String {
                assertSame(worker, currentCoroutineContext()[kotlin.coroutines.ContinuationInterceptor])
                return snapshot
            }
            override suspend fun write(value: String) {
                assertSame(worker, currentCoroutineContext()[kotlin.coroutines.ContinuationInterceptor])
                snapshot = value
            }
        }
        val repository = AppRepository(store, platform, SyntheticTransport(platform), worker)
        repository.load()
        repository.selectAccount(syntheticB.id)
        assertEquals(syntheticB.id, AppSnapshotCodec.decode(store.snapshot).currentAccountId)
        assertEquals(syntheticB.id, repository.state.value.currentAccountId)
    }

    @Test fun firstLoadIsEmptyAndDoesNotContactServer() = runTest {
        val p=SyntheticPlatform(); val store=SyntheticStore(); val wire=SyntheticTransport(p)
        val repo=AppRepository(store,p,wire)
        repo.load();repo.load();repo.refresh()
        assertTrue(repo.state.value.accountsLoaded);assertTrue(repo.state.value.accounts.isEmpty())
        assertFalse(repo.state.value.mapVisible);assertEquals(1,store.reads);assertEquals(0,store.writes);assertTrue(wire.requests.isEmpty())
    }
    @Test fun storageReadErrorFailsClosedWithoutOverwritingSource() = runTest {
        val p=SyntheticPlatform(); val store=SyntheticStore("synthetic unreadable source").also { it.failRead=true }
        val wire=SyntheticTransport(p);val repo=AppRepository(store,p,wire);repo.load()
        assertEquals("STORAGE_READ",repo.state.value.error)
        assertEquals("STORAGE_UNAVAILABLE",assertFailsWith<AppFailure> { repo.addToken(SYNTHETIC_TOKEN_A) }.code)
        assertEquals(0,store.writes);assertTrue(wire.requests.isEmpty())
    }
    @Test fun protectedStorageCanRetryAfterUnlockWithoutWritingAnEmptySnapshot() = runTest {
        val p=SyntheticPlatform();val original=AppSnapshotCodec.encode(syntheticState(false))
        val store=SyntheticStore(original).also { it.failRead=true };val wire=SyntheticTransport(p);val repo=AppRepository(store,p,wire)
        repo.load();assertFalse(repo.state.value.accountsLoaded);assertEquals("STORAGE_READ",repo.state.value.error)
        store.failRead=false;repo.load()
        assertTrue(repo.state.value.accountsLoaded);assertEquals(syntheticA.id,repo.state.value.account?.id)
        assertEquals("",repo.state.value.error);assertEquals(2,store.reads);assertEquals(0,store.writes)
        assertEquals(original,store.value);assertTrue(wire.requests.isEmpty())
    }
    @Test fun nativeStorageFailureKeepsSafeStageAndStatusAndCanRetry() = runTest {
        val platform = SyntheticPlatform()
        val original = AppSnapshotCodec.encode(syntheticState(false))
        var broken = true
        var writes = 0
        val store = object : SecureAppStore {
            override suspend fun read(): String? {
                if (broken) throw AppFailure("SECURE_STORE_KEYCHAIN_READ_-50")
                return original
            }
            override suspend fun write(value: String) { writes++ }
        }
        val wire = SyntheticTransport(platform)
        val repo = AppRepository(store, platform, wire)
        repo.load()
        assertEquals("STORAGE_READ:SECURE_STORE_KEYCHAIN_READ_-50", repo.state.value.error)
        assertFalse(repo.state.value.accountsLoaded)
        assertEquals("STORAGE_UNAVAILABLE", assertFailsWith<AppFailure> { repo.addToken(SYNTHETIC_TOKEN_A) }.code)
        broken = false
        repo.load()
        assertTrue(repo.state.value.accountsLoaded)
        assertEquals(syntheticA.id, repo.state.value.account?.id)
        assertEquals("", repo.state.value.error)
        assertEquals(0, writes)
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun storageFailureNeverExposesArbitraryExceptionOrFailureText() = runTest {
        for (failure in listOf(IllegalStateException("synthetic private path"), AppFailure("SECURE_STORE_synthetic_private"))) {
            val store = object : SecureAppStore {
                override suspend fun read(): String? = throw failure
                override suspend fun write(value: String) = error("must not write")
            }
            val p = SyntheticPlatform()
            val repo = AppRepository(store, p, SyntheticTransport(p))
            repo.load()
            assertEquals("STORAGE_READ", repo.state.value.error)
        }
    }

    @Test fun strictImportPreflightRequiresExplicitOneUseConfirmation() = runTest {
        val p=SyntheticPlatform();val store=SyntheticStore();val wire=SyntheticTransport(p);val repo=AppRepository(store,p,wire)
        val preview=repo.importAccounts(syntheticBackup(syntheticA,syntheticA))
        assertEquals(1,preview.accountCount);assertTrue(wire.requests.isEmpty());assertEquals(0,store.writes)
        repo.confirmImport(preview.ticketId)
        assertEquals(1,repo.state.value.accounts.size);assertEquals(SYNTHETIC_UID_A,repo.state.value.account?.userid)
        assertEquals(1,store.writes);assertTrue(wire.requests.any { it.endpointId=="account_uid_like" })
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.confirmImport(preview.ticketId) }.code)
    }
    @Test fun expiredConfirmationNeverSendsNetwork() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(),p,wire)
        val preview=repo.importAccounts(syntheticBackup(syntheticA));p.now=preview.expiresAt
        assertEquals("CONFIRMATION_EXPIRED",assertFailsWith<AppFailure> { repo.confirmImport(preview.ticketId) }.code)
        assertTrue(wire.requests.isEmpty());assertTrue(repo.state.value.accounts.isEmpty())
    }
    @Test fun serverIdentityMismatchAndSecondAccountFailureAreAtomic() = runTest {
        val p=SyntheticPlatform();val store=SyntheticStore();val wire=SyntheticTransport(p);val repo=AppRepository(store,p,wire)
        wire.handler={ req -> if (req.token==SYNTHETIC_TOKEN_B && req.endpointId.startsWith("account_uid"))
            AppReply(code="AUTH_EXPIRED",auth=true,http=401) else wire.reply(req) }
        val preview=repo.importAccounts(syntheticBackup(syntheticA,syntheticB))
        assertEquals("AUTH_EXPIRED",assertFailsWith<AppFailure> { repo.confirmImport(preview.ticketId) }.code)
        assertTrue(repo.state.value.accounts.isEmpty());assertNull(store.value);assertEquals(0,store.writes)
        wire.handler=null
        assertEquals("AUTH_IDENTITY_MISMATCH",assertFailsWith<AppFailure> { repo.addToken(SYNTHETIC_TOKEN_A,SYNTHETIC_UID_B) }.code)
        assertTrue(repo.state.value.accounts.isEmpty());assertEquals(0,store.writes)
    }
    @Test fun failedAtomicStoreWriteLeavesStateAndPriorSnapshotIntact() = runTest {
        val p=SyntheticPlatform();val original=AppSnapshotCodec.encode(syntheticState(false))
        val store=SyntheticStore(original).also { it.failWrite=true };val repo=AppRepository(store,p,SyntheticTransport(p));repo.load()
        val preview=repo.importAccounts(syntheticBackup(syntheticB))
        assertEquals("STORAGE_WRITE",assertFailsWith<AppFailure> { repo.confirmImport(preview.ticketId) }.code)
        assertEquals(listOf(syntheticA),repo.state.value.accounts);assertEquals(original,store.value);assertEquals(0,store.writes)
    }
    @Test fun repeatedVerifiedUidUpdatesRatherThanDuplicatesAccount() = runTest {
        val p=SyntheticPlatform();val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)));val repo=AppRepository(store,p,SyntheticTransport(p));repo.load()
        repo.addToken(SYNTHETIC_TOKEN_A,SYNTHETIC_UID_A,"Synthetic alias")
        assertEquals(1,repo.state.value.accounts.size);assertEquals(syntheticA.id,repo.state.value.account?.id)
        assertEquals("Synthetic alias",repo.state.value.account?.name)
    }
    @Test fun accountSwitchDiscardsLateVehicleListsWithoutChangingNewErrorState() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="vehicle_list") { entered.complete(Unit);release.await() };wire.reply(req) }
        val task=async { runCatching { repo.refresh() } };entered.await()
        val epoch=repo.state.value.accountEpoch;repo.selectAccount(syntheticB.id);release.complete(Unit);task.await()
        assertEquals(syntheticB.id,repo.state.value.currentAccountId);assertTrue(repo.state.value.accountEpoch>epoch)
        assertTrue(repo.state.value.responses.isEmpty());assertNull(repo.state.value.status);assertEquals("",repo.state.value.error)
    }
    @Test fun sameVinOwnerSwitchHasIndependentVehicleEpochAndUsesOwnerToken() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load()
        val accountEpoch=repo.state.value.accountEpoch;val vehicleEpoch=repo.state.value.vehicleEpoch
        repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE);repo.refresh()
        assertEquals(accountEpoch,repo.state.value.accountEpoch);assertTrue(repo.state.value.vehicleEpoch>vehicleEpoch)
        assertEquals(syntheticA.id,repo.state.value.currentAccountId);assertEquals(syntheticB.id,repo.state.value.vehicle?.ownerAccountId)
        assertTrue(wire.requests.filter { it.endpointId in setOf("vehicle_home","battery_info","vehicle_set_info","ride_home","ota_records") }.all { it.token==SYNTHETIC_TOKEN_B })
        val h=repo.state.value.history.single();assertEquals(syntheticA.id,h.accountId);assertEquals(syntheticB.id,h.ownerAccountId)
        assertEquals(26.0,repo.state.value.status?.temperatureC);assertEquals(73.25,repo.state.value.status?.voltage)
        wire.handler={ req -> if (req.endpointId=="battery_info") AppReply(ok=true,code="10000",http=200,
            data=buildJsonObject { put("batteryTemp",0) },receivedAt=p.now) else wire.reply(req) }
        repo.refresh();assertNull(repo.state.value.status?.temperatureC)
        assertNull(repo.state.value.status?.soc);assertNull(repo.state.value.status?.voltage)
    }
    @Test fun ownerSwitchDropsLateDetailsAndNeverBorrowsSameVinResponse() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="battery_info") { entered.complete(Unit);release.await() };wire.reply(req) }
        val task=async { runCatching { repo.refresh() } };entered.await();repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE)
        release.complete(Unit);task.await()
        assertEquals(syntheticB.id,repo.state.value.vehicle?.ownerAccountId);assertTrue(repo.state.value.responses.isEmpty());assertTrue(repo.state.value.history.isEmpty())
    }
    @Test fun authenticationFinishingAfterAccountSwitchCannotReplaceNewAccountOrError() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState()));val repo=AppRepository(store,p,wire);repo.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="account_uid_like") { entered.complete(Unit);release.await() };wire.reply(req) }
        val task=async { runCatching { repo.addToken(SYNTHETIC_TOKEN_A) } };entered.await();repo.selectAccount(syntheticB.id)
        release.complete(Unit);task.await()
        assertEquals(syntheticB.id,repo.state.value.currentAccountId);assertEquals(2,repo.state.value.accounts.size);assertEquals("",repo.state.value.error)
    }
    @Test fun failedListPreservesCachedMembershipAndMarksFailure() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load()
        wire.handler={ req -> if (req.endpointId=="vehicle_list") AppReply(code="NETWORK") else wire.reply(req) };repo.refresh()
        assertEquals(1,repo.state.value.vehicles.size);assertEquals(setOf(syntheticA.id),repo.state.value.failedAccountIds)
        assertEquals("VEHICLE_LIST_FAILED",repo.state.value.error);assertNull(repo.state.value.status)
        assertEquals("VEHICLE_VERIFICATION_REQUIRED",assertFailsWith<AppFailure> { repo.prepareControl("seat") }.code)
    }
    @Test fun cancellationReleasesBusyWithoutPublishingSuccessOrPersistingDetails() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load()
        val entered=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="vehicle_list") { entered.complete(Unit);awaitCancellation() } else wire.reply(req) }
        val task=launch { repo.refresh() };entered.await();task.cancelAndJoin()
        assertFalse(repo.state.value.busy);assertFalse(repo.state.value.vehicleListRefreshing)
        assertEquals("CANCELLED",repo.state.value.error);assertTrue(repo.state.value.responses.isEmpty())
    }
    @Test fun atomicCommitCompletesStatePublicationDespiteCancellationDuringWrite() = runTest {
        val p=SyntheticPlatform();val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)));val repo=AppRepository(store,p,SyntheticTransport(p));repo.load()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        store.beforeWrite={ entered.complete(Unit);release.await() }
        val task=launch { repo.setMapVisible(true) };entered.await();task.cancel();release.complete(Unit);task.join()
        assertTrue(repo.state.value.mapVisible);assertTrue(AppSnapshotCodec.decode(store.value!!).mapVisible);assertEquals(1,store.writes)
    }
    @Test fun totalRefreshTimeoutIsExplicitAndNotSuccessfulEmptyData() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load()
        wire.handler={ req -> if (req.endpointId=="vehicle_list") delay(30_000);wire.reply(req) }
        assertEquals("REQUEST_TIMEOUT",assertFailsWith<AppFailure> { repo.refresh() }.code)
        assertEquals("REQUEST_TIMEOUT",repo.state.value.error);assertFalse(repo.state.value.busy);assertEquals(1,repo.state.value.vehicles.size)
    }
    @Test fun commandRequiresConfirmationUsesOwnerAndReadsBackWithoutPhysicalSuccessClaim() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load()
        repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE);repo.refresh();wire.requests.clear()
        val ticket=repo.prepareControl("seat");assertTrue(wire.requests.isEmpty())
        val result=repo.confirmControl(ticket.id)
        assertEquals("ACKNOWLEDGED",result.phase);assertTrue(result.sent);assertTrue(result.accepted);assertNotNull(result.readback)
        assertEquals(listOf("set_property2","vehicle_set_info"),wire.requests.map { it.endpointId })
        assertTrue(wire.requests.all { it.token==SYNTHETIC_TOKEN_B });assertEquals("28",wire.requests.first().body?.text("commond"))
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.confirmControl(ticket.id) }.code)
        val lockTicket = repo.prepareControl("unlock")
        val lockResult = repo.confirmControl(lockTicket.id)
        assertEquals("ACKNOWLEDGED", lockResult.phase)
        assertEquals(listOf("car_cmd", "net_unlock", "vcu_lock_status"), wire.requests.takeLast(3).map { it.endpointId })
        assertEquals("synthetic-secret-1-$SYNTHETIC_VEHICLE", wire.requests[wire.requests.size - 2].body?.text("secret"))
    }
    @Test fun commandReadbackFailureIsUnknownEvenWhenCloudAccepted() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load();repo.refresh()
        wire.handler={ req -> if (req.endpointId=="vehicle_set_info") AppReply(code="NETWORK") else wire.reply(req) }
        val result=repo.confirmControl(repo.prepareControl("seat").id)
        assertTrue(result.accepted);assertEquals("OUTCOME_UNKNOWN",result.phase);assertEquals("CONTROL_OUTCOME_UNKNOWN",result.error)
    }
    @Test fun controlTicketInvalidatesOnOwnerSwitchAndHornStopsAfterFirstRejection() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load();repo.refresh()
        val stale=repo.prepareControl("horn");repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE);wire.requests.clear()
        assertFailsWith<AppFailure> { repo.confirmControl(stale.id) };assertTrue(wire.requests.isEmpty())
        wire.handler={ req -> if (req.endpointId=="car_cmd") AppReply(code="SERVER_REJECTED",http=200) else wire.reply(req) }
        val result=repo.confirmControl(repo.prepareControl("horn").id)
        assertEquals("FAILED",result.phase);assertFalse(result.accepted);assertTrue(wire.requests.none { it.endpointId=="car_horn" })
        assertEquals("vehicle_home",wire.requests.last().endpointId)
    }
    @Test fun cancellationAfterDispatchReportsUnknownAndDoesNotRetryCommand() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load();repo.refresh()
        val entered=CompletableDeferred<Unit>();wire.requests.clear()
        wire.handler={ req -> if (req.endpointId=="car_ctrl_v2") { entered.complete(Unit);awaitCancellation() } else wire.reply(req) }
        val ticket=repo.prepareControl("loud");val task=launch { repo.confirmControl(ticket.id) };entered.await();task.cancelAndJoin()
        assertEquals("OUTCOME_UNKNOWN",repo.state.value.control?.phase);assertTrue(repo.state.value.control?.sent==true)
        assertEquals(1,wire.requests.count { it.endpointId=="car_ctrl_v2" })
    }
    @Test fun supersededRefreshCancellationCannotClearNewRefreshBusyOrPublishCancelled() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load()
        val firstEntered=CompletableDeferred<Unit>();val secondEntered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var lists=0
        wire.handler={ req -> if (req.endpointId=="vehicle_list") { lists++;if (lists==1) { firstEntered.complete(Unit);awaitCancellation() } else {secondEntered.complete(Unit);release.await()} };wire.reply(req) }
        val old=launch { repo.refresh() };firstEntered.await()
        val newer=async { repo.refresh() };secondEntered.await();old.cancelAndJoin()
        assertTrue(repo.state.value.busy);assertEquals("",repo.state.value.error)
        release.complete(Unit);newer.await();assertFalse(repo.state.value.busy);assertEquals("",repo.state.value.error)
    }
    @Test fun detailAuthRejectionRevokesVehicleConfirmationAuthorization() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire);repo.load()
        wire.handler={ req -> if (req.endpointId=="battery_info") AppReply(code="AUTH_EXPIRED",auth=true,http=401) else wire.reply(req) };repo.refresh()
        assertEquals("AUTH_EXPIRED",repo.state.value.error)
        assertEquals("VEHICLE_VERIFICATION_REQUIRED",assertFailsWith<AppFailure> { repo.prepareControl("seat") }.code)
    }
    @Test fun expiredControlTicketNeverDispatchesAndLateControlResultCannotReachNewOwner() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p);val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire);repo.load();repo.refresh()
        val expired=repo.prepareControl("seat");p.now=expired.expiresAt;wire.requests.clear()
        assertEquals("CONFIRMATION_EXPIRED",assertFailsWith<AppFailure> { repo.confirmControl(expired.id) }.code);assertTrue(wire.requests.isEmpty())
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="set_property2") { entered.complete(Unit);release.await() };wire.reply(req) }
        val ticket=repo.prepareControl("seat");val task=async { repo.confirmControl(ticket.id) };entered.await()
        repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE);release.complete(Unit);val oldResult=task.await()
        assertEquals("OUTCOME_UNKNOWN",oldResult.phase);assertNull(repo.state.value.control)
        assertEquals(syntheticB.id,repo.state.value.vehicle?.ownerAccountId);assertEquals("",repo.state.value.error)
        assertEquals(1,wire.requests.size)
    }
    @Test fun customAudioLoadDeleteUsesExactQueriesBodyAndVerifiedReadback() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p)
        val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire)
        repo.load(); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE); repo.refresh(); wire.requests.clear()
        var lists=0
        wire.handler={ req ->
            when (req.endpointId) {
                "custom_audio_list" -> {
                    lists++
                    AppReply(ok=true,code="10000",http=200,data=buildJsonObject {
                        put("audioList",buildJsonArray {
                            if (lists==1) add(buildJsonObject { put("id","8"); put("showName","tone") })
                        })
                    })
                }
                "custom_audio_delete" -> AppReply(ok=true,code="10000",http=200)
                else -> wire.reply(req)
            }
        }
        val loaded=repo.loadCustomAudio(settingFlag="1",vehicleAction="PLAY")
        assertTrue(loaded.ok)
        val list=wire.requests.first { it.endpointId=="custom_audio_list" }
        assertEquals(mapOf("vinNo" to SYNTHETIC_VEHICLE,"settingFlag" to "1","vehicleAction" to "PLAY"),list.query)
        assertEquals(SYNTHETIC_TOKEN_B,list.token)
        val deleted=repo.deleteCustomAudio("8")
        assertTrue(deleted.ok);assertEquals("10000",deleted.code)
        val del=wire.requests.first { it.endpointId=="custom_audio_delete" }
        assertEquals("POST",del.method);assertEquals("{\"vinNo\":\"$SYNTHETIC_VEHICLE\",\"audioId\":\"8\",\"cacheAudioId\":\"\"}",del.body.toString())
        assertEquals(2,wire.requests.count { it.endpointId=="custom_audio_list" })
        assertTrue(repo.state.value.responses.containsKey("custom_audio_list"))
        assertTrue(repo.state.value.responses.containsKey("custom_audio_delete"))
    }

    @Test fun customAudioLateResultAfterVehicleSwitchIsDiscarded() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p)
        val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())),p,wire); repo.load()
        val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
        wire.handler={ req ->
            if (req.endpointId=="custom_audio_list") { entered.complete(Unit); release.await() }
            wire.reply(req)
        }
        val task=async { runCatching { repo.loadCustomAudio() } }
        entered.await(); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE); release.complete(Unit); task.await()
        assertTrue(repo.state.value.responses.isEmpty()); assertEquals(syntheticB.id,repo.state.value.vehicle?.ownerAccountId)
    }

    @Test fun removalAndReloadKeepOtherOwnerAndPrivacyButClearForeignHistory() = runTest {
        val p=SyntheticPlatform();val s=syntheticState().copy(mapVisible=true,history=listOf(
            AppHistorySample(syntheticA.id,syntheticB.id,SYNTHETIC_VEHICLE,p.now,soc=50.0),
            AppHistorySample(syntheticB.id,syntheticB.id,SYNTHETIC_VEHICLE,p.now,soc=60.0)))
        val store=SyntheticStore(AppSnapshotCodec.encode(s));val repo=AppRepository(store,p,SyntheticTransport(p));repo.load();repo.removeAccount(syntheticA.id)
        val again=AppRepository(store,p,SyntheticTransport(p));again.load()
        assertEquals(syntheticB.id,again.state.value.account?.id);assertEquals(1,again.state.value.vehicles.size)
        assertEquals(1,again.state.value.history.size);assertEquals(syntheticB.id,again.state.value.history.single().accountId)
        assertTrue(again.state.value.mapVisible)
    }

    @Test fun profileRefreshSanitizesControlCharsAndLongNicknameBeforePersist() = runTest {
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState()))
        val platform = SyntheticPlatform()
        val longBadNick = "  猫娘" + "昵".repeat(95)
        val transport = object : AppTransport {
            override suspend fun execute(request: AppRequest): AppReply = when (request.endpointId) {
                "user_info" -> AppReply(
                    ok = true, http = 200,
                    data = buildJsonObject {
                        put("uid", SYNTHETIC_UID_A)
                        put("nickName", longBadNick)
                    },
                    requestAt = platform.now, receivedAt = platform.now + 100,
                )
                else -> AppReply(ok = false, code = "HTTP_404", http = 404, requestAt = platform.now, receivedAt = platform.now + 100)
            }
        }
        val repo = AppRepository(store, platform, transport)
        repo.load()
        repo.refreshProfile("2026-12")
        val saved = AppSnapshotCodec.decode(checkNotNull(store.value))
        val confirmed = saved.accounts.first { it.id == syntheticA.id }.confirmedName
        assertEquals(80, confirmed.length)
        assertFalse(confirmed.any { it.code < 32 || it.code == 127 })
    }

    @Test fun commitTrimsOldestHistoryWhenSnapshotExceedsMaxBytes() = runTest {
        val platform = SyntheticPlatform()
        val padding = "x".repeat(960_000)
        val hugeRaw = buildJsonObject {
            put("vinNo", SYNTHETIC_VEHICLE)
            put("vehicleName", "Synthetic")
            put("padding", padding)
        }
        val base = syntheticState().let { s ->
            s.copy(
                vehicles = s.vehicles.map { if (it.ownerAccountId == syntheticA.id) it.copy(raw = hugeRaw) else it },
                history = (1..420).map { idx ->
                    AppHistorySample(syntheticA.id, syntheticA.id, SYNTHETIC_VEHICLE, platform.now - 500_000L + idx * 1000L, 72.1, 25.0, 80.0)
                },
            )
        }
        val encodedBase = AppSnapshotCodec.encode(base)
        assertTrue(encodedBase.encodeToByteArray().size > 1_000_000)
        val store = SyntheticStore(encodedBase)
        val transport = object : AppTransport {
            override suspend fun execute(request: AppRequest): AppReply = when (request.endpointId) {
                "vehicle_list" -> AppReply(ok = true, http = 200, data = JsonArray(listOf(buildJsonObject {
                    put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic")
                    if (request.token == SYNTHETIC_TOKEN_A) put("padding", padding + "y".repeat(50_000))
                })), requestAt = platform.now, receivedAt = platform.now + 100)
                "vehicle_home" -> AppReply(ok = true, http = 200, data = buildJsonObject { put("bmssoc", 81); put("voltage", 72.5) }, requestAt = platform.now, receivedAt = platform.now + 100)
                "battery_info" -> AppReply(ok = true, http = 200, data = buildJsonObject { put("soc", 81); put("voltage", 72.5) }, requestAt = platform.now, receivedAt = platform.now + 100)
                else -> AppReply(ok = true, http = 200, data = buildJsonObject {}, requestAt = platform.now, receivedAt = platform.now + 100)
            }
        }
        val repo = AppRepository(store, platform, transport)
        repo.load()
        repo.refresh()
        val saved = AppSnapshotCodec.decode(checkNotNull(store.value))
        assertTrue(saved.history.size < 420)
        assertTrue(checkNotNull(store.value).encodeToByteArray().size <= AppSnapshotCodec.MAX_BYTES)
    }
}
