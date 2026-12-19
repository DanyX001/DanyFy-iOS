// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import Foundation
import UIKit
import DanyFyCore

/// Connection lifecycle for any modular Spotify playback backend.
enum SpotifyBackendConnection: Equatable {
    case disconnected
    case connecting
    case connected(backendName: String)
    case error(message: String, requiresSpotifyInstall: Bool)
}

/// Repeat mode unified across Spotify App Remote and AVFoundation local playback.
enum UnifiedRepeatMode: String, CaseIterable {
    case off = "Off"
    case context = "All"
    case track = "One"

    var next: UnifiedRepeatMode {
        switch self {
        case .off: return .context
        case .context: return .track
        case .track: return .off
        }
    }
}

/// Snapshot of the currently active track from a Spotify backend.
struct SpotifyNowPlayingSnapshot: Equatable {
    let uri: String
    let title: String
    let artist: String
    let album: String
    let contextTitle: String
    let durationMs: Int
    let positionMs: Int
    let isPaused: Bool
    let isShuffling: Bool
    let repeatMode: UnifiedRepeatMode
    let isAdvertisement: Bool
    let isEpisode: Bool
}

/// Modular contract for Spotify playback on iOS.
/// Keeping Spotify behind this protocol lets future playback improvements swap in without rebuilding the app.
@MainActor
protocol SpotifyPlaybackBackendProtocol: AnyObject {
    var connection: SpotifyBackendConnection { get }
    var capabilities: PlaybackCapabilities { get }
    var nowPlaying: SpotifyNowPlayingSnapshot? { get }
    var artwork: UIImage? { get }
    var logs: [String] { get }

    func authorizeAndConnect(playURI: String)
    func reconnectIfAuthorized()
    func disconnect()
    func handleOpenURL(_ url: URL)
    func togglePlayPause()
    func skipNext()
    func skipPrevious()
    func seek(toPositionMs positionMs: Int)
    func toggleShuffle()
    func cycleRepeatMode()
    func playContextOrTrack(uri: String)
}
