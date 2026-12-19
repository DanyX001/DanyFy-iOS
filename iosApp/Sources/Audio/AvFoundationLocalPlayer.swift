// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import AVFoundation
import Combine
import Foundation
import MediaPlayer

/// One independent audio item played by AVFoundation (local file, download, radio stream, or extension audio).
struct IosLocalAudioTrack: Identifiable, Hashable {
    let id: String
    let url: URL
    let title: String
    let artist: String
    let album: String
    let durationSec: Double
    /// Relative folder path under Documents or picked folder (e.g. "Music/DanyFy/").
    let folderPath: String
    /// True when [url] comes from a security-scoped external folder bookmark.
    let securityScopedFolderURL: URL?
}

/// Independent native iOS audio player (`AVFoundation`) for Local Files, Downloads, Live Radio,
/// and extension audio sources—with background playback and Lock Screen / Control Center controls.
@MainActor
final class AvFoundationLocalPlayer: ObservableObject {

    @Published private(set) var queue: [IosLocalAudioTrack] = []
    @Published private(set) var currentIndex: Int = 0
    @Published private(set) var isPlaying: Bool = false
    @Published private(set) var positionSec: Double = 0
    @Published private(set) var durationSec: Double = 0
    @Published private(set) var isShuffling: Bool = false
    @Published private(set) var repeatMode: UnifiedRepeatMode = .off
    @Published private(set) var contextName: String = "Local Files"
    @Published private(set) var statusMessage: String?

    var currentTrack: IosLocalAudioTrack? {
        guard queue.indices.contains(currentIndex) else { return nil }
        return queue[currentIndex]
    }

    private let player = AVPlayer()
    private var timeObserver: Any?
    private var endObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    private var routeChangeObserver: NSObjectProtocol?
    private var activeSecurityURL: URL?

    init() {
        configureAudioSession()
        configureRemoteCommands()
        observePlayerLifecycle()
    }

    deinit {
        if let timeObserver {
            player.removeTimeObserver(timeObserver)
        }
        [endObserver, interruptionObserver, routeChangeObserver].compactMap { $0 }.forEach {
            NotificationCenter.default.removeObserver($0)
        }
    }

    func play(tracks: [IosLocalAudioTrack], startIndex: Int, shuffle: Bool = false, context: String) {
        guard !tracks.isEmpty else { return }
        let safeIndex = min(max(0, startIndex), tracks.count - 1)
        isShuffling = shuffle
        contextName = context
        if shuffle && tracks.count > 1 {
            var rest = tracks
            let first = rest.remove(at: safeIndex)
            rest.shuffle()
            queue = [first] + rest
            currentIndex = 0
        } else {
            queue = tracks
            currentIndex = safeIndex
        }
        loadAndPlayCurrent()
    }

    func togglePlayPause() {
        guard currentTrack != nil else { return }
        if isPlaying {
            pause()
        } else {
            resume()
        }
    }

    func pause() {
        player.pause()
        isPlaying = false
        updateNowPlayingInfo()
    }

    func resume() {
        activateAudioSession()
        player.play()
        isPlaying = true
        updateNowPlayingInfo()
    }

    func next() {
        guard !queue.isEmpty else { return }
        if currentIndex + 1 < queue.count {
            currentIndex += 1
            loadAndPlayCurrent()
        } else if repeatMode == .context {
            currentIndex = 0
            loadAndPlayCurrent()
        } else {
            pause()
            seek(to: 0)
        }
    }

    func previous() {
        guard !queue.isEmpty else { return }
        if positionSec > 3.0 {
            seek(to: 0)
            return
        }
        if currentIndex > 0 {
            currentIndex -= 1
            loadAndPlayCurrent()
        } else if repeatMode == .context {
            currentIndex = queue.count - 1
            loadAndPlayCurrent()
        } else {
            seek(to: 0)
        }
    }

    func seek(to seconds: Double) {
        let clamped = max(0, min(seconds, max(durationSec, 0)))
        let target = CMTime(seconds: clamped, preferredTimescale: 600)
        player.seek(to: target) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.positionSec = clamped
                self?.updateNowPlayingInfo()
            }
        }
    }

    func cycleRepeatMode() {
        repeatMode = repeatMode.next
    }

    /// Generates a short local WAV chord clip in caches to verify background + Lock Screen audio on device.
    func playBuiltInBackgroundVerificationClip() {
        do {
            let clipURL = try Self.ensureVerificationToneWav()
            let track = IosLocalAudioTrack(
                id: "verification:tone",
                url: clipURL,
                title: "DanyFy Background Audio Check (440 Hz)",
                artist: "AVFoundation Local Engine",
                album: "Lock Screen Verification",
                durationSec: 20.0,
                folderPath: "",
                securityScopedFolderURL: nil
            )
            play(tracks: [track], startIndex: 0, shuffle: false, context: "AVFoundation Check")
            statusMessage = "Playing 20 s local audio clip—lock your iPhone screen to verify background playback & Lock Screen controls."
        } catch {
            statusMessage = "Could not create verification clip: \(error.localizedDescription)"
        }
    }

    private func loadAndPlayCurrent() {
        stopSecurityAccess()
        guard let track = currentTrack else { return }
        activateAudioSession()

        if let folderURL = track.securityScopedFolderURL, folderURL.startAccessingSecurityScopedResource() {
            activeSecurityURL = folderURL
        }
        let item = AVPlayerItem(url: track.url)
        player.replaceCurrentItem(with: item)
        positionSec = 0
        durationSec = track.durationSec
        player.play()
        isPlaying = true
        statusMessage = nil
        updateNowPlayingInfo()
    }

    private func stopSecurityAccess() {
        activeSecurityURL?.stopAccessingSecurityScopedResource()
        activeSecurityURL = nil
    }

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .default, options: [.allowAirPlay, .allowBluetoothA2DP])
        } catch {
            statusMessage = "AVAudioSession category error: \(error.localizedDescription)"
        }
    }

    private func activateAudioSession() {
        do {
            try AVAudioSession.sharedInstance().setActive(true)
        } catch {
            statusMessage = "AVAudioSession activation error: \(error.localizedDescription)"
        }
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.resume() }
            return .success
        }
        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.pause() }
            return .success
        }
        center.togglePlayPauseCommand.isEnabled = true
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.togglePlayPause() }
            return .success
        }
        center.nextTrackCommand.isEnabled = true
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.next() }
            return .success
        }
        center.previousTrackCommand.isEnabled = true
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.previous() }
            return .success
        }
        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            Task { @MainActor in self?.seek(to: posEvent.positionTime) }
            return .success
        }
    }

    private func observePlayerLifecycle() {
        let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            Task { @MainActor [weak self] in
                guard let self else { return }
                let secs = time.seconds
                if secs.isFinite && secs >= 0 {
                    self.positionSec = secs
                }
                if let dur = self.player.currentItem?.duration.seconds, dur.isFinite && dur > 0 {
                    self.durationSec = dur
                }
                self.updateNowPlayingInfo()
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.repeatMode == .track {
                    self.seek(to: 0)
                    self.resume()
                } else {
                    self.next()
                }
            }
        }

        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let info = notification.userInfo,
                  let rawType = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType) else { return }
            Task { @MainActor [weak self] in
                guard let self else { return }
                if type == .began {
                    self.pause()
                } else if type == .ended,
                          let rawOpts = info[AVAudioSessionInterruptionOptionKey] as? UInt,
                          AVAudioSession.InterruptionOptions(rawValue: rawOpts).contains(.shouldResume) {
                    self.resume()
                }
            }
        }

        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let info = notification.userInfo,
                  let rawReason = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  AVAudioSession.RouteChangeReason(rawValue: rawReason) == .oldDeviceUnavailable else { return }
            Task { @MainActor [weak self] in
                self?.pause()
            }
        }
    }

    private func updateNowPlayingInfo() {
        guard let track = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist.isEmpty ? contextName : track.artist,
            MPMediaItemPropertyAlbumTitle: track.album.isEmpty ? contextName : track.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: positionSec,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if durationSec > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = durationSec
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    /// Writes a soft 20-second 44.1 kHz PCM WAV chord to Caches for real-device background verification.
    private static func ensureVerificationToneWav() throws -> URL {
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
        let url = dir.appendingPathComponent("danyfy-bg-check.wav")
        if FileManager.default.fileExists(atPath: url.path) { return url }

        let sampleRate: Int = 44100
        let durationSec: Int = 20
        let sampleCount = sampleRate * durationSec
        let dataBytes = sampleCount * 2
        var data = Data(capacity: 44 + dataBytes)

        func appendLE32(_ v: UInt32) { var x = v.littleEndian; withUnsafeBytes(of: &x) { data.append(contentsOf: $0) } }
        func appendLE16(_ v: UInt16) { var x = v.littleEndian; withUnsafeBytes(of: &x) { data.append(contentsOf: $0) } }

        data.append(contentsOf: "RIFF".utf8)
        appendLE32(UInt32(36 + dataBytes))
        data.append(contentsOf: "WAVE".utf8)
        data.append(contentsOf: "fmt ".utf8)
        appendLE32(16)
        appendLE16(1) // PCM
        appendLE16(1) // Mono
        appendLE32(UInt32(sampleRate))
        appendLE32(UInt32(sampleRate * 2))
        appendLE16(2)
        appendLE16(16)
        data.append(contentsOf: "data".utf8)
        appendLE32(UInt32(dataBytes))

        for i in 0..<sampleCount {
            let t = Double(i) / Double(sampleRate)
            // Soft A-major triad with gentle fade in/out so it is pleasant during verification.
            let env = min(1.0, min(t * 2.0, Double(durationSec) - t))
            let wave = (sin(2.0 * .pi * 220.0 * t) + 0.6 * sin(2.0 * .pi * 277.18 * t) + 0.5 * sin(2.0 * .pi * 329.63 * t)) / 2.1
            let sample = Int16(max(-32767.0, min(32767.0, wave * env * 6500.0)))
            var le = sample.littleEndian
            withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
        }
        try data.write(to: url, options: .atomic)
        return url
    }
}
