import AideShared
import SwiftTerm
import UIKit

/// A nonmodal panel. Closing the panel releases its PTY. Switching tabs preserves it.
final class TerminalPanel: UIView, TerminalViewDelegate, UIGestureRecognizerDelegate {
    private let actions: TerminalActions
    private let project: String
    private let enabled: Bool
    private let bubble = GlassSurface()
    private let handle = UIView()
    private let title = UILabel()
    private let status = UILabel()
    private let tabs = UISegmentedControl(items: ["工具详情", "终端命令"])
    private let close = UIButton(type: .system)
    private let expand = UIButton(type: .system)
    private let log = UITextView()
    private let output = UIButton(type: .system)
    private let form = UIScrollView()
    private let help = UILabel()
    private let key = UITextField()
    private let connect = UIButton(type: .system)
    private let screen = UIView()
    private let controls = UIView()
    private let shortcuts = UIScrollView()
    private let keys = UIStackView()
    private let keyboard = UIButton(type: .system)
    private let stop = UIButton(type: .system)
    private let ctrl = UIButton(type: .system)
    #if targetEnvironment(simulator)
    private var sentProbe = false
    #endif
    private let terminal = TerminalView(frame: CGRect(x: 0, y: 0, width: 320, height: 210),
                                        font: .monospacedSystemFont(ofSize: 13, weight: .regular))
    private var position = CGPoint(x: 0.5, y: 0.54)
    private var full = false
    private var phase = "idle"
    private var message = "未连接"
    private var running = false
    private var keyboardTop: CGFloat = .greatestFiniteMagnitude
    private var shellShown: Bool { tabs.selectedSegmentIndex == 1 }
    private var live: Bool { phase == "running" }
    private var area: CGRect {
        var frame = bounds.inset(by: window?.safeAreaInsets ?? safeAreaInsets).insetBy(dx: 6, dy: 6)
        frame.size.height = max(0, min(frame.height, keyboardTop - frame.minY - 6))
        return frame
    }

    init(actions: TerminalActions, project: String, connected: Bool, enabled: Bool) {
        self.actions = actions
        self.project = project
        self.enabled = enabled
        super.init(frame: .zero)
        autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(bubble)
        bubble.layer.cornerRadius = 28
        let content = bubble.contentView
        [handle, title, status, expand, close, tabs, log, output, form, screen, controls].forEach(content.addSubview)
        screen.addSubview(terminal)
        controls.addSubview(shortcuts)
        controls.addSubview(keyboard)
        controls.addSubview(stop)
        shortcuts.addSubview(keys)
        shortcuts.showsHorizontalScrollIndicator = false
        shortcuts.alwaysBounceHorizontal = true
        handle.backgroundColor = .tertiaryLabel
        handle.layer.cornerRadius = 2
        title.font = .preferredFont(forTextStyle: .headline)
        title.adjustsFontSizeToFitWidth = true
        title.minimumScaleFactor = 0.8
        status.font = .preferredFont(forTextStyle: .caption1)
        status.textAlignment = .right
        status.textColor = .secondaryLabel
        tintColor = UIColor { traits in
            traits.userInterfaceStyle == .dark ? .systemMint : UIColor(red: 0.07, green: 0.40, blue: 0.31, alpha: 1)
        }
        icon(close, "xmark", "关闭工具浮窗", #selector(dismiss))
        icon(expand, "arrow.up.left.and.arrow.down.right", "切换全屏", #selector(toggleFull))
        tabs.selectedSegmentIndex = 0
        tabs.addTarget(self, action: #selector(selectTab), for: .valueChanged)
        log.isEditable = false
        log.backgroundColor = .secondarySystemBackground.withAlphaComponent(0.74)
        log.font = .monospacedSystemFont(ofSize: 13, weight: .regular)
        log.textContainerInset = UIEdgeInsets(top: 12, left: 8, bottom: 12, right: 8)
        log.layer.cornerRadius = 16
        output.setTitle("构建与发布", for: .normal)
        output.addTarget(self, action: #selector(showOutput), for: .touchUpInside)
        form.addSubview(help)
        form.addSubview(key)
        form.addSubview(connect)
        help.numberOfLines = 0
        help.font = .preferredFont(forTextStyle: .subheadline)
        help.textColor = .secondaryLabel
        help.text = !connected ? "连接远程工作区后，在这里启动交互式 Shell。" :
            enabled ? "在开发主机的项目目录中启动 Bash。命令按主机账户权限执行，关闭浮窗即断开。" :
            "主机未启用 Shell。请在开发主机上设置独立的 AIDE_SHELL_TOKEN 并重启服务。"
        key.isHidden = !enabled
        key.isSecureTextEntry = true
        key.autocorrectionType = .no
        key.autocapitalizationType = .none
        key.spellCheckingType = .no
        key.borderStyle = .roundedRect
        key.placeholder = "终端令牌 · 仅用于本次连接"
        key.returnKeyType = .go
        key.addTarget(self, action: #selector(start), for: .editingDidEndOnExit)
        connect.configuration = .filled()
        connect.setTitle(enabled ? "连接终端" : "开发环境", for: .normal)
        connect.addTarget(self, action: #selector(start), for: .touchUpInside)
        terminal.terminalDelegate = self
        terminal.inputAccessoryView = nil
        screen.layer.cornerRadius = 14
        screen.layer.cornerCurve = .continuous
        terminal.clipsToBounds = true
        terminal.nativeBackgroundColor = UIColor(red: 0.055, green: 0.085, blue: 0.076, alpha: 1)
        screen.backgroundColor = terminal.nativeBackgroundColor
        terminal.nativeForegroundColor = UIColor(white: 0.94, alpha: 1)
        keys.distribution = .fillEqually
        ctrl.setTitle("Ctrl", for: .normal)
        ctrl.layer.cornerRadius = 10
        ctrl.addTarget(self, action: #selector(toggleControl), for: .touchUpInside)
        NotificationCenter.default.addObserver(self, selector: #selector(syncControl),
            name: .terminalViewControlModifierReset, object: terminal)
        for (label, bytes) in [("Esc", "\u{1b}"), ("Tab", "\t"), ("^C", "\u{3}"), ("^D", "\u{4}"),
                               ("↑", "\u{1b}[A"), ("↓", "\u{1b}[B"),
                               ("←", "\u{1b}[D"), ("→", "\u{1b}[C"), ("^Z", "\u{1a}"), ("^L", "\u{c}")] {
            let button = UIButton(type: .system)
            button.setTitle(label, for: .normal)
            if label.starts(with: "^") { button.accessibilityLabel = "Control " + String(label.dropFirst()) }
            button.addAction(UIAction { [weak self] _ in self?.sendBytes(Data(bytes.utf8)) }, for: .touchUpInside)
            keys.addArrangedSubview(button)
        }
        keys.insertArrangedSubview(ctrl, at: 2)
        icon(keyboard, "keyboard", "切换键盘", #selector(toggleKeyboard))
        icon(stop, "power", "断开终端", #selector(stopSession))
        let drag = UIPanGestureRecognizer(target: self, action: #selector(movePanel(_:)))
        drag.delegate = self
        content.addGestureRecognizer(drag)
        NotificationCenter.default.addObserver(self, selector: #selector(keyboardChanged(_:)),
            name: UIResponder.keyboardWillChangeFrameNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(backgrounded),
            name: UIApplication.didEnterBackgroundNotification, object: nil)
        refresh()
    }

    required init?(coder: NSCoder) { fatalError() }

    private func icon(_ button: UIButton, _ symbol: String, _ label: String, _ selector: Selector) {
        button.setImage(UIImage(systemName: symbol), for: .normal)
        button.accessibilityLabel = label
        button.addTarget(self, action: selector, for: .touchUpInside)
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        bubble.frame.contains(point)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let space = area
        guard space.width > 0 && space.height > 0 else { return }
        let w = full ? space.width : min(500, space.width * 0.94)
        let h = full || space.height < 440 ? space.height : min(462, space.height * 0.62)
        bubble.frame = CGRect(x: space.minX + (space.width - w) * position.x,
                              y: space.minY + (space.height - h) * position.y, width: w, height: h).integral
        handle.frame = CGRect(x: w / 2 - 16, y: 7, width: 32, height: 4)
        title.frame = CGRect(x: 16, y: 12, width: max(40, w - 206), height: 40)
        status.frame = CGRect(x: w - 190, y: 12, width: 96, height: 40)
        expand.frame = CGRect(x: w - 92, y: 8, width: 44, height: 44)
        close.frame = CGRect(x: w - 48, y: 8, width: 44, height: 44)
        tabs.frame = CGRect(x: 14, y: 55, width: w - 28, height: 34)
        let content = CGRect(x: 12, y: 98, width: w - 24, height: max(50, h - 106))
        form.frame = content
        help.frame = CGRect(x: 4, y: 5, width: content.width - 8, height: 0)
        help.sizeToFit()
        key.frame = CGRect(x: 0, y: help.frame.maxY + 14, width: content.width, height: 44)
        connect.frame = CGRect(x: 0, y: (enabled ? key.frame.maxY : help.frame.maxY) + 12, width: content.width, height: 44)
        form.contentSize = CGSize(width: content.width, height: connect.frame.maxY + 8)
        let console = CGRect(x: content.minX, y: content.minY, width: content.width, height: max(32, content.height - 44))
        log.frame = console
        screen.frame = console
        terminal.frame = screen.bounds.insetBy(dx: 9, dy: 8)
        output.frame = CGRect(x: 12, y: console.maxY, width: content.width, height: 44)
        controls.frame = output.frame
        shortcuts.frame = CGRect(x: 0, y: 0, width: max(1, content.width - 88), height: 44)
        keyboard.frame = CGRect(x: shortcuts.frame.maxX, y: 0, width: 44, height: 44)
        stop.frame = CGRect(x: keyboard.frame.maxX, y: 0, width: 44, height: 44)
        keys.frame = CGRect(x: 0, y: 0, width: max(shortcuts.bounds.width, CGFloat(keys.arrangedSubviews.count * 44)), height: 44)
        shortcuts.contentSize = keys.bounds.size
    }

    func present(in host: UIView) {
        frame = host.bounds
        host.addSubview(self)
        layoutIfNeeded()
        if !UIAccessibility.isReduceMotionEnabled {
            bubble.transform = CGAffineTransform(scaleX: 0.94, y: 0.94)
            UIView.animate(withDuration: 0.32, delay: 0, usingSpringWithDamping: 0.86, initialSpringVelocity: 0) {
                self.bubble.transform = .identity
            }
        }
        #if targetEnvironment(simulator)
        if enabled, let testKey = ProcessInfo.processInfo.environment["AIDE_FIXTURE_SHELL"] {
            tabs.selectedSegmentIndex = 1
            tabs.sendActions(for: .valueChanged)
            key.text = testKey
            connect.sendActions(for: .touchUpInside)
        }
        #endif
    }

    func removePanel() {
        NotificationCenter.default.removeObserver(self)
        endEditing(true)
        terminal.terminalDelegate = nil
        removeFromSuperview()
    }

    @objc private func movePanel(_ pan: UIPanGestureRecognizer) {
        let delta = pan.translation(in: self)
        pan.setTranslation(.zero, in: self)
        let dx = area.width - bubble.bounds.width, dy = area.height - bubble.bounds.height
        if dx > 1 { position.x = max(0, min(1, position.x + delta.x / dx)) }
        if dy > 1 { position.y = max(0, min(1, position.y + delta.y / dy)) }
        setNeedsLayout()
    }

    @objc private func keyboardChanged(_ note: Notification) {
        guard let rect = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect, let window else { return }
        let local = convert(rect, from: window.screen.coordinateSpace)
        keyboardTop = local.intersects(bounds) ? local.minY : .greatestFiniteMagnitude
        setNeedsLayout()
        UIView.animate(withDuration: note.userInfo?[UIResponder.keyboardAnimationDurationUserInfoKey] as? Double ?? 0.25,
                       delay: 0, options: [.beginFromCurrentState, .allowUserInteraction]) { self.layoutIfNeeded() }
    }

    @objc private func selectTab() {
        endEditing(true)
        UIView.transition(with: bubble.contentView, duration: UIAccessibility.isReduceMotionEnabled ? 0 : 0.18,
                          options: [.transitionCrossDissolve, .allowUserInteraction]) { self.refresh() }
    }

    private func refresh() {
        title.text = shellShown ? "终端 · " + project : "工具详情"
        status.text = shellShown ? message : (running ? "执行中" : "就绪")
        log.isHidden = shellShown
        output.isHidden = shellShown
        let console = live || phase == "ended"
        form.isHidden = !shellShown || console
        screen.isHidden = !shellShown || !console
        controls.isHidden = !shellShown || !live
        connect.isEnabled = phase != "starting"
        key.isEnabled = phase != "starting"
        if shellShown && phase == "ended" {
            output.isHidden = false
            output.setTitle("重新连接", for: .normal)
        } else { output.setTitle("构建与发布", for: .normal) }
    }

    func details(title: String, text: String, running: Bool) {
        self.running = running
        let follow = log.contentOffset.y + log.bounds.height >= log.contentSize.height - 24
        log.text = title + "\n\n" + text
        if follow { log.scrollRangeToVisible(NSRange(location: (log.text as NSString).length, length: 0)) }
        refresh()
    }

    @objc private func start() {
        guard enabled else { actions.configure(); return }
        guard let secret = key.text, !secret.isEmpty else { key.becomeFirstResponder(); return }
        key.text = nil
        endEditing(true)
        let screen = terminal.getTerminal()
        actions.start(key: secret, cols: Int32(max(1, screen.cols)), rows: Int32(max(1, screen.rows)))
    }

    func state(phase: String, message: String) {
        self.phase = phase
        self.message = message
        refresh()
        if live {
            terminal.feed(text: "\u{1b}c")
            terminal.isUserInteractionEnabled = true
            if shellShown { _ = terminal.becomeFirstResponder() }
        } else if phase == "ended" {
            _ = terminal.resignFirstResponder()
            terminal.controlModifier = false
            terminal.isUserInteractionEnabled = false
            terminal.feed(text: "\r\n" + message + "\r\n")
        }
    }

    func receive(_ encoded: String) {
        guard let bytes = Data(base64Encoded: encoded) else { return }
        terminal.feed(byteArray: Array(bytes)[...])
        #if targetEnvironment(simulator)
        guard ProcessInfo.processInfo.environment["AIDE_FIXTURE_SHELL"] != nil else { return }
        let rendered = String(decoding: terminal.getTerminal().getBufferAsData(), as: UTF8.self)
        if !sentProbe && (rendered.contains("workspace $") || rendered.contains("workspace #")) {
            sentProbe = true
            terminal.insertText("echo AIDE_$((6*7))")
            terminal.insertText("\n")
        }
        if rendered.contains("AIDE_42") {
            let flag = FileManager.default.temporaryDirectory.appendingPathComponent("aide-pty-ready")
            if #available(iOS 26.0, *), bubble.effect is UIGlassEffect, GlassDock.renderedNativeGlass {
                try? Data("pty-glass".utf8).write(to: flag, options: .atomic)
            }
        }
        #endif
    }

    private func sendBytes(_ bytes: Data) {
        guard live else { return }
        for i in stride(from: 0, to: bytes.count, by: 12288) {
            actions.input(encoded: bytes.subdata(in: i..<min(bytes.count, i + 12288)).base64EncodedString())
        }
    }

    @objc private func toggleFull() {
        full.toggle()
        expand.setImage(UIImage(systemName: full ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right"), for: .normal)
        setNeedsLayout()
        UIView.animate(withDuration: 0.22) { self.layoutIfNeeded() }
    }

    @objc private func toggleControl() {
        terminal.controlModifier.toggle()
        syncControl()
        _ = terminal.becomeFirstResponder()
    }

    @objc private func syncControl() {
        ctrl.backgroundColor = terminal.controlModifier ? tintColor.withAlphaComponent(0.18) : .clear
        ctrl.accessibilityValue = terminal.controlModifier ? "开启" : "关闭"
    }

    @objc private func toggleKeyboard() {
        if terminal.isFirstResponder { _ = terminal.resignFirstResponder() } else { _ = terminal.becomeFirstResponder() }
    }
    @objc private func dismiss() { actions.dismiss() }
    @objc private func stopSession() { actions.disconnect() }
    @objc private func backgrounded() { key.text = nil; actions.disconnect() }
    @objc private func showOutput() {
        if shellShown { state(phase: "idle", message: "未连接") } else { actions.showOutput() }
    }

    func send(source: TerminalView, data: ArraySlice<UInt8>) { sendBytes(Data(data)) }
    func sizeChanged(source: TerminalView, newCols: Int, newRows: Int) {
        if live && newCols > 0 && newRows > 0 { actions.resize(cols: Int32(newCols), rows: Int32(newRows)) }
    }

    // Remote escape sequences cannot open URLs or overwrite the device clipboard.
    func clipboardCopy(source: TerminalView, content: Data) {}
    func requestOpenLink(source: TerminalView, link: String, params: [String: String]) {}
    func iTermContent(source: TerminalView, content: ArraySlice<UInt8>) {}
    func setTerminalTitle(source: TerminalView, title: String) {}
    func hostCurrentDirectoryUpdate(source: TerminalView, directory: String?) {}
    func scrolled(source: TerminalView, position: Double) {}
    func rangeChanged(source: TerminalView, startY: Int, endY: Int) {}
    func bell(source: TerminalView) {}

    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        let point = gestureRecognizer.location(in: bubble.contentView)
        return point.y < 53 && point.x < bubble.bounds.width - 94 && !full
    }
}
