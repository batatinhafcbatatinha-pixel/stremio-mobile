import ImageIO
import SwiftUI

/// Pictures kept in memory at about the size they are drawn.
private enum Images {
    static let memory: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 96 * 1024 * 1024
        return cache
    }()

    static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 4 << 20, diskCapacity: 200 << 20)
        config.requestCachePolicy = .returnCacheDataElseLoad
        return URLSession(configuration: config)
    }()

    static func load(_ address: String, pixels: Int) async -> UIImage? {
        guard let url = URL(string: address), let (data, _) = try? await session.data(from: url) else { return nil }
        let work = Task.detached(priority: .utility) { () -> UIImage? in
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: pixels,
            ]
            guard let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
            return UIImage(cgImage: image)
        }
        return await work.value
    }
}

struct RemoteImage: View {
    let url: String?
    /// Fills its space (cropped), or fits in it.
    var fill = true
    @State private var image: UIImage?

    var body: some View {
        GeometryReader { space in
            let pixels = Int(max(space.size.width, space.size.height) * UIScreen.main.scale / 200 + 1) * 200
            let key = "\(pixels)|\(url ?? "")"
            Group {
                if let shown = image ?? Images.memory.object(forKey: key as NSString) {
                    Image(uiImage: shown).resizable().aspectRatio(contentMode: fill ? .fill : .fit)
                } else {
                    Color.clear
                }
            }
            .frame(width: space.size.width, height: space.size.height).clipped()
            .task(id: key) {
                if let known = Images.memory.object(forKey: key as NSString) {
                    image = known
                    return
                }
                image = nil
                guard let url, let found = await Images.load(url, pixels: pixels), !Task.isCancelled else { return }
                Images.memory.setObject(found, forKey: key as NSString, cost: (found.cgImage?.bytesPerRow ?? 0) * (found.cgImage?.height ?? 0))
                image = found
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

struct Poster: View {
    let item: Preview
    var width: CGFloat?
    @Environment(\.theme) private var theme

    private var ratio: CGFloat { item.shape == "landscape" ? 16 / 9 : item.shape == "square" ? 1 : 2 / 3 }

    var body: some View {
        ZStack(alignment: .bottom) {
            theme.surface
            if item.poster == nil {
                Text(item.name.unescaped).font(.system(size: 12, weight: .medium)).lineLimit(3).multilineTextAlignment(.center)
                    .padding(8).frame(maxHeight: .infinity)
            } else {
                RemoteImage(url: item.poster)
            }
            if let progress = item.progress, progress > 0 {
                Bar(part: progress / 100, over: .white.opacity(0.25)).padding(8)
            }
        }
        .aspectRatio(ratio, contentMode: .fit)
        .frame(width: width)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(item.name.unescaped)
        .accessibilityAddTraits(.isButton)
    }
}

struct Bar: View {
    let part: Double
    let over: Color
    @Environment(\.theme) private var theme
    var body: some View {
        GeometryReader { space in
            ZStack(alignment: .leading) {
                over
                theme.accent.frame(width: space.size.width * min(1, max(0, part)))
            }
        }
        .frame(height: 3).clipShape(Capsule())
    }
}

struct SectionTitle: View {
    let text: String
    var body: some View {
        Text(text).font(.system(size: 18, weight: .semibold)).lineLimit(1).padding(.horizontal, 16).padding(.vertical, 10)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Posters are smaller in landscape, where the screen is short.
struct PosterRow: View {
    let title: String
    let items: [Preview]
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        let width: CGFloat = height == .compact ? 100 : 120
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle(text: title)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 10) {
                    ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                        NavigationLink(value: Route.title(item)) { Poster(item: item, width: item.shape == "landscape" ? width * 11 / 6 : width) }
                            .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }
}

struct LoadingRow: View {
    let title: String
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle(text: title)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) {
                    ForEach(0..<5, id: \.self) { _ in RoundedRectangle(cornerRadius: 10).fill(theme.surface).frame(width: 120, height: 180) }
                }
                .padding(.horizontal, 16)
            }
            .disabled(true)
        }
    }
}

struct Chip: View {
    let label: String
    let selected: Bool
    let action: () -> Void
    @Environment(\.theme) private var theme

    init(_ label: String, _ selected: Bool, action: @escaping () -> Void) {
        self.label = label
        self.selected = selected
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            Text(label).font(.system(size: 14, weight: .medium)).lineLimit(1).padding(.horizontal, 14).frame(height: 34)
                .foregroundColor(selected ? theme.onAccent : theme.text)
                .background(Capsule().fill(selected ? theme.accent : theme.surface))
                .overlay(Capsule().stroke(theme.text.opacity(selected ? 0 : 0.14)))
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct Chips<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { content }.padding(.horizontal, 16) }
    }
}

struct FilledButton: View {
    let label: String
    let wide: Bool
    let action: () -> Void
    @Environment(\.theme) private var theme
    @Environment(\.isEnabled) private var enabled

    init(_ label: String, wide: Bool = true, action: @escaping () -> Void) {
        self.label = label
        self.wide = wide
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            Text(label).font(.system(size: 15, weight: .semibold)).padding(.horizontal, 18).frame(maxWidth: wide ? .infinity : nil, minHeight: 44)
                .foregroundColor(enabled ? theme.onAccent : theme.muted)
                .background(Capsule().fill(enabled ? theme.accent : theme.text.opacity(0.12)))
        }
        .buttonStyle(.plain)
    }
}

/// A quieter button, with an outline.
struct LineButton: View {
    let label: String
    let action: () -> Void

    init(_ label: String, action: @escaping () -> Void) {
        self.label = label
        self.action = action
    }

    var body: some View { Button(action: action) { LineLabel(label) }.buttonStyle(.plain) }
}

struct LineLabel: View {
    let label: String
    @Environment(\.theme) private var theme
    init(_ label: String) { self.label = label }
    var body: some View {
        Text(label).font(.system(size: 15, weight: .medium)).foregroundColor(theme.text).padding(.horizontal, 16).frame(minHeight: 44)
            .overlay(Capsule().stroke(theme.text.opacity(0.25))).contentShape(Capsule())
    }
}

struct Field: View {
    let label: String
    var hint = ""
    @Binding var text: String
    var secret = false
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if !label.isEmpty { Text(label).font(.system(size: 13)).foregroundColor(theme.muted) }
            Group {
                if secret { SecureField(hint, text: $text) } else { TextField(hint, text: $text) }
            }
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .padding(.horizontal, 12).frame(minHeight: 44)
            .background(RoundedRectangle(cornerRadius: 10).fill(theme.surface))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(theme.text.opacity(0.18)))
        }
    }
}

struct Notice: View {
    let text: String
    @Environment(\.theme) private var theme
    var body: some View {
        Text(text).foregroundColor(theme.muted).multilineTextAlignment(.center).padding(24).frame(maxWidth: .infinity)
    }
}

/// The optional service on a PC, for the watch party and shared intros.
enum Companion {
    static func save(_ address: String) {
        Preferences.companion = address.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        Rust.tell("companion", ["url": .string(Preferences.companion)])
    }
}
