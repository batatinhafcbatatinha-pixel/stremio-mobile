import AVFoundation
import AVKit
import UIKit

/// Picture-in-picture on iPhone and iPad. iOS only floats a video played by
/// its own player (AVPlayer), and mpv draws with Metal, so the video is handed
/// over: AVPlayer opens it at mpv's position (MP4 and HLS as they are, the
/// rest as HLS from the streaming server, see core's system_player_url) and
/// takes over in the floating window; when it closes, mpv goes on from
/// where AVPlayer stopped.
final class SystemPip: NSObject, AVPictureInPictureControllerDelegate {
    /// The floating window opened (true) or closed (false).
    var onActive: ((Bool) -> Void)?
    /// Back to mpv: the position reached, and whether to keep playing.
    var onEnd: ((Double, Bool) -> Void)?
    /// The video could not go to picture-in-picture.
    var onFail: (() -> Void)?

    private let host: UIView
    private var playerView: UIView?
    private var player: AVPlayer?
    private var controller: AVPictureInPictureController?
    private var observations: [NSKeyValueObservation] = []
    private var timeout: DispatchWorkItem?
    private var resume = false
    private var started = false

    static var supported: Bool { AVPictureInPictureController.isPictureInPictureSupported() }

    /// `host`: a view the size of the video, under the controls.
    init(host: UIView) {
        self.host = host
        super.init()
    }

    var active: Bool { player != nil }

    func start(url: URL, at time: Double) {
        guard player == nil else { return }
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)

        let item = AVPlayerItem(url: url)
        let player = AVPlayer(playerItem: item)
        let view = PlayerLayerView(frame: host.bounds)
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.playerLayer.player = player
        view.playerLayer.videoGravity = .resizeAspect
        host.addSubview(view)
        self.player = player
        self.playerView = view
        resume = false
        started = false

        guard let controller = AVPictureInPictureController(playerLayer: view.playerLayer) else {
            fail()
            return
        }
        controller.delegate = self
        if #available(iOS 14.2, *) { controller.canStartPictureInPictureAutomaticallyFromInline = true }
        self.controller = controller

        // Ready -> to mpv's position, play; possible -> float.
        observations.append(item.observe(\.status, options: [.new]) { [weak self] item, _ in
            DispatchQueue.main.async {
                guard let self, self.player != nil else { return }
                switch item.status {
                case .readyToPlay:
                    let target = CMTime(seconds: max(0, time), preferredTimescale: 600)
                    player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { _ in
                        player.play()
                        self.startWhenPossible()
                    }
                case .failed:
                    NSLog("pip: \(item.error?.localizedDescription ?? "player failed")")
                    self.fail()
                default:
                    break
                }
            }
        })
        observations.append(controller.observe(\.isPictureInPicturePossible, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { self?.startWhenPossible() }
        })
        // A conversion that never starts is a failure, not a wait forever.
        let timeout = DispatchWorkItem { [weak self] in
            guard let self, !self.started else { return }
            self.fail()
        }
        self.timeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 30, execute: timeout)
    }

    /// Back to mpv, playing (the app's button, not the floating window's).
    func stop() {
        guard let controller, controller.isPictureInPictureActive else {
            finish(keepPlaying: player?.rate ?? 0 > 0)
            return
        }
        resume = true
        controller.stopPictureInPicture()
    }

    private func startWhenPossible() {
        guard let controller, !started, controller.isPictureInPicturePossible,
              player?.currentItem?.status == .readyToPlay else { return }
        started = true
        controller.startPictureInPicture()
    }

    private func fail() {
        let wasActive = started
        tearDown()
        if wasActive { onActive?(false) }
        onFail?()
    }

    private func finish(keepPlaying: Bool) {
        guard let player else { return }
        let seconds = player.currentTime().seconds
        tearDown()
        onActive?(false)
        onEnd?(seconds.isFinite ? seconds : 0, keepPlaying)
    }

    private func tearDown() {
        timeout?.cancel()
        timeout = nil
        observations.forEach { $0.invalidate() }
        observations = []
        player?.pause()
        player = nil
        controller = nil
        playerView?.removeFromSuperview()
        playerView = nil
        started = false
    }

    // MARK: AVPictureInPictureControllerDelegate

    func pictureInPictureControllerDidStartPictureInPicture(_ controller: AVPictureInPictureController) {
        onActive?(true)
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    failedToStartPictureInPictureWithError error: Error) {
        NSLog("pip: \(error.localizedDescription)")
        fail()
    }

    /// The floating window's "back to the app" button: playing goes on in mpv.
    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void) {
        resume = true
        completionHandler(true)
    }

    /// Closed (✕ keeps the position, paused) or restored (keeps playing).
    func pictureInPictureControllerDidStopPictureInPicture(_ controller: AVPictureInPictureController) {
        finish(keepPlaying: resume)
    }
}

/// A view whose layer is an AVPlayerLayer.
private final class PlayerLayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}
