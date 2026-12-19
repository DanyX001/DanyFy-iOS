// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import SwiftUI

@main
struct DanyFyApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var spotifyBackend = SpotifyAppRemoteBackend()
    @StateObject private var localPlayer = AvFoundationLocalPlayer()
    @StateObject private var localFiles = IosLocalFilesProvider()

    var body: some Scene {
        WindowGroup {
            VerificationRootView(
                spotify: spotifyBackend,
                localPlayer: localPlayer,
                localFiles: localFiles
            )
            .onOpenURL { url in
                spotifyBackend.handleOpenURL(url)
            }
            .onChange(of: scenePhase) { phase in
                switch phase {
                case .active:
                    spotifyBackend.reconnectIfAuthorized()
                    localFiles.refresh()
                case .background:
                    spotifyBackend.disconnect()
                default:
                    break
                }
            }
        }
    }
}
