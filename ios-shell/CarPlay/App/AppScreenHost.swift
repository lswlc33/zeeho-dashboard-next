import CoreVideo
import UIKit

/// 应用市场在仪表上的运行时：维护页面状态、消费把件按键、产出 1024×600 画面。
///
/// 生命周期由 `NativeReceiver` 驱动：应用前台时按键不再注入 CarPlay，
/// 而是交给这里；`ZeehoOutput` 每帧向 `currentFrame()` 取画面。
final class AppScreenHost {
    static let shared = AppScreenHost()

    private let renderer = AppScreenRenderer()

    private var state = AppScreenState()
    private var frame: CVPixelBuffer?
    private let frameLock = NSLock()

    private(set) var isActive = false
    private var ticker: Timer?
    private var statusWork: DispatchWorkItem?
    private var webStatusToken: UUID?

    var onLog: ((String) -> Void)?
    var onActiveChange: ((Bool) -> Void)?

    init() {
        WorkBuddyHost.shared.onUpdate = { [weak self] in
            guard let self else { return }
            self.state.workbuddy = WorkBuddyHost.shared.snapshot
            if self.isActive { self.render() }
        }
        WorkBuddyHost.shared.onCommand = { [weak self] command in
            self?.perform(command)
        }
        WorkBuddyHost.shared.onLog = { [weak self] message in
            self?.onLog?(message)
        }

        // WorkBuddy 页现在是 `workbuddy.cn/app` 的网页投屏：网页自己渲染，
        // 这里只接收抓下来的 1024×600 帧并转给渲染器。
        let web = WorkBuddyWeb.shared
        web.onFrame = { [weak self] image in
            guard let self else { return }
            self.state.webFrame = image
            if self.isActive, self.state.page == .workbuddy { self.render() }
        }
        // 用订阅而不是单个闭包：手机端网页窗口也会订阅状态，
        // 之前后打开的窗口会把这里的回调顶掉，仪表文案就永远不更新。
        webStatusToken = web.addStatusListener { [weak self] text in
            guard let self else { return }
            self.state.webStatus = text
            self.state.webReady = web.isReady
            if self.isActive, self.state.page == .workbuddy { self.render() }
        }
        web.onFocus = { [weak self] text in
            guard let self else { return }
            self.state.webFocus = text
            if self.isActive, self.state.page == .workbuddy { self.render() }
        }
        web.onLog = { [weak self] message in
            self?.onLog?(message)
        }

        // 天气服务拿到定位 / 接口结果后更新仪表页面。
        let weather = AppWeatherService.shared
        weather.onUpdate = { [weak self] in
            guard let self else { return }
            self.state.weather = weather.snapshot
            if self.isActive, self.state.page == .weather { self.render() }
        }
        weather.onLog = { [weak self] message in
            AppDebugLog.shared.log(.weather, message)
            self?.onLog?(message)
        }
    }

    // MARK: - 生命周期

    func activate() {
        guard !isActive else { return }
        isActive = true
        state = AppScreenState()
        render()
        onActiveChange?(true)
        onLog?("应用市场：已进入")
        startTicker()
    }

    func deactivate() {
        guard isActive else { return }
        isActive = false
        stopTicker()
        WorkBuddyHost.shared.dismiss()
        WorkBuddyWeb.shared.suspend()
        onActiveChange?(false)
        onLog?("应用市场：已返回仪表")
    }

    /// 供推流线程调用，永远返回最近一次合成好的画面。
    func currentFrame() -> CVPixelBuffer? {
        frameLock.lock()
        defer { frameLock.unlock() }
        return frame
    }

    func handleOnMain(_ control: CarPlayControl) -> Bool {
        if Thread.isMainThread { return handle(control) }
        return DispatchQueue.main.sync { handle(control) }
    }

    // MARK: - 按键

    private func handle(_ control: CarPlayControl) -> Bool {
        guard isActive else { return false }

        if state.keyGuideVisible {
            if control == .back || control == .select || control == .home {
                state.keyGuideVisible = false
                render()
            }
            return true
        }

        switch state.page {
        case .market: handleMarket(control)
        case .workbuddy: handleWorkBuddy(control)
        case .games: handleGames(control)
        case .weather: handleWeather(control)
        }
        return true
    }

    /// 极核把件只有 上 / 下 / SET / BACK 四个键，没有左右。
    /// 所有页面统一把「上 / 下」当作唯一的移动键，按列表顺序线性遍历，
    /// 保证每一项都能被选中（之前市场页 ±3、首页 ±5 会跳过整列，永远选不到）。
    private func handleMarket(_ control: CarPlayControl) {
        let count = AppMarketCatalog.entries.count
        state.focus = min(state.focus, max(0, count - 1))
        switch control {
        case .knobPrevious, .previous:
            state.focus = max(0, state.focus - 1)
        case .knobNext, .next:
            state.focus = min(count - 1, state.focus + 1)
        case .select:
            activateEntry(AppMarketCatalog.entries[state.focus])
            return
        case .back, .home:
            deactivate()
            return
        default:
            return
        }
        render()
    }

    private func activateEntry(_ entry: MarketEntry) {
        switch entry.action {
        case .workbuddy:
            // 关键：必须走 openWorkBuddy() 启动网页 + 抓帧。原来这里只切页面，
            // 网页从未 start()，仪表就一直停在“正在打开 WorkBuddy 网页…”。
            AppDebugLog.shared.log(.market, "打开应用：WorkBuddy")
            openWorkBuddy()
        case .games:
            AppDebugLog.shared.log(.games, "打开应用：小游戏合集")
            openGames()
        case .weather:
            AppDebugLog.shared.log(.weather, "打开应用：天气空气")
            openWeather()
        case .keyGuide:
            AppDebugLog.shared.log(.keys, "打开应用：按键操作说明")
            state.keyGuideVisible = true
            render()
        }
    }

    // MARK: 小游戏

    private func openGames() {
        if !isActive { activate() }
        MiniGameEngine.shared.toMenu()
        state.page = .games
        state.miniGame = MiniGameEngine.shared.snapshot
        render()
    }

    private func handleGames(_ control: CarPlayControl) {
        let consumed = MiniGameEngine.shared.handle(control)
        state.miniGame = MiniGameEngine.shared.snapshot
        if !consumed {
            // BACK 从游戏中先回游戏列表，列表上再按才回市场。
            if state.miniGame.phase == .menu {
                state.page = .market
                state.focus = AppMarketCatalog.entries.firstIndex { $0.action == .games } ?? 0
            }
        }
        render()
    }

    // MARK: 天气空气

    private func openWeather() {
        if !isActive { activate() }
        state.page = .weather
        state.weather = AppWeatherService.shared.snapshot
        AppWeatherService.shared.activate()
        render()
    }

    private func handleWeather(_ control: CarPlayControl) {
        switch control {
        case .knobPrevious, .previous:
            AppWeatherService.shared.moveCity(-1)
        case .knobNext, .next:
            AppWeatherService.shared.moveCity(1)
        case .select:
            AppWeatherService.shared.refresh(force: true)
        case .back, .home:
            state.page = .market
            state.focus = AppMarketCatalog.entries.firstIndex { $0.action == .weather } ?? 0
        default:
            return
        }
        render()
    }

    /// WorkBuddy 页的按键：↑↓ 在网页可交互元素间移动焦点，SET 点击当前元素，
    /// BACK 先退回网页上一层、已在首页才回市场。键盘/语音在这台 iPhone 上完成。
    private func handleWorkBuddy(_ control: CarPlayControl) {
        let web = WorkBuddyWeb.shared
        switch control {
        case .select:
            web.focusActivate()
        case .playPause:
            // 播/停键留作语音快捷键：开车时按一下就说话，识别结果落到输入框。
            if WorkBuddyHost.shared.snapshot.listening {
                WorkBuddyHost.shared.stopListening()
                showStatus("已停止说话")
            } else {
                WorkBuddyHost.shared.startListening()
                showStatus("请说话…")
            }
        case .knobPrevious, .previous:
            web.focusMove(-1)
        case .knobNext, .next:
            web.focusMove(1)
        case .back, .home:
            // 网页能退就退一层；已经在首页就回应用市场。
            if web.canGoBack {
                web.goBack()
            } else {
                WorkBuddyHost.shared.stopListening()
                web.suspend()
                state.page = .market
                state.focus = AppMarketCatalog.entries.firstIndex { $0.action == .workbuddy } ?? 0
                render()
            }
        default:
            break
        }
    }

    /// 手机上打开 WorkBuddy 页：启动网页、切到该页、开始投屏。
    func openWorkBuddy() {
        if !isActive { activate() }
        state.page = .workbuddy
        state.focus = 0
        let web = WorkBuddyWeb.shared
        AppDebugLog.shared.log(.workbuddy, "仪表进入投屏页：ready=\(web.isReady) status=\(web.statusText)")
        state.webReady = web.isReady
        state.webStatus = web.statusText == "未启动"
            ? "正在打开 WorkBuddy 网页…"
            : web.statusText
        state.webFocus = ""
        web.start()
        web.publishStatus()
        // 页面可能早已就绪（只是被 suspend），进来时重建一次焦点高亮。
        if web.isReady { web.focusReset() }
        // 默认语音输入：进 WorkBuddy 页就开麦，识别结果直接进网页输入框；
        // 播/停键可随时重听。键盘仍可在手机上用，但不是默认输入方式。
        if !WorkBuddyHost.shared.snapshot.listening {
            WorkBuddyHost.shared.startListening()
            AppDebugLog.shared.log(.workbuddy, "默认语音输入已开启")
        }
        render()
    }

    /// 手机上点「语音指令」：仪表切到 WorkBuddy 页并立刻开始收音。
    func openWorkBuddyAndListen() {
        openWorkBuddy()
        WorkBuddyHost.shared.startListening()
    }

    /// 本机指令的执行端。返回一句话结果，WorkBuddy 页会把它记进对话列表。
    private func perform(_ command: WorkBuddyCommand) -> String? {
        switch command {
        case .openMarket:
            state.page = .market
            state.focus = 0
            render()
            return "已打开应用市场"
        case .closeMarket:
            deactivate()
            return "已退出应用市场"
        case .back:
            return goBack()
        case .logout:
            WorkBuddyHost.shared.logout()
            WorkBuddyWeb.shared.reset()
            return "已退出 WorkBuddy 网页账号"
        case .help:
            return "可说：打开市场 / 退出市场 / 返回 / 退出登录"
        case .ask:
            return nil
        }
    }

    private func goBack() -> String {
        switch state.page {
        case .workbuddy:
            WorkBuddyHost.shared.dismiss()
            WorkBuddyWeb.shared.suspend()
            state.page = .market
            state.focus = 0
            render()
            return "已返回应用市场"
        case .games:
            MiniGameEngine.shared.toMenu()
            state.miniGame = MiniGameEngine.shared.snapshot
            state.page = .market
            state.focus = AppMarketCatalog.entries.firstIndex { $0.action == .games } ?? 0
            render()
            return "已返回应用市场"
        case .weather:
            state.page = .market
            state.focus = AppMarketCatalog.entries.firstIndex { $0.action == .weather } ?? 0
            render()
            return "已返回应用市场"
        case .market:
            deactivate()
            return "已退出应用市场"
        }
    }

    // MARK: - 渲染

    private func startTicker() {
        stopTicker()
        let timer = Timer(timeInterval: 1.0 / 30.0, repeats: true) { [weak self] _ in
            self?.tick()
        }
        RunLoop.main.add(timer, forMode: .common)
        ticker = timer
    }

    private func stopTicker() {
        ticker?.invalidate()
        ticker = nil
    }

    private var gameTickCounter = 0

    private func tick() {
        guard isActive, state.page == .games else { return }
        // 30fps 定时器里每 4 拍推进一次游戏，约 7.5fps。
        gameTickCounter += 1
        if gameTickCounter >= 4 {
            gameTickCounter = 0
            MiniGameEngine.shared.tick()
            state.miniGame = MiniGameEngine.shared.snapshot
            render()
        }
    }

    /// 后台串行绘制，队列只保留最新的待绘制状态。
    private let renderQueue = DispatchQueue(label: "local.zynpg.jh.appscreen.render", qos: .userInitiated)
    private let renderLock = NSLock()
    private var pendingRender: AppScreenState?
    private var renderScheduled = false

    /// 在主线程取快照并排队绘制；不在主线程时先回主线程。
    private func render() {
        guard isActive else { return }
        if !Thread.isMainThread {
            DispatchQueue.main.async { [weak self] in self?.render() }
            return
        }
        let snapshot = state
        renderLock.lock()
        let alreadyScheduled = renderScheduled
        pendingRender = snapshot
        renderScheduled = true
        renderLock.unlock()
        guard !alreadyScheduled else { return }
        renderQueue.async { [weak self] in self?.drainRenders() }
    }

    private func drainRenders() {
        while true {
            renderLock.lock()
            guard let job = pendingRender else {
                renderScheduled = false
                renderLock.unlock()
                return
            }
            pendingRender = nil
            renderLock.unlock()
            guard let buffer = renderer.render(job) else { continue }
            frameLock.lock()
            frame = buffer
            frameLock.unlock()
        }
    }

    private var statusLogPrefix: String {
        switch state.page {
        case .workbuddy: return "WorkBuddy"
        case .games: return "小游戏"
        case .weather: return "天气"
        case .market: return "应用市场"
        }
    }

    private func showStatus(_ text: String) {
        state.status = text
        render()
        scheduleStatusClear()
        onLog?("\(statusLogPrefix)：\(text)")
    }

    private func scheduleStatusClear() {
        statusWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.isActive else { return }
            self.state.status = ""
            self.render()
        }
        statusWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.2, execute: work)
    }
}
