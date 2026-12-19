// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.

import SwiftUI
import UIKit

final class DanyFyAppDelegate: NSObject, UIApplicationDelegate {
    var onOpenURL: ((URL) -> Void)?

    func application(
        _ app: UIApplication,
        open url: URL,
        options: [UIApplication.OpenURLOptionsKey: Any] = [:]
    ) -> Bool {
        onOpenURL?(url)
        return true
    }
}

@main
struct DanyFyApp: App {
    @UIApplicationDelegateAdaptor(DanyFyAppDelegate.self) private var appDelegate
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
            .onAppear {
                let backend = spotifyBackend
                appDelegate.onOpenURL = { url in
                    Task { @MainActor in
                        backend.handleOpenURL(url)
                    }
                }
            }
            .onOpenURL { url in
                spotifyBackend.handleOpenURL(url)
            }
            .onChange(of: scenePhase) { phase in
                switch phase {
                case .active:
                    spotifyBackend.onAppBecameActive()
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
