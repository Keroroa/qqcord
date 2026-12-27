import AVFoundation
import Combine
import Shared
import SwiftUI
import UIKit
import UserNotifications

private final class NotificationTapDelegate: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let userInfo = response.notification.request.content.userInfo
        if let channelId = userInfo["channel_id"] as? String, !channelId.isEmpty {
            let guildId = (userInfo["guild_id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            let accountId = (userInfo["account_id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            MainViewControllerKt.handleNotificationTap(
                channelId: channelId,
                guildId: guildId,
                accountId: accountId
            )
        }
        completionHandler()
    }
}

@main
struct LampcordApp: App {
    private let notificationDelegate = NotificationTapDelegate()

    init() {
        configureAppAudioSession()
        UNUserNotificationCenter.current().delegate = notificationDelegate
        LampcordPlatform.shared.initialize()
    }

    var body: some Scene {
        WindowGroup {
            AppHostView()
        }
    }

    private func configureAppAudioSession() {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default)
            try session.setActive(true)
        } catch {
            print("Audio session configuration error: \(error.localizedDescription)")
        }
    }
}

private struct AppHostView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea()
            .onOpenURL { url in
                MainViewControllerKt.handleOpenUrl(url: url.absoluteString)
            }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
