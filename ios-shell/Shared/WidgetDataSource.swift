import Foundation

// 小组件的取数策略：「自己拉 + 快照兜底」。
//
// 顺序（每一步失败都往下退，绝不因为上层失败就把卡片清空）：
//   1. 有可用凭据 → 扩展自己调接口（官方 `ZHWidgetExtension` 同款做法）；
//   2. 命中缓存或接口失败 → 同一完整 owner 的合法缓存与宿主快照按组件来源时间择新；
//   3. 没凭据/缓存不可用 → 读主 App 写的前台快照。
//
// 这样既拿到「自己拉」的三个好处（无 180 秒 TTL、无残留 vehicleID、不依赖宿主存活），
// 又保留了弱网/未授权时的老行为。**任何异常都不得让卡片变成空白**——只有三条路
// 都真的没有数据时才如实显示「车况暂无数据」。
public struct WidgetDataSourceResult: Sendable, Equatable {
    public enum Origin: String, Sendable, Equatable {
        /// 扩展自己拉的（最新）。
        case live
        /// 扩展自己拉过的缓存。
        case cache
        /// 主 App 前台快照。
        case snapshot
        case none
    }

    public let snapshot: SystemSnapshot?
    public let origin: Origin
    /// 诊断码：live 成功为空；失败时是 `WidgetFetchError.code` 或 `snapshot_*`。
    public let reason: String
    /// Exact grant proof for independent data, only retained in memory until WidgetKit delivery.
    public let authorizationProof: String?
    fileprivate var supplementDeadline: TimeInterval?
    fileprivate var supplemented = false

    public init(snapshot: SystemSnapshot?, origin: Origin, reason: String, authorizationProof: String? = nil) {
        self.snapshot = snapshot
        self.origin = origin
        self.reason = reason
        self.authorizationProof = authorizationProof
    }
}

public enum WidgetDataSource {
    /// 主路径自取缓存的窗口，与小组件 5 分钟刷新档对齐：
    /// 否则 getTimeline 醒来时缓存还年轻，直接命中旧值、整轮都不联网，
    /// 刷新节奏调得再短也读不到新数据。
    public static let fetchCacheSeconds: TimeInterval = 5 * 60
    /// 仅失败回退与图库预览沿用桌面 45 分钟窗口，不能据此跳过 5 分钟后的联网。
    public static let cacheMaxAgeSeconds: TimeInterval = 45 * 60

    // 进程内只共享实际联网及其一次提交。强刷不读热缓存；充电探测使用独立的取消链。
    private static let refreshes = Refreshes()
    private actor Refreshes {
        private struct Key: Hashable, Sendable {
            let owner: SystemSnapshotOwner
            let proof: String
        }
        private struct Flight {
            let task: Task<Void, Never>
            var waiters: [UUID: CheckedContinuation<WidgetDataSourceResult?, Never>]
        }
        private var flights: [Key: Flight] = [:]

        func join(owner: SystemSnapshotOwner, credential: WidgetCredential, proof: String,
                  at date: Date, force: Bool, deadline: TimeInterval? = nil) async -> WidgetDataSourceResult? {
            let key = Key(owner: owner, proof: proof)
            let id = UUID()
            return await withTaskCancellationHandler(operation: {
                await withCheckedContinuation { (continuation: CheckedContinuation<WidgetDataSourceResult?, Never>) in
                    guard !Task.isCancelled else { continuation.resume(returning: nil); return }
                    if self.flights[key] != nil {
                        self.flights[key]?.waiters[id] = continuation
                        return
                    }
                    let task = Task<Void, Never> {
                        let result = await WidgetDataSource.refresh(owner, credential: credential, at: date, coreOnly: false, force: force, deadline: deadline)
                        // 最后一位等待者离开后可能已有同 key 新请求，取消的旧任务不得摘走它。
                        guard !Task.isCancelled, let flight = self.flights.removeValue(forKey: key) else { return }
                        for waiter in flight.waiters.values { waiter.resume(returning: result) }
                    }
                    self.flights[key] = Flight(task: task, waiters: [id: continuation])
                }
            }, onCancel: { Task { await self.cancel(key, id: id) } })
        }

        private func cancel(_ key: Key, id: UUID) {
            guard let waiter = self.flights[key]?.waiters.removeValue(forKey: id) else { return }
            if self.flights[key]?.waiters.isEmpty == true { self.flights.removeValue(forKey: key)?.task.cancel() }
            waiter.resume(returning: nil)
        }
    }

    public static func removingAccountStats(_ snapshot: SystemSnapshot) -> SystemSnapshot {
        guard let vehicle = snapshot.vehicle, vehicle.integral != nil || vehicle.unread != nil else { return snapshot }
        let projected = SystemVehicleSnapshot(name: vehicle.name, vinDisplaySuffix: vehicle.vinDisplaySuffix,
            socPercent: vehicle.socPercent, socUpdatedAt: vehicle.socUpdatedAt,
            charging: vehicle.charging, chargingUpdatedAt: vehicle.chargingUpdatedAt,
            chargeProgressPercent: vehicle.chargeProgressPercent,
            chargeProgressUpdatedAt: vehicle.chargeProgressUpdatedAt, updatedAt: vehicle.updatedAt,
            voltage: vehicle.voltage, current: vehicle.current, power: vehicle.power,
            lockState: vehicle.lockState, seatState: vehicle.seatState, online: vehicle.online,
            todayMileKm: vehicle.todayMileKm, lastMileKm: vehicle.lastMileKm,
            lastRideMinutes: vehicle.lastRideMinutes, totalMileKm: vehicle.totalMileKm,
            rangeKm: vehicle.rangeKm, integral: nil, unread: nil,
            tireFrontBar: vehicle.tireFrontBar, tireRearBar: vehicle.tireRearBar,
            tireFrontTemp: vehicle.tireFrontTemp, tireRearTemp: vehicle.tireRearTemp,
            statsUpdatedAt: vehicle.statsUpdatedAt, dualDisplay: vehicle.dualDisplay)
        return SystemSnapshot(owner: snapshot.owner, capturedAt: snapshot.capturedAt,
            expiresAt: snapshot.expiresAt, vehicle: projected, ride: snapshot.ride, gauge: snapshot.gauge)
    }

    private static func safeCache(_ snapshot: SystemSnapshot) -> SystemSnapshot {
        guard snapshot.vehicle?.integral != nil || snapshot.vehicle?.unread != nil else { return snapshot }
        let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner)
        return WidgetVehicleClient.allowsAccount(settings, owner: snapshot.owner) ? snapshot : removingAccountStats(snapshot)
    }

    public static func needsSupplement(_ snapshot: SystemSnapshot, at date: Date) -> Bool {
        guard let vehicle = snapshot.vehicle, let credential = WidgetCredentialStore.read(at: date),
              credential.ownerID == snapshot.owner.ownerIdentifierString,
              let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner) else { return false }
        let attempts = WidgetFetchCache.read(owner: snapshot.owner, grantAt: credential.updatedAt)?.attempts ?? [:]
        return !WidgetVehicleClient.missingFields(settings, owner: snapshot.owner, vehicle: vehicle,
                                                  at: date, attempts: attempts).isEmpty
    }

    /// 手动刷新绕过普通热缓存；仍须服从归属、授权与服务端限流。
    public static func load(at date: Date = Date(), force: Bool = false,
                            coreOnly: Bool = false) async -> WidgetDataSourceResult {
        guard !Task.isCancelled else { return currentSnapshot(at: date, reason: "cancelled") }
        guard let activeOwner = try? SystemSnapshotStore.currentOwner(),
              let credential = WidgetCredentialStore.read(at: date),
              credential.ownerID == activeOwner.ownerIdentifierString else {
            return currentSnapshot(at: date, reason: "no_credential")
        }
        if coreOnly { return await refresh(activeOwner, credential: credential, at: date, coreOnly: true, force: true) }
        if !force {
            let local = loadLocal(at: date)
            if let snapshot = local.snapshot, snapshot.owner == activeOwner,
               SystemSnapshotFreshness.isFresh(SystemActivityPolicy.widgetSourceAt(snapshot, at: date),
                                                at: date, maxAgeSeconds: fetchCacheSeconds),
               !needsSupplement(snapshot, at: date) { return local }
        }
        guard let proof = credential.deliveryProof else { return currentSnapshot(at: date, reason: "stale_credential") }
        guard let result = await refreshes.join(owner: activeOwner, credential: credential, proof: proof,
                                                at: date, force: force),
              !Task.isCancelled else { return currentSnapshot(at: Date(), reason: "cancelled") }
        // 强刷若恰好加入仅补项的请求，仍需取一次核心；后来的尺寸只为新缺项再汇合一次。
        let now = Date()
        let manualCore = force && result.supplemented
        let remaining = (result.supplementDeadline ?? 0) - ProcessInfo.processInfo.systemUptime
        if let snapshot = result.snapshot, snapshot.owner == activeOwner,
           manualCore || (remaining > 0 && needsSupplement(snapshot, at: now)) {
            guard let next = await refreshes.join(owner: activeOwner, credential: credential, proof: proof,
                    at: now, force: manualCore, deadline: manualCore ? nil : result.supplementDeadline),
                  !Task.isCancelled else { return currentSnapshot(at: now, reason: "cancelled") }
            if !manualCore, result.origin == .live, next.origin == .cache, next.snapshot == result.snapshot,
               next.authorizationProof == result.authorizationProof { return result }
            return next
        }
        return result
    }

    private static func refresh(_ activeOwner: SystemSnapshotOwner, credential: WidgetCredential,
                                at date: Date, coreOnly: Bool, force: Bool, deadline: TimeInterval? = nil) async -> WidgetDataSourceResult {
        let settings = coreOnly ? nil : (try? SystemSnapshotStore.widgetSettings(expectedOwner: activeOwner))
        guard !Task.isCancelled, let batch = WidgetCredentialStore.beginRefresh(owner: activeOwner,
                matching: credential, coreOnly: coreOnly) else {
            return currentSnapshot(at: Date(), reason: "stale_credential")
        }
        var seed: SystemVehicleSnapshot?
        if !force {
            let local = loadLocal(at: date)
            if let hot = local.snapshot, hot.owner == activeOwner, let vehicle = hot.vehicle,
               SystemSnapshotFreshness.isFresh(SystemActivityPolicy.widgetSourceAt(hot, at: date),
                                                at: date, maxAgeSeconds: fetchCacheSeconds) {
                let missing = WidgetVehicleClient.missingFields(settings, owner: activeOwner, vehicle: vehicle,
                                                               at: date, attempts: batch.attempts)
                guard !missing.isEmpty else { return local }
                // 旧统计时钟已失效或跨日时，不能用补项给旧值续期。
                let reusable = vehicle.statsUpdatedAt.map { time in
                    SystemSnapshotFreshness.isFresh(time, at: date, maxAgeSeconds: fetchCacheSeconds)
                        && SystemSnapshotFreshness.rideCalendar.isDate(Date(timeIntervalSince1970: Double(time) / 1000),
                                                                       inSameDayAs: date)
                } ?? true
                if reusable && !missing.contains(where: { WidgetVehicleClient.group($0) == .core }) {
                    seed = safeCache(hot).vehicle
                }
            }
        }
        if let deadline, seed == nil || ProcessInfo.processInfo.systemUptime >= deadline { return loadLocal() }
        if let attempt = batch.attempts[.core], attempt.blocks(at: date, force: force),
           attempt.outcome == .limited || attempt.outcome == .denied || (seed == nil && attempt.outcome == .failed) {
            return fallback(batch, credential: credential, at: date, reason: "core_" + attempt.outcome.rawValue)
        }
        let result = await WidgetVehicleClient.fetch(credential, at: date, coreOnly: coreOnly, settings: settings,
                                                     batch: batch, seed: seed, force: force, until: deadline)
        guard !Task.isCancelled else { return currentSnapshot(at: Date(), reason: "cancelled") }
        let liveReason: String
        let completedAt = Date()
        // success / failure 都会继续读写数据，必须在分流前复核完整授权。
        // 只比 owner 会漏掉同车换 token、换密钥和撤权；Equatable 也包含 updatedAt。
        guard let currentOwner = try? SystemSnapshotStore.currentOwner(),
              currentOwner == activeOwner,
              currentOwner.ownerIdentifierString == credential.ownerID,
              WidgetCredentialStore.read(at: completedAt) == credential else {
            return currentSnapshot(at: completedAt, reason: "stale_credential")
        }
        switch result {
        case .success(let vehicle):
            if let snapshot = makeSnapshot(vehicle, credential: credential, owner: currentOwner, at: completedAt) {
                guard !Task.isCancelled,
                      WidgetCredentialStore.commitRefresh(snapshot, matching: credential, vehicle: vehicle) else {
                    let latest = WidgetFetchCache.read(owner: currentOwner, grantAt: credential.updatedAt)
                    return fallback(latest ?? batch, credential: credential, at: completedAt, reason: "refresh_commit_rejected")
                }
                guard WidgetCredentialStore.permitsDelivery(owner: snapshot.owner, matching: credential) else {
                    return currentSnapshot(at: Date(), reason: "stale_credential")
                }
                let outcomes = vehicle.attempts.values.map { $0.outcome }
                let reason = [WidgetFetchAttempt.Outcome.limited, .denied, .failed, .empty, .partial].first { outcomes.contains($0) }
                var delivery = WidgetDataSourceResult(snapshot: safeCache(snapshot),
                    origin: vehicle.seed == nil || vehicle.hasStatistics ? .live : .cache,
                    reason: reason.map { "fields_" + $0.rawValue } ?? "", authorizationProof: credential.deliveryProof)
                delivery.supplemented = vehicle.seed != nil
                delivery.supplementDeadline = vehicle.supplementDeadline
                return delivery
            }
            liveReason = "snapshot_invalid"
        case .failure(let error):
            WidgetCredentialStore.recordFailure(batch, matching: credential, error: error, coreOnly: coreOnly)
            liveReason = error.code
        }
        let latest = WidgetFetchCache.read(owner: currentOwner, grantAt: credential.updatedAt)
        return fallback(latest ?? batch, credential: credential, at: completedAt, reason: liveReason)
    }

    private static func fallback(_ batch: WidgetFetchCache.Record, credential: WidgetCredential,
                                 at date: Date, reason: String) -> WidgetDataSourceResult {
        if let cached = batch.cached(at: date, maxAgeSeconds: cacheMaxAgeSeconds) {
            return preferredLocal(cached, owner: batch.owner, credential: credential, at: date, reason: reason)
        }
        return currentSnapshot(at: date, reason: reason)
    }

    /// 图库预览和时间线超时只读本地。
    public static func loadLocal(at date: Date = Date()) -> WidgetDataSourceResult {
        if let active = try? SystemSnapshotStore.currentOwner(), let credential = WidgetCredentialStore.read(at: date),
           credential.ownerID == active.ownerIdentifierString,
           let batch = WidgetFetchCache.read(owner: active, grantAt: credential.updatedAt) {
            return fallback(batch, credential: credential, at: date, reason: "")
        }
        return currentSnapshot(at: date, reason: "local_fallback")
    }

    /// 三条本地路径共用整份择新：不拼接字段，避免账号/车辆或不同采样批次混用。
    private static func preferredLocal(_ cached: SystemSnapshot, owner: SystemSnapshotOwner,
                                       credential: WidgetCredential, at date: Date,
                                       reason: String) -> WidgetDataSourceResult {
        let host = currentSnapshot(at: date, reason: reason)
        // 读宿主快照也可能遇到换车/撤权；在交付缓存前再次核对完整 owner 和完整凭据。
        guard (try? SystemSnapshotStore.currentOwner()) == owner,
              host.snapshot.map({ $0.owner == owner }) ?? true,
              owner.ownerIdentifierString == credential.ownerID,
              WidgetCredentialStore.read(at: date) == credential else {
            return currentSnapshot(at: date, reason: "stale_credential")
        }
        guard (try? cached.validated(expectedOwner: owner, now: date)) != nil else { return host }
        if let snapshot = host.snapshot, snapshot.owner == owner,
           prefersHost(snapshot, over: cached, at: date,
                       settings: try? SystemSnapshotStore.widgetSettings(expectedOwner: owner)) {
            return host
        }
        let presented = SystemSnapshotStore.applyingDualDisplay(safeCache(cached))
        guard WidgetCredentialStore.permitsDelivery(owner: owner, matching: credential) else {
            return currentSnapshot(at: Date(), reason: "stale_credential")
        }
        return WidgetDataSourceResult(snapshot: presented, origin: .cache, reason: reason,
                                      authorizationProof: credential.deliveryProof)
    }

    // 两份均已验证。仅纯统计快照允许用统计时钟作来源，不能借补项给旧电量续鲜。
    static func prefersHost(_ host: SystemSnapshot, over cached: SystemSnapshot, at date: Date,
                            settings: @autoclosure () -> SystemWidgetSettings?) -> Bool {
        guard let hostTime = SystemActivityPolicy.widgetSourceAt(host, at: date) else { return false }
        let cacheTime = SystemActivityPolicy.widgetSourceAt(cached, at: date) ?? 0
        if hostTime != cacheTime { return hostTime > cacheTime }
        // 同一采样的补项可能保留原统计时钟。优先实际补齐展示字段的一份，平手再比统计时钟。
        guard let current = host.vehicle, let prior = cached.vehicle else { return false }
        let projection = settings()
        func missing(_ vehicle: SystemVehicleSnapshot) -> Int {
            WidgetVehicleClient.missingFields(projection, owner: host.owner, vehicle: vehicle, at: date,
                                              attempts: [:], maxAgeSeconds: cacheMaxAgeSeconds).count
        }
        let hostMissing = missing(current), cacheMissing = missing(prior)
        if hostMissing != cacheMissing { return hostMissing < cacheMissing }
        return (current.statsUpdatedAt ?? 0) > (prior.statsUpdatedAt ?? 0)
    }

    private static func currentSnapshot(at date: Date, reason: String) -> WidgetDataSourceResult {
        // 保留合法的最后车况，过期由展示层标注；读取不能把真实采样时间改成现在。
        do {
            if let snapshot = try SystemSnapshotStore.readCurrent(now: date), snapshot.vehicle != nil {
                return WidgetDataSourceResult(snapshot: SystemSnapshotStore.applyingDualDisplay(snapshot), origin: .snapshot, reason: reason)
            }
        } catch {
            let code = (error as? SystemSnapshotError)?.code ?? "snapshot_read_failed"
            return WidgetDataSourceResult(snapshot: nil, origin: .none, reason: code)
        }
        return WidgetDataSourceResult(snapshot: nil, origin: .none, reason: reason)
    }

    /// 把接口结果拼成共享 schema 的快照。构造不出合规数据就返回 nil（调用方退回缓存/快照）。
    ///
    /// 时间全部用**响应到达时刻**（`sampledAt` / `statsUpdatedAt`），不用服务端的
    /// `refreshTime`：那个是车机上报时间，可能比本地时钟旧几分钟，会让卡片一加上就「可能已过期」。
    ///
    /// **必须自己过一遍 `validated()`**：这份快照会进缓存、被扩展当权威数据渲染，
    /// 一旦违反 schema（时间倒挂、owner 非法、数值越界）就该当场失败，
    /// 而不是等渲染时显示成一片「--」还查不出原因。
    private static func makeSnapshot(_ vehicle: WidgetFetchedVehicle,
                                     credential: WidgetCredential, owner: SystemSnapshotOwner,
                                     at date: Date) -> SystemSnapshot? {
        // 沿用刚复核的完整 owner（含 accountHash），不能从短 id 重建并丢掉账号归属。
        guard owner.isValid, owner.ownerIdentifierString == credential.ownerID else { return nil }
        let suffix = credential.vin.utf8.count > 6 ? String(credential.vin.suffix(4)) : nil
        let statsAt = vehicle.statsUpdatedAt
        let prior = vehicle.seed
        let value = SystemVehicleSnapshot(
            name: prior?.name ?? vehicle.name, vinDisplaySuffix: suffix,
            socPercent: prior?.socPercent ?? vehicle.socPercent,
            socUpdatedAt: prior?.socUpdatedAt ?? (vehicle.socPercent == nil ? nil : vehicle.sampledAt),
            charging: prior?.charging ?? vehicle.charging,
            chargingUpdatedAt: prior?.chargingUpdatedAt ?? (vehicle.charging == nil ? nil : vehicle.sampledAt),
            chargeProgressPercent: prior?.chargeProgressPercent ?? vehicle.chargeProgressPercent,
            chargeProgressUpdatedAt: prior?.chargeProgressUpdatedAt ?? (vehicle.chargeProgressPercent == nil ? nil : vehicle.sampledAt),
            updatedAt: prior?.updatedAt ?? vehicle.sampledAt,
            voltage: vehicle.voltage ?? prior?.voltage,
            current: vehicle.current ?? prior?.current,
            power: vehicle.power ?? prior?.power,
            lockState: vehicle.lockState ?? prior?.lockState,
            seatState: vehicle.seatState ?? prior?.seatState,
            online: vehicle.online ?? prior?.online,
            todayMileKm: vehicle.todayMileKm ?? prior?.todayMileKm,
            lastMileKm: vehicle.lastMileKm ?? prior?.lastMileKm,
            lastRideMinutes: vehicle.lastRideMinutes ?? prior?.lastRideMinutes,
            totalMileKm: vehicle.totalMileKm ?? prior?.totalMileKm,
            rangeKm: vehicle.rangeKm ?? prior?.rangeKm,
            integral: vehicle.integral ?? prior?.integral,
            unread: vehicle.unread ?? prior?.unread,
            tireFrontBar: vehicle.tireFrontBar ?? prior?.tireFrontBar,
            tireRearBar: vehicle.tireRearBar ?? prior?.tireRearBar,
            tireFrontTemp: vehicle.tireFrontTemp ?? prior?.tireFrontTemp,
            tireRearTemp: vehicle.tireRearTemp ?? prior?.tireRearTemp,
            statsUpdatedAt: statsAt,
            dualDisplay: SystemSnapshotStore.dualDisplay(expectedOwner: owner))
        // A supplement changes the wrapper time only, never the core or control lifetime.
        let captured = max(vehicle.sampledAt, statsAt ?? 0)
        let snapshot = SystemSnapshot(owner: owner, capturedAt: captured,
                                      expiresAt: vehicle.sampledAt + SystemSnapshot.maxLifetimeMs,
                                      vehicle: value)
        return (try? snapshot.validated(expectedOwner: owner, now: date)) == nil ? nil : snapshot
    }
}
