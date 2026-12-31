import Foundation
import UIKit
import UniformTypeIdentifiers
import shared

/// Pure classification and staging helpers for iOS / iPadOS (and Designed for iPad on Apple Silicon
/// Mac) file drag-and-drop into the message composer (`#proj-mobile:#787`).
enum RaftIosComposerFileDropClassifier {
    enum ItemKind: Equatable, Sendable {
        case ignore
        case folder
        case file(loadTypeIdentifier: String)
    }

    private static let inlineTextOnlyTypes: [UTType] = [
        .plainText,
        .utf8PlainText,
        .utf16PlainText,
        .utf16ExternalPlainText,
        .rtf,
        .html,
        .url,
    ]

    /// Classifies one dragged `NSItemProvider` from its advertised UTIs.
    /// - Regular folders (`public.folder` without `com.apple.package`) return `.folder` so the
    ///   composer shows the standard skipped-folder notice.
    /// - Any item advertising `public.file-url` (including `.txt`, `.md`, `.html`, `.json` dragged
    ///   from Finder on Mac or Files on iPad) returns `.file`.
    /// - Media/document/binary items without `public.file-url` (e.g. Photos app drags) return `.file`.
    /// - Pure inline text or web-link drags return `.ignore` so UIKit lets the text field take them.
    static func classify(registeredTypeIdentifiers: [String], suggestedName: String? = nil) -> ItemKind {
        let identifiers = registeredTypeIdentifiers
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard !identifiers.isEmpty else { return .ignore }

        let types = identifiers.compactMap { UTType($0) }

        let hasPackage = types.contains { $0.conforms(to: .package) }
        let hasFolder = types.contains { $0.conforms(to: .folder) }
        if hasFolder && !hasPackage {
            return .folder
        }

        let hasFileURL = types.contains { $0.conforms(to: .fileURL) }
        if hasFileURL {
            if let preferred = firstPreferredFileRepresentationType(
                identifiers: identifiers,
                suggestedName: suggestedName
            ) {
                return .file(loadTypeIdentifier: preferred)
            }
            return .file(loadTypeIdentifier: UTType.item.identifier)
        }

        if let attachmentType = firstNonTextAttachmentType(identifiers: identifiers) {
            return .file(loadTypeIdentifier: attachmentType)
        }

        return .ignore
    }

    private static func firstPreferredFileRepresentationType(
        identifiers: [String],
        suggestedName: String?
    ) -> String? {
        // Only consider real file content UTIs (`public.data` / `public.package`), ignoring
        // non-content Finder/pasteboard metadata UTIs such as `com.apple.finder.node` or
        // `com.apple.pasteboard.promised-file-url`.
        var textFallback: String?
        for id in identifiers {
            guard let type = UTType(id) else { continue }
            if type == .fileURL || type == .url { continue }
            if type == .item || type == .content || type == .data { continue }
            guard type.conforms(to: .data) || type.conforms(to: .package) else { continue }
            if isInlineTextOnly(type) {
                if textFallback == nil {
                    textFallback = id
                }
                continue
            }
            return id
        }
        // Only accept a generic plain-text/markup representation when the filename extension
        // itself identifies a text document (e.g. `.txt`, `.md`, `.html`); otherwise fall back to
        // `public.item` / `public.file-url` so Finder's filename/path string never shadows binary
        // file contents.
        if let textFallback,
           let suggestedName,
           case let ext = (suggestedName as NSString).pathExtension,
           !ext.isEmpty,
           let extType = UTType(filenameExtension: ext),
           extType.conforms(to: .text) {
            return textFallback
        }
        return nil
    }

    private static func firstNonTextAttachmentType(identifiers: [String]) -> String? {
        for id in identifiers {
            guard let type = UTType(id) else { continue }
            if isInlineTextOnly(type) { continue }
            if type == .item || type == .content || type == .data { continue }
            if type.conforms(to: .image) ||
                type.conforms(to: .audiovisualContent) ||
                type.conforms(to: .pdf) ||
                type.conforms(to: .archive) ||
                type.conforms(to: .spreadsheet) ||
                type.conforms(to: .presentation) ||
                type.conforms(to: .vCard) ||
                type.conforms(to: .calendarEvent) ||
                type.conforms(to: .database) ||
                type.conforms(to: .diskImage) ||
                type.conforms(to: .font) ||
                type.conforms(to: .package) {
                return id
            }
        }
        return nil
    }

    private static func isInlineTextOnly(_ type: UTType) -> Bool {
        if type.conforms(to: .fileURL) { return false }
        for textType in inlineTextOnlyTypes {
            if type == textType { return true }
        }
        return type.conforms(to: .plainText)
    }

    /// Produces a safe, single-component filename preserving extension when available.
    static func sanitizedFileName(
        suggestedName: String?,
        sourceFileName: String?,
        typeIdentifier: String?,
        fallbackBaseName: String = "dropped-file"
    ) -> String {
        let candidates = [sourceFileName, suggestedName]
        var chosen = ""
        for raw in candidates {
            guard let raw else { continue }
            let base = (raw as NSString).lastPathComponent
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let cleaned = base.replacingOccurrences(of: "/", with: "_")
                .replacingOccurrences(of: ":", with: "_")
                .filter { !$0.isNewline && !($0.asciiValue.map { $0 < 32 } ?? false) }
            if !cleaned.isEmpty && cleaned != "." && cleaned != ".." {
                chosen = cleaned
                break
            }
        }
        if chosen.isEmpty {
            chosen = fallbackBaseName
        }
        let ext = (chosen as NSString).pathExtension
        if ext.isEmpty,
           let typeIdentifier,
           let preferredExt = UTType(typeIdentifier)?.preferredFilenameExtension,
           !preferredExt.isEmpty {
            chosen = "\(chosen).\(preferredExt)"
        }
        return chosen
    }

    /// Returns a unique filename within [usedNames] (case-insensitive) by appending ` (2)`, ` (3)`, etc.
    static func uniqueFileName(_ candidate: String, usedNames: inout Set<String>) -> String {
        if usedNames.insert(candidate.lowercased()).inserted {
            return candidate
        }
        let ns = candidate as NSString
        let ext = ns.pathExtension
        let stem = ext.isEmpty ? candidate : ns.deletingPathExtension
        var index = 2
        while true {
            let next = ext.isEmpty ? "\(stem) (\(index))" : "\(stem) (\(index)).\(ext)"
            if usedNames.insert(next.lowercased()).inserted {
                return next
            }
            index += 1
        }
    }

    /// True when [url] is a directory on disk (including directory-backed bundles that cannot be
    /// uploaded directly as a single file).
    static func isRegularDirectory(at url: URL) -> Bool {
        guard let values = try? url.resourceValues(forKeys: [.isDirectoryKey]) else {
            return false
        }
        return values.isDirectory == true
    }
}

/// Associated with a `UIViewController` so `RaftIosComposerFileDropHost` only ever stores plain
/// string tokens (zero `UIViewController` references in Kotlin/Native) and automatically removes
/// any remaining zones when the controller deallocates.
private final class DropViewControllerToken: NSObject {
    let token: String

    init(_ token: String) {
        self.token = token
        super.init()
    }

    deinit {
        let token = self.token
        if Thread.isMainThread {
            RaftIosComposerFileDropHost.shared.unregisterViewController(vcToken: token)
        } else {
            DispatchQueue.main.async {
                RaftIosComposerFileDropHost.shared.unregisterViewController(vcToken: token)
            }
        }
    }
}

/// Manages UIKit `UIDropInteraction` attachment, async staging of dropped `NSItemProvider`s into
/// `Caches/Slock/PickedAttachments/DropStaging/<uuid>/`, and delivery to `RaftIosComposerFileDropHost`.
enum RaftIosComposerFileDrop {
    static let stagingParentRelativePath = "Slock/PickedAttachments/DropStaging"
    nonisolated(unsafe) static var log: (@Sendable (String, String) -> Void)?

    /// Installs the Swift-side hooks on `RaftIosComposerFileDropHost` (idempotent).
    static func installHostHooks() {
        RaftIosComposerFileDropHost.shared.resolveViewControllerToken = { viewController in
            MainActor.assumeIsolated {
                RaftIosComposerFileDrop.ensureToken(for: viewController)
            }
        }
        RaftIosComposerFileDropHost.shared.onViewControllerZoneRegistered = { viewController in
            MainActor.assumeIsolated {
                RaftIosComposerFileDrop.attach(to: viewController)
            }
        }
    }

    /// Returns the opaque string token associated with [viewController], or `nil` if none exists yet.
    @MainActor
    static func existingToken(for viewController: UIViewController) -> String? {
        (objc_getAssociatedObject(viewController, &associatedTokenKey) as? DropViewControllerToken)?.token
    }

    /// Returns the opaque string token associated with [viewController], associating a new
    /// `DropViewControllerToken` dealloc sentinel if none exists yet.
    @MainActor
    static func ensureToken(for viewController: UIViewController) -> String {
        if let existing = existingToken(for: viewController) {
            return existing
        }
        nextTokenId += 1
        let token = "ios-drop-vc-\(nextTokenId)"
        let sentinel = DropViewControllerToken(token)
        objc_setAssociatedObject(
            viewController,
            &associatedTokenKey,
            sentinel,
            .OBJC_ASSOCIATION_RETAIN_NONATOMIC
        )
        return token
    }

    /// Clears any active composer drop highlight for [viewController] (main thread).
    static func clearHighlight(for viewController: UIViewController) {
        MainActor.assumeIsolated {
            guard let vcToken = existingToken(for: viewController) else { return }
            RaftIosComposerFileDropHost.shared.clearHighlight(vcToken: vcToken)
        }
    }

    /// Staging root directory under `Caches/Slock/PickedAttachments/DropStaging`.
    static func stagingRootDirectory(fileManager: FileManager = .default) -> URL? {
        guard let caches = fileManager.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return nil
        }
        return caches.appendingPathComponent(stagingParentRelativePath, isDirectory: true)
    }

    /// Attaches one `UIDropInteraction` to [viewController]'s already-loaded view (idempotent,
    /// never forces `loadView()` prematurely).
    @MainActor
    static func attach(to viewController: UIViewController) {
        guard let view = viewController.viewIfLoaded else { return }
        let alreadyInstalled = view.interactions.contains { interaction in
            (interaction as? UIDropInteraction)?.delegate is RaftIosComposerFileDropInteraction
        }
        if alreadyInstalled { return }
        let delegate = RaftIosComposerFileDropInteraction(viewController: viewController)
        let interaction = UIDropInteraction(delegate: delegate)
        // Retain the delegate strongly for the lifetime of the view alongside the interaction.
        objc_setAssociatedObject(
            view,
            &associatedDelegateKey,
            delegate,
            .OBJC_ASSOCIATION_RETAIN_NONATOMIC
        )
        view.addInteraction(interaction)
    }

    /// Removes stale drop staging directories older than 1 hour (best-effort, off main thread).
    static func sweepStaleStaging(maxAgeSeconds: TimeInterval = 3600) {
        DispatchQueue.global(qos: .utility).async {
            let fileManager = FileManager.default
            guard let root = stagingRootDirectory(fileManager: fileManager),
                  let entries = try? fileManager.contentsOfDirectory(
                      at: root,
                      includingPropertiesForKeys: [.contentModificationDateKey],
                      options: [.skipsHiddenFiles]
                  )
            else {
                return
            }
            let cutoff = Date().addingTimeInterval(-maxAgeSeconds)
            for entry in entries {
                let modified = (try? entry.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
                if modified < cutoff {
                    try? fileManager.removeItem(at: entry)
                }
            }
        }
    }

    /// Stages a local file URL into [stagingDirectory], rejecting regular folders.
    enum StageResult: Equatable, Sendable {
        case staged(URL)
        case folder
        case failed
    }

    static func stageFile(
        from sourceURL: URL,
        suggestedName: String?,
        typeIdentifier: String?,
        into stagingDirectory: URL,
        usedNames: inout Set<String>,
        fileManager: FileManager = .default
    ) -> StageResult {
        // Resolve symlinks so symlinked folders are detected as `.folder` and symlinked files are
        // copied as real regular files inside `DropStaging/` (never as symlinks pointing outside).
        let resolvedSourceURL = sourceURL.resolvingSymlinksInPath()
        if RaftIosComposerFileDropClassifier.isRegularDirectory(at: resolvedSourceURL) {
            return .folder
        }
        let baseName = RaftIosComposerFileDropClassifier.sanitizedFileName(
            suggestedName: suggestedName,
            sourceFileName: sourceURL.lastPathComponent,
            typeIdentifier: typeIdentifier
        )
        let fileName = RaftIosComposerFileDropClassifier.uniqueFileName(baseName, usedNames: &usedNames)
        let destination = stagingDirectory.appendingPathComponent(fileName, isDirectory: false)
        do {
            try fileManager.copyItem(at: resolvedSourceURL, to: destination)
            return .staged(destination)
        } catch {
            try? fileManager.removeItem(at: destination)
            return .failed
        }
    }

    private nonisolated(unsafe) static var associatedDelegateKey: UInt8 = 0
    private nonisolated(unsafe) static var associatedTokenKey: UInt8 = 0
    private nonisolated(unsafe) static var nextTokenId: Int64 = 0
}

private final class UncheckedProviderBox: @unchecked Sendable {
    let provider: NSItemProvider

    init(_ provider: NSItemProvider) {
        self.provider = provider
    }
}

private struct StagedDropItem: Sendable {
    let index: Int
    let kind: RaftIosComposerFileDropClassifier.ItemKind
    let suggestedName: String?
    let hasFileURL: Bool
    let hasImage: Bool
}

private final class DropLoadCollector: @unchecked Sendable {
    private let lock = NSLock()
    private let stagingDirectory: URL
    private var usedNames = Set<String>()
    private var filePathsByIndex: [Int: String] = [:]
    private var folderCount = 0

    init(stagingDirectory: URL) {
        self.stagingDirectory = stagingDirectory
    }

    func recordFolder() {
        lock.lock()
        folderCount += 1
        lock.unlock()
    }

    func stageFile(
        index: Int,
        sourceURL: URL,
        suggestedName: String?,
        typeIdentifier: String?
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        switch RaftIosComposerFileDrop.stageFile(
            from: sourceURL,
            suggestedName: suggestedName,
            typeIdentifier: typeIdentifier,
            into: stagingDirectory,
            usedNames: &usedNames
        ) {
        case .staged(let url):
            filePathsByIndex[index] = url.path
            return true
        case .folder:
            folderCount += 1
            return true
        case .failed:
            return false
        }
    }

    func stageData(
        index: Int,
        data: Data,
        suggestedName: String?,
        typeIdentifier: String?,
        fallbackBaseName: String
    ) -> Bool {
        guard !data.isEmpty else { return false }
        lock.lock()
        defer { lock.unlock() }
        let baseName = RaftIosComposerFileDropClassifier.sanitizedFileName(
            suggestedName: suggestedName,
            sourceFileName: nil,
            typeIdentifier: typeIdentifier,
            fallbackBaseName: fallbackBaseName
        )
        let fileName = RaftIosComposerFileDropClassifier.uniqueFileName(baseName, usedNames: &usedNames)
        let destination = stagingDirectory.appendingPathComponent(fileName, isDirectory: false)
        do {
            try data.write(to: destination, options: .atomic)
            filePathsByIndex[index] = destination.path
            return true
        } catch {
            try? FileManager.default.removeItem(at: destination)
            return false
        }
    }

    func snapshot() -> (filePaths: [String], folderCount: Int) {
        lock.lock()
        defer { lock.unlock() }
        let ordered = filePathsByIndex.keys.sorted().compactMap { filePathsByIndex[$0] }
        return (ordered, folderCount)
    }
}

@MainActor
final class RaftIosComposerFileDropInteraction: NSObject, UIDropInteractionDelegate {
    private weak var viewController: UIViewController?
    private var lastHighlightedZoneId: String?

    init(viewController: UIViewController) {
        self.viewController = viewController
        super.init()
    }

    func dropInteraction(_ interaction: UIDropInteraction, canHandle session: UIDropSession) -> Bool {
        guard let vc = viewController,
              let vcToken = RaftIosComposerFileDrop.existingToken(for: vc),
              RaftIosComposerFileDropHost.shared.hasActiveZones(vcToken: vcToken)
        else {
            return false
        }
        return session.items.contains { item in
            let provider = item.itemProvider
            return RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: provider.registeredTypeIdentifiers,
                suggestedName: provider.suggestedName
            ) != .ignore
        }
    }

    func dropInteraction(_ interaction: UIDropInteraction, sessionDidUpdate session: UIDropSession) -> UIDropProposal {
        guard let vc = viewController,
              let view = vc.viewIfLoaded,
              let vcToken = RaftIosComposerFileDrop.existingToken(for: vc)
        else {
            return UIDropProposal(operation: .cancel)
        }
        let point = session.location(in: view)
        let zoneId = RaftIosComposerFileDropHost.shared.hitTestZoneId(
            vcToken: vcToken,
            x: Double(point.x),
            y: Double(point.y)
        )
        lastHighlightedZoneId = zoneId
        RaftIosComposerFileDropHost.shared.setHighlightedZone(vcToken: vcToken, zoneId: zoneId)
        return UIDropProposal(operation: zoneId != nil ? .copy : .cancel)
    }

    func dropInteraction(_ interaction: UIDropInteraction, sessionDidExit session: UIDropSession) {
        clearHighlight()
    }

    func dropInteraction(_ interaction: UIDropInteraction, sessionDidEnd session: UIDropSession) {
        clearHighlight()
    }

    func dropInteraction(_ interaction: UIDropInteraction, performDrop session: UIDropSession) {
        guard let vc = viewController,
              let view = vc.viewIfLoaded,
              let vcToken = RaftIosComposerFileDrop.existingToken(for: vc)
        else {
            clearHighlight()
            return
        }
        let point = session.location(in: view)
        let targetZoneId = RaftIosComposerFileDropHost.shared.hitTestZoneId(
            vcToken: vcToken,
            x: Double(point.x),
            y: Double(point.y)
        ) ?? lastHighlightedZoneId
        clearHighlight()
        guard let zoneId = targetZoneId else { return }

        guard let stagingRoot = RaftIosComposerFileDrop.stagingRootDirectory() else { return }
        let stagingDir = stagingRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: stagingDir, withIntermediateDirectories: true)
        } catch {
            RaftIosComposerFileDrop.log?("warn", "drop_staging_mkdir_failed error=\(error.localizedDescription)")
            return
        }

        let entries: [(StagedDropItem, NSItemProvider)] = session.items.enumerated().map { index, item in
            let provider = item.itemProvider
            let ids = provider.registeredTypeIdentifiers
            let kind = RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: ids,
                suggestedName: provider.suggestedName
            )
            let metadata = StagedDropItem(
                index: index,
                kind: kind,
                suggestedName: provider.suggestedName,
                hasFileURL: provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier),
                hasImage: provider.hasItemConformingToTypeIdentifier(UTType.image.identifier)
            )
            return (metadata, provider)
        }

        RaftIosComposerFileDrop.log?("info", "perform_drop items=\(entries.count)")
        let collector = DropLoadCollector(stagingDirectory: stagingDir)
        let group = DispatchGroup()

        for (meta, provider) in entries {
            switch meta.kind {
            case .ignore:
                continue
            case .folder:
                collector.recordFolder()
            case .file(let loadTypeIdentifier):
                let providerBox = UncheckedProviderBox(provider)
                group.enter()
                providerBox.provider.loadFileRepresentation(forTypeIdentifier: loadTypeIdentifier) { url, _ in
                    if let url,
                       collector.stageFile(
                           index: meta.index,
                           sourceURL: url,
                           suggestedName: meta.suggestedName,
                           typeIdentifier: loadTypeIdentifier
                       ) {
                        group.leave()
                        return
                    }
                    // Fallback 1: explicit file URL item (some Finder/Files providers expose URL directly).
                    if meta.hasFileURL {
                        providerBox.provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                            defer { group.leave() }
                            let resolvedURL: URL?
                            if let url = item as? URL {
                                resolvedURL = url
                            } else if let data = item as? Data {
                                resolvedURL = URL(dataRepresentation: data, relativeTo: nil)
                            } else if let text = item as? String {
                                resolvedURL = URL(string: text)
                            } else {
                                resolvedURL = nil
                            }
                            guard let fileURL = resolvedURL, fileURL.isFileURL else { return }
                            let scoped = fileURL.startAccessingSecurityScopedResource()
                            defer { if scoped { fileURL.stopAccessingSecurityScopedResource() } }
                            _ = collector.stageFile(
                                index: meta.index,
                                sourceURL: fileURL,
                                suggestedName: meta.suggestedName,
                                typeIdentifier: loadTypeIdentifier
                            )
                        }
                        return
                    }
                    // Fallback 2: in-memory image (e.g. Photos / Safari drag without file representation).
                    if meta.hasImage && providerBox.provider.canLoadObject(ofClass: UIImage.self) {
                        providerBox.provider.loadObject(ofClass: UIImage.self) { object, _ in
                            defer { group.leave() }
                            guard let image = object as? UIImage else { return }
                            if let png = image.pngData() {
                                _ = collector.stageData(
                                    index: meta.index,
                                    data: png,
                                    suggestedName: meta.suggestedName,
                                    typeIdentifier: UTType.png.identifier,
                                    fallbackBaseName: "dropped-image"
                                )
                            } else if let jpeg = image.jpegData(compressionQuality: 0.92) {
                                _ = collector.stageData(
                                    index: meta.index,
                                    data: jpeg,
                                    suggestedName: meta.suggestedName,
                                    typeIdentifier: UTType.jpeg.identifier,
                                    fallbackBaseName: "dropped-image"
                                )
                            }
                        }
                        return
                    }
                    group.leave()
                }
            }
        }

        group.notify(queue: .main) { [weak self] in
            MainActor.assumeIsolated {
                let result = collector.snapshot()
                guard let vc = self?.viewController,
                      let vcToken = RaftIosComposerFileDrop.existingToken(for: vc)
                else {
                    try? FileManager.default.removeItem(at: stagingDir)
                    return
                }
                RaftIosComposerFileDrop.log?(
                    "info",
                    "deliver_drop files=\(result.filePaths.count) folders=\(result.folderCount)"
                )
                _ = RaftIosComposerFileDropHost.shared.deliverDrop(
                    vcToken: vcToken,
                    zoneId: zoneId,
                    filePaths: result.filePaths,
                    folderCount: Int32(result.folderCount),
                    stagingDirPath: stagingDir.path
                )
            }
        }
    }

    private func clearHighlight() {
        lastHighlightedZoneId = nil
        if let vc = viewController {
            RaftIosComposerFileDrop.clearHighlight(for: vc)
        }
    }
}
