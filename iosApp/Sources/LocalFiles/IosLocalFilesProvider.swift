// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import AVFoundation
import Combine
import Foundation
import DanyFyCore

/// Folder entry matching Android's `LocalFolder` structure via shared `DanyFyCore` KMP rules.
struct IosLocalFolder: Identifiable, Hashable {
    var id: String { path }
    let path: String
    let name: String
    let relativePath: String
    let tracks: [IosLocalAudioTrack]
}

/// Scans audio files in DanyFy's iOS Files folder (`On My iPhone/DanyFy`) plus any user-linked
/// folders via security-scoped bookmarks, grouped with DanyFy's shared KMP folder rules.
@MainActor
final class IosLocalFilesProvider: ObservableObject {

    @Published private(set) var tracks: [IosLocalAudioTrack] = []
    @Published private(set) var folders: [IosLocalFolder] = []
    @Published private(set) var isScanning: Bool = false

    private static let supportedExtensions: Set<String> = [
        "mp3", "m4a", "flac", "wav", "aac", "aiff", "aif", "alac", "caf"
    ]
    private static let bookmarksKey = "danyfy.ios.localFolderBookmarks"
    private let rootLabel = "On My iPhone"

    func refresh() {
        isScanning = true
        let bookmarks = UserDefaults.standard.array(forKey: Self.bookmarksKey) as? [Data] ?? []
        Task.detached(priority: .userInitiated) {
            var found: [IosLocalAudioTrack] = []
            if let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
                found.append(contentsOf: Self.scanDirectory(root: docs, prefix: "", securityRoot: nil))
            }
            for bookmarkData in bookmarks {
                var stale = false
                if let url = try? URL(
                    resolvingBookmarkData: bookmarkData,
                    options: [],
                    relativeTo: nil,
                    bookmarkDataIsStale: &stale
                ) {
                    if url.startAccessingSecurityScopedResource() {
                        defer { url.stopAccessingSecurityScopedResource() }
                        found.append(contentsOf: Self.scanDirectory(root: url, prefix: url.lastPathComponent, securityRoot: url))
                    }
                }
            }
            found.sort { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
            await MainActor.run {
                self.tracks = found
                self.folders = self.groupIntoFolders(found)
                self.isScanning = false
            }
        }
    }

    func addExternalFolder(_ folderURL: URL) {
        let accessed = folderURL.startAccessingSecurityScopedResource()
        defer { if accessed { folderURL.stopAccessingSecurityScopedResource() } }
        guard let bookmark = try? folderURL.bookmarkData(
            options: [],
            includingResourceValuesForKeys: nil,
            relativeTo: nil
        ) else { return }
        var existing = UserDefaults.standard.array(forKey: Self.bookmarksKey) as? [Data] ?? []
        existing.append(bookmark)
        UserDefaults.standard.set(existing, forKey: Self.bookmarksKey)
        refresh()
    }

    private func groupIntoFolders(_ allTracks: [IosLocalAudioTrack]) -> [IosLocalFolder] {
        let grouped = Dictionary(grouping: allTracks, by: \.folderPath)
        return grouped.map { rawPath, items in
            IosLocalFolder(
                path: rawPath,
                name: DanyFyIosCore.shared.folderDisplayName(relativePath: rawPath, rootLabel: rootLabel),
                relativePath: DanyFyIosCore.shared.folderRelativeSubtitle(relativePath: rawPath),
                tracks: items
            )
        }.sorted { lhs, rhs in
            let lhsRoot = lhs.path.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")).isEmpty
            let rhsRoot = rhs.path.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")).isEmpty
            if lhsRoot != rhsRoot { return !lhsRoot }
            let cmp = lhs.name.localizedCaseInsensitiveCompare(rhs.name)
            if cmp != .orderedSame { return cmp == .orderedAscending }
            return lhs.path.localizedCaseInsensitiveCompare(rhs.path) == .orderedAscending
        }
    }

    nonisolated private static func scanDirectory(
        root: URL,
        prefix: String,
        securityRoot: URL?
    ) -> [IosLocalAudioTrack] {
        guard let enumerator = FileManager.default.enumerator(
            at: root,
            includingPropertiesForKeys: [.isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else { return [] }

        let rootPath = root.standardizedFileURL.path
        var results: [IosLocalAudioTrack] = []

        for case let fileURL as URL in enumerator {
            guard supportedExtensions.contains(fileURL.pathExtension.lowercased()) else { continue }
            let parentPath = fileURL.deletingLastPathComponent().standardizedFileURL.path
            var relDir = ""
            if parentPath.hasPrefix(rootPath) {
                relDir = String(parentPath.dropFirst(rootPath.count)).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            }
            let combinedFolder: String
            switch (prefix.isEmpty, relDir.isEmpty) {
            case (true, true): combinedFolder = ""
            case (true, false): combinedFolder = relDir + "/"
            case (false, true): combinedFolder = prefix + "/"
            case (false, false): combinedFolder = "\(prefix)/\(relDir)/"
            }

            let asset = AVURLAsset(url: fileURL)
            let title = fileURL.deletingPathExtension().lastPathComponent
            let durationSec = CMTimeGetSeconds(asset.duration)
            results.append(
                IosLocalAudioTrack(
                    id: fileURL.standardizedFileURL.path,
                    url: fileURL,
                    title: title,
                    artist: "",
                    album: "",
                    durationSec: durationSec.isFinite && durationSec > 0 ? durationSec : 0,
                    folderPath: combinedFolder,
                    securityScopedFolderURL: securityRoot
                )
            )
        }
        return results
    }
}
