import Foundation
import Darwin

/// Main App <-> widget command mailbox.
///
/// The mailbox is a one-shot, owner-bound handoff. A command without its original
/// owner scope or a fresh timestamp must never be rebound to the currently selected
/// vehicle by the host app.
public enum ZeehoWidgetCommandMailbox {
    public static let directoryName = "WidgetCommands"
    public static let fileName = "pending-command.json"
    public static let maxAgeMs: Int64 = 60_000

    public struct Command: Codable, Sendable {
        public let id: String
        public let action: String
        public let ownerID: String
        public let createdAt: Int64
    }

    private static func lockURL(_ root: URL) -> URL { root.appendingPathComponent(".command.lock") }

    private static func withLock<T>(_ root: URL, _ body: () throws -> T) throws -> T {
        let path = lockURL(root).path
        let descriptor = open(path, O_CREAT | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw CocoaError(.fileReadNoPermission) }
        defer { close(descriptor) }
        var locked = false
        for attempt in 0..<21 {
            if flock(descriptor, LOCK_EX | LOCK_NB) == 0 { locked = true; break }
            if attempt < 20 { usleep(5_000) }
        }
        guard locked else { throw CocoaError(.fileLocking) }
        defer { _ = flock(descriptor, LOCK_UN) }
        return try body()
    }

    // Only actions backed by the shared confirmation and repository path are accepted.
    private static let actions: Set<String> = ["horn", "seat", "loud"]

    public enum PostResult: Sendable { case posted, busy, unavailable }

    public static func authorizedOwner(for action: String) -> String? {
        guard actions.contains(action), let snapshot = WidgetDataSource.loadLocal().snapshot,
              snapshot.vehicle != nil, let settings = try? SystemSnapshotStore.widgetSettings(expectedOwner: snapshot.owner),
              settings.design.projectedOwner == snapshot.owner.ownerIdentifierString,
              settings.design.controlActions.contains(action), !snapshot.isStale() else { return nil }
        return snapshot.owner.ownerIdentifierString
    }

    // 调用方持有邮箱锁。读取失败不等于空邮箱；只有明确缺失或已失效才允许写入。
    private static func pending(at url: URL, now: Int64) throws -> Command? {
        let metadata: URLResourceValues
        do {
            metadata = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
            return nil
        }
        guard metadata.isRegularFile == true, metadata.isSymbolicLink != true, let size = metadata.fileSize else {
            throw CocoaError(.fileReadUnknown)
        }
        if (1...1024).contains(size) {
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            guard let data = try handle.read(upToCount: 1025), data.count == size else {
                throw CocoaError(.fileReadUnknown)
            }
            if let value = try? JSONDecoder().decode(Command.self, from: data),
               UUID(uuidString: value.id) != nil, actions.contains(value.action),
               SystemSnapshotStore.ownerIdentifier(value.ownerID) != nil, value.createdAt > 0,
               now >= value.createdAt, now - value.createdAt < maxAgeMs { return value }
        }
        try FileManager.default.removeItem(at: url)
        return nil
    }

    public static func post(_ action: String, ownerID: String) -> PostResult {
        guard SystemSnapshotStore.ownerIdentifier(ownerID) != nil,
              let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.current()) else { return .unavailable }
        let directory = root.appendingPathComponent(directoryName, isDirectory: true)
        let url = directory.appendingPathComponent(fileName)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let result = try withLock(root) { () -> PostResult in
                guard authorizedOwner(for: action) == ownerID else { return .unavailable }
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                guard try pending(at: url, now: now) == nil else { return .busy }
                let payload = Command(id: UUID().uuidString, action: action, ownerID: ownerID, createdAt: now)
                let data = try JSONEncoder().encode(payload)
                try data.write(to: url, options: [.atomic, .completeFileProtection])
                return .posted
            }
            if case .posted = result {
                NotificationCenter.default.post(name: Notification.Name("io.github.lswlc33.zeehocoui.vehicle-command-posted"), object: nil)
            }
            return result
        } catch { return .unavailable }
    }

    /// Explicit logout/disable revokes a queued confirmation request.
    public static func clear() {
        guard let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.current()) else { return }
        try? withLock(root) {
            let url = root.appendingPathComponent(directoryName).appendingPathComponent(fileName)
            if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
        }
    }

    /// 旧小组件命令永不重绑定到当前选中的 owner。
    public static func consume(ownerID: String, now: Int64? = nil) -> Command? {
        guard SystemSnapshotStore.ownerIdentifier(ownerID) != nil,
              let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.current()) else { return nil }
        let url = root.appendingPathComponent(directoryName, isDirectory: true).appendingPathComponent(fileName)
        return try? withLock(root) { () -> Command? in
            guard let value = try pending(at: url, now: now ?? Int64(Date().timeIntervalSince1970 * 1000)),
                  value.ownerID == ownerID else { return nil }
            // 在交给确认页之前删除；撤权、删除失败或等锁期间过期都不得执行。
            try FileManager.default.removeItem(at: url)
            guard authorizedOwner(for: value.action) == ownerID else { return nil }
            let deliveredAt = now ?? Int64(Date().timeIntervalSince1970 * 1000)
            guard deliveredAt >= value.createdAt, deliveredAt - value.createdAt < maxAgeMs else { return nil }
            return value
        }
    }
}
