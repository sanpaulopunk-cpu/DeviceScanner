import SwiftUI
import UIKit
import WebKit
import AVFoundation

@main
struct DeviceScannerApp: App {
    var body: some Scene {
        WindowGroup {
            DeviceWorkspace().ignoresSafeArea(.container)
        }
    }
}

struct DeviceWorkspace: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> WorkspaceController {
        WorkspaceController()
    }
    func updateUIViewController(_ uiViewController: WorkspaceController, context: Context) {}
    static func dismantleUIViewController(_ controller: WorkspaceController, coordinator: ()) {
        controller.detachBridge()
    }
}

final class WorkspaceController: UIViewController, WKScriptMessageHandlerWithReply, WKNavigationDelegate {
    private var web: WKWebView!
    private let page = Bundle.main.url(forResource: "DeviceScanner", withExtension: "html")!
    private var storage: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("workspace-v1.json")
    }
    private var panelSession: URLSession?
    private var panelSocket: URLSessionWebSocketTask?
    private var panelID = ""
    private var panelUnlocked = false
    private var panelClosing = false
    private var wasIdleDisabled = false
    private let printerBLE = PrinterBluetooth()
    private var lookupTask: URLSessionDataTask?

    override func viewDidLoad() {
        super.viewDidLoad()
        NotificationCenter.default.addObserver(self, selector: #selector(stopPanelInBackground),
             name: UIApplication.didEnterBackgroundNotification, object: nil)
        printerBLE.event = { [weak self] value in
            self?.run("bleEvent(payload);", ["payload":value])
        }
        let config = WKWebViewConfiguration()
        config.dataDetectorTypes = []
        config.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "device")
        web = WKWebView(frame: view.bounds, configuration: config)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.navigationDelegate = self
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.keyboardDismissMode = .interactive
        web.scrollView.bounces = false
        view.addSubview(web)
        web.loadFileURL(page, allowingReadAccessTo: page)
    }

    func detachBridge() {
        lookupTask?.cancel()
        closePanel()
        printerBLE.stop()
        web?.configuration.userContentController.removeScriptMessageHandler(forName: "device", contentWorld: .page)
    }

    #if DEBUG && targetEnvironment(simulator)
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        checkPreview(webView)
    }
    #endif

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        closePanel()
        printerBLE.stop()
        webView.reload()
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let url = navigationAction.request.url
        decisionHandler(url?.isFileURL == true && url?.standardizedFileURL == page.standardizedFileURL ? .allow : .cancel)
    }

    func userContentController(_ userContentController: WKUserContentController,
                               didReceive message: WKScriptMessage,
                               replyHandler: @escaping (Any?, String?) -> Void) {
        guard message.frameInfo.isMainFrame, message.webView === web,
              let payload = message.body as? [String: String], let op = payload["op"] else {
            replyHandler(nil, "Запрос отклонён")
            return
        }
        var destination = storage
        if let profile = payload["profile"] {
            guard profile.count == 32, profile.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
            else { replyHandler(nil, "Неверный профиль"); return }
            destination = storage.deletingLastPathComponent().appendingPathComponent("user-" + profile + ".json")
        }
        do {
            switch op {
            case "usoOpen":
                guard let id = payload["id"], (1...30).contains(id.count), panelSocket == nil else {
                    replyHandler(nil, "Сеанс уже открыт")
                    return
                }
                openPanel(id)
            case "usoSend":
                guard let data = payload["data"], payload["id"] == panelID,
                      let task = panelSocket, validPanelCommand(data) else {
                    replyHandler(nil, "Команда или сеанс не подтверждены")
                    return
                }
                task.send(.string(data)) { error in
                    DispatchQueue.main.async {
                        replyHandler(error == nil ? true : nil, error == nil ? nil : "Нет связи с прибором")
                    }
                }
                return
            case "usoClose":
                if payload["id"] == panelID { closePanel() }
            case "pnr":
                serverRequest(payload, completion: replyHandler)
                return
            case "load":
                if FileManager.default.fileExists(atPath: destination.path) {
                    let json = try String(contentsOf: destination, encoding: .utf8)
                    replyHandler(json, nil)
                } else {
                    replyHandler("", nil)
                }
                return
            case "save":
                guard let json = payload["value"], json.utf8.count <= 16_000_000 else {
                    replyHandler(nil, "Слишком большой файл проекта")
                    return
                }
                try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
                try Data(json.utf8).write(to: destination, options: [.atomic, .completeFileProtection])
            case "share":
                guard let filename = payload["filename"], !filename.contains("/"),
                      !filename.contains("\\"), ["json","xlsx","zip"].contains((filename as NSString).pathExtension),
                      let raw = payload["data"], raw.count <= 32_000_000, let bytes = Data(base64Encoded: raw)
                else { replyHandler(nil, "Проверьте имя и размер файла"); return }
                try share(bytes, filename: filename)
            case "scan":
                askForCamera()
            case "hex":
                guard let sn = payload["sn"], sn.count == 16, sn.utf8.allSatisfy({ (48...57).contains($0) })
                else { replyHandler(nil, "Проверьте серийный номер"); return }
                fetchHex(sn, completion: replyHandler)
                return
            case "bleStart":
                printerBLE.search()
            case "bleStop":
                printerBLE.stop()
            case "bleConnect":
                printerBLE.connect(payload["id"] ?? "")
            case "bleWrite":
                guard let value = payload["data"], let bytes = Data(base64Encoded: value) else {
                    replyHandler(nil, "Неверные данные печати.")
                    return
                }
                printerBLE.write(bytes, completion: replyHandler)
                return
            case "print":
                guard let raw = payload["png"], raw.count < 3_000_000,
                      let data = Data(base64Encoded: raw), let label = UIImage(data: data),
                      let bitmap = label.cgImage, bitmap.width <= 1200, bitmap.height <= 1200
                else { replyHandler(nil, "Не удалось подготовить этикетку"); return }
                printLabel(label)
            default:
                replyHandler(nil, "Неизвестное действие")
                return
            }
            replyHandler(true, nil)
        } catch {
            replyHandler(nil, "Не удалось прочитать или сохранить файл. Проверьте доступное место.")
        }
    }

    private func run(_ javascript: String, _ arguments: [String: Any] = [:]) {
        web.callAsyncJavaScript(javascript, arguments: arguments, in: nil, in: .page, completionHandler: nil)
    }

    private func share(_ data: Data, filename: String) throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(filename)
        try data.write(to: url, options: [.atomic, .completeFileProtection])
        let activity = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        activity.popoverPresentationController?.sourceView = view
        activity.popoverPresentationController?.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
        activity.completionWithItemsHandler = { _,_,_,_ in try? FileManager.default.removeItem(at: dir) }
        present(activity, animated: true)
    }

    private func askForCamera() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: openScanner()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] ok in
                DispatchQueue.main.async {
                    if ok { self?.openScanner() } else { self?.cameraUnavailable() }
                }
            }
        default: cameraUnavailable()
        }
    }

    private func cameraUnavailable() {
        run("editor(); notify('Камера недоступна. Разрешите доступ в Настройках или введите номер.');")
    }

    private func openScanner() {
        let controller = ScanController()
        controller.modalPresentationStyle = .fullScreen
        controller.onResult = { [weak self] result in
            switch result {
            case .code(let code): self?.run("scanned(code);", ["code":code])
            case .manual: self?.run("editor();")
            case .unavailable: self?.cameraUnavailable()
            case .cancel: break
            }
        }
        present(controller, animated: true)
    }

    private func fetchHex(_ sn: String, completion: @escaping (Any?, String?) -> Void) {
        lookupTask?.cancel()
        guard let url = URL(string: "https://devices.rubetek.com/sn/" + sn) else { completion(nil,"Неверная ссылка."); return }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
        request.httpShouldHandleCookies = false
        let session = URLSession(configuration: .ephemeral)
        lookupTask = session.dataTask(with: request) { data, response, error in
            guard error == nil else {
                DispatchQueue.main.async { completion(nil, "Не удалось связаться с Rubetek. Проверьте сеть.") }
                return
            }
            if let http = response as? HTTPURLResponse, http.statusCode != 200 {
                let reason = http.statusCode == 404 ? "Карточка не найдена. Проверьте номер." : "Запрос Rubetek вернул HTTP \(http.statusCode)."
                DispatchQueue.main.async { completion(nil, reason) }
                return
            }
            var result = ""
            if let http = response as? HTTPURLResponse, http.statusCode == 200,
               http.url?.host == "devices.rubetek.com", http.url?.scheme == "https",
               let data = data, data.count < 2_000_000, let html = String(data: data, encoding: .utf8) {
                result = html
            }
            let pageText = result
            DispatchQueue.main.async { completion(pageText, nil) }
        }
        lookupTask?.resume()
        session.finishTasksAndInvalidate()
    }

    private func printLabel(_ label: UIImage) {
        guard UIPrintInteractionController.isPrintingAvailable else {
            run("notify('Системная печать недоступна.');")
            return
        }
        let printer = UIPrintInteractionController.shared
        printer.printingItem = label
        if traitCollection.userInterfaceIdiom == .pad {
            printer.present(from: CGRect(x: view.bounds.midX,y: view.bounds.midY,width: 1,height: 1),
                            in: view, animated: true, completionHandler: nil)
        } else {
            printer.present(animated: true, completionHandler: nil)
        }
    }
}

// Keep credentials on the explicitly selected HTTPS server.
private final class PNRRedirectPolicy: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

extension WorkspaceController {
    fileprivate func serverRequest(_ payload: [String:String], completion: @escaping (Any?,String?) -> Void) {
        guard let root = payload["root"], let method = payload["method"],
              ["login","logout","users","create","access","backup","read","list"].contains(method),
              let base = URLComponents(string: root), base.scheme == "https", base.host != nil,
              base.user == nil, base.password == nil, base.query == nil, base.fragment == nil,
              base.path.isEmpty, let url = URL(string: root + "/api/" + method),
              let data = payload["data"], data.utf8.count <= 600000 else {
            completion(nil,"Проверьте адрес сервера и размер таблицы.")
            return
        }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 18)
        request.httpMethod = "POST"
        request.httpBody = Data(data.utf8)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("1", forHTTPHeaderField: "X-DeviceScanner")
        if let token = payload["token"], !token.isEmpty {
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        }
        let session = URLSession(configuration: .ephemeral, delegate: PNRRedirectPolicy(), delegateQueue: .main)
        session.dataTask(with: request) { body, response, error in
            guard error == nil, let http = response as? HTTPURLResponse, http.url == url,
                  http.mimeType == "application/json", let body = body, body.count < 5000000,
                  let json = String(data: body, encoding: .utf8) else {
                completion(nil, "Сервер ПНР недоступен. Проверьте адрес и сертификат.")
                return
            }
            completion(json,nil)
        }.resume()
        session.finishTasksAndInvalidate()
    }
}

// The phone must already be on the selected panel's Wi-Fi. No remote endpoint or redirect.
extension WorkspaceController {
    private func openPanel(_ id: String) {
        let config = URLSessionConfiguration.ephemeral
        config.allowsCellularAccess = false
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = 10
        let session = URLSession(configuration: config, delegate: PNRRedirectPolicy(), delegateQueue: .main)
        let task = session.webSocketTask(with: URL(string: "ws://192.168.4.1:80/v2")!)
        task.maximumMessageSize = 4096
        panelSession = session
        panelSocket = task
        panelID = id
        wasIdleDisabled = UIApplication.shared.isIdleTimerDisabled
        UIApplication.shared.isIdleTimerDisabled = true
        task.resume()
        listenPanel(task)
    }

    private func validPanelCommand(_ text: String) -> Bool {
        if text == #"{"ping":0}"# { return true }
        guard text.utf8.count <= 256,
              let json = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String:Any],
              json["addr"] as? Int == 222 else { return false }
        let slots = 33447..<(33447 + 12 * 250)
        if let reg = json["read"] as? Int { return json.count == 2 && slots.contains(reg) }
        guard let reg = json["write"] as? Int, json.count == 3 else { return false }
        if reg == 0 {
            if json["value"] as? Int == 286331153 { panelUnlocked = true; panelClosing = false; return true }
            panelClosing = json["value"] as? Int == 0
            return panelClosing
        }
        guard panelUnlocked, slots.contains(reg) else { return false }
        let offset = (reg - 33447) % 12
        if offset >= 10 {
            guard let name = json["value"] as? String else { return false }
            return name.utf16.count <= (offset == 10 ? 8 : 7)
        }
        guard let value = json["value"] as? Int, value >= 0 else { return false }
        switch offset {
        case 0: return value <= 0xffffffff
        case 1: return value <= 255
        case 3: return value <= 250
        case 4: return value <= 65535
        default: return value == 0
        }
    }

    private func listenPanel(_ task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self, task === self.panelSocket else { return }
                if case .success(.string(let text)) = result {
                    if let obj = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String:Any],
                       obj["write"] as? Int == 0, obj["result"] as? Bool == true,
                       self.panelClosing {
                        self.panelUnlocked = false
                    }
                    self.run("panelEvent(id, data, '');", ["id":self.panelID,"data":text])
                    self.listenPanel(task)
                } else {
                    self.run("panelEvent(id, '', 'Соединение с ППК/КС прервано. Проверьте Wi-Fi.');", ["id":self.panelID])
                    self.closePanel()
                }
            }
        }
    }

    @objc private func stopPanelInBackground() {
        guard panelSocket != nil else { return }
        run("panelEvent(id, '', 'Приложение было свёрнуто. Сверьте прибор заново.');", ["id":panelID])
        closePanel()
    }

    private func closePanel() {
        guard let task = panelSocket else { return }
        let session = panelSession
        panelSocket = nil
        panelSession = nil
        panelID = ""
        UIApplication.shared.isIdleTimerDisabled = wasIdleDisabled
        let end: () -> Void = {
            task.cancel(with: .normalClosure, reason: nil)
            session?.invalidateAndCancel()
        }
        if panelUnlocked {
            // Best effort if the UI has been suspended before the final acknowledgement.
            task.send(.string(#"{"addr":222,"write":0,"value":0}"#)) { _ in end() }
        } else {
            end()
        }
        panelUnlocked = false
    }
}
