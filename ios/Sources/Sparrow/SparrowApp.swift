import SparrowPlayer
import SwiftUI

private struct PlayerView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        IosPlayerKt.playerViewController {
            if #available(iOS 26.0, *) {
                return UIGlassEffect(style: .regular)
            }
            return UIBlurEffect(style: .systemMaterialDark)
        }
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
