import SwiftUI

/// Installed ones (turned off on this phone, or removed from the account) and
/// others to install.
struct AddonsScreen: View {
    @ObservedObject private var core = Core.shared
    @State private var search = ""
    @State private var off = Set(DisabledAddons.urls)
    @State private var removing: Addon?
    @State private var linking = false
    @State private var link = ""
    @State private var reading = false
    @Environment(\.theme) private var theme

    private func matches(_ addon: Addon) -> Bool {
        search.isEmpty || addon.name.localizedCaseInsensitiveContains(search) || (addon.description ?? "").localizedCaseInsensitiveContains(search)
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 10) {
                Field(label: "", hint: t("addons_search"), text: $search)
                LineButton(t("addon_install_link")) { linking = true }
                Text(t("addons_installed")).font(.system(size: 18, weight: .semibold)).padding(.top, 8)
                ForEach((core.addons?.addons ?? []).filter(matches), id: \.transportUrl) { installed($0) }
                Text(t("addons_discover")).font(.system(size: 18, weight: .semibold)).padding(.top, 12)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(core.remoteAddons?.types ?? []) { type in
                            Chip(name(type.label), type.selected) { core.send(Action.remoteAddons(type.request), .remoteAddons) }
                        }
                    }
                }
                if core.remoteAddons?.state == "loading" { ProgressView().frame(maxWidth: .infinity).padding() }
                ForEach((core.remoteAddons?.addons ?? []).filter(matches), id: \.transportUrl) { remote($0) }
            }
            .padding(16)
        }
        .navigationTitle(t("addons")).navigationBarTitleDisplayMode(.inline)
        .onAppear {
            core.send(Action.remoteAddons(nil), .remoteAddons)
            core.refreshFailing()
        }
        .alert(t("addon_remove_question", removing?.name ?? ""), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { addon in
            Button(t("ext_remove"), role: .destructive) { ask("remove_addon", addon.transportUrl) }
            Button(t("cancel"), role: .cancel) {}
        } message: { _ in
            Text(t("addon_remove_hint"))
        }
        .alert(t("addon_install_link"), isPresented: $linking) {
            TextField("https://…/manifest.json", text: $link).keyboardType(.URL).textInputAutocapitalization(.never)
            Button(t("load"), action: read)
            Button(t("cancel"), role: .cancel) {}
        } message: {
            Text(t("addon_link_hint"))
        }
        .sheet(isPresented: $reading) { found.environment(\.theme, theme) }
    }

    private func name(_ type: String) -> String {
        if type == "all" { return t("addons_all") }
        if ["movie", "series", "channel", "tv"].contains(type) { return t("type_\(type)") }
        return type.prefix(1).uppercased() + type.dropFirst()
    }

    private func read() {
        let address = link.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "stremio://", with: "https://")
        guard address.hasPrefix("http") else {
            Toasts.shared.show(t("addon_link_failed"))
            return
        }
        core.send(Action.addon(address), .addonDetails)
        reading = true
    }

    private func ask(_ call: String, _ url: String) {
        Task { if let error = await core.ask(call, ["url": .string(url)]) { Toasts.shared.show(error) } }
    }

    /// The addon at the typed address, before it is installed.
    private var found: some View {
        VStack(spacing: 16) {
            if let addon = core.addonDetails?.addon {
                about(addon, note: addon.host)
                if addon.installed {
                    Text(t("addon_already")).foregroundColor(theme.muted)
                } else if addon.needsConfiguration, let page = addon.configureUrl {
                    FilledButton(t("addon_configure")) { UIApplication.shared.open(page) }
                } else {
                    FilledButton(t("ext_install")) {
                        ask("install_addon", addon.transportUrl)
                        reading = false
                    }
                }
            } else if core.addonDetails?.state == "error" {
                Notice(text: t("addon_link_failed"))
            } else {
                ProgressView()
            }
        }
        .padding(20).frame(maxWidth: .infinity, maxHeight: .infinity).themed().presentationDetents([.medium])
    }

    private func about(_ addon: Addon, note: String, failing: Bool = false) -> some View {
        HStack(alignment: .top, spacing: 12) {
            RemoteImage(url: addon.logo, fill: false).background(theme.surface).frame(width: 48, height: 48).clipShape(RoundedRectangle(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(addon.name).fontWeight(.semibold).lineLimit(1)
                    Text(addon.version).font(.system(size: 12)).foregroundColor(theme.muted)
                }
                if failing {
                    Label(t("addon_failing"), systemImage: "exclamationmark.triangle.fill").font(.system(size: 13, weight: .medium))
                        .foregroundColor(Color(hex: theme.light ? "7A5200" : "F5B942"))
                }
                if let text = addon.description { Text(text).font(.system(size: 13)).foregroundColor(theme.muted).lineLimit(2) }
                Text(note).font(.system(size: 12)).foregroundColor(theme.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }

    private func card<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8, content: content).padding(12)
            .background(RoundedRectangle(cornerRadius: 12).fill(theme.modal))
    }

    private func note(_ addon: Addon, on: Bool) -> String {
        addon.protected ? t("addon_system") : on ? addon.host : t("addon_off", addon.host)
    }

    private func installed(_ addon: Addon) -> some View {
        let url = addon.transportUrl
        let on = !off.contains(url)
        return card {
            HStack(alignment: .top) {
                about(addon, note: note(addon, on: on), failing: on && core.failing.contains(url))
                if !addon.protected {
                    Toggle(addon.name, isOn: Binding(get: { on }, set: { value in
                        if value { off.remove(url) } else { off.insert(url) }
                        DisabledAddons.set(url, on: value)
                    }))
                    .labelsHidden()
                }
            }
            if !addon.protected {
                HStack(spacing: 8) {
                    if addon.configurable, let page = addon.configureUrl { LineButton(t("addon_configure")) { UIApplication.shared.open(page) } }
                    LineButton(t("ext_remove")) { removing = addon }
                }
            }
        }
    }

    private func remote(_ addon: Addon) -> some View {
        card {
            about(addon, note: addon.types.map(name).joined(separator: ", "))
            if addon.installed {
                Text(t("addon_already")).font(.system(size: 13)).foregroundColor(theme.muted)
            } else if addon.needsConfiguration, let page = addon.configureUrl {
                LineButton(t("addon_configure")) { UIApplication.shared.open(page) }
            } else {
                LineButton(t("ext_install")) { ask("install_addon", addon.transportUrl) }
            }
        }
    }
}
