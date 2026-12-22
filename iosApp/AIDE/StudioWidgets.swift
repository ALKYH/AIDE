import AideShared
import UIKit
import Security
import UserNotifications

// Keep effects alive throughout gestures. Only the geometry changes per frame.
final class GlassSurface: UIVisualEffectView {
    private let accent: Bool
    init(accent: Bool = false) {
        self.accent = accent
        super.init(effect: nil)
        clipsToBounds = true
        layer.cornerCurve = .continuous
        NotificationCenter.default.addObserver(self, selector: #selector(updateMaterial),
            name: UIAccessibility.reduceTransparencyStatusDidChangeNotification, object: nil)
        updateMaterial()
    }

    required init?(coder: NSCoder) { fatalError() }

    @objc private func updateMaterial() {
        let tint = UIColor(red: 0.10, green: 0.57, blue: 0.40, alpha: 1)
        contentView.backgroundColor = .clear
        if UIAccessibility.isReduceTransparencyEnabled {
            effect = nil
            contentView.backgroundColor = accent ? .systemMint : .secondarySystemBackground
        } else if #available(iOS 26.0, *) {
            let glass = UIGlassEffect(style: .regular)
            glass.isInteractive = accent
            if accent { glass.tintColor = tint.withAlphaComponent(0.28) }
            effect = glass
        } else {
            effect = UIBlurEffect(style: .systemThinMaterial)
            if accent { contentView.backgroundColor = tint.withAlphaComponent(0.21) }
        }
    }
}

final class GlassDock: UIView {
    #if targetEnvironment(simulator)
    private(set) static var renderedNativeGlass = false
    #endif
    private let base = GlassSurface()
    private let lens = GlassSurface(accent: true)
    private var position: CGFloat = 0
    private var cells: CGFloat = 4
    private var stretch = CGSize(width: 1, height: 1)

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .secondarySystemBackground
        addSubview(base)
        addSubview(lens)
    }

    required init?(coder: NSCoder) { fatalError() }

    func move(_ index: Double, count: Int32, sx: Double, sy: Double, dark: Bool) {
        let style: UIUserInterfaceStyle = dark ? .dark : .light
        if overrideUserInterfaceStyle != style { overrideUserInterfaceStyle = style }
        cells = CGFloat(count)
        position = CGFloat(index)
        stretch = UIAccessibility.isReduceMotionEnabled ? CGSize(width: 1, height: 1) : CGSize(width: sx, height: sy)
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        base.frame = bounds
        base.layer.cornerRadius = bounds.height / 2
        let track = bounds.insetBy(dx: 5, dy: 5)
        guard track.width > 0, track.height > 0 else { return }
        #if targetEnvironment(simulator)
        if #available(iOS 26.0, *), window != nil, base.effect is UIGlassEffect, lens.effect is UIGlassEffect {
            Self.renderedNativeGlass = true
        }
        #endif
        let cell = track.width / cells
        lens.bounds = CGRect(x: 0, y: 0, width: cell * stretch.width, height: track.height * stretch.height)
        lens.layer.cornerRadius = lens.bounds.height / 2
        lens.center = CGPoint(x: track.minX + cell * (position + 0.5), y: track.midY)
    }
}

final class StudioWidgets: NSObject, AppleWidgets {
    private weak var host: UIViewController?
    private var panel: TerminalPanel?
    init(host: UIViewController) {
        self.host = host
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(didEnterBackground),
            name: UIApplication.didEnterBackgroundNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(didActivate),
            name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    private var backgroundID: UIBackgroundTaskIdentifier = .invalid
    private var taskPhase = ""
    private let alertID = "aide.turn"

    private func endBackgroundTime() {
        guard backgroundID != .invalid else { return }
        let id = backgroundID
        backgroundID = .invalid
        UIApplication.shared.endBackgroundTask(id)
    }

    @objc private func didActivate() {
        endBackgroundTime()
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: [alertID])
        center.removeDeliveredNotifications(withIdentifiers: [alertID])
    }

    @objc private func didEnterBackground() {
        if taskPhase == "running" && backgroundID == .invalid {
            backgroundID = UIApplication.shared.beginBackgroundTask(withName: "AIDE conversation") { [weak self] in
                self?.endBackgroundTime()
            }
        }
        if taskPhase == "approval" || taskPhase == "question" { notifyTask(taskPhase) }
    }

    private func notifyTask(_ phase: String) {
        let titles = ["approval": "助手需要操作授权", "question": "助手需要你回答问题",
                      "done": "助手已完成本轮任务", "failed": "本轮执行失败"]
        guard let title = titles[phase] else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = "返回 AIDE 查看对话"
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: alertID, content: content, trigger: nil),
            withCompletionHandler: nil)
    }

    func taskState(state: String) {
        if state == "settings" {
            let center = UNUserNotificationCenter.current()
            center.getNotificationSettings { settings in
                if settings.authorizationStatus == .notDetermined {
                    center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
                } else {
                    DispatchQueue.main.async {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                }
            }
            return
        }
        taskPhase = state
        if UIApplication.shared.applicationState == .background {
            if state == "running" { didEnterBackground() } else { notifyTask(state) }
        }
        if state != "running" { endBackgroundTime() }
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
        endBackgroundTime()
    }

    private func identity(_ slot: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "com.alky.aide.connections",
         kSecAttrAccount as String: slot]
    }

    func readSecret(slot: String, endpoint: String) -> String {
        var query = identity(slot)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let bytes = item as? Data,
              let entry = try? JSONDecoder().decode([String: String].self, from: bytes),
              entry["endpoint"] == endpoint else { return "" }
        return entry["secret"] ?? ""
    }

    func saveSecret(slot: String, endpoint: String, secret: String) -> Bool {
        var query = identity(slot)
        if secret.isEmpty {
            let code = SecItemDelete(query as CFDictionary)
            return code == errSecSuccess || code == errSecItemNotFound
        }
        guard let bytes = try? JSONEncoder().encode(["endpoint": endpoint, "secret": secret]) else { return false }
        let update: [String: Any] = [kSecValueData as String: bytes,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let code = SecItemUpdate(query as CFDictionary, update as CFDictionary)
        if code != errSecItemNotFound { return code == errSecSuccess }
        query.merge(update) { _, new in new }
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    func makeGlass() -> UIView { GlassDock(frame: .zero) }
    func positionGlass(view: UIView, fraction: Double, count: Int32, sx: Double, sy: Double, dark: Bool) {
        (view as? GlassDock)?.move(fraction, count: count, sx: sx, sy: sy, dark: dark)
    }

    func showTerminal(actions: TerminalActions, project: String, connected: Bool, enabled: Bool, dark: Bool) {
        guard let root = host?.view else { return }
        hideTerminal()
        let window = TerminalPanel(actions: actions, project: project, connected: connected, enabled: enabled)
        window.overrideUserInterfaceStyle = dark ? .dark : .light
        panel = window
        window.present(in: root)
    }

    func details(title: String, text: String, running: Bool) {
        panel?.details(title: title, text: text, running: running)
    }
    func terminalState(phase: String, message: String) { panel?.state(phase: phase, message: message) }
    func terminalBytes(encoded: String) { panel?.receive(encoded) }
    func hideTerminal() {
        panel?.removePanel()
        panel = nil
    }
}
