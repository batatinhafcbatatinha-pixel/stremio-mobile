import UIKit

/// Stremio Fork for iPhone and iPad: the same pieces as the Android app.
/// The fork's Web UI in a transparent WKWebView over mpv (MPVKit, drawing
/// into a Metal layer); the Rust core (../core, C ABI in ffi.rs) serves the
/// Web UI, forwards the streaming server and speaks the Windows shell's
/// player protocol. iOS cannot run Node.js inside an app, so the streaming
/// server is Stremio on a PC of the network.
@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let window = UIWindow(frame: UIScreen.main.bounds)
        window.rootViewController = MainViewController()
        window.backgroundColor = .black
        window.makeKeyAndVisible()
        self.window = window
        return true
    }
}

/// The Rust core.
enum Core {
    private static func take(_ value: UnsafeMutablePointer<CChar>?) -> String {
        guard let value else { return "" }
        defer { sf_free_string(value) }
        return String(cString: value)
    }

    static func startServer(webDir: String, tv: Bool) -> String { take(sf_start_server(webDir, tv)) }
    static func setStreamingServer(_ url: String) -> Bool { sf_set_streaming_server(url) }
    static func onWebMessage(_ message: String) -> String { take(sf_on_web_message(message)) }
    static func onMpvProperty(name: String, kind: String, value: String) -> String {
        take(sf_on_mpv_property(name, kind, value))
    }
    static func onMpvEvent(_ event: Int64) -> String { take(sf_on_mpv_event(event)) }
    static func setPictureInPicture(_ supported: Bool) { sf_set_picture_in_picture(supported) }
    static func pipChanged(_ on: Bool) -> String { take(sf_pip_changed(on)) }
    static func systemPlayerUrl(_ path: String) -> String { take(sf_system_player_url(path)) }
}
