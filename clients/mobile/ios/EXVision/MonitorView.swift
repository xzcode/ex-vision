import SwiftUI
import WebKit

@MainActor final class MonitorState: ObservableObject {
    @Published var status = ""
    @Published var externalURL: URL?
    @Published var sharedFile: SharedFile?
    weak var web: WKWebView?
    var active = true
    func suspend() {
        active = false
        web?.evaluateJavaScript("window.dispatchEvent(new Event('pagehide'))", completionHandler: nil)
        web?.setMicrophoneCaptureState(.none, completionHandler: nil)
        web?.setAllMediaPlaybackSuspended(true, completionHandler: nil)
    }
    func resume() { active = true; web?.setAllMediaPlaybackSuspended(false, completionHandler: nil) }
}
struct SharedFile: Identifiable { let id = UUID(); let url: URL }

struct MonitorScreen: View {
    let profile: ServerProfile
    let tr: (String, String) -> String
    let close: () -> Void
    @StateObject private var state = MonitorState()
    @Environment(\.scenePhase) private var phase
    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(tr("Servers", "服务器")) { state.suspend(); close() }
                Spacer(); Text(profile.name).font(.headline).lineLimit(1); Spacer()
                Button { state.web?.reload() } label: { Image(systemName: "arrow.clockwise") }.accessibilityLabel(tr("Reload", "重新加载"))
            }.padding()
            Text(state.status).font(.caption).foregroundStyle(.secondary).lineLimit(2).padding(.horizontal).padding(.bottom, 5)
            if phase != .background {
                SecureWorkbench(profile: profile, state: state, tr: tr).opacity(phase == .active ? 1 : 0)
            } else {
                Spacer(); Image(systemName: "video.slash").font(.largeTitle); Spacer()
            }
        }
        .onChange(of: phase) { value in if value == .active { state.resume() } else { state.suspend() } }
        .onDisappear { state.suspend() }
        .confirmationDialog(tr("Open this external link in your browser?", "在浏览器打开此外部链接？"), isPresented: Binding(get: { state.externalURL != nil }, set: { if !$0 { state.externalURL = nil } }), titleVisibility: .visible) {
            Button(tr("Open", "打开")) { if let url = state.externalURL { UIApplication.shared.open(url) }; state.externalURL = nil }
        }
        .sheet(item: $state.sharedFile, onDismiss: { }) { file in ShareSheet(url: file.url) }
    }
}

private struct ShareSheet: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        controller.completionWithItemsHandler = { _, _, _, _ in try? FileManager.default.removeItem(at: url) }
        return controller
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) { }
}

private struct SecureWorkbench: UIViewRepresentable {
    let profile: ServerProfile
    @ObservedObject var state: MonitorState
    let tr: (String, String) -> String
    func makeCoordinator() -> Coordinator { Coordinator(origin: try! ServerOrigin(profile.origin, allowLocalHTTP: profile.allowHTTP), state: state, tr: tr) }
    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .default()
        configuration.allowsInlineMediaPlayback = true
        configuration.mediaTypesRequiringUserActionForPlayback = .audio
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        // No WKScriptMessageHandler or native object is exposed to the hosted workbench.
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator; view.uiDelegate = context.coordinator
        view.allowsBackForwardNavigationGestures = false
        state.web = view; state.status = tr("Connecting…", "连接中…")
        context.coordinator.prepare(view)
        return view
    }
    func updateUIView(_ view: WKWebView, context: Context) { }
    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.setMicrophoneCaptureState(.none, completionHandler: nil)
        view.setAllMediaPlaybackSuspended(true, completionHandler: nil)
        view.stopLoading(); view.navigationDelegate = nil; view.uiDelegate = nil
        coordinator.cancelDownloads()
    }
    @MainActor final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate, WKDownloadDelegate {
        let origin: ServerOrigin
        let state: MonitorState
        let tr: (String, String) -> String
        private var downloads: [ObjectIdentifier: (WKDownload, URL?)] = [:]
        init(origin: ServerOrigin, state: MonitorState, tr: @escaping (String, String) -> String) { self.origin = origin; self.state = state; self.tr = tr }
        func prepare(_ web: WKWebView) {
            // The gateway is the sole HTTP resource origin. This also blocks off-origin subresources.
            let host = origin.host.contains(":") ? "[\(origin.host)]" : origin.host
            let escaped = NSRegularExpression.escapedPattern(for: "\(origin.scheme)://\(host)")
            let port = (origin.scheme == "https" && origin.port == 443) || (origin.scheme == "http" && origin.port == 80) ? "(:\(origin.port))?" : ":\(origin.port)"
            let rules: [[String: Any]] = [
                ["trigger": ["url-filter": "^https?://"], "action": ["type": "block"]],
                ["trigger": ["url-filter": "^wss?://"], "action": ["type": "block"]],
                ["trigger": ["url-filter": "^\(escaped)\(port)/"], "action": ["type": "ignore-previous-rules"]]
            ]
            guard let data = try? JSONSerialization.data(withJSONObject: rules), let json = String(data: data, encoding: .utf8) else { return }
            WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "vision-active-origin", encodedContentRuleList: json) { [weak self, weak web] list, error in
                guard let self, let web, self.state.web === web else { return }
                guard let list else { self.state.status = self.tr("Could not initialize the connection policy", "无法初始化连接策略"); return }
                web.configuration.userContentController.add(list); web.load(URLRequest(url: self.origin.url))
            }
        }
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = action.request.url else { decisionHandler(.cancel); return }
            guard origin.matches(url) else {
                if action.navigationType == .linkActivated && ["https", "http"].contains(url.scheme?.lowercased() ?? "") { state.externalURL = url }
                decisionHandler(.cancel); return
            }
            decisionHandler(action.shouldPerformDownload ? .download : .allow)
        }
        func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
            guard let url = response.response.url, origin.matches(url) else { decisionHandler(.cancel); return }
            decisionHandler(response.canShowMIMEType ? .allow : .download)
        }
        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { state.status = origin.origin + (origin.scheme == "http" ? tr(" · HTTP · microphone unavailable", " · HTTP · 麦克风不可用") : "") }
        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { state.status = tr("Connection failed. Check the network and trusted server certificate, then reload.", "连接失败，请检查网络与服务器可信证书后重新加载。") }
        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { state.status = tr("Could not load this page. Reload to retry.", "页面加载失败，请重新加载。") }
        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { state.status = tr("The web process stopped. Reload to reconnect.", "网页进程已停止，请重新加载以连接。") }
        func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge, completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            // The operating system performs certificate trust evaluation; no accept-all exception.
            completionHandler(.performDefaultHandling, nil)
        }
        func webView(_ webView: WKWebView, requestMediaCapturePermissionFor securityOrigin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
            let allowed = state.active && UIApplication.shared.applicationState == .active && type == .microphone && frame.isMainFrame && origin.scheme == "https" && origin.matches(scheme: securityOrigin.protocol, host: securityOrigin.host, port: securityOrigin.port)
            decisionHandler(allowed ? .prompt : .deny)
        }
        private func presenter(_ web: WKWebView) -> UIViewController? {
            var controller = web.window?.rootViewController
            while let presented = controller?.presentedViewController { controller = presented }
            return controller
        }
        func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
            guard state.active, let presenter = presenter(webView) else { completionHandler(); return }
            let alert = UIAlertController(title: origin.host, message: String(message.prefix(2048)), preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: tr("OK", "好"), style: .default) { _ in completionHandler() }); presenter.present(alert, animated: true)
        }
        func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
            guard state.active, let presenter = presenter(webView) else { completionHandler(false); return }
            let alert = UIAlertController(title: origin.host, message: String(message.prefix(2048)), preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: tr("Cancel", "取消"), style: .cancel) { _ in completionHandler(false) })
            alert.addAction(UIAlertAction(title: tr("Continue", "继续"), style: .default) { _ in completionHandler(true) }); presenter.present(alert, animated: true)
        }
        func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) { download.delegate = self }
        func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) { download.delegate = self }
        func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
            guard downloads.isEmpty, state.active, let url = response.url, origin.matches(url), response.mimeType == "video/mp4" else { completionHandler(nil); return }
            let destination = FileManager.default.temporaryDirectory.appendingPathComponent("ex-vision-\(UUID().uuidString).mp4")
            downloads[ObjectIdentifier(download)] = (download, destination); state.status = tr("Downloading export…", "正在下载导出…")
            completionHandler(destination)
        }
        func download(_ download: WKDownload, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, decisionHandler: @escaping (WKDownload.RedirectPolicy) -> Void) {
            decisionHandler(request.url.map(origin.matches) == true ? .allow : .cancel)
        }
        func downloadDidFinish(_ download: WKDownload) {
            if let item = downloads.removeValue(forKey: ObjectIdentifier(download)), let url = item.1 { state.sharedFile = SharedFile(url: url); state.status = tr("Export ready to save or share", "导出已就绪，可保存或分享") }
        }
        func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
            if let item = downloads.removeValue(forKey: ObjectIdentifier(download)), let url = item.1 { try? FileManager.default.removeItem(at: url) }
            state.status = tr("Export download failed", "导出下载失败")
        }
        func cancelDownloads() {
            let active = Array(downloads.values); downloads.removeAll()
            for item in active { item.0.cancel { _ in }; if let url = item.1 { try? FileManager.default.removeItem(at: url) } }
        }
    }
}
