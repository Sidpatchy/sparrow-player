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
    private let play = URL(string: "sparrow-player://mix/default")!

    var body: some View {
        Group {
            if family == .systemMedium {
                VStack(alignment: .leading) {
                    Link(destination: play) {
                        Label("Play music", systemImage: "play.circle.fill")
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
                    Image(systemName: "play.circle.fill").font(.largeTitle)
                    if family == .systemSmall { Text("Play music").font(.headline) }
                }.widgetURL(play)
            }
        }
        .containerBackground(.background, for: .widget)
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
