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
    /// Only the seasonal themes (Christmas, New Year…) have one; their lights are "season_<id>.png".
    var season: Season?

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
        Theme("christmas", "Christmas", "051314", "0D3730", "0C2623", "FFD38A", onAccent: "23190C", text: "FFF9EB", muted: "C5D8CD",
              season: Season(from: 1125, until: 1228)),
        Theme("newyear", "New Year", "060B1B", "142246", "101933", "F8D598", onAccent: "0D1328", text: "FFFBF3", muted: "C4D1ED",
              season: Season(from: 1229, until: 105)),
        Theme("valentine", "Valentine's Day", "130C1A", "2D1729", "241423", "FFB9B6", onAccent: "300C21", text: "FFF7F5", muted: "E0C7D4",
              season: Season(from: 201, until: 215)),
        Theme("easter", "Easter", "100D20", "231937", "1E1630", "9BE8CC", onAccent: "11242B", text: "FFF9F6", muted: "D2CAE2",
              season: Season(from: -7, until: 1, easter: true)),
        Theme("solstice", "Solstice", "0B1126", "1B203F", "161C37", "FFCF78", onAccent: "241822", text: "FFFAEF", muted: "C9CFE8",
              season: Season(from: 614, until: 628)),
        Theme("halloween", "Halloween", "100C1E", "251937", "1F162F", "FFBA68", onAccent: "26131C", text: "FFF8EF", muted: "D1C3E4",
              season: Season(from: 1015, until: 1102)),
    ]

    private init(_ id: String, _ name: String, _ background: String, _ surface: String, _ modal: String, _ accent: String,
                 onAccent: String = "F9F9F9", text: String = "F9F9F9", muted: String = "CAC4D0", light: Bool = false,
                 season: Season? = nil) {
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
        self.season = season
    }

    /// The account's theme; none chosen: the one in season, if any; a theme of
    /// the web app this one does not have: the default.
    static func named(_ id: String?) -> Theme {
        if let id, !id.isEmpty { return all.first { $0.id == id } ?? all[0] }
        return all.first { $0.season?.covers(Date()) == true } ?? all[0]
    }

    /// The themes to choose from: a seasonal one only in its season, or while in use.
    static func choices(_ current: Theme) -> [Theme] {
        all.filter { $0.season == nil || $0 == current || $0.season?.covers(Date()) == true }
    }
}

/// When a seasonal theme shows: month * 100 + day, or days around Easter
/// Sunday. The same dates as @stremio/themes, which the web app uses.
struct Season: Equatable {
    let from: Int
    let until: Int
    var easter = false

    func covers(_ date: Date) -> Bool {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let day = calendar.dateComponents([.year, .month, .day], from: date)
        guard let year = day.year, let month = day.month, let number = day.day else { return false }
        if !easter {
            let today = month * 100 + number
            // New Year's goes over the end of the year.
            return from <= until ? (from...until).contains(today) : today >= from || today <= until
        }
        guard let march = calendar.date(from: DateComponents(year: year, month: 3, day: 1)),
              let since = calendar.dateComponents([.day], from: march, to: calendar.startOfDay(for: date)).day else { return false }
        let century = year / 100
        let correction = century - century / 4
        let cycle = year % 19
        let moon = (19 * cycle + 15 + correction - (8 * century + 13) / 25) % 30
        let western = moon - (moon == 29 || (moon == 28 && cycle > 10) ? 1 : 0)
        let orthodox = (19 * cycle + 15) % 30 + correction - 2
        return [western, orthodox].contains { offset in
            let sunday = 28 + offset - (year + year / 4 + offset + 2 - correction) % 7
            return (sunday + from...sunday + until).contains(since + 1)
        }
    }
}

/// A seasonal theme's lights at the two top corners, behind the screen. They stand still.
struct SeasonLights: View {
    let theme: Theme

    var body: some View {
        if theme.season != nil, let lights = UIImage(named: "season_\(theme.id)") {
            HStack(spacing: 0) {
                side(lights)
                Spacer(minLength: 0)
                side(lights).scaleEffect(x: -1, y: 1)
            }
            .allowsHitTesting(false).accessibilityHidden(true)
        }
    }

    private func side(_ lights: UIImage) -> some View {
        Image(uiImage: lights).resizable().aspectRatio(480 / 116, contentMode: .fit).frame(maxWidth: 300)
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
