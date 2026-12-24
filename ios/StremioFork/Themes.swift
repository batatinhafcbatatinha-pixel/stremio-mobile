import SwiftUI

/// The fork's themes, the same as on Android, web and TV. The account keeps
/// the chosen one ("interfaceTheme").
struct Theme: Equatable, Identifiable {
    let id: String
    let name: String
    let background: Color
    let surface: Color
    let modal: Color
    let accent: Color
    var onAccent = Color(hex: "F9F9F9")
    var text = Color(hex: "F9F9F9")
    var muted = Color(hex: "CAC4D0")
    var light = false

    static let all: [Theme] = [
        Theme("stremio-tv", "Stremio Fork", "0F0E17", "22213A", "161523", "7B5BF5", onAccent: "FFFFFF", text: "FFFFFF", muted: "B8B6C8"),
        Theme("blueberry", "Blueberry", "0C0B11", "1A173E", "0F0D20", "7B5BF5"),
        Theme("lime", "Lime", "020302", "101200", "151713", "D1F600", onAccent: "0C0C0C"),
        Theme("night", "Night", "0C0B11", "1D1B25", "100F16", "7B5BF5"),
        Theme("ocean", "Ocean", "040E1C", "1E324B", "08101D", "5B7FF5"),
        Theme("paper", "Paper", "BDBDBD", "F7F4F4", "E8E8E8", "7B5BF5", text: "161616", muted: "232323", light: true),
        Theme("vulcano", "Vulcano", "080302", "200808", "1D0908", "BB3D24"),
        Theme("cinema", "Cinema", "0B0406", "2B0710", "16070B", "C8102E"),
        Theme("amoled", "AMOLED", "000000", "000000", "0A0A0A", "7B5BF5"),
        Theme("shinobi", "Shinobi", "060D1A", "10264A", "0B1830", "F57C00", onAccent: "140A00"),
        Theme("vila-da-folha", "Vila da Folha", "0A1A2E", "1D3B5C", "0E2036", "F57C00", onAccent: "140A00"),
        Theme("codigo", "Código", "000000", "001A0A", "000D05", "00C853", onAccent: "001A0A", text: "C8FFD9", muted: "5FD38A"),
    ]

    private init(_ id: String, _ name: String, _ background: String, _ surface: String, _ modal: String, _ accent: String,
                 onAccent: String = "F9F9F9", text: String = "F9F9F9", muted: String = "CAC4D0", light: Bool = false) {
        self.id = id
        self.name = name
        self.background = Color(hex: background)
        self.surface = Color(hex: surface)
        self.modal = Color(hex: modal)
        self.accent = Color(hex: accent)
        self.onAccent = Color(hex: onAccent)
        self.text = Color(hex: text)
        self.muted = Color(hex: muted)
        self.light = light
    }

    /// The account's theme; a theme of the web app this one does not have: the default.
    static func named(_ id: String?) -> Theme {
        all.first { $0.id == id } ?? all[0]
    }
}

private struct ThemeKey: EnvironmentKey {
    static let defaultValue = Theme.all[0]
}

extension EnvironmentValues {
    var theme: Theme {
        get { self[ThemeKey.self] }
        set { self[ThemeKey.self] = newValue }
    }
}

extension Color {
    /// "RRGGBB".
    init(hex: String) {
        let value = UInt32(hex.prefix(6), radix: 16) ?? 0
        self.init(.sRGB, red: Double(value >> 16 & 255) / 255, green: Double(value >> 8 & 255) / 255, blue: Double(value & 255) / 255, opacity: 1)
    }

    /// "#RRGGBB" or "#RRGGBBAA", as the account writes the subtitles' colours.
    init(css: String) {
        let digits = css.hasPrefix("#") ? String(css.dropFirst()) : css
        let alpha = digits.count == 8 ? Double(UInt8(digits.suffix(2), radix: 16) ?? 255) / 255 : 1
        self = Color(hex: digits).opacity(alpha)
    }
}
