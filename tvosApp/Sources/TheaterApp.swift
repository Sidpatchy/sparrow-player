import SparrowTheater
import SwiftUI
import UIKit

private struct TheaterView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        TvosPlayerKt.theaterViewController {
            if #available(tvOS 26.0, *) {
                return UIGlassEffect(style: .regular)
            }
            return UIBlurEffect(style: .dark)
        }
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

@main
struct TheaterApp: App {
    var body: some Scene {
        WindowGroup {
            TheaterView().ignoresSafeArea().preferredColorScheme(.dark)
        }
    }
}
