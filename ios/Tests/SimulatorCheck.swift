#if DEBUG && targetEnvironment(simulator)
import WebKit

// GitHub uses a clean simulator. No test hooks are compiled for a physical device.
@MainActor
func checkPreview(_ web: WKWebView) {
    guard ProcessInfo.processInfo.environment["PRIME_PREVIEW"] == "suite" else { return }
    let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    runScreen(web, folder, ["home", "table", "wizard", "slots", "print", "dark"])
}

// Acknowledge one screen at a time. The runner captures it, then removes the marker.
@MainActor
private func runScreen(_ web: WKWebView, _ folder: URL, _ screens: [String]) {
    guard let screen = screens.first else { return }
    let marker = folder.appendingPathComponent("prime-" + screen + ".txt")
    web.callAsyncJavaScript("""
        const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
        const get = selector => document.querySelector(selector);
        const assertUI = (ok, message) => { if (!ok) throw Error(message); };
        const clickText = (selector, title) => {
            const button = Array.from(document.querySelectorAll(selector)).find(b => b.textContent.trim() === title);
            assertUI(button, title);
            button.click();
        };
        try {
            if (screenName !== 'home') go('home');
            // The native load reply mounts the header after didFinish. WebKit decodes
            // the inline WebP independently, sometimes several frames later.
            for (let i = 0; i < 300; i++) {
                const logo = get('#main .brand img');
                const themeReady = screenName !== 'dark' || document.documentElement.dataset.theme === 'dark';
                if (logo?.complete && logo.naturalWidth > 0 && themeReady) break;
                await delay(100);
            }
            assertUI(get('#main .brand')?.textContent.includes('PRIME ПНР'), 'home');
            assertUI(get('#main .pill')?.textContent === 'Демо' && window.webkit.messageHandlers.device, 'demo');
            assertUI(get('#main .brand img')?.naturalWidth > 0, 'logo');
            if (screenName === 'dark') assertUI(document.documentElement.dataset.theme === 'dark', 'theme');
            if (screenName === 'table') {
                clickText('#nav button', 'Таблица');
                assertUI(document.querySelectorAll('#list .slot').length === 12, 'table rows');
            }
            if (screenName === 'wizard' || screenName === 'slots') {
                clickText('#main button', 'Мастер этажей');
                assertUI(get('#sheet[open] #first')?.value === '1', 'first apartment');
                if (screenName === 'slots') {
                    clickText('#sheet button', 'Настроить группы и слоты');
                    clickText('#sheet button', 'Сетка');
                    assertUI(document.querySelectorAll('#wfGrid button').length === 250, 'grid');
                    assertUI(get('[data-slot="2"]').disabled, 'reserved slot');
                    get('[data-slot="11"]').click();
                    assertUI(get('[data-slot="11"]').getAttribute('aria-pressed') === 'true', 'selection');
                }
            }
            if (screenName === 'print') {
                get('[aria-label="Настройки печати"]').click();
                for (const [id, value] of [['#lpSize', '70×40'], ['#lpQR', 'pair']]) {
                    get(id).value = value;
                    get(id).dispatchEvent(new Event('change'));
                    assertUI(get(id).value === value, id);
                }
                clickText('#sheet button', 'Только с HEX');
                const canvas = get('#labelCanvas');
                assertUI(canvas.width === 560 && canvas.height === 320, 'sheet size');
                assertUI(get('#lpSend').disabled === false && !get('#err').textContent, 'sheet preview');
                assertUI(document.querySelectorAll('#qrDetail code').length === 8, 'QR labels');
                const codes = Array.from(document.querySelectorAll('#qrDetail code'), c => JSON.parse(c.textContent));
                assertUI(codes.every(code => code.HEX && Number.isInteger(code.dev_type) && code.dev_type > 0), 'model code');
            }
            document.activeElement?.blur();
            await delay(350);
            return 'OK';
        } catch (error) {
            return 'FAIL ' + error.message;
        }
        """, arguments: ["screenName": screen], in: nil, in: .page) { result in
            let status: String
            switch result {
            case .success(let value): status = value as? String ?? "Missing result"
            case .failure(let error): status = error.localizedDescription
            }
            try? status.write(to: marker, atomically: true, encoding: .utf8)
            guard status == "OK", screens.count > 1 else { return }
            Task { @MainActor in
                for _ in 0..<1200 {
                    if !FileManager.default.fileExists(atPath: marker.path) {
                        runScreen(web, folder, Array(screens.dropFirst()))
                        return
                    }
                    try? await Task.sleep(nanoseconds: 250_000_000)
                }
            }
        }
}
#endif
