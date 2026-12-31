import Foundation
import UIKit
import WidgetKit
import ZeehoSystemShared

/// Host-app-only artwork downloader. The shared/Widget extension target never performs network IO.
enum VehicleArtDownloader {
    static func downloadIfNeeded(_ raw: String, ownerID: String) {
        guard isApprovedURL(raw) else { return }
        Task.detached(priority: .utility) {
            guard SystemWidgetArt.needsDownload(ownerID: ownerID, sourceURL: raw), let url = URL(string: raw) else { return }
            var request = URLRequest(url: url)
            request.timeoutInterval = 15
            request.cachePolicy = .returnCacheDataElseLoad
            guard let (data, response) = try? await URLSession.shared.data(for: request),
                  let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
                  data.count > 0, data.count <= 8 * 1024 * 1024,
                  let image = UIImage(data: data), image.size.width > 0, image.size.height > 0 else { return }
            let ratio = min(1, min(Double(SystemWidgetArt.maxPixelWidth) / Double(image.size.width * image.scale),
                                   Double(SystemWidgetArt.maxPixelHeight) / Double(image.size.height * image.scale)))
            let size = CGSize(width: image.size.width * image.scale * ratio, height: image.size.height * image.scale * ratio)
            let scaled = UIGraphicsImageRenderer(size: size).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
            guard let png = scaled.pngData(), png.count <= SystemWidgetArt.maxBytes,
                  (try? SystemSnapshotStore.currentOwner())?.ownerIdentifierString == ownerID else { return }
            SystemWidgetArt.write(png, ownerID: ownerID, sourceURL: raw)
            await MainActor.run { WidgetCenter.shared.reloadTimelines(ofKind: "ZeehoVehicleWidget") }
        }
    }

    private static func isApprovedURL(_ raw: String) -> Bool {
        guard raw.utf8.count <= 2048, let url = URL(string: raw),
              url.scheme?.lowercased() == "https", let host = url.host?.lowercased() else { return false }
        return ["aliyuncs.com", "zeehoev.com", "cfmoto.com"].contains { host == $0 || host.hasSuffix("." + $0) }
    }
}
