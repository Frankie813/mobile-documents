import Foundation
import UIKit
import QuickLook
import UniformTypeIdentifiers

// MARK: - Documents Function Namespace

/// Functions for opening and picking documents on device.
/// Namespace: "Documents.*"
enum DocumentsFunctions {

    // MARK: - Documents.Open

    /// Preview a local file with QuickLook.
    /// Parameters:
    ///   - path: string - Absolute path to the file to preview (required)
    ///   - mime: (optional) string - Unused on iOS; QLPreviewController sniffs the type itself
    class Open: BridgeFunction {
        func execute(parameters: [String: Any]) throws -> [String: Any] {
            guard let path = parameters["path"] as? String, !path.isEmpty else {
                return BridgeResponse.error(code: "INVALID_PARAMETERS", message: "path is required")
            }

            let url = URL(fileURLWithPath: path)

            guard FileManager.default.fileExists(atPath: url.path) else {
                return BridgeResponse.error(code: "FILE_NOT_FOUND", message: "The specified file does not exist")
            }

            guard QLPreviewController.canPreview(url as NSURL) else {
                return BridgeResponse.error(code: "CANNOT_PREVIEW", message: "Cannot preview this file type")
            }

            DispatchQueue.main.async {
                guard let windowScene = UIApplication.shared.connectedScenes
                    .compactMap({ $0 as? UIWindowScene })
                    .first(where: { $0.activationState == .foregroundActive }),
                      let rootVC = windowScene.windows
                    .first(where: { $0.isKeyWindow })?
                    .rootViewController else {
                    print("Could not find root view controller")
                    return
                }

                var topVC = rootVC
                while let presented = topVC.presentedViewController {
                    topVC = presented
                }

                // QLPreviewController does NOT retain its data source or delegate.
                // Keep the host alive via a static reference until dismissal.
                let host = DocumentPreviewHost(url: url)
                DocumentPreviewHost.active = host

                let previewController = QLPreviewController()
                previewController.dataSource = host
                previewController.delegate = host
                previewController.modalPresentationStyle = .fullScreen

                topVC.present(previewController, animated: true)
            }

            return ["success": true]
        }
    }

    // MARK: - Documents.Pick

    /// Present the system document picker and copy the chosen file into a destination directory.
    /// Parameters:
    ///   - types: (optional) array of extension strings - defaults to ["pdf"]
    ///   - directory: string - Absolute path to the destination directory (required)
    class Pick: BridgeFunction {
        func execute(parameters: [String: Any]) throws -> [String: Any] {
            let extensions = parameters["types"] as? [String] ?? ["pdf"]

            guard let directory = parameters["directory"] as? String, !directory.isEmpty else {
                return BridgeResponse.error(code: "INVALID_PARAMETERS", message: "directory is required")
            }

            let utTypes: [UTType] = extensions.map { ext in
                switch ext.lowercased() {
                case "pdf":
                    return .pdf
                case "jpg", "jpeg":
                    return .jpeg
                case "png":
                    return .png
                default:
                    return UTType(filenameExtension: ext.lowercased()) ?? .item
                }
            }

            let destDir = URL(fileURLWithPath: directory, isDirectory: true)

            DispatchQueue.main.async {
                guard let windowScene = UIApplication.shared.connectedScenes
                    .compactMap({ $0 as? UIWindowScene })
                    .first(where: { $0.activationState == .foregroundActive }),
                      let rootVC = windowScene.windows
                    .first(where: { $0.isKeyWindow })?
                    .rootViewController else {
                    print("Could not find root view controller")
                    return
                }

                var topVC = rootVC
                while let presented = topVC.presentedViewController {
                    topVC = presented
                }

                // asCopy: true — iOS hands us a temporary copy, so no security-scoped
                // resource handling is needed. The delegate is not retained by the
                // picker, so keep the host alive via a static reference.
                let host = DocumentPickHost(destDir: destDir)
                DocumentPickHost.active = host

                let picker = UIDocumentPickerViewController(forOpeningContentTypes: utTypes, asCopy: true)
                picker.delegate = host
                picker.allowsMultipleSelection = false

                topVC.present(picker, animated: true)
            }

            return ["success": true]
        }
    }
}

// MARK: - QuickLook Preview Host

/// Holds the previewed URL and keeps itself alive while QuickLook is presented.
/// QLPreviewController does not retain its data source, so we retain the host here.
final class DocumentPreviewHost: NSObject, QLPreviewControllerDataSource, QLPreviewControllerDelegate {
    static var active: DocumentPreviewHost?

    private let url: URL

    init(url: URL) {
        self.url = url
        super.init()
    }

    func numberOfPreviewItems(in controller: QLPreviewController) -> Int {
        return 1
    }

    func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem {
        return url as NSURL
    }

    func previewControllerDidDismiss(_ controller: QLPreviewController) {
        DocumentPreviewHost.active = nil
    }
}

// MARK: - Document Picker Host

/// Holds the destination directory and keeps itself alive while the picker is presented.
/// UIDocumentPickerViewController does not retain its delegate, so we retain the host here.
final class DocumentPickHost: NSObject, UIDocumentPickerDelegate {
    static var active: DocumentPickHost?

    private static let eventClass = "StudyLink\\Documents\\Events\\DocumentPicked"

    private let destDir: URL

    init(destDir: URL) {
        self.destDir = destDir
        super.init()
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        defer { DocumentPickHost.active = nil }

        guard let source = urls.first else {
            dispatch(["success": false, "cancelled": true])
            return
        }

        let originalName = source.lastPathComponent

        do {
            try FileManager.default.createDirectory(at: destDir, withIntermediateDirectories: true)

            let dest = uniqueDestination(for: originalName)
            try FileManager.default.moveItem(at: source, to: dest)

            let mime = Self.mimeType(forExtension: dest.pathExtension)

            dispatch([
                "success": true,
                "count": 1,
                "cancelled": false,
                "files": [
                    [
                        "path": dest.path,
                        "name": originalName,
                        "mime": mime,
                    ],
                ],
            ])
        } catch {
            dispatch(["success": false, "error": error.localizedDescription])
        }
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        defer { DocumentPickHost.active = nil }
        dispatch(["success": false, "cancelled": true])
    }

    // MARK: - Helpers

    /// Build a destination URL that does not collide with an existing file,
    /// appending -1, -2, … to the base name until a free path is found.
    private func uniqueDestination(for filename: String) -> URL {
        let candidate = destDir.appendingPathComponent(filename)
        if !FileManager.default.fileExists(atPath: candidate.path) {
            return candidate
        }

        let base = (filename as NSString).deletingPathExtension
        let ext = (filename as NSString).pathExtension

        var suffix = 1
        while true {
            let name = ext.isEmpty ? "\(base)-\(suffix)" : "\(base)-\(suffix).\(ext)"
            let url = destDir.appendingPathComponent(name)
            if !FileManager.default.fileExists(atPath: url.path) {
                return url
            }
            suffix += 1
        }
    }

    private func dispatch(_ payload: [String: Any]) {
        DispatchQueue.main.async {
            LaravelBridge.shared.send?(
                DocumentPickHost.eventClass,
                payload
            )
        }
    }

    private static func mimeType(forExtension ext: String) -> String {
        if let type = UTType(filenameExtension: ext.lowercased()),
           let mime = type.preferredMIMEType {
            return mime
        }
        return "application/octet-stream"
    }
}
