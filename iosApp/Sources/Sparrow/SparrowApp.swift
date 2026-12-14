import SparrowPlayer
import SwiftUI
import AppIntents

// xcross compiles the Swift host for iOS 15 even when the project targets 17.
@available(iOS 16.0, *)
enum InstantMix: String, AppEnum {
    case preferred, comfort, release

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Mix" }
    static var caseDisplayRepresentations: [InstantMix: DisplayRepresentation] {
        [.preferred: "Default mix", .comfort: "Comfort", .release: "Let It Out"]
    }
}

@available(iOS 16.0, *)
struct PlayMixIntent: AppIntent {
    static var title: LocalizedStringResource { "Play a Sparrow mix" }
    static var openAppWhenRun: Bool { true }
    @Parameter(title: "Mix", default: .preferred) var mix: InstantMix

    @MainActor
    func perform() async throws -> some IntentResult {
        IosPlayerKt.playMix(key: mix == .preferred ? "default" : mix.rawValue)
        return .result()
    }
}

@available(iOS 16.0, *)
struct SparrowShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: PlayMixIntent(), phrases: [
            "Play music in \(.applicationName)",
            "Play \(\.$mix) in \(.applicationName)"
        ], shortTitle: "Play a mix", systemImageName: "play.fill")
    }
}

private final class ShortcutScene: NSObject, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        IosPlayerKt.playMix(key: shortcutItem.type)
        completionHandler(true)
    }
}

private final class ShortcutDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, configurationForConnecting session: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        if let item = options.shortcutItem { IosPlayerKt.playMix(key: item.type) }
        let configuration = UISceneConfiguration(name: nil, sessionRole: session.role)
        configuration.delegateClass = ShortcutScene.self
        return configuration
    }
}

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
    @UIApplicationDelegateAdaptor(ShortcutDelegate.self) private var delegate
    var body: some Scene {
        WindowGroup {
            PlayerView().ignoresSafeArea().preferredColorScheme(.dark)
                .onOpenURL { url in
                    guard url.scheme == "sparrow-player", url.host == "mix",
                          url.pathComponents.count == 2 else { return }
                    IosPlayerKt.playMix(key: url.lastPathComponent)
                }
        }
    }
}
