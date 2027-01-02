import SwiftUI
import WidgetKit

/// Widget AMPIPTV pentru Home Screen (mic + mediu), în același stil
/// albastru-argintiu, sticlă stratificată „3D din viitor” ca aplicația.
///
/// Important pentru instalarea prin iloader cu cont gratuit:
/// widgetul este STATIC și nu folosește App Groups sau alte
/// entitlements. Nu împarte date cu aplicația; butoanele sunt doar
/// deep-linkuri `ampiptv://...`, iar aplicația rezolvă destinația
/// (tab/grup/ultimul canal) din datele ei locale.
struct AMPIPTVWidgetEntry: TimelineEntry {
    let date: Date
}

struct AMPIPTVWidgetProvider: TimelineProvider {
    func placeholder(in context: Context) -> AMPIPTVWidgetEntry {
        AMPIPTVWidgetEntry(date: Date())
    }

    func getSnapshot(in context: Context,
                     completion: @escaping (AMPIPTVWidgetEntry) -> Void) {
        completion(AMPIPTVWidgetEntry(date: Date()))
    }

    func getTimeline(in context: Context,
                     completion: @escaping (Timeline<AMPIPTVWidgetEntry>) -> Void) {
        // Conținut static: o singură intrare, fără reîncărcări periodice.
        let entry = AMPIPTVWidgetEntry(date: Date())
        completion(Timeline(entries: [entry], policy: .never))
    }
}

@main
struct AMPIPTVWidgetBundle: WidgetBundle {
    var body: some Widget {
        AMPIPTVWidget()
    }
}

struct AMPIPTVWidget: Widget {
    let kind = "AMPIPTVWidget"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: AMPIPTVWidgetProvider()) { _ in
            AMPIPTVWidgetView()
        }
        .configurationDisplayName("AMPIPTV")
        .description("Live, Muzică, Filme și Favorite, dintr-o atingere.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

// MARK: - Culori (aceleași ca Theme din aplicație; widgetul nu poate
// folosi asset-urile aplicației fără App Groups, deci logo-ul e vectorial)

private enum WidgetTheme {
    static let backgroundTop = Color(red: 0.016, green: 0.063, blue: 0.122)
    static let background = Color(red: 0.008, green: 0.039, blue: 0.086)
    static let surface = Color(red: 0.051, green: 0.106, blue: 0.180)
    static let surfaceMuted = Color(red: 0.039, green: 0.086, blue: 0.149)
    static let accent = Color(red: 0.369, green: 0.694, blue: 1.0)
    static let accentDeep = Color(red: 0.03, green: 0.32, blue: 0.92)
    static let silver = Color(red: 0.788, green: 0.839, blue: 0.894)
    static let silverDim = Color(red: 0.561, green: 0.639, blue: 0.722)
    static let silverBorder = silver.opacity(0.28)
}

private enum WidgetLink {
    static let home = URL(string: "ampiptv://home")!
    static let live = URL(string: "ampiptv://live")!
    static let music = URL(string: "ampiptv://music")!
    static let movies = URL(string: "ampiptv://movies")!
    static let favorites = URL(string: "ampiptv://favorites")!
    static let continueWatching = URL(string: "ampiptv://continue")!
}

struct AMPIPTVWidgetView: View {
    @Environment(\.widgetFamily) private var family

    var body: some View {
        Group {
            switch family {
            case .systemMedium:
                mediumView
            default:
                smallView
            }
        }
        .modifier(WidgetBackdropModifier())
        // Atingerea în afara butoanelor deschide Acasă.
        .widgetURL(WidgetLink.home)
    }

    // MARK: Mic: logo + Live / Muzică

    private var smallView: some View {
        VStack(alignment: .leading, spacing: 10) {
            logoRow(markSize: 34, fontSize: 19)
            Spacer(minLength: 0)
            HStack(spacing: 8) {
                shortcut(title: "Live",
                         systemImage: "dot.radiowaves.left.and.right",
                         destination: WidgetLink.live,
                         highlighted: true)
                shortcut(title: "Muzică",
                         systemImage: "music.note",
                         destination: WidgetLink.music,
                         highlighted: false)
            }
        }
        .padding(14)
    }

    // MARK: Mediu: Continuă vizionarea + Live / Muzică / Filme / Favorite

    private var mediumView: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 8) {
                logoRow(markSize: 28, fontSize: 16)
                Link(destination: WidgetLink.continueWatching) {
                    HStack(spacing: 9) {
                        Image(systemName: "play.fill")
                            .font(.system(size: 13, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 34, height: 34)
                            .background(Circle().fill(LinearGradient(
                                colors: [WidgetTheme.accent,
                                         WidgetTheme.accentDeep],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing)))
                            .overlay(Circle().stroke(
                                WidgetTheme.silver.opacity(0.55), lineWidth: 1))
                            .shadow(color: WidgetTheme.accent.opacity(0.55),
                                    radius: 8, y: 2)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Continuă")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            Text("vizionarea")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(.white)
                                .lineLimit(1)
                            Text("Ultimul titlu")
                                .font(.system(size: 10))
                                .foregroundStyle(WidgetTheme.silverDim)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(9)
                    .frame(maxWidth: .infinity, maxHeight: .infinity,
                           alignment: .leading)
                    .glassPanel(cornerRadius: 16)
                }
                .accessibilityLabel("Continuă vizionarea")
            }
            .frame(width: 158)

            LazyVGrid(columns: [GridItem(.flexible(), spacing: 8),
                                GridItem(.flexible(), spacing: 8)],
                      spacing: 8) {
                shortcut(title: "Live",
                         systemImage: "dot.radiowaves.left.and.right",
                         destination: WidgetLink.live,
                         highlighted: true,
                         height: 52)
                shortcut(title: "Muzică",
                         systemImage: "music.note",
                         destination: WidgetLink.music,
                         highlighted: false,
                         height: 52)
                shortcut(title: "Filme",
                         systemImage: "film.fill",
                         destination: WidgetLink.movies,
                         highlighted: false,
                         height: 52)
                shortcut(title: "Favorite",
                         systemImage: "heart.fill",
                         destination: WidgetLink.favorites,
                         highlighted: false,
                         height: 52)
            }
            .frame(maxWidth: .infinity)
        }
        .padding(12)
    }

    // MARK: Piese comune

    private func logoRow(markSize: CGFloat, fontSize: CGFloat) -> some View {
        HStack(spacing: 8) {
            ZStack {
                RoundedRectangle(cornerRadius: markSize * 0.28,
                                 style: .continuous)
                    .fill(LinearGradient(
                        colors: [WidgetTheme.accent, WidgetTheme.silver],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing))
                Image(systemName: "play.fill")
                    .font(.system(size: markSize * 0.42, weight: .bold))
                    .foregroundStyle(WidgetTheme.background)
                    .offset(x: markSize * 0.04)
            }
            .frame(width: markSize, height: markSize)
            .overlay(RoundedRectangle(cornerRadius: markSize * 0.28,
                                      style: .continuous)
                .stroke(WidgetTheme.silverBorder, lineWidth: 1))
            .shadow(color: WidgetTheme.accent.opacity(0.45), radius: 8, y: 2)

            HStack(spacing: 0) {
                Text("AMP").foregroundStyle(.white)
                Text("IPTV").foregroundStyle(WidgetTheme.accent)
            }
            .font(.system(size: fontSize, weight: .heavy, design: .rounded))
            .tracking(0.5)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("AMPIPTV")
    }

    private func shortcut(title: String,
                          systemImage: String,
                          destination: URL,
                          highlighted: Bool,
                          height: CGFloat = 40) -> some View {
        Link(destination: destination) {
            VStack(spacing: 3) {
                Image(systemName: systemImage)
                    .font(.system(size: 15, weight: .semibold))
                Text(title)
                    .font(.caption.weight(.bold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(highlighted ? .white : WidgetTheme.silver)
            .frame(maxWidth: .infinity)
            .frame(height: height)
            .background(RoundedRectangle(cornerRadius: 14,
                                         style: .continuous)
                .fill(highlighted
                      ? LinearGradient(
                        colors: [Color(red: 0.10, green: 0.62, blue: 1.0),
                                 WidgetTheme.accentDeep],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)
                      : LinearGradient(
                        colors: [WidgetTheme.surface,
                                 WidgetTheme.surfaceMuted],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(highlighted
                        ? WidgetTheme.silver.opacity(0.55)
                        : WidgetTheme.silverBorder, lineWidth: 1))
            .shadow(color: highlighted
                    ? WidgetTheme.accent.opacity(0.45)
                    : Color.black.opacity(0.35),
                    radius: highlighted ? 9 : 6, y: 3)
        }
        .accessibilityLabel(title)
    }
}

/// Fundal albastru-negru cu halouri statice, ca în aplicație.
/// Pe iOS 17+ folosește containerBackground (umplere corectă a
/// widgetului); pe iOS 16 cade pe background simplu.
private struct WidgetBackdropModifier: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 17.0, *) {
            content.containerBackground(for: .widget) { backdrop }
        } else {
            content.background(backdrop)
        }
    }

    private var backdrop: some View {
        ZStack {
            LinearGradient(colors: [WidgetTheme.backgroundTop,
                                    WidgetTheme.background],
                           startPoint: .top, endPoint: .bottom)
            Circle()
                .fill(WidgetTheme.accent.opacity(0.16))
                .frame(width: 190, height: 190)
                .blur(radius: 46)
                .offset(x: -105, y: -72)
            Circle()
                .fill(Color(red: 0.25, green: 0.15, blue: 0.65)
                    .opacity(0.14))
                .frame(width: 170, height: 170)
                .blur(radius: 52)
                .offset(x: 118, y: 78)
        }
    }
}

private extension View {
    /// Panou de sticlă stratificată, ca GlassCard din aplicație.
    func glassPanel(cornerRadius: CGFloat) -> some View {
        background(RoundedRectangle(cornerRadius: cornerRadius,
                                    style: .continuous)
            .fill(LinearGradient(
                colors: [WidgetTheme.surface.opacity(0.96),
                         WidgetTheme.surfaceMuted.opacity(0.92)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing)))
        .overlay(RoundedRectangle(cornerRadius: cornerRadius,
                                  style: .continuous)
            .stroke(LinearGradient(
                colors: [WidgetTheme.silver.opacity(0.45),
                         WidgetTheme.accent.opacity(0.18),
                         WidgetTheme.silver.opacity(0.08)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing), lineWidth: 1))
        .shadow(color: Color.black.opacity(0.45), radius: 10, y: 5)
        .shadow(color: WidgetTheme.accent.opacity(0.12), radius: 12, y: 2)
    }
}
