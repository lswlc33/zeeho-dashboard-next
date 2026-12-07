import CoreVideo
import UIKit

/// 应用画面（1024×600）的状态，仪表推流直接消费它。
struct AppScreenState {
    enum Page: Equatable {
        case market
        case workbuddy
        case games
        case weather
    }

    var page: Page = .market
    var focus: Int = 0
    var status = ""
    var keyGuideVisible = false
    /// WorkBuddy 页的快照，由 `WorkBuddyHost` 推送过来。
    var workbuddy = WorkBuddySnapshot()
    /// WorkBuddy 网页版投屏的最新画面（1024×600）。
    var webFrame: UIImage?
    /// 网页焦点导航的当前项（"3/21 · 新建任务"）。
    var webFocus = ""
    /// 网页加载状态：空表示正常，否则是“正在加载 / 加载失败”的原因。
    var webStatus = ""
    /// 网页已加载但快照还没到时要给不同提示，避免一直写“正在打开网页”。
    var webReady = false
    /// 小游戏 / 天气页的渲染快照。
    var miniGame = MiniGameSnapshot()
    var weather = WeatherSnapshot()
}

/// 把应用界面绘制成 BGRA 像素缓冲区，交给仪表推流。
final class AppScreenRenderer {
    static let width = 1024
    static let height = 600

    private static let background = UIColor(red: 0.047, green: 0.051, blue: 0.071, alpha: 1)
    private static let card = UIColor(red: 0.145, green: 0.149, blue: 0.192, alpha: 1)
    private static let cardFocused = UIColor(red: 0.165, green: 0.170, blue: 0.216, alpha: 1)
    private static let accent = UIColor(red: 0.953, green: 0.365, blue: 0.482, alpha: 1)
    private static let secondary = UIColor(red: 0.773, green: 0.773, blue: 0.808, alpha: 1)
    private static let tertiary = UIColor(red: 0.612, green: 0.612, blue: 0.659, alpha: 1)
    private static let faint = UIColor(red: 0.467, green: 0.475, blue: 0.522, alpha: 1)
    private static let heat = UIColor(red: 1.0, green: 0.545, blue: 0.145, alpha: 1)
    private static let footerY: CGFloat = 566

    private var pool: CVPixelBufferPool?

    init() {
        let poolAttributes: [CFString: Any] = [kCVPixelBufferPoolMinimumBufferCountKey: 3]
        let pixelAttributes: [CFString: Any] = [
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey: Self.width,
            kCVPixelBufferHeightKey: Self.height,
            kCVPixelBufferBytesPerRowAlignmentKey: Self.width * 4,
            kCVPixelBufferIOSurfacePropertiesKey: [:],
        ]
        var created: CVPixelBufferPool?
        let status = CVPixelBufferPoolCreate(kCFAllocatorDefault, poolAttributes as CFDictionary,
                                             pixelAttributes as CFDictionary, &created)
        pool = status == kCVReturnSuccess ? created : nil
    }

    // MARK: - 入口

    func render(_ state: AppScreenState) -> CVPixelBuffer? {
        guard let buffer = dequeue() else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let bytesPerRow = CVPixelBufferGetBytesPerRow(buffer)
        guard let context = CGContext(data: base, width: Self.width, height: Self.height,
                                      bitsPerComponent: 8, bytesPerRow: bytesPerRow,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else {
            return nil
        }
        // 转成左上原点，这样可以直接用 UIKit 的绘制 API 和常见坐标。
        context.translateBy(x: 0, y: CGFloat(Self.height))
        context.scaleBy(x: 1, y: -1)
        UIGraphicsPushContext(context)
        defer { UIGraphicsPopContext() }

        Self.background.setFill()
        UIBezierPath(rect: CGRect(x: 0, y: 0, width: Self.width, height: Self.height)).fill()

        switch state.page {
        case .market: drawMarket(state)
        case .workbuddy: drawWorkBuddy(state)
        case .games: drawGames(state)
        case .weather: drawWeather(state)
        }

        if state.keyGuideVisible {
            drawKeyGuide()
        }
        if !state.status.isEmpty && !state.keyGuideVisible {
            drawStatus(state.status)
        }
        return buffer
    }

    // MARK: - 应用市场

    /// 极核把件只有上/下键，所以市场画成纵向列表：焦点线性移动、列表跟随滚动，
    /// 不再依赖左右键在网格里换列（之前的 3 列网格在纯上下键下有一半卡片选不到）。
    private func drawMarket(_ state: AppScreenState) {
        drawHeader(title: "应用市场", trailing: "")

        let entries = AppMarketCatalog.entries
        let originX: CGFloat = 40
        let originY: CGFloat = 112
        let rowHeight: CGFloat = 92
        let gap: CGFloat = 12
        let width = CGFloat(Self.width) - originX * 2
        let visibleRows = 4

        let maxFirst = max(0, entries.count - visibleRows)
        let first = min(maxFirst, max(0, state.focus - (visibleRows - 1)))

        let workbuddyBadge = state.workbuddy.loggedIn
            ? (state.workbuddy.displayName.isEmpty ? "已登录" : "已登录 · \(state.workbuddy.displayName)")
            : "未登录 · 手机登录"
        for (index, entry) in entries.enumerated() where index >= first && index < first + visibleRows {
            let row = index - first
            let rect = CGRect(x: originX, y: originY + CGFloat(row) * (rowHeight + gap),
                              width: width, height: rowHeight)
            let badge = entry.action == .workbuddy ? workbuddyBadge : nil
            drawMarketRow(entry, in: rect, focused: index == state.focus, badge: badge)
        }

        drawFooterHint("↑↓ 选择（\(min(state.focus + 1, entries.count))/\(entries.count)）· SET 打开 · BACK 返回仪表")
    }

    private func drawMarketRow(_ entry: MarketEntry, in rect: CGRect, focused: Bool, badge: String?) {
        let path = UIBezierPath(roundedRect: rect, cornerRadius: 16)
        (focused ? Self.cardFocused : Self.card).setFill()
        path.fill()

        if focused {
            Self.accent.setStroke()
            path.lineWidth = 3
            path.stroke()
            let bar = CGRect(x: rect.minX + 3, y: rect.minY + 16, width: 6, height: rect.height - 32)
            Self.accent.setFill()
            UIBezierPath(roundedRect: bar, cornerRadius: 3).fill()
        }

        let iconRect = CGRect(x: rect.minX + 26, y: rect.midY - 28, width: 56, height: 56)
        let iconPath = UIBezierPath(roundedRect: iconRect, cornerRadius: 14)
        entry.tint.withAlphaComponent(focused ? 0.95 : 0.75).setFill()
        iconPath.fill()
        let symbol = entry.icon?.withTintColor(.white, renderingMode: .alwaysTemplate)
        drawImage(symbol, in: iconRect.insetBy(dx: 13, dy: 13))

        let textX = iconRect.maxX + 24
        let trailingWidth: CGFloat = 190
        let textWidth = rect.maxX - textX - trailingWidth - 16
        drawText(entry.title, at: CGPoint(x: textX, y: rect.midY - 30),
                 font: .systemFont(ofSize: 26, weight: .semibold), color: .white, width: textWidth)
        drawText(entry.subtitle, at: CGPoint(x: textX, y: rect.midY + 3),
                 font: .systemFont(ofSize: 15, weight: .regular), color: Self.secondary, width: textWidth)

        if focused {
            drawText("SET 打开 ›", at: CGPoint(x: rect.maxX - trailingWidth - 16, y: rect.midY - 11),
                     font: .systemFont(ofSize: 17, weight: .semibold), color: Self.accent,
                     width: trailingWidth, alignment: .right)
        } else if let badge {
            drawText(badge, at: CGPoint(x: rect.maxX - trailingWidth - 16, y: rect.midY - 9),
                     font: .systemFont(ofSize: 14, weight: .medium), color: entry.tint,
                     width: trailingWidth, alignment: .right)
        }
    }

    // MARK: - WorkBuddy

    /// WorkBuddy 页现在是网页版投屏：整屏就是 `workbuddy.cn/app` 的画面，
    /// 只叠两个小胶囊（标题、状态）和一行底部提示，尽量不挡内容。
    private func drawWorkBuddy(_ state: AppScreenState) {
        if let frame = state.webFrame {
            frame.draw(in: CGRect(x: 0, y: 0, width: Self.width, height: Self.height))
        } else {
            let message: String
            if !state.webStatus.isEmpty {
                message = state.webStatus
            } else if state.webReady {
                message = "网页已加载 · 正在抓取画面…"
            } else {
                message = "正在打开 WorkBuddy 网页…"
            }
            drawCenterMessage(message)
        }

        // TV 式轻量 HUD：网页自己已经画了侧栏、标题、登录入口和输入框，
        // 原生这边不再常驻叠标题/账号/键位三块胶囊——那样会把 TV 版布局挡住。
        // 只有在加载/出错时才在右上角给一条窄提示；焦点也在右下角小条显示，
        // 且只在实际按过 ↑↓ 后出现（见 state.webFocus）。
        if !state.webStatus.isEmpty {
            let text = state.webStatus
            let width = min(520, CGFloat(text.count * 12 + 24))
            let rect = CGRect(x: CGFloat(Self.width) - width - 12, y: 8,
                              width: width, height: 22)
            UIColor(white: 0, alpha: 0.55).setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: 11).fill()
            drawText(text, at: CGPoint(x: rect.minX + 10, y: rect.minY + 4),
                     font: .systemFont(ofSize: 11), color: Self.accent,
                     width: rect.width - 20, alignment: .right)
        }

        if !state.webFocus.isEmpty {
            let width = min(420, CGFloat(state.webFocus.count + 2) * 11 + 22)
            let rect = CGRect(x: CGFloat(Self.width) - width - 12,
                              y: CGFloat(Self.height) - 28,
                              width: width, height: 22)
            UIColor(white: 0, alpha: 0.5).setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: 11).fill()
            drawText(state.webFocus, at: CGPoint(x: rect.minX + 10, y: rect.minY + 4),
                     font: .systemFont(ofSize: 11), color: .white,
                     width: rect.width - 20, alignment: .right)
        }
    }

    // MARK: - 小游戏合集

    private func drawGames(_ state: AppScreenState) {
        let game = state.miniGame
        drawHeader(title: "小游戏合集", trailing: "最高分 \(game.best)", showBack: true)

        if game.phase == .menu {
            let kinds = MiniGameSnapshot.Kind.allCases
            let rowHeight: CGFloat = 118
            let top: CGFloat = 128
            for (index, kind) in kinds.enumerated() {
                let rect = CGRect(x: 56, y: top + CGFloat(index) * rowHeight,
                                  width: CGFloat(Self.width) - 112, height: rowHeight - 16)
                let focused = index == game.menuIndex
                let path = UIBezierPath(roundedRect: rect, cornerRadius: 16)
                (focused ? Self.cardFocused : Self.card).setFill()
                path.fill()
                if focused {
                    Self.accent.setStroke()
                    path.lineWidth = 3
                    path.stroke()
                }
                let symbol: String
                switch kind {
                case .snake: symbol = "circle.grid.3x3.fill"
                case .tetris: symbol = "square.stack.3d.up.fill"
                case .game2048: symbol = "number"
                }
                drawSymbol(symbol, in: CGRect(x: rect.minX + 22, y: rect.midY - 24,
                                              width: 48, height: 48),
                           color: focused ? Self.accent : Self.secondary)
                drawText(kind.title, at: CGPoint(x: rect.minX + 92, y: rect.midY - 34),
                         font: .systemFont(ofSize: 26, weight: .semibold), color: .white, width: 320)
                drawText(kind.subtitle, at: CGPoint(x: rect.minX + 92, y: rect.midY + 4),
                         font: .systemFont(ofSize: 16), color: Self.secondary, width: 560)
            }
            drawFooterHint("↑↓ 选择 · SET 开始 · BACK 回应用市场")
            return
        }

        // 游戏中：左侧棋盘 + 右侧说明。
        let boardRect = CGRect(x: 56, y: 116, width: 660, height: 430)
        UIColor(white: 0, alpha: 0.35).setFill()
        UIBezierPath(roundedRect: boardRect, cornerRadius: 18).fill()

        let cols = max(1, game.cols)
        let rows = max(1, game.rows)
        let cell = min((boardRect.width - 32) / CGFloat(cols),
                       (boardRect.height - 32) / CGFloat(rows))
        let gridWidth = cell * CGFloat(cols)
        let gridHeight = cell * CGFloat(rows)
        let originX = boardRect.midX - gridWidth / 2
        let originY = boardRect.midY - gridHeight / 2

        for row in 0..<rows {
            for col in 0..<cols {
                let index = row * cols + col
                let rect = CGRect(x: originX + CGFloat(col) * cell + 1,
                                  y: originY + CGFloat(row) * cell + 1,
                                  width: cell - 2, height: cell - 2)
                let value = index < game.cells.count ? game.cells[index] : 0
                var fill = UIColor(white: 1, alpha: 0.05)
                var text = ""
                switch game.kind {
                case .snake:
                    if value == 1 { fill = Self.accent.withAlphaComponent(0.7) }
                    else if value == 2 { fill = Self.accent }
                    else if value == 3 { fill = Self.heat }
                case .tetris:
                    if value > 0 {
                        let palette: [UIColor] = [.systemTeal, .systemBlue, .systemOrange,
                                                  .systemYellow, .systemGreen, .systemPurple, .systemRed]
                        fill = palette[(value - 1) % palette.count].withAlphaComponent(0.85)
                    }
                case .game2048:
                    if value > 0 {
                        text = "\(value)"
                        let level = Int(log2(Double(value)))
                        let tints: [UIColor] = [.systemGray3, .systemGray2, .systemTeal, .systemBlue,
                                                .systemGreen, .systemOrange, .systemRed, .systemPurple]
                        fill = tints[min(level, tints.count - 1)].withAlphaComponent(0.88)
                    }
                }
                fill.setFill()
                UIBezierPath(roundedRect: rect, cornerRadius: min(8, cell / 4)).fill()
                if !text.isEmpty {
                    let size: CGFloat = value >= 100 ? 24 : value >= 10 ? 30 : 34
                    drawText(text, at: CGPoint(x: rect.minX, y: rect.midY - size / 2 - 2),
                             font: .systemFont(ofSize: size, weight: .bold), color: .white,
                             width: rect.width, alignment: .center)
                }
            }
        }

        let infoX: CGFloat = 748
        drawText("得分", at: CGPoint(x: infoX, y: 152), font: .systemFont(ofSize: 17),
                 color: Self.secondary, width: 220)
        drawText("\(game.score)", at: CGPoint(x: infoX, y: 182),
                 font: .systemFont(ofSize: 48, weight: .bold), color: .white, width: 220)
        drawText("最高分", at: CGPoint(x: infoX, y: 250), font: .systemFont(ofSize: 17),
                 color: Self.secondary, width: 220)
        drawText("\(game.best)", at: CGPoint(x: infoX, y: 278),
                 font: .systemFont(ofSize: 30, weight: .semibold), color: Self.accent, width: 220)
        if game.kind == .tetris {
            drawText("下一个", at: CGPoint(x: infoX, y: 350), font: .systemFont(ofSize: 17),
                     color: Self.secondary, width: 220)
            let palette: [UIColor] = [.systemTeal, .systemBlue, .systemOrange,
                                      .systemYellow, .systemGreen, .systemPurple, .systemRed]
            let color = palette[(game.nextPiece) % palette.count]
            color.withAlphaComponent(0.85).setFill()
            UIBezierPath(roundedRect: CGRect(x: infoX, y: 382, width: 64, height: 64),
                         cornerRadius: 12).fill()
        }
        if game.paused {
            drawText("已暂停", at: CGPoint(x: infoX, y: 470), font: .systemFont(ofSize: 22, weight: .semibold),
                     color: Self.heat, width: 220)
        } else if game.over {
            drawText("游戏结束", at: CGPoint(x: infoX, y: 470), font: .systemFont(ofSize: 22, weight: .semibold),
                     color: Self.accent, width: 220)
        }
        drawFooterHint(game.status)
    }

    // MARK: - 天气空气

    private func drawWeather(_ state: AppScreenState) {
        let weather = state.weather
        drawHeader(title: "天气空气", trailing: weather.updatedAt.isEmpty ? "" : "更新 \(weather.updatedAt)", showBack: true)

        if weather.days.isEmpty && !weather.status.isEmpty {
            drawCenterMessage(weather.status)
            drawFooterHint("↑↓ 切换城市 · SET 重新获取 · BACK 回应用市场")
            return
        }

        // 当前天气主卡
        let main = CGRect(x: 56, y: 116, width: 600, height: 300)
        UIColor(white: 1, alpha: 0.05).setFill()
        UIBezierPath(roundedRect: main, cornerRadius: 20).fill()

        drawText(weather.city, at: CGPoint(x: main.minX + 28, y: main.minY + 24),
                 font: .systemFont(ofSize: 26, weight: .semibold), color: .white, width: 300)
        drawText("\(weather.temperature)°", at: CGPoint(x: main.minX + 28, y: main.minY + 66),
                 font: .systemFont(ofSize: 92, weight: .bold), color: .white, width: 320)
        drawText(weather.condition, at: CGPoint(x: main.minX + 32, y: main.minY + 180),
                 font: .systemFont(ofSize: 26, weight: .medium), color: Self.accent, width: 300)
        drawText("体感 \(weather.feelsLike)° · 湿度 \(weather.humidity)% · 风速 \(weather.wind)km/h",
                 at: CGPoint(x: main.minX + 32, y: main.minY + 224),
                 font: .systemFont(ofSize: 17), color: Self.secondary, width: 540)
        drawSymbol(weather.symbol, in: CGRect(x: main.maxX - 170, y: main.minY + 40,
                                              width: 128, height: 128), color: Self.accent)

        // 空气质量卡
        let air = CGRect(x: 680, y: 116, width: CGFloat(Self.width) - 736, height: 300)
        UIColor(white: 1, alpha: 0.05).setFill()
        UIBezierPath(roundedRect: air, cornerRadius: 20).fill()
        drawText("空气质量", at: CGPoint(x: air.minX + 24, y: air.minY + 24),
                 font: .systemFont(ofSize: 20, weight: .semibold), color: .white, width: 200)
        let aqiColor = weather.aqiColor
        UIColor(red: aqiColor.r, green: aqiColor.g, blue: aqiColor.b, alpha: 1).setFill()
        UIBezierPath(roundedRect: CGRect(x: air.minX + 24, y: air.minY + 74, width: 200, height: 62),
                     cornerRadius: 14).fill()
        drawText("AQI \(weather.aqi)  \(weather.aqiText)", at: CGPoint(x: air.minX + 38, y: air.minY + 92),
                 font: .systemFont(ofSize: 22, weight: .bold), color: .white, width: 180)
        drawText(String(format: "PM2.5  %.0f μg/m³", weather.pm25),
                 at: CGPoint(x: air.minX + 24, y: air.minY + 162),
                 font: .systemFont(ofSize: 18), color: Self.secondary, width: 240)
        drawText(String(format: "PM10   %.0f μg/m³", weather.pm10),
                 at: CGPoint(x: air.minX + 24, y: air.minY + 196),
                 font: .systemFont(ofSize: 18), color: Self.secondary, width: 240)
        if weather.isLocating {
            drawText("正在定位…", at: CGPoint(x: air.minX + 24, y: air.minY + 244),
                     font: .systemFont(ofSize: 15), color: Self.tertiary, width: 240)
        }

        // 三天预报
        drawText("未来三天", at: CGPoint(x: 56, y: 448), font: .systemFont(ofSize: 20, weight: .semibold),
                 color: .white, width: 200)
        let cardWidth: CGFloat = 270
        let gap: CGFloat = 18
        for (index, day) in weather.days.enumerated() {
            let rect = CGRect(x: 56 + CGFloat(index) * (cardWidth + gap), y: 482,
                              width: cardWidth, height: 68)
            UIColor(white: 1, alpha: 0.06).setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: 12).fill()
            let label = index == 0 ? "今天" : index == 1 ? "明天" : shortDate(day.date)
            drawText(label, at: CGPoint(x: rect.minX + 14, y: rect.minY + 10),
                     font: .systemFont(ofSize: 15, weight: .medium), color: Self.secondary, width: 90)
            drawText("\(day.low)° / \(day.high)°", at: CGPoint(x: rect.minX + 14, y: rect.minY + 34),
                     font: .systemFont(ofSize: 20, weight: .semibold), color: .white, width: 150)
            drawSymbol(Self.conditionSymbol(day.code), in: CGRect(x: rect.maxX - 54, y: rect.minY + 16,
                                                                  width: 40, height: 40),
                       color: Self.accent)
        }

        drawFooterHint(weather.status.isEmpty
            ? "↑↓ 切换城市 · SET 重新获取 · BACK 回应用市场"
            : weather.status)
    }

    private static func conditionSymbol(_ code: Int) -> String {
        switch code {
        case 0: return "sun.fill"
        case 1, 2: return "cloud.sun.fill"
        case 3: return "cloud.fill"
        case 45, 48: return "cloud.fog.fill"
        case 51...57, 80...82: return "cloud.drizzle.fill"
        case 61...67: return "cloud.rain.fill"
        case 71...77, 85, 86: return "cloud.snow.fill"
        case 95...99: return "cloud.bolt.rain.fill"
        default: return "cloud.fill"
        }
    }

    private func shortDate(_ date: String) -> String {
        let parts = date.split(separator: "-")
        guard parts.count == 3 else { return date }
        return "\(parts[1])/\(parts[2])"
    }

    // MARK: - 公共绘制

    private func drawHeader(title: String, trailing: String, showBack: Bool = false) {
        UIColor(red: 0.078, green: 0.086, blue: 0.11, alpha: 1).setFill()
        UIBezierPath(rect: CGRect(x: 0, y: 0, width: Self.width, height: 88)).fill()

        var x: CGFloat = 40
        if showBack {
            drawText("‹", at: CGPoint(x: 36, y: 22), font: .systemFont(ofSize: 34, weight: .medium),
                     color: Self.secondary, width: 24)
            x = 72
        }
        drawText(title, at: CGPoint(x: x, y: 26), font: .systemFont(ofSize: 30, weight: .bold),
                 color: .white, width: 640)
        let width = CGFloat(Self.width) - 40 - 300
        drawText(trailing, at: CGPoint(x: CGFloat(Self.width) - 40 - width, y: 34),
                 font: .systemFont(ofSize: 15), color: Self.secondary, width: width, alignment: .right)
    }

    private func drawFooterHint(_ text: String) {
        let x: CGFloat = 40
        drawText(text, at: CGPoint(x: x, y: Self.footerY),
                 font: .systemFont(ofSize: 14), color: Self.faint, width: CGFloat(Self.width) - x - 24)
    }

    private func drawStatus(_ text: String) {
        let rect = CGRect(x: 40, y: CGFloat(Self.height) - 66, width: CGFloat(Self.width) - 80, height: 30)
        UIColor(white: 0, alpha: 0.55).setFill()
        UIBezierPath(roundedRect: rect, cornerRadius: 15).fill()
        drawText(text, at: CGPoint(x: rect.minX + 14, y: rect.minY + 6),
                 font: .systemFont(ofSize: 14), color: .white, width: rect.width - 28)
    }

    private func drawCenterMessage(_ text: String) {
        drawText(text, at: CGPoint(x: 0, y: CGFloat(Self.height) / 2 - 12),
                 font: .systemFont(ofSize: 20), color: Self.secondary, width: CGFloat(Self.width), alignment: .center)
    }

    private func drawKeyGuide() {
        UIColor(white: 0, alpha: 0.86).setFill()
        UIBezierPath(rect: CGRect(x: 0, y: 0, width: Self.width, height: Self.height)).fill()

        drawText("按键操作", at: CGPoint(x: 56, y: 44), font: .systemFont(ofSize: 30, weight: .bold),
                 color: .white, width: 400)

        let rows = AppMarketCatalog.keyGuide()
        let pitch: CGFloat = 40
        let top: CGFloat = 92
        for (index, (key, description)) in rows.enumerated() {
            let y = top + CGFloat(index) * pitch
            let keyRect = CGRect(x: 56, y: y, width: 150, height: 36)
            UIColor(white: 1, alpha: 0.12).setFill()
            UIBezierPath(roundedRect: keyRect, cornerRadius: 9).fill()
            drawText(key, at: CGPoint(x: keyRect.minX + 12, y: keyRect.minY + 8),
                     font: .systemFont(ofSize: 15, weight: .medium), color: .white, width: keyRect.width - 20)
            drawText(description, at: CGPoint(x: 222, y: y + 7),
                     font: .systemFont(ofSize: 16), color: Self.secondary, width: 748)
        }

        drawText("按 BACK 或 SET 关闭", at: CGPoint(x: 56, y: top + CGFloat(rows.count) * pitch + 10),
                 font: .systemFont(ofSize: 15), color: Self.tertiary, width: 600)
    }

    /// 符号图按「名字 | 字号 | 颜色」缓存：每帧要画十来个，不必每次重新渲染模板图。
    private let symbolCache = NSCache<NSString, UIImage>()

    private func drawSymbol(_ name: String, in rect: CGRect, color: UIColor) {
        let pointSize = min(rect.width, rect.height)
        let key = "\(name)|\(pointSize)|\(color.description)" as NSString
        let tinted = symbolCache.object(forKey: key) ?? {
            let configuration = UIImage.SymbolConfiguration(pointSize: pointSize, weight: .semibold)
            let symbol = UIImage(systemName: name, withConfiguration: configuration) ?? UIImage(systemName: name)
            guard let symbol else { return nil }
            let image = symbol.withTintColor(color, renderingMode: .alwaysTemplate)
            symbolCache.setObject(image, forKey: key)
            return image
        }()
        guard let tinted else { return }
        drawImage(tinted, in: rect)
    }

    private func drawText(_ text: String, at point: CGPoint, font: UIFont, color: UIColor,
                          width: CGFloat, alignment: NSTextAlignment = .left, maxLines: Int = 1) {
        let paragraph = NSMutableParagraphStyle()
        paragraph.alignment = alignment
        paragraph.lineBreakMode = maxLines > 1 ? .byTruncatingTail : .byTruncatingTail
        let attributes: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: color,
            .paragraphStyle: paragraph,
        ]
        let height = CGFloat(maxLines) * font.lineHeight
        (text as NSString).draw(in: CGRect(x: point.x, y: point.y, width: width, height: height),
                                withAttributes: attributes)
    }

    private func drawImage(_ image: UIImage?, in rect: CGRect) {
        guard let image, let cgImage = image.cgImage else { return }
        let sourceSize = CGSize(width: cgImage.width, height: cgImage.height)
        let target = Self.aspectFit(size: sourceSize, in: rect)
        // UIImage.draw 已经处理方向与翻转，直接用当前 UIKit 上下文绘制。
        UIImage(cgImage: cgImage, scale: 1, orientation: image.imageOrientation).draw(in: target)
    }

    private static func aspectFit(size: CGSize, in rect: CGRect) -> CGRect {
        guard size.width > 0, size.height > 0 else { return rect }
        let scale = min(rect.width / size.width, rect.height / size.height)
        let width = size.width * scale
        let height = size.height * scale
        return CGRect(x: rect.midX - width / 2, y: rect.midY - height / 2, width: width, height: height)
    }

    private func dequeue() -> CVPixelBuffer? {
        guard let pool else { return nil }
        var buffer: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &buffer) == kCVReturnSuccess else {
            return nil
        }
        return buffer
    }
}
