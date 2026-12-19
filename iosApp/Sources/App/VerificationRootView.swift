// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import SwiftUI
import UniformTypeIdentifiers
import UIKit

/// Phase 1 real-device verification UI for iPhone & iPad:
/// 1. Official Spotify iOS App Remote SDK (Free & Premium within Spotify's official rules)
/// 2. Independent AVFoundation local player + folder-first Local Files browser (matching Android)
struct VerificationRootView: View {
    @ObservedObject var spotify: SpotifyAppRemoteBackend
    @ObservedObject var localPlayer: AvFoundationLocalPlayer
    @ObservedObject var localFiles: IosLocalFilesProvider

    @State private var customURI: String = ""
    @State private var showingFolderPicker = false

    var body: some View {
        TabView {
            SpotifyVerificationTab(spotify: spotify, customURI: $customURI)
                .tabItem {
                    Label("Spotify", systemImage: "music.note.list")
                }

            LocalFilesVerificationTab(
                localPlayer: localPlayer,
                localFiles: localFiles,
                showingFolderPicker: $showingFolderPicker
            )
            .tabItem {
                Label("Local Files", systemImage: "folder.fill")
            }
        }
        .preferredColorScheme(.dark)
        .tint(Color(red: 0.12, green: 0.84, blue: 0.38))
        .sheet(isPresented: $showingFolderPicker) {
            FolderDocumentPicker { url in
                localFiles.addExternalFolder(url)
            }
        }
        .onAppear {
            localFiles.refresh()
        }
    }
}

private struct SpotifyVerificationTab: View {
    @ObservedObject var spotify: SpotifyAppRemoteBackend
    @Binding var customURI: String
    @State private var copiedLabel: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    statusCard
                    dashboardSetupCard
                    if let np = spotify.nowPlaying {
                        nowPlayingCard(np)
                        capabilitiesCard
                    }
                    uriPlayCard
                    diagnosticsLogCard
                }
                .padding(16)
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle("DanyFy iOS · Phase 1")
        }
    }

    private var dashboardSetupCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Installed App Identity (Add to Spotify Dashboard)")
                .font(.subheadline.weight(.semibold))

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Bundle ID").font(.caption).foregroundStyle(.secondary)
                    Text(spotify.runtimeBundleID)
                        .font(.caption.monospaced())
                        .textSelection(.enabled)
                }
                Spacer()
                Button(copiedLabel == "bundle" ? "Copied" : "Copy") {
                    UIPasteboard.general.string = spotify.runtimeBundleID
                    copiedLabel = "bundle"
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Redirect URI").font(.caption).foregroundStyle(.secondary)
                    Text(spotify.redirectURIString)
                        .font(.caption.monospaced())
                        .textSelection(.enabled)
                }
                Spacer()
                Button(copiedLabel == "redirect" ? "Copied" : "Copy") {
                    UIPasteboard.general.string = spotify.redirectURIString
                    copiedLabel = "redirect"
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            HStack {
                Text("Client ID: \(spotify.maskedClientID)")
                    .font(.caption2.monospaced())
                    .foregroundStyle(.secondary)
                Spacer()
                Text("Spotify app: \(spotify.spotifyAppDetected ? "Installed" : "Not found")")
                    .font(.caption2)
                    .foregroundStyle(spotify.spotifyAppDetected ? .green : .red)
            }
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private var statusCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Circle()
                    .fill(statusColor)
                    .frame(width: 10, height: 10)
                Text(statusText)
                    .font(.headline)
                Spacer()
            }
            Text("Primary Spotify backend: Official Spotify iOS App Remote SDK. Supports Free accounts within Spotify's official rules (requires the official Spotify app installed on this iPhone/iPad).")
                .font(.caption)
                .foregroundStyle(.secondary)

            HStack(spacing: 12) {
                Button {
                    spotify.authorizeAndConnect(playURI: "")
                } label: {
                    Label(spotify.hasAccessToken ? "Reconnect Spotify" : "Connect Spotify", systemImage: "link.circle.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)

                if case .connected = spotify.connection {
                    Button("Disconnect", role: .destructive) {
                        spotify.disconnect()
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private func nowPlayingCard(_ np: SpotifyNowPlayingSnapshot) -> some View {
        VStack(spacing: 16) {
            HStack(spacing: 14) {
                if let image = spotify.artwork {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                        .frame(width: 72, height: 72)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                } else {
                    RoundedRectangle(cornerRadius: 10)
                        .fill(Color(white: 0.2))
                        .frame(width: 72, height: 72)
                        .overlay(Image(systemName: "music.note").foregroundStyle(.secondary))
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(np.title)
                        .font(.headline)
                        .lineLimit(1)
                    Text(np.artist)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    if !np.contextTitle.isEmpty {
                        Text(np.contextTitle)
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                            .lineLimit(1)
                    }
                }
                Spacer()
            }

            HStack(spacing: 24) {
                Button { spotify.toggleShuffle() } label: {
                    Image(systemName: "shuffle")
                        .foregroundStyle(np.isShuffling ? Color.accentColor : .secondary)
                }
                .disabled(!spotify.capabilities.canToggleShuffle)

                Button { spotify.skipPrevious() } label: {
                    Image(systemName: "backward.fill").font(.title3)
                }
                .disabled(!spotify.capabilities.canSkipPrevious)

                Button { spotify.togglePlayPause() } label: {
                    Image(systemName: np.isPaused ? "play.circle.fill" : "pause.circle.fill")
                        .font(.system(size: 44))
                }

                Button { spotify.skipNext() } label: {
                    Image(systemName: "forward.fill").font(.title3)
                }
                .disabled(!spotify.capabilities.canSkipNext)

                Button { spotify.cycleRepeatMode() } label: {
                    Image(systemName: np.repeatMode == .track ? "repeat.1" : "repeat")
                        .foregroundStyle(np.repeatMode == .off ? .secondary : Color.accentColor)
                }
                .disabled(!spotify.capabilities.canToggleRepeat)
            }
            .frame(maxWidth: .infinity)
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private var capabilitiesCard: some View {
        let c = spotify.capabilities
        return VStack(alignment: .leading, spacing: 8) {
            Text("Account Capabilities Reported by Spotify")
                .font(.subheadline.weight(.semibold))
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 120), spacing: 8)], spacing: 8) {
                capabilityBadge("Skip Next", enabled: c.canSkipNext)
                capabilityBadge("Skip Prev", enabled: c.canSkipPrevious)
                capabilityBadge("Seek", enabled: c.canSeek)
                capabilityBadge("Shuffle", enabled: c.canToggleShuffle)
                capabilityBadge("Repeat", enabled: c.canToggleRepeat)
            }
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private func capabilityBadge(_ label: String, enabled: Bool) -> some View {
        HStack(spacing: 6) {
            Image(systemName: enabled ? "checkmark.circle.fill" : "minus.circle")
                .foregroundStyle(enabled ? Color.accentColor : .secondary)
            Text(label).font(.caption)
            Spacer()
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Color(white: 0.17), in: RoundedRectangle(cornerRadius: 8))
    }

    private var uriPlayCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Play Spotify Context / Playlist URI")
                .font(.subheadline.weight(.semibold))
            HStack {
                TextField("spotify:playlist:...", text: $customURI)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .padding(10)
                    .background(Color(white: 0.17), in: RoundedRectangle(cornerRadius: 10))
                Button("Play") {
                    spotify.playContextOrTrack(uri: customURI)
                }
                .buttonStyle(.borderedProminent)
                .disabled(customURI.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private var diagnosticsLogCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("App Remote Diagnostics")
                .font(.subheadline.weight(.semibold))
            if spotify.logs.isEmpty {
                Text("No events yet.").font(.caption).foregroundStyle(.secondary)
            } else {
                ForEach(spotify.logs.prefix(12), id: \.self) { line in
                    Text(line)
                        .font(.caption2.monospaced())
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .padding(16)
        .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 16))
    }

    private var statusColor: Color {
        switch spotify.connection {
        case .connected: return .green
        case .connecting: return .orange
        case .disconnected: return .gray
        case .error: return .red
        }
    }

    private var statusText: String {
        switch spotify.connection {
        case .connected(let name): return "Connected · \(name)"
        case .connecting: return "Connecting to Spotify..."
        case .disconnected: return "Not Connected"
        case .error(let msg, _): return msg
        }
    }
}

private struct LocalFilesVerificationTab: View {
    @ObservedObject var localPlayer: AvFoundationLocalPlayer
    @ObservedObject var localFiles: IosLocalFilesProvider
    @Binding var showingFolderPicker: Bool

    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink {
                        LocalTrackListView(
                            title: "All songs",
                            tracks: localFiles.tracks,
                            contextName: "Local Files",
                            localPlayer: localPlayer
                        )
                    } label: {
                        HStack(spacing: 14) {
                            RoundedRectangle(cornerRadius: 10)
                                .fill(Color.accentColor)
                                .frame(width: 44, height: 44)
                                .overlay(Image(systemName: "music.note.list").foregroundStyle(.black))
                            VStack(alignment: .leading, spacing: 2) {
                                Text("All songs").font(.headline)
                                Text("\(localFiles.tracks.count) tracks")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }

                Section("Folders") {
                    if localFiles.folders.isEmpty {
                        Text("Copy MP3/M4A/FLAC files into Files → On My iPhone → DanyFy, or link any folder with the + button above.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(localFiles.folders) { folder in
                            NavigationLink {
                                LocalTrackListView(
                                    title: folder.name,
                                    tracks: folder.tracks,
                                    contextName: folder.name,
                                    localPlayer: localPlayer
                                )
                            } label: {
                                HStack(spacing: 14) {
                                    RoundedRectangle(cornerRadius: 8)
                                        .fill(Color(white: 0.18))
                                        .frame(width: 44, height: 44)
                                        .overlay(Image(systemName: "folder.fill").foregroundStyle(Color.accentColor))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(folder.name).font(.body.weight(.medium))
                                        let sub = folder.relativePath.isEmpty
                                            ? "\(folder.tracks.count) tracks"
                                            : "\(folder.tracks.count) tracks · \(folder.relativePath)"
                                        Text(sub).font(.caption).foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }

                Section("AVFoundation Background Audio Check") {
                    Button {
                        localPlayer.playBuiltInBackgroundVerificationClip()
                    } label: {
                        Label("Play 20 s Background & Lock Screen Test Clip", systemImage: "waveform.circle.fill")
                    }
                    if let msg = localPlayer.statusMessage {
                        Text(msg).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle("Local Files")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { localFiles.refresh() } label: { Image(systemName: "arrow.clockwise") }
                    Button { showingFolderPicker = true } label: { Image(systemName: "folder.badge.plus") }
                }
            }
            .safeAreaInset(edge: .bottom) {
                if let track = localPlayer.currentTrack {
                    LocalMiniPlayerBar(track: track, player: localPlayer)
                }
            }
        }
    }
}

private struct LocalTrackListView: View {
    let title: String
    let tracks: [IosLocalAudioTrack]
    let contextName: String
    @ObservedObject var localPlayer: AvFoundationLocalPlayer
    @State private var query: String = ""

    private var filtered: [IosLocalAudioTrack] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return tracks }
        return tracks.filter { $0.title.localizedCaseInsensitiveContains(q) }
    }

    var body: some View {
        List {
            if !tracks.isEmpty {
                Section {
                    HStack(spacing: 12) {
                        Button {
                            localPlayer.play(tracks: tracks, startIndex: 0, shuffle: false, context: contextName)
                        } label: {
                            Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)

                        Button {
                            localPlayer.play(tracks: tracks, startIndex: Int.random(in: 0..<tracks.count), shuffle: true, context: contextName)
                        } label: {
                            Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }
                    .listRowBackground(Color.clear)
                }
            }

            Section {
                ForEach(filtered) { track in
                    Button {
                        let idx = tracks.firstIndex(of: track) ?? 0
                        localPlayer.play(tracks: tracks, startIndex: idx, shuffle: false, context: contextName)
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(track.title)
                                    .foregroundStyle(localPlayer.currentTrack?.id == track.id ? Color.accentColor : .primary)
                                    .lineLimit(1)
                                if !track.folderPath.isEmpty {
                                    Text(track.folderPath).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                            Spacer()
                            if localPlayer.currentTrack?.id == track.id && localPlayer.isPlaying {
                                Image(systemName: "waveform").foregroundStyle(Color.accentColor)
                            }
                        }
                    }
                }
            }
        }
        .searchable(text: $query, prompt: "Find in \(title)")
        .navigationTitle(title)
    }
}

private struct LocalMiniPlayerBar: View {
    let track: IosLocalAudioTrack
    @ObservedObject var player: AvFoundationLocalPlayer

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                Text(player.contextName).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            Button { player.previous() } label: { Image(systemName: "backward.fill") }
            Button { player.togglePlayPause() } label: {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill").font(.title3)
            }
            Button { player.next() } label: { Image(systemName: "forward.fill") }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
        .padding(.horizontal, 12)
        .padding(.bottom, 8)
    }
}

private struct FolderDocumentPicker: UIViewControllerRepresentable {
    let onPicked: (URL) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onPicked: onPicked) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
        picker.allowsMultipleSelection = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPicked: (URL) -> Void
        init(onPicked: @escaping (URL) -> Void) { self.onPicked = onPicked }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            if let first = urls.first {
                onPicked(first)
            }
        }
    }
}
