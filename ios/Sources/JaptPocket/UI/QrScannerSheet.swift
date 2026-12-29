import SwiftUI
import AVFoundation
import PhotosUI
import CoreImage
import UIKit

/// 通用原生二维码扫描页（AVFoundation 实时取景 + 闪光灯 + 相册识图），复用于胖乖生活、趣智热水等设备扫码绑定。
struct QrScannerSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    let hint: String
    let onDetected: (String) -> Void

    @State private var authStatus: AVAuthorizationStatus = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var torchOn = false
    @State private var photoItem: PhotosPickerItem?
    @State private var photoError: String?
    @State private var didEmit = false

    init(title: String = "扫描二维码", hint: String = "将设备二维码放入取景框内自动识别", onDetected: @escaping (String) -> Void) {
        self.title = title
        self.hint = hint
        self.onDetected = onDetected
    }

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if authStatus == .authorized {
                    QrCameraPreviewView(torchOn: torchOn) { code in
                        emitOnce(code)
                    }
                    .ignoresSafeArea()
                    reticleOverlay
                } else {
                    permissionFallback
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarColorScheme(.dark, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("取消") { dismiss() }
                        .foregroundStyle(.white)
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    PhotosPicker(selection: $photoItem, matching: .images, photoLibrary: .shared()) {
                        Image(systemName: "photo.on.rectangle")
                            .foregroundStyle(.white)
                    }
                    .accessibilityLabel("从相册识别二维码")
                    if authStatus == .authorized {
                        Button {
                            torchOn.toggle()
                        } label: {
                            Image(systemName: torchOn ? "flashlight.on.fill" : "flashlight.off.fill")
                                .foregroundStyle(torchOn ? .yellow : .white)
                        }
                        .accessibilityLabel(torchOn ? "关闭手电筒" : "打开手电筒")
                    }
                }
            }
            .task {
                if authStatus == .notDetermined {
                    let granted = await AVCaptureDevice.requestAccess(for: .video)
                    authStatus = granted ? .authorized : .denied
                }
            }
            .onChange(of: photoItem) { _, item in
                guard let item else { return }
                photoItem = nil
                Task { await decodeFromPhoto(item) }
            }
        }
    }

    private var reticleOverlay: some View {
        VStack(spacing: 18) {
            Spacer()
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .strokeBorder(Color.white.opacity(0.92), lineWidth: 2.5)
                .frame(width: 248, height: 248)
                .shadow(color: .black.opacity(0.45), radius: 10)
            Text(hint)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.white)
                .padding(.horizontal, 14)
                .padding(.vertical, 7)
                .background(Capsule().fill(Color.black.opacity(0.55)))
            if let err = photoError {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(Color(hex: 0xFCA5A5))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(Capsule().fill(Color.black.opacity(0.70)))
            }
            Spacer()
        }
        .padding(.horizontal, 24)
        .allowsHitTesting(false)
    }

    private var permissionFallback: some View {
        VStack(spacing: 14) {
            Image(systemName: "camera.fill")
                .font(.system(size: 40))
                .foregroundStyle(.white.opacity(0.85))
            Text(authStatus == .denied || authStatus == .restricted ? "未获得相机权限" : "正在请求相机权限…")
                .font(.headline)
                .foregroundStyle(.white)
            Text("请到 系统设置 → 隐私与安全性 → 相机 中允许「吉通」访问相机，或点右上角从相册图片识别二维码。")
                .font(.caption)
                .foregroundStyle(.white.opacity(0.75))
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)
            if authStatus == .denied {
                Button("前往系统设置") {
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                }
                .font(.subheadline.weight(.bold))
                .foregroundStyle(.black)
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
                .background(Capsule().fill(.white))
                .buttonStyle(.plain)
            }
        }
    }

    private func emitOnce(_ raw: String) {
        let clean = raw.trimmed
        guard !didEmit, !clean.isEmpty else { return }
        didEmit = true
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        onDetected(clean)
        dismiss()
    }

    private func decodeFromPhoto(_ item: PhotosPickerItem) async {
        photoError = nil
        guard let data = try? await item.loadTransferable(type: Data.self),
              let ciImage = CIImage(data: data) else {
            photoError = "无法读取所选图片"
            return
        }
        let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
        let features = detector?.features(in: ciImage) ?? []
        for feature in features {
            if let qr = feature as? CIQRCodeFeature, let msg = qr.messageString?.trimmed, !msg.isEmpty {
                emitOnce(msg)
                return
            }
        }
        photoError = "图片中未识别到二维码"
    }
}

private struct QrCameraPreviewView: UIViewControllerRepresentable {
    let torchOn: Bool
    let onDetected: (String) -> Void

    func makeUIViewController(context: Context) -> QrCameraViewController {
        let vc = QrCameraViewController()
        vc.onDetected = onDetected
        return vc
    }

    func updateUIViewController(_ uiViewController: QrCameraViewController, context: Context) {
        uiViewController.setTorch(torchOn)
    }
}

private final class QrCameraViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onDetected: ((String) -> Void)?
    private let session = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "com.japt.pocket.qr.session")
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var configured = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        previewLayer = layer
        configureAndStart()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        sessionQueue.async { [weak self] in
            guard let self, self.configured, !self.session.isRunning else { return }
            self.session.startRunning()
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        setTorch(false)
        sessionQueue.async { [weak self] in
            guard let self, self.session.isRunning else { return }
            self.session.stopRunning()
        }
    }

    func setTorch(_ on: Bool) {
        sessionQueue.async {
            guard let dev = AVCaptureDevice.default(for: .video), dev.hasTorch else { return }
            do {
                try dev.lockForConfiguration()
                dev.torchMode = on ? .on : .off
                dev.unlockForConfiguration()
            } catch {}
        }
    }

    private func configureAndStart() {
        sessionQueue.async { [weak self] in
            guard let self else { return }
            guard let device = AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: device) else { return }
            self.session.beginConfiguration()
            if self.session.canSetSessionPreset(.high) { self.session.sessionPreset = .high }
            if self.session.canAddInput(input) { self.session.addInput(input) }
            let output = AVCaptureMetadataOutput()
            if self.session.canAddOutput(output) {
                self.session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: .main)
                let wanted: [AVMetadataObject.ObjectType] = [.qr, .code128, .ean13]
                output.metadataObjectTypes = wanted.filter { output.availableMetadataObjectTypes.contains($0) }
            }
            self.session.commitConfiguration()
            self.configured = true
            self.session.startRunning()
        }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
              let value = obj.stringValue, !value.trimmed.isEmpty else { return }
        sessionQueue.async { [weak self] in
            self?.session.stopRunning()
        }
        onDetected?(value)
    }
}
