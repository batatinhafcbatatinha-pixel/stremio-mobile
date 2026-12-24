import Foundation
import Libmpv
import QuartzCore
import UIKit

/// The view mpv draws into (vo=gpu-next over MoltenVK).
final class VideoView: UIView {
    override class var layerClass: AnyClass { CAMetalLayer.self }
    var metalLayer: CAMetalLayer { layer as! CAMetalLayer }

    override func layoutSubviews() {
        super.layoutSubviews()
        let scale = window?.screen.nativeScale ?? UIScreen.main.nativeScale
        metalLayer.contentsScale = scale
        metalLayer.drawableSize = CGSize(width: max(1, bounds.width * scale), height: max(1, bounds.height * scale))
    }
}

struct Track: Identifiable, Equatable {
    let id: Int
    let type: String
    let lang: String?
    let title: String?
    let file: String?
    let external: Bool
    let selected: Bool
}

/// libmpv: commands, properties and events. Nothing here waits for the network.
final class Mpv {
    enum Event {
        case number(String, Double)
        case flag(String, Bool)
        /// The file stopped; `failed`: it could not be played.
        case ended(failed: Bool)
        case loaded
    }

    private var mpv: OpaquePointer?
    private let deliver: (Event) -> Void

    init?(view: VideoView, deliver: @escaping (Event) -> Void) {
        self.deliver = deliver
        guard let mpv = mpv_create() else { return nil }
        self.mpv = mpv
        var layer = view.metalLayer
        mpv_set_option(mpv, "wid", MPV_FORMAT_INT64, &layer)
        let options: [(String, String)] = [
            ("vo", "gpu-next"),
            ("gpu-api", "vulkan"),
            ("gpu-context", "moltenvk"),
            ("hwdec", "videotoolbox"),
            ("idle", "yes"),
            ("keep-open", "yes"),
            ("force-window", "yes"),
            ("input-default-bindings", "no"),
            ("cache", "yes"),
            ("demuxer-max-bytes", "64MiB"),
            ("demuxer-max-back-bytes", "32MiB"),
            ("sub-ass", "yes"),
            // The app picks the subtitles.
            ("sid", "no"),
            ("sub-auto", "no"),
            ("save-position-on-quit", "no"),
            ("tls-verify", "no"),
        ]
        for (name, value) in options { mpv_set_option_string(mpv, name, value) }
        guard mpv_initialize(mpv) >= 0 else {
            mpv_terminate_destroy(mpv)
            return nil
        }
        for name in ["time-pos", "duration", "track-list/count"] { mpv_observe_property(mpv, 0, name, MPV_FORMAT_DOUBLE) }
        for name in ["pause", "paused-for-cache", "seeking", "eof-reached"] { mpv_observe_property(mpv, 0, name, MPV_FORMAT_FLAG) }
        Thread.detachNewThread { [weak self] in self?.listen(mpv) }
    }

    func set(_ name: String, _ value: String) {
        guard let mpv else { return }
        var text = strdup(value)
        mpv_set_property_async(mpv, 0, name, MPV_FORMAT_STRING, &text)
        free(text)
    }

    func command(_ args: String...) {
        guard let mpv else { return }
        var pointers: [UnsafePointer<CChar>?] = args.map { UnsafePointer(strdup($0)) }
        pointers.append(nil)
        mpv_command_async(mpv, 0, &pointers)
        pointers.forEach { free(UnsafeMutablePointer(mutating: $0)) }
    }

    func string(_ name: String) -> String? {
        guard let mpv, let value = mpv_get_property_string(mpv, name) else { return nil }
        defer { mpv_free(value) }
        return String(cString: value)
    }

    func number(_ name: String) -> Double? {
        guard let mpv else { return nil }
        var value = 0.0
        return mpv_get_property(mpv, name, MPV_FORMAT_DOUBLE, &value) >= 0 ? value : nil
    }

    func tracks() -> [Track] {
        (0..<Int(number("track-list/count") ?? 0)).compactMap { i in
            func field(_ name: String) -> String? { string("track-list/\(i)/\(name)") }
            guard let id = field("id").flatMap(Int.init), let type = field("type") else { return nil }
            return Track(id: id, type: type, lang: field("lang"), title: field("title"), file: field("external-filename"),
                         external: field("external") == "yes", selected: field("selected") == "yes")
        }
    }

    private func listen(_ mpv: OpaquePointer) {
        while let event = mpv_wait_event(mpv, -1)?.pointee {
            switch event.event_id {
            case MPV_EVENT_SHUTDOWN: return
            case MPV_EVENT_FILE_LOADED: deliver(.loaded)
            case MPV_EVENT_END_FILE:
                guard let end = event.data?.assumingMemoryBound(to: mpv_event_end_file.self).pointee else { continue }
                // Not when another file takes its place.
                if end.reason == MPV_END_FILE_REASON_ERROR || end.reason == MPV_END_FILE_REASON_EOF {
                    deliver(.ended(failed: end.reason == MPV_END_FILE_REASON_ERROR))
                }
            case MPV_EVENT_PROPERTY_CHANGE:
                guard let property = event.data?.assumingMemoryBound(to: mpv_event_property.self).pointee, let data = property.data else { continue }
                let name = String(cString: property.name)
                if property.format == MPV_FORMAT_DOUBLE {
                    deliver(.number(name, data.assumingMemoryBound(to: Double.self).pointee))
                } else if property.format == MPV_FORMAT_FLAG {
                    deliver(.flag(name, data.assumingMemoryBound(to: Int32.self).pointee != 0))
                }
            default: continue
            }
        }
    }
}
