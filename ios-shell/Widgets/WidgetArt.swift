import Foundation
import SwiftUI
import UIKit
import WidgetKit
import ZeehoSystemShared

// 小组件车模素材（读侧）。
//
// 素材由主 App 在 `system.snapshot` 落盘后按需下载（见 SystemSurfaces 的车模下载），
// 存进 App Group 的 `widget-vehicle-art-<ownerID>.png`（存取契约在
// Shared/SystemWidgetArt.swift）。扩展只读文件、不联网、不解码之外的任何事。
//
// 为什么按匿名 owner id 分文件，而不是一个固定 `widget-vehicle-art.png`：
// 换车/换账号时同一个固定文件会被上一辆车（或上一个账号）的图覆盖，
// 桌面小组件在刷新窗口内就会显示别人的车。ownerID 是
// accountVINHash + "." + scopeID 的匿名摘要，既不含原始 VIN 也不含账号名。
enum ZeehoWidgetArt {
    /// 素材解码上限，与 Android WidgetCar.MAX_W/H(420×280) 对齐。
    static let maxPixelWidth = SystemWidgetArt.maxPixelWidth
    static let maxPixelHeight = SystemWidgetArt.maxPixelHeight
    /// 读盘上限，与 Android WidgetCar.MAX_BYTES 同一口径（Shared 侧写入也按它截断）。
    static let maxBytes = SystemWidgetArt.maxBytes

    /// ownerID 为空（还没拿到快照）→ nil，由布局层改画电量仪表。
    static func vehicleImage(ownerID: String) -> UIImage? {
        guard !ownerID.isEmpty,
              let data = SystemWidgetArt.read(ownerID: ownerID, limit: maxBytes), !data.isEmpty,
              let image = UIImage(data: data) else { return nil }
        // 超过上限等比缩小：小组件里贴图不能吃满内存。
        let width = image.size.width * image.scale
        let height = image.size.height * image.scale
        guard width > 0, height > 0 else { return nil }
        let ratio = min(1, min(Double(maxPixelWidth) / Double(width), Double(maxPixelHeight) / Double(height)))
        guard ratio < 1 else { return image }
        let target = CGSize(width: width * ratio, height: height * ratio)
        // 尺寸已按像素裁定，不能再按屏幕倍率放大。
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(size: target, format: format)
        return renderer.image { _ in image.draw(in: CGRect(origin: .zero, size: target)) }
    }
}

/// 立绘和光晕仅作装饰，状态不依赖原图颜色。
struct WidgetVehicleArt: View {
    let image: UIImage

    @ViewBuilder
    var body: some View {
        let art = Image(uiImage: image).resizable()
        if #available(iOS 18.0, *) {
            art.widgetAccentedRenderingMode(.accentedDesaturated)
                .scaledToFit().accessibilityHidden(true)
        } else {
            art.scaledToFit().accessibilityHidden(true)
        }
    }
}

/// 无车模素材时的原生电量仪表；不伪造车辆图像或数值。
struct WidgetVehicleFallback: View {
    let soc: Double?
    let tint: Color
    let track: Color

    var body: some View {
        ZStack {
            Circle().stroke(track, lineWidth: 2)
            if let soc = soc, soc.isFinite {
                Circle().trim(from: 0, to: CGFloat(max(0, min(100, soc)) / 100))
                    .stroke(tint, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
            Image(systemName: "car.fill").font(.title3).foregroundColor(tint)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}
