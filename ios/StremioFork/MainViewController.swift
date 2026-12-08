import UIKit
import WebKit

/// mpv underneath, the Web UI on top (transparent where there is no interface).
final class MainViewController: UIViewController, WKScriptMessageHandler {
    private let videoView = VideoView()
    private var web: WKWebView!
    private var player: Player?
    private var entry = ""
    private lazy var pip = SystemPip(host: videoView)

    private static let serverKey = "streamingServer"

    // The core's bridge calls StremioAndroid.postMessage: here it is WebKit's
    // message handler (the same as the Linux app).
    private static let bridgeShim =
        "window.StremioAndroid = { postMessage: function (m) { window.webkit.messageHandlers.stremio.postMessage(m); } };"

    override var prefersStatusBarHidden: Bool { true }
    override var prefersHomeIndicatorAutoHidden: Bool { true }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        videoView.frame = view.bounds
        videoView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(videoView)

        let configuration = WKWebViewConfiguration()
        configuration.allowsInlineMediaPlayback = true
        configuration.mediaTypesRequiringUserActionForPlayback = []
        configuration.userContentController.addUserScript(
            WKUserScript(source: Self.bridgeShim, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        configuration.userContentController.add(self, name: "stremio")
        web = WKWebView(frame: view.bounds, configuration: configuration)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.backgroundColor = .clear
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.bounces = false
        #if DEBUG
        if #available(iOS 16.4, *) { web.isInspectable = true }
        #endif
        view.addSubview(web)

        player = Player(view: videoView) { [weak self] message in self?.deliver(message) }
        setUpPictureInPicture()

        guard let webDir = Bundle.main.url(forResource: "web", withExtension: nil)?.path else { return }
        entry = Core.startServer(webDir: webDir, tv: UIDevice.current.userInterfaceIdiom == .tv)
        if entry.isEmpty { return }

        if let saved = UserDefaults.standard.string(forKey: Self.serverKey), Core.setStreamingServer(saved) {
            web.load(URLRequest(url: URL(string: entry)!))
        } else {
            DispatchQueue.main.async { self.askServer(current: nil) }
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        if !pip.active { player?.pause() }
    }

    // MARK: Picture-in-picture (SystemPip: the video handed to AVPlayer)

    private func setUpPictureInPicture() {
        Core.setPictureInPicture(SystemPip.supported)
        pip.onActive = { [weak self] on in self?.deliver(Core.pipChanged(on)) }
        pip.onEnd = { [weak self] time, keepPlaying in
            guard let player = self?.player else { return }
            player.set("time-pos", String(time))
            player.set("pause", keepPlaying ? "no" : "yes")
        }
        pip.onFail = { [weak self] in
            guard let self else { return }
            self.player?.set("pause", "no")
            self.deliver(Core.pipChanged(false))
        }
    }

    private func setPictureInPicture(_ on: Bool) {
        guard let player else { return }
        if !on {
            pip.stop()
            return
        }
        guard !pip.active, let path = player.string("path"),
              let url = URL(string: Core.systemPlayerUrl(path)), url.scheme != nil else {
            deliver(Core.pipChanged(false))
            return
        }
        let time = player.double("time-pos") ?? 0
        player.pause()
        pip.start(url: url, at: time)
    }

    /// Where the streaming server is: Stremio open on a PC of the network.
    private func askServer(current: String?) {
        let alert = UIAlertController(
            title: NSLocalizedString("Streaming server", comment: ""),
            message: NSLocalizedString(
                "Keep Stremio open on your PC and type its address (port 11470). The PC and this device must be on the same network.",
                comment: ""),
            preferredStyle: .alert)
        alert.addTextField { field in
            field.text = current ?? "http://192.168.0."
            field.keyboardType = .URL
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "OK", style: .default) { [weak self, weak alert] _ in
            guard let self else { return }
            var url = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespaces) ?? ""
            if !url.hasPrefix("http") { url = "http://" + url }
            if url.range(of: ":\\d+/?$", options: .regularExpression) == nil {
                url = url.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + ":11470"
            }
            if Core.setStreamingServer(url) {
                UserDefaults.standard.set(url, forKey: Self.serverKey)
                self.web.load(URLRequest(url: URL(string: self.entry)!))
            } else {
                self.askServer(current: url)
            }
        })
        present(alert, animated: true)
    }

    // MARK: Web UI <-> core <-> mpv

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let text = message.body as? String else { return }
        let json = Core.onWebMessage(text)
        guard let actions = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [[String: Any]] else { return }
        actions.forEach(run)
    }

    private func run(_ action: [String: Any]) {
        guard let op = action["op"] as? String, let player else { return }
        switch op {
        case "observe":
            player.observe(action["name"] as? String ?? "", format: action["format"] as? Int ?? 1)
        case "set":
            player.set(action["name"] as? String ?? "", action["value"] as? String ?? "")
        case "command":
            let args = (action["args"] as? [Any] ?? []).map { $0 as? String ?? "\($0)" }
            player.command(args)
        case "send":
            deliver(action["message"] as? String ?? "")
        case "open":
            if let text = action["url"] as? String, let url = URL(string: text),
               ["http", "https", "magnet"].contains(url.scheme ?? "") {
                UIApplication.shared.open(url)
            }
        case "pip":
            setPictureInPicture(action["on"] as? Bool ?? false)
        default:
            break // fullscreen and quit: the app is always full screen
        }
    }

    /// A message for the Web UI (any thread).
    private func deliver(_ message: String) {
        guard let data = try? JSONSerialization.data(withJSONObject: [message]),
              let array = String(data: data, encoding: .utf8) else { return }
        let script = "window.__shellDeliver && window.__shellDeliver(\(array)[0])"
        DispatchQueue.main.async { [weak self] in self?.web.evaluateJavaScript(script) }
    }
}
