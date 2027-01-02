import Foundation

// 小组件自己拉到的车况在 App Group 里的短期缓存。
//
// 为什么需要缓存而不是每次渲染都打接口：
// · WidgetKit 一个时间线会渲染多次（快照预览、刷新、系统重绘），每次都联网既慢又费流量；
// · 「刷新」按钮是 AppIntent，执行完必须靠 `reloadTimelines` 让系统重读，而 intent 无法
//   把数据直接塞进渲染 —— 只能落一份缓存，让下一次读取命中。
//
// 版本二将快照、完整归属、授权时间、在途代次及冷却合为一个原子文件。
// 旧版裸快照无法证明账号数据来源，不作为新版缓存解码；不落盘授权摘要、请求参数或原始 VIN。
enum WidgetFetchGroup: String, Codable, Sendable { case core, ride, tires, integral, unread }

struct WidgetFetchAttempt: Codable, Sendable, Equatable {
    enum Outcome: String, Codable, Sendable { case value, partial, empty, denied, failed, limited }
    let outcome: Outcome
    let until: Date

    init(error: WidgetFetchError?, hasValue: Bool, at date: Date = Date()) {
        switch error {
        case .throttled(let retry): outcome = .limited; until = date.addingTimeInterval(retry)
        case .unauthorized, .noCredential: outcome = .denied; until = date.addingTimeInterval(900)
        case .some: outcome = .failed; until = date.addingTimeInterval(60)
        case .none:
            outcome = hasValue ? .value : .empty
            until = date.addingTimeInterval(hasValue ? 0 : 600)
        }
    }

    init(partialAt date: Date) {
        outcome = .partial
        until = date.addingTimeInterval(WidgetDataSource.fetchCacheSeconds)
    }

    func blocks(at date: Date, force: Bool, fullFetch: Bool = false) -> Bool {
        // 部分返回只抑制热缓存补项；新一轮从零组装时仍要重取已知可用的值。
        if fullFetch && outcome == .partial { return false }
        return date < until && (!force || outcome == .limited || outcome == .denied)
    }
}

public enum WidgetFetchCache {
    private static let directoryName = "WidgetFetch-v1"
    private static let fileName = "widget-fetch.json"
    private static let maxBytes = 16 * 1024

    private static func directoryURL() throws -> URL {
        try SystemSnapshotStore.containerURL().appendingPathComponent(directoryName, isDirectory: true)
    }

    private static func fileURL() throws -> URL {
        try directoryURL().appendingPathComponent(fileName, isDirectory: false)
    }

    struct Record: Codable, Sendable {
        let owner: SystemSnapshotOwner
        let grantAt: Int64
        var generation = UUID()
        var snapshot: SystemSnapshot?
        var sensorType: String?
        var attempts: [WidgetFetchGroup: WidgetFetchAttempt] = [:]

        func cached(at date: Date, maxAgeSeconds: Double) -> SystemSnapshot? {
            guard let snapshot, snapshot.vehicle != nil,
                  (try? snapshot.validated(expectedOwner: owner, now: date)) != nil,
                  SystemSnapshotFreshness.isFresh(SystemActivityPolicy.widgetSourceAt(snapshot, at: date),
                      at: date, maxAgeSeconds: maxAgeSeconds) else { return nil }
            return snapshot
        }
    }

    static func read(owner: SystemSnapshotOwner, grantAt: Int64) -> Record? {
        guard let data = boundedRead(try? fileURL(), limit: maxBytes),
              let record = try? JSONDecoder().decode(Record.self, from: data),
              record.owner == owner, record.grantAt == grantAt else { return nil }
        return record
    }

    // 调用方持有凭据跨进程锁。先占代次，后完成的旧请求不得覆盖更新的在途或已提交批次。
    static func begin(owner: SystemSnapshotOwner, grantAt: Int64) -> Record? {
        var batch = read(owner: owner, grantAt: grantAt) ?? Record(owner: owner, grantAt: grantAt)
        batch.generation = UUID()
        return persist(batch) ? batch : nil
    }

    static func fail(_ batch: Record, error: WidgetFetchError) -> Bool {
        let stored = read(owner: batch.owner, grantAt: batch.grantAt)
        // 仅首次轻量探测可能没有预占记录；绝不把已清除的在途快照重新写回。
        guard stored?.generation == batch.generation || (stored == nil && batch.snapshot == nil && error.stopsRequests) else { return false }
        var current = stored ?? Record(owner: batch.owner, grantAt: batch.grantAt)
        current.attempts[.core] = WidgetFetchAttempt(error: error, hasValue: false)
        return persist(current)
    }

    static func write(_ snapshot: SystemSnapshot, vehicle: WidgetFetchedVehicle) -> Bool {
        guard var batch = read(owner: snapshot.owner, grantAt: vehicle.grantAt),
              batch.generation == vehicle.generation,
              (try? snapshot.validated(expectedOwner: batch.owner)) != nil,
              let sampledAt = SystemActivityPolicy.widgetSourceAt(snapshot),
              sampledAt >= (batch.snapshot.flatMap { SystemActivityPolicy.widgetSourceAt($0) } ?? 0) else { return false }
        batch.snapshot = snapshot
        batch.sensorType = vehicle.sensorType
        batch.attempts.merge(vehicle.attempts) { _, latest in latest }
        return persist(batch)
    }

    private static func persist(_ record: Record) -> Bool {
        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
            let data = try encoder.encode(record)
            guard data.count <= maxBytes else { return false }
            let directory = try directoryURL()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            #if os(iOS)
            try FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: directory.path)
            #endif
            let url = try fileURL()
            #if os(iOS)
            try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try data.write(to: url, options: [.atomic])
            #endif
            var protected = url
            var resource = URLResourceValues()
            resource.isExcludedFromBackup = true
            try protected.setResourceValues(resource)
            return true
        } catch { return false }
    }

    @discardableResult public static func clear() -> Bool {
        do {
            let directory = try directoryURL()
            if FileManager.default.fileExists(atPath: directory.path) {
                try FileManager.default.removeItem(at: directory)
            }
            return true
        } catch { return false }
    }

    private static func boundedRead(_ url: URL?, limit: Int) -> Data? {
        guard let url = url,
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]),
              values.isRegularFile == true, values.isSymbolicLink != true,
              let size = values.fileSize, size > 0, size <= limit,
              let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        let data: Data?
        do { data = try handle.read(upToCount: limit + 1) } catch { return nil }
        guard let read = data, !read.isEmpty, read.count <= limit else { return nil }
        return read
    }
}
