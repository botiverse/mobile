import Foundation
import UIKit
import UniformTypeIdentifiers
import XCTest
import shared

final class RaftIosComposerFileDropTests: XCTestCase {
    override func setUp() {
        super.setUp()
        RaftIosComposerFileDrop.installHostHooks()
    }

    private final class RecordingSink: NSObject, RaftIosComposerFileDropTestSink {
        var highlights: [Bool] = []
        var droppedFiles: [[String]] = []
        var droppedFolders: [Int32] = []

        func onHighlightChanged(dragging: Bool) {
            highlights.append(dragging)
        }

        func onDropped(fileRefs: [String], folderCount: Int32) {
            droppedFiles.append(fileRefs)
            droppedFolders.append(folderCount)
        }
    }

    func testClassifierAcceptsFinderFilesIncludingPlainTextAndDocuments() {
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.fileURL.identifier, UTType.plainText.identifier],
                suggestedName: "notes.txt"
            ),
            .file(loadTypeIdentifier: UTType.plainText.identifier)
        )
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.pdf.identifier, UTType.fileURL.identifier],
                suggestedName: "invoice.pdf"
            ),
            .file(loadTypeIdentifier: UTType.pdf.identifier)
        )
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.fileURL.identifier],
                suggestedName: "archive.bin"
            ),
            .file(loadTypeIdentifier: UTType.item.identifier)
        )
        // Finder metadata UTIs (non-data) must not win over real file content UTIs.
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [
                    "com.apple.finder.node",
                    "com.apple.pasteboard.promised-file-url",
                    UTType.fileURL.identifier,
                    UTType.pdf.identifier,
                ],
                suggestedName: "contract.pdf"
            ),
            .file(loadTypeIdentifier: UTType.pdf.identifier)
        )
        // Concrete binary/media UTIs must win over co-advertised plain-text path strings.
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [
                    UTType.fileURL.identifier,
                    UTType.utf8PlainText.identifier,
                    UTType.png.identifier,
                ],
                suggestedName: "screenshot.png"
            ),
            .file(loadTypeIdentifier: UTType.png.identifier)
        )
        // Non-text binary file with co-advertised plain-text falls back to public.item / file-url.
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.fileURL.identifier, UTType.utf8PlainText.identifier],
                suggestedName: "archive.bin"
            ),
            .file(loadTypeIdentifier: UTType.item.identifier)
        )
    }

    func testClassifierAcceptsPhotosAndBinaryAttachmentsWithoutFileURL() {
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.heic.identifier, UTType.jpeg.identifier],
                suggestedName: "IMG_0001"
            ),
            .file(loadTypeIdentifier: UTType.heic.identifier)
        )
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.pdf.identifier],
                suggestedName: "spec.pdf"
            ),
            .file(loadTypeIdentifier: UTType.pdf.identifier)
        )
    }

    func testClassifierIgnoresInlineTextAndWebLinkDrags() {
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.utf8PlainText.identifier, UTType.plainText.identifier]
            ),
            .ignore
        )
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.html.identifier, UTType.rtf.identifier, UTType.url.identifier]
            ),
            .ignore
        )
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(registeredTypeIdentifiers: []),
            .ignore
        )
    }

    func testClassifierDistinguishesFoldersFromPackages() {
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.folder.identifier, UTType.fileURL.identifier],
                suggestedName: "Photos"
            ),
            .folder
        )
        // A macOS/iPadOS package bundle (e.g. .rtfd) conforms to both folder and package and is treated as a file.
        XCTAssertEqual(
            RaftIosComposerFileDropClassifier.classify(
                registeredTypeIdentifiers: [UTType.rtfd.identifier, UTType.folder.identifier, UTType.package.identifier, UTType.fileURL.identifier],
                suggestedName: "Notes.rtfd"
            ),
            .file(loadTypeIdentifier: UTType.rtfd.identifier)
        )
    }

    func testStageFileSanitizesDeduplicatesAndDetectsDirectories() throws {
        let fm = FileManager.default
        let tempRoot = fm.temporaryDirectory.appendingPathComponent("raft-drop-test-\(UUID().uuidString)", isDirectory: true)
        let sourceDir = tempRoot.appendingPathComponent("src", isDirectory: true)
        let stagingDir = tempRoot.appendingPathComponent("staging", isDirectory: true)
        try fm.createDirectory(at: sourceDir, withIntermediateDirectories: true)
        try fm.createDirectory(at: stagingDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: tempRoot) }

        let fileA = sourceDir.appendingPathComponent("report.pdf")
        let fileB = sourceDir.appendingPathComponent("nested")
        try Data("hello".utf8).write(to: fileA)
        try fm.createDirectory(at: fileB, withIntermediateDirectories: true)

        var usedNames = Set<String>()
        let first = RaftIosComposerFileDrop.stageFile(
            from: fileA,
            suggestedName: "report.pdf",
            typeIdentifier: UTType.pdf.identifier,
            into: stagingDir,
            usedNames: &usedNames
        )
        let second = RaftIosComposerFileDrop.stageFile(
            from: fileA,
            suggestedName: "report.pdf",
            typeIdentifier: UTType.pdf.identifier,
            into: stagingDir,
            usedNames: &usedNames
        )
        let folderResult = RaftIosComposerFileDrop.stageFile(
            from: fileB,
            suggestedName: "nested",
            typeIdentifier: UTType.item.identifier,
            into: stagingDir,
            usedNames: &usedNames
        )

        guard case .staged(let url1) = first, case .staged(let url2) = second else {
            return XCTFail("Expected both files to stage cleanly")
        }
        XCTAssertEqual(url1.lastPathComponent, "report.pdf")
        XCTAssertEqual(url2.lastPathComponent, "report (2).pdf")
        XCTAssertEqual(folderResult, .folder)

        // Symlink to a regular file stages a real regular file preserving the link's filename;
        // symlink to a directory is detected as `.folder`.
        let fileLink = sourceDir.appendingPathComponent("alias-report.pdf")
        let dirLink = sourceDir.appendingPathComponent("alias-dir")
        try fm.createSymbolicLink(at: fileLink, withDestinationURL: fileA)
        try fm.createSymbolicLink(at: dirLink, withDestinationURL: fileB)

        let stagedLink = RaftIosComposerFileDrop.stageFile(
            from: fileLink,
            suggestedName: nil,
            typeIdentifier: UTType.pdf.identifier,
            into: stagingDir,
            usedNames: &usedNames
        )
        guard case .staged(let stagedLinkURL) = stagedLink else {
            return XCTFail("Expected symlink to regular file to stage cleanly")
        }
        XCTAssertEqual(stagedLinkURL.lastPathComponent, "alias-report.pdf")
        let linkValues = try stagedLinkURL.resourceValues(forKeys: [.isSymbolicLinkKey, .isRegularFileKey])
        XCTAssertEqual(linkValues.isSymbolicLink, false)
        XCTAssertEqual(linkValues.isRegularFile, true)

        let stagedDirLink = RaftIosComposerFileDrop.stageFile(
            from: dirLink,
            suggestedName: nil,
            typeIdentifier: UTType.item.identifier,
            into: stagingDir,
            usedNames: &usedNames
        )
        XCTAssertEqual(stagedDirLink, .folder)
    }

    @MainActor
    func testHostRoutesSplitViewZonesHighlightsAndCleansUpStagingDirectory() throws {
        let vc = UIViewController()
        let otherVC = UIViewController()
        let leftSink = RecordingSink()
        let rightSink = RecordingSink()

        let leftZone = RaftIosComposerFileDropHost.shared.registerTestZone(
            viewController: vc,
            left: 0,
            top: 500,
            right: 400,
            bottom: 620,
            sink: leftSink
        )
        let rightZone = RaftIosComposerFileDropHost.shared.registerTestZone(
            viewController: vc,
            left: 420,
            top: 500,
            right: 820,
            bottom: 620,
            sink: rightSink
        )
        defer {
            RaftIosComposerFileDropHost.shared.unregisterZone(zoneId: leftZone)
            RaftIosComposerFileDropHost.shared.unregisterZone(zoneId: rightZone)
        }

        let vcToken = try XCTUnwrap(RaftIosComposerFileDrop.existingToken(for: vc))
        XCTAssertNil(RaftIosComposerFileDrop.existingToken(for: otherVC))
        XCTAssertTrue(RaftIosComposerFileDropHost.shared.hasActiveZones(vcToken: vcToken))
        XCTAssertFalse(RaftIosComposerFileDropHost.shared.hasActiveZones(vcToken: "ios-drop-vc-unregistered"))

        XCTAssertEqual(RaftIosComposerFileDropHost.shared.hitTestZoneId(vcToken: vcToken, x: 100, y: 550), leftZone)
        XCTAssertEqual(RaftIosComposerFileDropHost.shared.hitTestZoneId(vcToken: vcToken, x: 600, y: 550), rightZone)
        XCTAssertNil(RaftIosComposerFileDropHost.shared.hitTestZoneId(vcToken: vcToken, x: 100, y: 200))

        RaftIosComposerFileDropHost.shared.setHighlightedZone(vcToken: vcToken, zoneId: leftZone)
        XCTAssertEqual(leftSink.highlights, [true])
        XCTAssertEqual(rightSink.highlights, [])

        RaftIosComposerFileDropHost.shared.setHighlightedZone(vcToken: vcToken, zoneId: rightZone)
        XCTAssertEqual(leftSink.highlights, [true, false])
        XCTAssertEqual(rightSink.highlights, [true])

        let stagingDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("raft-drop-cleanup-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: stagingDir, withIntermediateDirectories: true)
        let stagedFile = stagingDir.appendingPathComponent("doc.pdf")
        try Data("pdf".utf8).write(to: stagedFile)

        let delivered = RaftIosComposerFileDropHost.shared.deliverDrop(
            vcToken: vcToken,
            zoneId: rightZone,
            filePaths: [stagedFile.path],
            folderCount: 1,
            stagingDirPath: stagingDir.path
        )
        XCTAssertTrue(delivered)
        XCTAssertEqual(rightSink.highlights, [true, false])
        XCTAssertEqual(rightSink.droppedFiles, [[stagedFile.path]])
        XCTAssertEqual(rightSink.droppedFolders, [1])
        XCTAssertFalse(FileManager.default.fileExists(atPath: stagingDir.path))
    }

    @MainActor
    func testAttachDoesNotForceLoadViewAndZoneRegistrationHookFires() {
        final class CounterBox: @unchecked Sendable {
            var count = 0
        }
        let unloadedVC = UIViewController()
        XCTAssertFalse(unloadedVC.isViewLoaded)
        RaftIosComposerFileDrop.attach(to: unloadedVC)
        XCTAssertFalse(unloadedVC.isViewLoaded)

        let loadedVC = UIViewController()
        _ = loadedVC.view
        XCTAssertTrue(loadedVC.isViewLoaded)
        let previousHook = RaftIosComposerFileDropHost.shared.onViewControllerZoneRegistered
        let hooked = CounterBox()
        RaftIosComposerFileDropHost.shared.onViewControllerZoneRegistered = { vc in
            hooked.count += 1
            MainActor.assumeIsolated {
                RaftIosComposerFileDrop.attach(to: vc)
            }
        }
        defer { RaftIosComposerFileDropHost.shared.onViewControllerZoneRegistered = previousHook }

        let zoneId = RaftIosComposerFileDropHost.shared.registerTestZone(
            viewController: loadedVC,
            left: 0,
            top: 0,
            right: 200,
            bottom: 80,
            sink: RecordingSink()
        )
        defer { RaftIosComposerFileDropHost.shared.unregisterZone(zoneId: zoneId) }

        XCTAssertEqual(hooked.count, 1)
        let dropInteractions = loadedVC.view.interactions.filter { $0 is UIDropInteraction }
        XCTAssertEqual(dropInteractions.count, 1)
    }

    @MainActor
    func testHostDoesNotRetainRegisteredViewController() throws {
        // Verify both an unloaded VC and a loaded VC (with UIDropInteraction attached) deallocate
        // cleanly and their zones are automatically removed by the dealloc sentinel.
        for loadView in [false, true] {
            weak var weakVC: UIViewController?
            var token: String?
            autoreleasepool {
                let ephemeralVC = UIViewController()
                if loadView {
                    _ = ephemeralVC.view
                }
                weakVC = ephemeralVC
                _ = RaftIosComposerFileDropHost.shared.registerTestZone(
                    viewController: ephemeralVC,
                    left: 0,
                    top: 0,
                    right: 300,
                    bottom: 100,
                    sink: RecordingSink()
                )
                token = RaftIosComposerFileDrop.existingToken(for: ephemeralVC)
                if let token {
                    XCTAssertTrue(RaftIosComposerFileDropHost.shared.hasActiveZones(vcToken: token))
                }
            }
            let registeredToken = try XCTUnwrap(token)
            for _ in 0..<20 where weakVC != nil {
                autoreleasepool {
                    RaftIosComposerFileDropHost.shared.collectGarbageForTest()
                }
                RunLoop.main.run(until: Date().addingTimeInterval(0.05))
            }
            XCTAssertNil(weakVC, "RaftIosComposerFileDropHost must not retain UIViewController (loadView=\(loadView))")
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
            XCTAssertFalse(
                RaftIosComposerFileDropHost.shared.hasActiveZones(vcToken: registeredToken),
                "Deallocated UIViewController zones must be cleaned up (loadView=\(loadView))"
            )
        }
    }
}
