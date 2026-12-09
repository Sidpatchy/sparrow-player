import SparrowPlayer
import SwiftUI

private struct PlayerView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        IosPlayerKt.playerViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct SparrowApp: App {
    var body: some Scene {
        WindowGroup {
            PlayerView().ignoresSafeArea().preferredColorScheme(.dark)
        }
    }
}
