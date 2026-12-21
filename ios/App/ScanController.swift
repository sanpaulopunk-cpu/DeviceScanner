import UIKit
import AVFoundation

final class ScanController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    enum Result { case code(String), manual, unavailable, cancel }
    var onResult: ((Result) -> Void)?
    private let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "DeviceScanner.camera")
    private let output = AVCaptureMetadataOutput()
    private var camera: AVCaptureDevice?
    private var finished = false
    private lazy var preview = AVCaptureVideoPreviewLayer(session: session)
    private let frame = UIView()
    private let instructions = UILabel()
    private let torch = UIButton(type: .system)

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        preview.videoGravity = .resizeAspectFill
        view.layer.addSublayer(preview)
        frame.layer.borderWidth = 3
        frame.layer.borderColor = UIColor.systemMint.cgColor
        frame.layer.cornerRadius = 24
        instructions.text = "Наведите камеру на код УСО"
        instructions.textColor = .white
        instructions.numberOfLines = 0
        instructions.textAlignment = .center
        instructions.font = .preferredFont(forTextStyle: .headline)
        instructions.adjustsFontForContentSizeCategory = true
        instructions.layer.shadowColor = UIColor.black.cgColor
        instructions.layer.shadowOpacity = 1
        instructions.layer.shadowRadius = 3
        instructions.layer.shadowOffset = .zero
        let exit = UIButton(type: .system)
        let manual = UIButton(type: .system)
        for (button, label, action) in [(exit, "Закрыть", #selector(cancelScan)),
                                        (manual, "Ввести вручную", #selector(manualEntry)),
                                        (torch, "Фонарь", #selector(toggleTorch))] {
            var c = UIButton.Configuration.filled()
            c.title = label
            c.cornerStyle = .capsule
            c.baseBackgroundColor = button === manual ? .systemBlue : UIColor(white: 0.08, alpha: 0.8)
            c.baseForegroundColor = .white
            button.configuration = c
            button.addTarget(self, action: action, for: .touchUpInside)
            button.heightAnchor.constraint(greaterThanOrEqualToConstant: 48).isActive = true
        }
        for v in [frame,instructions,exit,manual,torch] as [UIView] {
            view.addSubview(v)
            v.translatesAutoresizingMaskIntoConstraints = false
        }
        let guide = view.safeAreaLayoutGuide
        let size = frame.widthAnchor.constraint(equalTo: guide.widthAnchor, multiplier: 0.78)
        size.priority = .defaultHigh
        NSLayoutConstraint.activate([
            exit.topAnchor.constraint(equalTo: guide.topAnchor, constant: 12),
            exit.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 18),
            torch.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -18),
            torch.topAnchor.constraint(equalTo: exit.topAnchor),
            frame.centerXAnchor.constraint(equalTo: guide.centerXAnchor),
            frame.centerYAnchor.constraint(equalTo: guide.centerYAnchor,constant: -12),
            size, frame.widthAnchor.constraint(lessThanOrEqualToConstant: 410),
            frame.heightAnchor.constraint(equalTo: frame.widthAnchor),
            frame.heightAnchor.constraint(lessThanOrEqualTo: guide.heightAnchor,multiplier: 0.50),
            instructions.topAnchor.constraint(equalTo: frame.bottomAnchor,constant: 18),
            instructions.leadingAnchor.constraint(equalTo: guide.leadingAnchor,constant: 12),
            instructions.trailingAnchor.constraint(equalTo: guide.trailingAnchor,constant: -12),
            manual.bottomAnchor.constraint(equalTo: guide.bottomAnchor, constant: -22),
            manual.centerXAnchor.constraint(equalTo: guide.centerXAnchor),
            manual.widthAnchor.constraint(equalTo: guide.widthAnchor,multiplier: 0.80)
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !finished else { return }
        if camera == nil {
            guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                  let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) else {
                finish(.unavailable); return
            }
            session.addInput(input)
            guard session.canAddOutput(output) else { finish(.unavailable); return }
            session.addOutput(output)
            let requested: [AVMetadataObject.ObjectType] = [.qr, .dataMatrix, .code128, .code39, .pdf417, .aztec, .interleaved2of5]
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = requested.filter { output.availableMetadataObjectTypes.contains($0) }
            guard !output.metadataObjectTypes.isEmpty else { finish(.unavailable); return }
            camera = device
            torch.isHidden = !device.hasTorch
        }
        view.setNeedsLayout()
        let capture = session
        queue.async { if !capture.isRunning { capture.startRunning() } }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        preview.frame = view.bounds
        if camera != nil {
            output.rectOfInterest = preview.metadataOutputRectConverted(fromLayerRect: frame.frame)
        }
    }
    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        let capture = session
        queue.async { if capture.isRunning { capture.stopRunning() } }
    }
    @objc private func manualEntry() { finish(.manual) }
    @objc private func cancelScan() { finish(.cancel) }
    @objc private func toggleTorch() {
        guard let camera = camera, camera.isTorchAvailable else { return }
        do {
            try camera.lockForConfiguration()
            defer { camera.unlockForConfiguration() }
            camera.torchMode = camera.torchMode == .on ? .off : .on
            torch.configuration?.title = camera.torchMode == .on ? "Выключить" : "Фонарь"
        } catch { instructions.text = "Фонарь недоступен" }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject],
                        from connection: AVCaptureConnection) {
        guard !finished else { return }
        for case let machine as AVMetadataMachineReadableCodeObject in metadataObjects {
            guard let code = machine.stringValue, code.count <= 512 else { continue }
            let value = code.trimmingCharacters(in: .whitespacesAndNewlines)
            let pattern = #"^(?:https?://devices\.rubetek\.com/sn/)?[0-9]{16}/?(?:\?.*)?$"#
            guard value.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil else {
                instructions.text = "Нужен код Rubetek или 16 цифр"
                continue
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            finish(.code(value)); return
        }
    }

    private func finish(_ result: Result) {
        guard !finished else { return }
        finished = true
        let send = onResult
        dismiss(animated: true) { send?(result) }
    }
}
