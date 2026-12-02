import SwiftUI
import WebKit

struct ServerProfile: Codable, Identifiable, Equatable {
    var id = UUID()
    var name: String
    var origin: String
    var allowHTTP: Bool
}

@MainActor final class ProfileStore: ObservableObject {
    @Published var profiles: [ServerProfile] = []
    init() {
        if let data = UserDefaults.standard.data(forKey: "vision.profiles"), let saved = try? JSONDecoder().decode([ServerProfile].self, from: data) {
            profiles = saved.filter { (try? ServerOrigin($0.origin, allowLocalHTTP: $0.allowHTTP)) != nil }
        }
    }
    func save(_ profile: ServerProfile) {
        profiles.removeAll { $0.id == profile.id || $0.origin == profile.origin }; profiles.append(profile); persist()
    }
    func remove(_ profile: ServerProfile) { profiles.removeAll { $0.id == profile.id }; persist() }
    private func persist() { if let data = try? JSONEncoder().encode(profiles) { UserDefaults.standard.set(data, forKey: "vision.profiles") } }
}

@main struct EXVisionApp: App {
    var body: some Scene { WindowGroup { LauncherView() } }
}

struct LauncherView: View {
    @StateObject private var store = ProfileStore()
    @AppStorage("vision.language") private var language = "system"
    @AppStorage("vision.theme") private var theme = "system"
    @State private var editing: ServerProfile?
    @State private var selected: ServerProfile?
    @State private var clearPrompt = false
    @State private var removeProfile: ServerProfile?
    func tr(_ en: String, _ zh: String) -> String { language == "zh-CN" || (language == "system" && Locale.preferredLanguages.first?.hasPrefix("zh") == true) ? zh : en }
    private var colorScheme: ColorScheme? { ["black", "grey"].contains(theme) ? .dark : ["white", "soft-white"].contains(theme) ? .light : nil }
    private var background: Color {
        switch theme {
        case "black": return Color(red: 0.055, green: 0.065, blue: 0.08)
        case "grey": return Color(red: 0.19, green: 0.205, blue: 0.225)
        case "white": return .white
        case "soft-white": return Color(red: 0.953, green: 0.945, blue: 0.922)
        default: return Color(uiColor: .systemGroupedBackground)
        }
    }
    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        Image(systemName: "video.circle.fill").font(.system(size: 42))
                        Text(tr("Your private monitoring workspace", "你的私有监控工作台")).font(.title2.weight(.semibold))
                        Text(tr("Connect to your EX Vision gateway and sign in inside the workbench.", "连接 EX Vision 网关，进入工作台后登录。" )).foregroundStyle(.secondary)
                    }.padding(.vertical, 10)
                }.listRowBackground(background)
                Section(tr("Servers", "服务器")) {
                    ForEach(store.profiles) { profile in
                        Button { selected = profile } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(profile.name).font(.headline)
                                Text(profile.origin).font(.caption).foregroundStyle(.secondary)
                            }.padding(.vertical, 5)
                        }.tint(.primary)
                        .swipeActions {
                            Button(tr("Remove", "删除"), role: .destructive) { removeProfile = profile }
                            Button(tr("Edit", "编辑")) { editing = profile }.tint(.gray)
                        }
                    }
                    Button { editing = ServerProfile(name: "", origin: "", allowHTTP: false) } label: { Label(tr("Add server", "添加服务器"), systemImage: "plus") }
                }.listRowBackground(background)
                Section(tr("Appearance & language", "外观与语言")) {
                    Picker(tr("Theme", "主题"), selection: $theme) {
                        Text(tr("System", "跟随系统")).tag("system")
                        Text(tr("Black", "纯黑")).tag("black")
                        Text(tr("Grey", "灰色")).tag("grey")
                        Text(tr("White", "白色")).tag("white")
                        Text(tr("Soft white", "柔和白")).tag("soft-white")
                    }
                    Picker(tr("Language", "语言"), selection: $language) {
                        Text(tr("System", "跟随系统")).tag("system"); Text("English").tag("en"); Text("简体中文").tag("zh-CN")
                    }
                    Button(tr("Clear saved sign-ins and web data", "清除登录状态与网页数据"), role: .destructive) { clearPrompt = true }
                }.listRowBackground(background)
                Section {
                    Text(tr("Use your LAN, VPN or HTTPS gateway. This app does not create a remote tunnel. Microphone access requires a trusted HTTPS connection.", "通过局域网、VPN 或 HTTPS 网关连接。本应用不会创建远程隧道。对讲麦克风需要可信 HTTPS 连接。")).font(.footnote).foregroundStyle(.secondary)
                }.listRowBackground(background)
            }.scrollContentBackground(.hidden).background(background).navigationTitle("EX Vision")
            .sheet(item: $editing) { profile in ProfileEditor(profile: profile, tr: tr) { store.save($0); editing = nil } }
            .fullScreenCover(item: $selected) { profile in MonitorScreen(profile: profile, tr: tr) { selected = nil } }
            .confirmationDialog(tr("Clear all sign-ins on this device?", "清除此设备上所有登录状态？"), isPresented: $clearPrompt, titleVisibility: .visible) {
                Button(tr("Clear", "清除"), role: .destructive) { WKWebsiteDataStore.default().removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) { } }
            }
            .confirmationDialog(tr("Remove server profile?", "删除服务器配置？"), isPresented: Binding(get: { removeProfile != nil }, set: { if !$0 { removeProfile = nil } }), titleVisibility: .visible) {
                Button(tr("Remove", "删除"), role: .destructive) { if let profile = removeProfile { store.remove(profile) }; removeProfile = nil }
            }
        }.preferredColorScheme(colorScheme)
    }
}

private struct ProfileEditor: View {
    @State var profile: ServerProfile
    let tr: (String, String) -> String
    let save: (ServerProfile) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var error = false
    var body: some View {
        NavigationStack {
            Form {
                TextField(tr("Server name", "服务器名称"), text: $profile.name).autocorrectionDisabled()
                TextField("https://nvr.example:8443", text: $profile.origin).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                Toggle(tr("Allow HTTP for this local IP address", "允许此局域网 IP 使用 HTTP"), isOn: $profile.allowHTTP)
                Text(tr("HTTP exposes sign-in and video traffic to your local network. Use HTTPS for microphone access. Do not include passwords in the address.", "HTTP 会将登录和视频流量暴露给本地网络。麦克风需要 HTTPS。请勿在地址中包含密码。")).font(.footnote).foregroundStyle(.secondary)
                if error { Text(tr("Enter an HTTPS origin, or explicitly allow HTTP with a private IP. No path, query, fragment or credentials.", "请输入 HTTPS 源地址，或勾选 HTTP 并使用私有 IP。不可包含路径、查询参数、片段或凭据。")).foregroundStyle(.red) }
            }.navigationTitle(tr("Server profile", "服务器配置"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(tr("Cancel", "取消")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button(tr("Save", "保存")) {
                    do {
                        let origin = try ServerOrigin(profile.origin, allowLocalHTTP: profile.allowHTTP)
                        guard profile.name.count <= 80 else { error = true; return }
                        profile.origin = origin.origin
                        profile.name = profile.name.trimmingCharacters(in: .whitespacesAndNewlines)
                        if profile.name.isEmpty { profile.name = origin.host }
                        save(profile)
                    } catch { self.error = true }
                } }
            }
        }
    }
}
