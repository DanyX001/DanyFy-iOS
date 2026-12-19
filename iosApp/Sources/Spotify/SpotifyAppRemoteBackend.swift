// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import Combine
import Foundation
import UIKit
import SpotifyiOS
import DanyFyCore

/// Official Spotify iOS App Remote SDK backend (`SpotifyiOS.xcframework`).
///
/// Supports Spotify Free and Premium accounts within Spotify's official iOS SDK rules:
/// - Requires the official Spotify iOS app installed on a physical iPhone/iPad.
/// - Free accounts support auth, real-time state, play/pause, shuffle, and limited skips.
/// - Restrictions reported by Spotify (`playbackRestrictions`) are surfaced cleanly in `capabilities`.
@MainActor
final class SpotifyAppRemoteBackend: NSObject, ObservableObject, SpotifyPlaybackBackendProtocol {

    @Published private(set) var connection: SpotifyBackendConnection = .disconnected
    @Published private(set) var capabilities: PlaybackCapabilities = DanyFyIosCore.shared.freeAppRemoteCapabilities(
        canSkipNext: false,
        canSkipPrevious: false,
        canSeek: false,
        canToggleShuffle: false,
        canToggleRepeat: false
    )
    @Published private(set) var nowPlaying: SpotifyNowPlayingSnapshot?
    @Published private(set) var artwork: UIImage?
    @Published private(set) var logs: [String] = []
    @Published private(set) var hasAccessToken: Bool = false
    @Published private(set) var runtimeBundleID: String = Bundle.main.bundleIdentifier ?? "unknown"
    @Published private(set) var redirectURIString: String = ""
    @Published private(set) var maskedClientID: String = ""
    @Published private(set) var spotifyAppDetected: Bool = false

    private let clientID: String
    private let redirectURL: URL
    private var lastArtworkURI: String = ""
    private var appRemote: SPTAppRemote?
    private var awaitingAuthCallback: Bool = false
    private var pendingConnectAfterCallback: Bool = false
    private var lastHandledURL: String = ""
    private var lastHandledURLTime: Date = .distantPast

    override init() {
        let info = Bundle.main.infoDictionary ?? [:]
        let rawClientId = (info["SPOTIFY_CLIENT_ID"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let rawRedirect = (info["SPOTIFY_REDIRECT_URI"] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? DanyFyIosCore.shared.REDIRECT_URI
        self.clientID = rawClientId
        self.redirectURL = URL(string: rawRedirect) ?? URL(string: "danyfy://spotify-login-callback")!
        super.init()

        self.redirectURIString = self.redirectURL.absoluteString
        self.maskedClientID = rawClientId.count >= 8
            ? "\(rawClientId.prefix(4))…\(rawClientId.suffix(4)) (\(rawClientId.count) chars)"
            : (rawClientId.isEmpty ? "MISSING" : "\(rawClientId.count) chars")
        self.spotifyAppDetected = UIApplication.shared.canOpenURL(URL(string: "spotify:")!)

        appendLog("Bundle ID: \(runtimeBundleID)")
        appendLog("Spotify app detected (spotify://): \(spotifyAppDetected ? "YES" : "NO")")

        if !clientID.isEmpty && clientID != "YOUR_SPOTIFY_CLIENT_ID_HERE" {
            let config = SPTConfiguration(clientID: clientID, redirectURL: redirectURL)
            let remote = SPTAppRemote(configuration: config, logLevel: .debug)
            remote.delegate = self
            self.appRemote = remote
            appendLog("Configured SpotifyiOS App Remote (redirect: \(redirectURL.absoluteString))")
        } else {
            connection = .error(
                message: "Missing SPOTIFY_CLIENT_ID in Info.plist / Local.xcconfig.",
                requiresSpotifyInstall: false
            )
            appendLog("ERROR: SPOTIFY_CLIENT_ID is empty.")
        }
    }

    func authorizeAndConnect(playURI: String = "") {
        guard let appRemote else {
            connection = .error(
                message: "SPOTIFY_CLIENT_ID is not configured in this build.",
                requiresSpotifyInstall: false
            )
            return
        }
        awaitingAuthCallback = true
        connection = .connecting
        appendLog("Requesting Spotify authorization (playURI: \(playURI.isEmpty ? "<resume/none>" : playURI))")
        appRemote.authorizeAndPlayURI(playURI) { [weak self] spotifyInstalled in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.spotifyAppDetected = spotifyInstalled
                if !spotifyInstalled {
                    self.awaitingAuthCallback = false
                    self.connection = .error(
                        message: "Official Spotify app is not installed on this device. Install Spotify from the App Store to use App Remote playback.",
                        requiresSpotifyInstall: true
                    )
                    self.appendLog("Spotify app not installed (authorizeAndPlayURI returned false)")
                } else {
                    self.appendLog("Handed off authorization to official Spotify app; waiting for callback...")
                }
            }
        }
    }

    func onAppBecameActive() {
        spotifyAppDetected = UIApplication.shared.canOpenURL(URL(string: "spotify:")!)
        if pendingConnectAfterCallback {
            pendingConnectAfterCallback = false
            scheduleConnect(delayMs: 350)
            return
        }
        if awaitingAuthCallback {
            // Give onOpenURL / AppDelegate a brief moment to fire before warning.
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: 800_000_000)
                guard let self, self.awaitingAuthCallback else { return }
                self.awaitingAuthCallback = false
                self.connection = .error(
                    message: "Returned without Spotify callback. Make sure Bundle ID '\(self.runtimeBundleID)' and Redirect URI '\(self.redirectURIString)' are saved in Spotify Developer Dashboard.",
                    requiresSpotifyInstall: false
                )
                self.appendLog("No callback URL received on return! Verify Bundle ID '\(self.runtimeBundleID)' in Spotify Dashboard.")
            }
            return
        }
        reconnectIfAuthorized()
    }

    func reconnectIfAuthorized() {
        guard let appRemote, hasAccessToken, !appRemote.isConnected else { return }
        connection = .connecting
        appendLog("Reconnecting to Spotify App Remote...")
        scheduleConnect(delayMs: 250)
    }

    private func scheduleConnect(delayMs: UInt64) {
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: delayMs * 1_000_000)
            guard let self, let appRemote = self.appRemote, !appRemote.isConnected else { return }
            self.appendLog("Calling appRemote.connect()...")
            appRemote.connect()
        }
    }

    func disconnect() {
        guard let appRemote else { return }
        if appRemote.isConnected {
            appRemote.disconnect()
            appendLog("Disconnected from Spotify App Remote")
        }
        if case .connected = connection {
            connection = .disconnected
        }
    }

    func handleOpenURL(_ url: URL) {
        let now = Date()
        if url.absoluteString == lastHandledURL && now.timeIntervalSince(lastHandledURLTime) < 1.5 {
            return
        }
        lastHandledURL = url.absoluteString
        lastHandledURLTime = now
        awaitingAuthCallback = false

        guard let appRemote else { return }
        let paramKeys = (appRemote.authorizationParameters(from: url) ?? [:]).keys.sorted().joined(separator: ",")
        appendLog("Received callback: \(url.scheme ?? "")://\(url.host ?? "") [keys: \(paramKeys.isEmpty ? "none" : paramKeys)]")
        let parameters = appRemote.authorizationParameters(from: url)
        if let token = parameters?[SPTAppRemoteAccessTokenKey], !token.isEmpty {
            appRemote.connectionParameters.accessToken = token
            hasAccessToken = true
            connection = .connecting
            appendLog("Access token received (\(token.count) chars); connecting once active...")
            if UIApplication.shared.applicationState == .active {
                scheduleConnect(delayMs: 350)
            } else {
                pendingConnectAfterCallback = true
            }
        } else if let errorDesc = parameters?[SPTAppRemoteErrorDescriptionKey] {
            connection = .error(message: "Spotify authorization error: \(errorDesc)", requiresSpotifyInstall: false)
            appendLog("Authorization error: \(errorDesc)")
        } else {
            connection = .error(message: "Callback URL had no Spotify token (check Redirect URI).", requiresSpotifyInstall: false)
            appendLog("Callback URL contained no Spotify App Remote parameters.")
        }
    }

    func togglePlayPause() {
        guard let playerAPI = appRemote?.playerAPI, appRemote?.isConnected == true else {
            authorizeAndConnect()
            return
        }
        if nowPlaying?.isPaused ?? true {
            playerAPI.resume { [weak self] _, error in
                Task { @MainActor in self?.logCommandResult("resume", error: error) }
            }
        } else {
            playerAPI.pause { [weak self] _, error in
                Task { @MainActor in self?.logCommandResult("pause", error: error) }
            }
        }
    }

    func skipNext() {
        guard let playerAPI = appRemote?.playerAPI else { return }
        playerAPI.skip(toNext: { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("skipToNext", error: error) }
        })
    }

    func skipPrevious() {
        guard let playerAPI = appRemote?.playerAPI else { return }
        playerAPI.skip(toPrevious: { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("skipToPrevious", error: error) }
        })
    }

    func seek(toPositionMs positionMs: Int) {
        guard let playerAPI = appRemote?.playerAPI else { return }
        playerAPI.seek(toPosition: max(0, positionMs)) { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("seek(\(positionMs)ms)", error: error) }
        }
    }

    func toggleShuffle() {
        guard let playerAPI = appRemote?.playerAPI else { return }
        let nextShuffle = !(nowPlaying?.isShuffling ?? false)
        playerAPI.setShuffle(nextShuffle) { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("setShuffle(\(nextShuffle))", error: error) }
        }
    }

    func cycleRepeatMode() {
        guard let playerAPI = appRemote?.playerAPI else { return }
        let nextMode = (nowPlaying?.repeatMode ?? .off).next
        let sptMode: SPTAppRemotePlaybackOptionsRepeatMode
        switch nextMode {
        case .off: sptMode = .off
        case .context: sptMode = .context
        case .track: sptMode = .track
        }
        playerAPI.setRepeatMode(sptMode) { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("setRepeatMode(\(nextMode.rawValue))", error: error) }
        }
    }

    func playContextOrTrack(uri: String) {
        let trimmed = uri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard let playerAPI = appRemote?.playerAPI, appRemote?.isConnected == true else {
            authorizeAndConnect(playURI: trimmed)
            return
        }
        playerAPI.play(trimmed) { [weak self] _, error in
            Task { @MainActor in self?.logCommandResult("play(\(trimmed))", error: error) }
        }
    }

    func refreshPlayerState() {
        appRemote?.playerAPI?.getPlayerState { [weak self] result, error in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if let error {
                    self.appendLog("getPlayerState error: \(error.localizedDescription)")
                } else if let state = result as? SPTAppRemotePlayerState {
                    self.apply(playerState: state)
                }
            }
        }
    }

    private func apply(playerState: SPTAppRemotePlayerState) {
        let r = playerState.playbackRestrictions
        let opts = playerState.playbackOptions
        let repeatMode: UnifiedRepeatMode
        switch opts.repeatMode {
        case .track: repeatMode = .track
        case .context: repeatMode = .context
        default: repeatMode = .off
        }

        capabilities = DanyFyIosCore.shared.freeAppRemoteCapabilities(
            canSkipNext: r.canSkipNext,
            canSkipPrevious: r.canSkipPrevious,
            canSeek: r.canSeek,
            canToggleShuffle: r.canToggleShuffle,
            canToggleRepeat: r.canRepeatContext || r.canRepeatTrack
        )

        let track = playerState.track
        nowPlaying = SpotifyNowPlayingSnapshot(
            uri: track.uri,
            title: track.name,
            artist: track.artist.name,
            album: track.album.name,
            contextTitle: playerState.contextTitle,
            durationMs: Int(track.duration),
            positionMs: playerState.playbackPosition,
            isPaused: playerState.isPaused,
            isShuffling: opts.isShuffling,
            repeatMode: repeatMode,
            isAdvertisement: track.isAdvertisement,
            isEpisode: track.isEpisode
        )

        if lastArtworkURI != track.uri {
            lastArtworkURI = track.uri
            fetchArtwork(for: track)
        }
    }

    private func fetchArtwork(for track: SPTAppRemoteTrack) {
        appRemote?.imageAPI?.fetchImage(forItem: track, with: CGSize(width: 600, height: 600)) { [weak self] result, error in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if let image = result as? UIImage {
                    self.artwork = image
                } else if let error {
                    self.appendLog("Artwork fetch warning: \(error.localizedDescription)")
                }
            }
        }
    }

    private func logCommandResult(_ name: String, error: Error?) {
        if let error {
            appendLog("\(name) failed: \(error.localizedDescription)")
        } else {
            appendLog("\(name) OK")
            refreshPlayerState()
        }
    }

    private func appendLog(_ line: String) {
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm:ss"
        let stamped = "[\(formatter.string(from: Date()))] \(line)"
        logs.insert(stamped, at: 0)
        if logs.count > 40 {
            logs.removeLast(logs.count - 40)
        }
    }
}

extension SpotifyAppRemoteBackend: SPTAppRemoteDelegate {
    nonisolated func appRemoteDidEstablishConnection(_ appRemote: SPTAppRemote) {
        Task { @MainActor in
            self.connection = .connected(backendName: "Spotify iOS App Remote")
            self.appendLog("Connected to Spotify iOS App Remote")
            appRemote.playerAPI?.delegate = self
            appRemote.playerAPI?.subscribe(toPlayerState: { [weak self] _, error in
                Task { @MainActor in
                    if let error {
                        self?.appendLog("subscribe(toPlayerState) failed: \(error.localizedDescription)")
                    } else {
                        self?.appendLog("Subscribed to live Spotify player state")
                        self?.refreshPlayerState()
                    }
                }
            })
        }
    }

    nonisolated func appRemote(_ appRemote: SPTAppRemote, didFailConnectionAttemptWithError error: Error?) {
        let message = error?.localizedDescription ?? "Connection attempt failed."
        Task { @MainActor in
            self.connection = .error(message: message, requiresSpotifyInstall: false)
            self.appendLog("Connection failed: \(message)")
        }
    }

    nonisolated func appRemote(_ appRemote: SPTAppRemote, didDisconnectWithError error: Error?) {
        let message = error?.localizedDescription
        Task { @MainActor in
            if let message {
                self.connection = .error(message: "Disconnected: \(message)", requiresSpotifyInstall: false)
                self.appendLog("Disconnected with error: \(message)")
            } else {
                self.connection = .disconnected
                self.appendLog("Disconnected cleanly")
            }
        }
    }
}

extension SpotifyAppRemoteBackend: SPTAppRemotePlayerStateDelegate {
    nonisolated func playerStateDidChange(_ playerState: SPTAppRemotePlayerState) {
        Task { @MainActor in
            self.apply(playerState: playerState)
        }
    }
}
