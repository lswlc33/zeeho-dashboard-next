import Foundation
import Darwin
#if os(iOS)
import CryptoKit
import Security
#endif

// Never export credentials without explicit independent-refresh approval.
public struct WidgetCredential: Codable, Equatable, Sendable {
    /// 匿名 owner id（accountVINHash.scopeID），与快照/车模素材同一拼法。
    /// 空串表示「没绑定具体车辆」，此时扩展不自己拉，只用快照兜底。
    public var ownerID: String
    /// 原始 VIN：接口路径要它。只存在 App Group 内部，绝不进快照/日志。
    public var vin: String
    /// app 域 token（tapi.zeehoev.com）。
    public var token: String
    /// app 域 appId / 签名密钥。
    public var appID: String
    public var appSecret: String
    /// 写入时刻（毫秒）。扩展据此判断这份凭据是否还有效，过期就只用快照。
    public var updatedAt: Int64

    public init(ownerID: String, vin: String, token: String, appID: String,
                appSecret: String, updatedAt: Int64) {
        self.ownerID = ownerID
        self.vin = vin
        self.token = token
        self.appID = appID
        self.appSecret = appSecret
        self.updatedAt = updatedAt
    }

    /// 与 `IOSBackgroundCredential.isValid` 同一套判据：非空、长度受限、无控制字符。
    public var isValid: Bool {
        [ownerID, vin, token, appID, appSecret].allSatisfy { value in
            !value.isEmpty && value.utf8.count <= 4096
                && !value.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) }
        }
            && SystemSnapshotStore.ownerIdentifier(ownerID) != nil
            && updatedAt > 0
    }

    /// 续期只允许同一份前台授权材料；时间戳不同不代表可以用旧 Keychain 覆盖新 token。
    public func matchesMaterial(_ other: WidgetCredential) -> Bool {
        ownerID == other.ownerID && vin == other.vin && token == other.token
            && appID == other.appID && appSecret == other.appSecret
    }

    /// In-memory delivery proof; never persisted in snapshots or written to diagnostics.
    /// Covers the complete material and grant timestamp without carrying secrets into entries.
    public var deliveryProof: String? {
        #if os(iOS)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let bytes = try? encoder.encode(self) else { return nil }
        return SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        #else
        return nil
        #endif
    }

    /// 是否还在可用期内。
    ///
    /// 窗口给 30 天：用户完全可能连续几周不开 App，而小组件仍应该能自己刷新车况
    /// （这正是「不依赖宿主存活」的意义）。同材料同步仅在最后一天续期；一旦过期，
    /// 扩展只能读取宿主快照，不能靠独立采样自行延长授权。
    public func isUsable(at date: Date = Date(), maxAgeSeconds: Double = 30 * 24 * 3600) -> Bool {
        guard isValid else { return false }
        let age = date.timeIntervalSince1970 - Double(updatedAt) / 1000
        return age >= -SystemSnapshotFreshness.futureToleranceSeconds && age < maxAgeSeconds
    }
}


/// Optional read-only refresh credential. Only AES-GCM ciphertext enters the isolated
/// App Group; the random key lives in a nonsynchronizing, device-only shared Keychain.
public enum WidgetCredentialStore {
    private static let directoryName = "WidgetCredentials-v1"
    private static let fileName = "widget-credential.aesgcm"
    private static let maxBytes = 20 * 1024
    private static let service = "io.github.lswlc33.zeehocoui.widget-key.v1"
    private static let lock = NSRecursiveLock()

    private static func directoryURL() throws -> URL {
        try SystemSnapshotStore.containerURL().appendingPathComponent(directoryName, isDirectory: true)
    }
    private static func fileURL() throws -> URL { try directoryURL().appendingPathComponent(fileName) }

    // Cross-process lock: a refresh cannot renew across logout/revocation.
    private static func coordinated<T>(_ body: () throws -> T) throws -> T {
        guard lock.lock(before: Date(timeIntervalSinceNow: 0.1)) else { throw SystemSnapshotError("credential_store_busy") }
        defer { lock.unlock() }
        let root = try SystemSnapshotStore.containerURL()
        let fd = open(root.appendingPathComponent(".credential.lock").path,
                      O_CREAT | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
        guard fd >= 0 else { throw SystemSnapshotError("credential_lock_unavailable") }
        defer { close(fd) }
        for attempt in 0...20 {
            if flock(fd, LOCK_EX | LOCK_NB) == 0 { break }
            guard errno == EWOULDBLOCK, attempt < 20 else { throw SystemSnapshotError("credential_store_busy") }
            usleep(5_000)
        }
        defer { _ = flock(fd, LOCK_UN) }
        return try body()
    }

    #if os(iOS)
    // Re-signers may replace the team prefix. The shared App Group is also an iOS
    // Keychain access group. Never create a key in the host-only default group.
    private static var sharedGroups: [String] {
        let group = AppGroup.current()
        guard let named = Bundle.main.object(forInfoDictionaryKey: "ZeehoWidgetKeychainAccessGroup") as? String,
              !named.contains("$("), named.hasSuffix(".io.github.lswlc33.zeehocoui.widgets") else { return [group] }
        return [named, group]
    }

    private static func keyQuery(group: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
         kSecAttrAccount as String: "aes-gcm-key", kSecAttrSynchronizable as String: false,
         kSecAttrAccessGroup as String: group]
    }

    private static func key(create: Bool) throws -> SymmetricKey {
        let groups = sharedGroups
        for group in groups {
            var query = keyQuery(group: group)
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            var item: CFTypeRef?
            let status = SecItemCopyMatching(query as CFDictionary, &item)
            if status == errSecSuccess, let data = item as? Data, data.count == 32 {
                return SymmetricKey(data: data)
            }
            if status == errSecMissingEntitlement { continue }
            guard status == errSecItemNotFound else { throw SystemSnapshotError("widget_key_unavailable") }
            if !create { continue }
            let key = SymmetricKey(size: .bits256)
            var add = keyQuery(group: group)
            add[kSecValueData as String] = key.withUnsafeBytes { Data($0) }
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            let addStatus = SecItemAdd(add as CFDictionary, nil)
            if addStatus == errSecMissingEntitlement { continue }
            guard addStatus == errSecSuccess else { throw SystemSnapshotError("widget_key_save_failed") }
            return key
        }
        throw SystemSnapshotError("widget_key_unavailable")
    }
    private static func readUnlocked(at date: Date) -> WidgetCredential? {
        guard let url = try? fileURL(),
              let meta = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]),
              meta.isRegularFile == true, meta.isSymbolicLink != true,
              let size = meta.fileSize, size > 0, size <= maxBytes,
              let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        guard let data = try? handle.read(upToCount: maxBytes + 1), data.count <= maxBytes,
              let key = try? key(create: false),
              let box = try? AES.GCM.SealedBox(combined: data),
              let plain = try? AES.GCM.open(box, using: key),
              let value = try? JSONDecoder().decode(WidgetCredential.self, from: plain),
              value.isUsable(at: date),
              let active = try? SystemSnapshotStore.currentOwner(),
              active.ownerIdentifierString == value.ownerID else { return nil }
        return value
    }
    #endif

    public static func read(at date: Date = Date()) -> WidgetCredential? {
        #if os(iOS)
        return (try? coordinated { readUnlocked(at: date) }) ?? nil
        #else
        return nil
        #endif
    }

    @discardableResult public static func save(_ value: WidgetCredential) -> Bool {
        persist(value, renewingOnly: false)
    }

    @discardableResult public static func renew(matching value: WidgetCredential) -> Bool {
        persist(value, renewingOnly: true)
    }

    private static func persist(_ value: WidgetCredential, renewingOnly: Bool) -> Bool {
        #if os(iOS)
        return (try? coordinated {
            let now = Date()
            guard value.isUsable(at: now) else { return false }
            if let current = readUnlocked(at: now), current.matchesMaterial(value) {
                // updatedAt 也是在途请求和交付凭证的一部分。普通同步不改写它，续期不清缓存。
                guard value.updatedAt >= current.updatedAt else { return false }
                if value.updatedAt == current.updatedAt || current.isUsable(at: now.addingTimeInterval(24 * 3600)) {
                    return true
                }
                return try saveUnlocked(value)
            }
            guard !renewingOnly else { return false }
            guard WidgetFetchCache.clear() else { return false }
            return try saveUnlocked(value)
        }) ?? false
        #else
        return false
        #endif
    }
    #if os(iOS)
    private static func saveUnlocked(_ value: WidgetCredential) throws -> Bool {
        guard let active = try SystemSnapshotStore.currentOwner(),
              active.ownerIdentifierString == value.ownerID else { return false }
        let data = try JSONEncoder().encode(value)
        guard data.count <= maxBytes - 64 else { return false }
        let encoded = try AES.GCM.seal(data, using: key(create: true)).combined
        guard let encoded = encoded else { return false }
        let directory = try directoryURL()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                                              ofItemAtPath: directory.path)
        var url = try fileURL()
        try encoded.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var resource = URLResourceValues(); resource.isExcludedFromBackup = true
        try url.setResourceValues(resource)
        return true
    }
    #endif

    static func beginRefresh(owner: SystemSnapshotOwner, matching credential: WidgetCredential,
                             coreOnly: Bool) -> WidgetFetchCache.Record? {
        #if os(iOS)
        return try? coordinated { () -> WidgetFetchCache.Record? in
            guard !Task.isCancelled, readUnlocked(at: Date()) == credential,
                  try SystemSnapshotStore.currentOwner() == owner else { return nil }
            if coreOnly {
                return WidgetFetchCache.read(owner: owner, grantAt: credential.updatedAt)
                    ?? WidgetFetchCache.Record(owner: owner, grantAt: credential.updatedAt)
            }
            return WidgetFetchCache.begin(owner: owner, grantAt: credential.updatedAt)
        }
        #else
        return nil
        #endif
    }

    static func recordFailure(_ batch: WidgetFetchCache.Record, matching credential: WidgetCredential,
                              error: WidgetFetchError, coreOnly: Bool) {
        #if os(iOS)
        _ = try? coordinated {
            guard !Task.isCancelled, readUnlocked(at: Date()) == credential,
                  try SystemSnapshotStore.currentOwner() == batch.owner,
                  !coreOnly || error.stopsRequests else { return false }
            return WidgetFetchCache.fail(batch, error: error)
        }
        #endif
    }

    /// Lock order: credential -> snapshot store. Host releases its owner lock before clear().
    /// No await or recursive coordinated call is allowed inside this cross-process lock.
    public static func commitRefresh(_ snapshot: SystemSnapshot, matching credential: WidgetCredential,
                                     vehicle: WidgetFetchedVehicle) -> Bool {
        #if os(iOS)
        return (try? coordinated {
            guard readUnlocked(at: Date()) == credential,
                  let owner = try SystemSnapshotStore.currentOwner(), owner == snapshot.owner,
                  owner.ownerIdentifierString == credential.ownerID else { return false }
            if snapshot.vehicle?.integral != nil || snapshot.vehicle?.unread != nil {
                guard WidgetVehicleClient.allowsAccount(try SystemSnapshotStore.widgetSettings(expectedOwner: owner),
                                                        owner: owner) else { return false }
            }
            guard vehicle.grantAt == credential.updatedAt else { return false }
            guard !Task.isCancelled, vehicle.coreOnly || WidgetFetchCache.write(snapshot, vehicle: vehicle) else { return false }
            // Owner revocation can run independently of this lock; remove any late write.
            guard (try SystemSnapshotStore.currentOwner()) == owner else {
                if !vehicle.coreOnly { _ = WidgetFetchCache.clear() }
                return false
            }
            // 撤权不能插入缓存提交与历史追加之间。
            if vehicle.seed == nil { WidgetHistoryStore.append(vehicle, ownerID: credential.ownerID) }
            return true
        }) ?? false
        #else
        return false
        #endif
    }

    public static func permitsDelivery(owner: SystemSnapshotOwner, matching credential: WidgetCredential) -> Bool {
        #if os(iOS)
        return (try? coordinated {
            guard readUnlocked(at: Date()) == credential else { return false }
            return try SystemSnapshotStore.currentOwner() == owner
        }) ?? false
        #else
        return false
        #endif
    }

    /// Revoke cache and key in the same lock as refresh commit; failures remain observable.
    @discardableResult public static func clear() -> Bool {
        do {
            try coordinated {
                let cacheCleared = WidgetFetchCache.clear()
                #if os(iOS)
                // Delete only this service/account across accessible groups, including
                // legacy private keys. Reads and creation always specify a shared group.
                var query = keyQuery(group: AppGroup.current())
                query.removeValue(forKey: kSecAttrAccessGroup as String)
                let status = SecItemDelete(query as CFDictionary)
                guard status == errSecSuccess || status == errSecItemNotFound else {
                    throw SystemSnapshotError("widget_key_delete_failed")
                }
                #endif
                let directory = try directoryURL()
                if FileManager.default.fileExists(atPath: directory.path) {
                    try FileManager.default.removeItem(at: directory)
                }
                guard cacheCleared else { throw SystemSnapshotError("widget_cache_delete_failed") }
            }
            return true
        } catch { return false }
    }
}
