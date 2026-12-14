import AVFAudio
import SwiftUI
import ComposeApp

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

@main
struct SimpMusicKmpApp: App {
    init() {
        configureInitialAudioSession()
    }

    var body: some Scene {
        WindowGroup {
            ComposeView()
                .ignoresSafeArea(.all)
                .onOpenURL { url in
                    MainViewControllerKt.handleIncomingUrl(url: url.absoluteString)
                }
        }
    }

    /// Configures pure stereo long-form background playback on launch so Bluetooth A2DP and AirPlay
    /// route cleanly without OS spatial upmixing before the first track starts.
    private func configureInitialAudioSession() {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .default, policy: .longFormAudio, options: [])
            try session.setActive(true)
        } catch {
            try? session.setCategory(.playback, mode: .default, options: [])
            try? session.setActive(true)
        }
    }
}
