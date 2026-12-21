import SwiftUI
import WidgetKit

private struct MixEntry: TimelineEntry {
    let date = Date()
}

private struct MixProvider: TimelineProvider {
    func placeholder(in context: Context) -> MixEntry { MixEntry() }

    func getSnapshot(in context: Context, completion: @escaping (MixEntry) -> Void) {
        completion(MixEntry())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<MixEntry>) -> Void) {
        completion(Timeline(entries: [MixEntry()], policy: .never))
    }
}

private struct MixControls: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode
    private let play = URL(string: "sparrow-player://mix/default")!
    private let indigo = Color(red: 25 / 255, green: 27 / 255, blue: 64 / 255)
    private let ivory = Color(red: 1, green: 249 / 255, blue: 240 / 255)
    private let orange = Color(red: 225 / 255, green: 134 / 255, blue: 91 / 255)

    private var playIcon: some View {
        Image(systemName: "play.circle.fill")
            .foregroundStyle(renderingMode == .fullColor ? orange : .primary)
            .widgetAccentable()
    }

    var body: some View {
        Group {
            if family == .systemMedium {
                VStack(alignment: .leading) {
                    Link(destination: play) {
                        Label { Text("Play music") } icon: { playIcon }
                            .font(.title2.bold()).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                    }
                    HStack {
                        Link(destination: URL(string: "sparrow-player://mix/comfort")!) {
                            Label("Comfort", systemImage: "heart.fill").frame(maxWidth: .infinity, minHeight: 48)
                        }
                        Link(destination: URL(string: "sparrow-player://mix/release")!) {
                            Label("Let It Out", systemImage: "waveform").frame(maxWidth: .infinity, minHeight: 48)
                        }
                    }.font(.headline).minimumScaleFactor(0.75)
                }
            } else {
                VStack {
                    playIcon.font(.largeTitle)
                    if family == .systemSmall { Text("Play music").font(.headline) }
                }.widgetURL(play)
            }
        }
        .foregroundStyle(renderingMode == .fullColor ? ivory : .primary)
        .containerBackground(for: .widget) {
            if renderingMode == .fullColor { indigo }
        }
    }
}

@main
struct SparrowMixWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "SparrowMixes", provider: MixProvider()) { _ in MixControls() }
            .configurationDisplayName("Sparrow Mixes")
            .description("Start your default mix, Comfort or Let It Out.")
            .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular])
    }
}
