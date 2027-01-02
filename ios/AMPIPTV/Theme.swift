import SwiftUI
import UIKit

/// Tema AMPIPTV, așezare ca în pozele SmartTV Club trimise de Manu,
/// dar albastru-argintiu (fără roz): fundal foarte închis albastru-negru,
/// suprafețe gri-albastru închis, accent albastru deschis, argintiu.
enum Theme {
    /// Fundal principal: aproape negru-albastru (#020A16).
    static let background = Color(red: 0.008, green: 0.039, blue: 0.086)      // #020A16
    static let backgroundTop = Color(red: 0.016, green: 0.063, blue: 0.122)   // #04101F
    /// Suprafețe gri-albastru închis (pastile, carduri EPG, rânduri setări).
    static let surface = Color(red: 0.051, green: 0.106, blue: 0.180)         // #0D1B2E
    static let surfaceMuted = Color(red: 0.039, green: 0.086, blue: 0.149)    // #0A1626
    static let surfaceDeep = Color(red: 0.024, green: 0.059, blue: 0.114)     // #060F1D
    /// Pastila plutitoare (bara de sus, bara de jos, acțiuni player).
    static let pill = Color(red: 0.055, green: 0.118, blue: 0.200)            // #0E1E33
    /// Accent: albastru deschis (element selectat, subliniere, progres).
    static let accent = Color(red: 0.369, green: 0.694, blue: 1.0)           // #5EB1FF
    static let accentSoft = Color(red: 0.369, green: 0.694, blue: 1.0).opacity(0.20)
    /// Argintiu: text secundar, contururi, iconițe neselectate.
    static let silver = Color(red: 0.788, green: 0.839, blue: 0.894)          // #C9D6E4
    static let silverDim = Color(red: 0.561, green: 0.639, blue: 0.722)       // #8FA3B8
    static let silverBorder = Color(red: 0.788, green: 0.839, blue: 0.894).opacity(0.22)
    /// Separator fin între rândurile plate.
    static let hairline = Color(red: 0.788, green: 0.839, blue: 0.894).opacity(0.14)
    static let textPrimary = Color.white
    /// Text lizibil pe butoanele albastru deschis / argintii.
    static let onAccent = Color(red: 0.008, green: 0.039, blue: 0.086)

    static var backgroundGradient: LinearGradient {
        LinearGradient(colors: [backgroundTop, background],
                       startPoint: .top, endPoint: .bottom)
    }

    /// Buton principal / ilustrații: albastru deschis → argintiu.
    static var accentGradient: LinearGradient {
        LinearGradient(colors: [accent, silver],
                       startPoint: .topLeading, endPoint: .bottomTrailing)
    }
}

/// Cheile preferințelor reale din Setări (UserDefaults / @AppStorage).
enum SettingsKeys {
    static let use24HourFormat = "use24HourFormat"
    static let autoSubtitles = "autoSubtitles"

    /// Implicit pornit, până când utilizatorul schimbă comutatorul.
    static func boolDefaultTrue(_ key: String) -> Bool {
        UserDefaults.standard.object(forKey: key) as? Bool ?? true
    }
}

/// Fundal albastru-negru, folosit pe toate ecranele.
struct AppBackground: View {
    var body: some View {
        ZStack {
            Theme.backgroundGradient
            // Halouri statice, ieftine: adâncime 3D fără animații grele.
            Circle()
                .fill(Theme.accent.opacity(0.13))
                .frame(width: 340, height: 340)
                .blur(radius: 70)
                .offset(x: -150, y: -320)
            Circle()
                .fill(Color(red: 0.25, green: 0.15, blue: 0.65)
                    .opacity(0.12))
                .frame(width: 300, height: 300)
                .blur(radius: 80)
                .offset(x: 170, y: 330)
        }
        .ignoresSafeArea()
    }
}

/// Sticlă stratificată: gradient argintiu-albastru, contur luminos
/// sus, umbră moale — aspectul „3D din viitor” cerut de Manu.
struct GlassCardModifier: ViewModifier {
    var cornerRadius: CGFloat = 18
    func body(content: Content) -> some View {
        content
            .background(
                RoundedRectangle(cornerRadius: cornerRadius,
                                 style: .continuous)
                    .fill(LinearGradient(
                        colors: [Theme.surface.opacity(0.96),
                                 Theme.surfaceMuted.opacity(0.92)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)))
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius,
                                 style: .continuous)
                    .stroke(LinearGradient(
                        colors: [Theme.silver.opacity(0.45),
                                 Theme.accent.opacity(0.18),
                                 Theme.silver.opacity(0.08)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing), lineWidth: 1))
            .shadow(color: Color.black.opacity(0.45), radius: 14, y: 7)
            .shadow(color: Theme.accent.opacity(0.10), radius: 18, y: 2)
    }
}

extension View {
    func glassCard(cornerRadius: CGFloat = 18) -> some View {
        modifier(GlassCardModifier(cornerRadius: cornerRadius))
    }
}

/// Logo-ul real AMPIPTV (imaginea lui Manu) ajunge în aplicație prin CI:
/// logo/logo-ui.b64 e decodat în Assets.xcassets/LogoFull.imageset
/// (vezi logo/WORKFLOW-LOGO.md). Fără asset (build local), interfața
/// folosește marcajul vectorial de mai jos, deci nimic nu se rupe.
enum AmpLogoAsset {
    static var hasFullLogo: Bool { UIImage(named: "LogoFull") != nil }
}

/// Logo AMPIPTV: imaginea completă dacă există în asset catalog (conține
/// deja textul AMP IPTV, deci fără wordmark separat), altfel triunghi de
/// redare într-un pătrat rotunjit albastru-argintiu + wordmark.
struct AmpLogo: View {
    var markSize: CGFloat = 44
    var showWordmark = true
    var wordmarkSize: CGFloat = 22

    var body: some View {
        if AmpLogoAsset.hasFullLogo {
            Image("LogoFull")
                .resizable()
                .scaledToFit()
                .frame(width: markSize * 1.7, height: markSize * 1.7)
                .accessibilityLabel("AMPIPTV")
        } else {
            vectorLogo
        }
    }

    private var vectorLogo: some View {
        HStack(spacing: markSize * 0.28) {
            ZStack {
                RoundedRectangle(cornerRadius: markSize * 0.28, style: .continuous)
                    .fill(Theme.accentGradient)
                Image(systemName: "play.fill")
                    .font(.system(size: markSize * 0.42, weight: .bold))
                    .foregroundStyle(Theme.onAccent)
                    .offset(x: markSize * 0.04)
            }
            .frame(width: markSize, height: markSize)
            .overlay(
                RoundedRectangle(cornerRadius: markSize * 0.28, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))

            if showWordmark {
                HStack(spacing: 0) {
                    Text("AMP")
                        .foregroundStyle(Theme.textPrimary)
                    Text("IPTV")
                        .foregroundStyle(Theme.accent)
                }
                .font(.system(size: wordmarkSize, weight: .heavy, design: .rounded))
                .tracking(0.5)
            }
        }
    }
}

/// Bara de sus a ecranelor principale, ca în poze: logo mic stânga,
/// pastilă plutitoare închisă dreapta cu reîmprospătare listă, setări
/// și profil/cont. Toate pictogramele au acțiuni reale.
struct TopBar: View {
    var isRefreshing = false
    let onRefresh: () -> Void
    let onSettings: () -> Void
    let onAccount: () -> Void
    var onSearch: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 12) {
            AmpLogo(markSize: 27, wordmarkSize: 17)
            Spacer(minLength: 0)
            HStack(spacing: 20) {
                if let onSearch {
                    Button(action: onSearch) {
                        Image(systemName: "magnifyingglass")
                            .font(.system(size: 18, weight: .semibold))
                    }
                    .accessibilityLabel("Căutare")
                }
                Button(action: onRefresh) {
                    if isRefreshing {
                        ProgressView()
                            .tint(Theme.silver)
                            .frame(width: 22, height: 22)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 18, weight: .semibold))
                    }
                }
                .accessibilityLabel("Reîmprospătează lista")
                Button(action: onSettings) {
                    Image(systemName: "gearshape.fill")
                        .font(.system(size: 18, weight: .semibold))
                }
                .accessibilityLabel("Setări")
                Button(action: onAccount) {
                    Image(systemName: "person.crop.circle.fill")
                        .font(.system(size: 20, weight: .semibold))
                }
                .accessibilityLabel("Cont și listă")
            }
            .foregroundStyle(Theme.silver)
            .buttonStyle(.plain)
            .padding(.horizontal, 18)
            .padding(.vertical, 11)
            .background(Capsule().fill(Theme.pill))
            .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
        }
    }
}

/// Pastilă mică cu pictograme, în dreapta antetelor de ecran secundar
/// (lista unui grup, ghid, setări): acțiuni reale, ca în poze.
struct HeaderPill<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        HStack(spacing: 18) {
            content()
        }
        .foregroundStyle(Theme.silver)
        .buttonStyle(.plain)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(Capsule().fill(Theme.pill))
        .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
    }
}

/// Antet de ecran secundar: buton înapoi circular stânga, titlu centrat,
/// pastilă cu acțiuni dreapta (ca lista de grup din poze).
struct BackHeader<Trailing: View>: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        ZStack {
            Text(title)
                .font(.headline)
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .padding(.horizontal, 110)
            HStack(spacing: 12) {
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(Theme.silver)
                        .frame(width: 42, height: 42)
                        .background(Circle().fill(Theme.pill))
                        .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Înapoi")
                Spacer(minLength: 0)
                trailing()
            }
        }
    }
}

/// Buton principal mare, pastilă: gradient albastru → argintiu, text închis.
struct PrimaryButtonStyle: ButtonStyle {
    var enabled = true

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(Theme.onAccent)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(Capsule().fill(Theme.accentGradient))
            .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
            .opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.45)
    }
}

/// Câmp pastilă închis (căutare / text), ca în poze.
struct AppTextField: View {
    let placeholder: String
    @Binding var text: String
    var systemImage: String? = "magnifyingglass"
    var keyboard: UIKeyboardType = .default
    var submitLabel: SubmitLabel = .search
    var onSubmit: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 10) {
            if let systemImage {
                Image(systemName: systemImage)
                    .foregroundStyle(Theme.silverDim)
            }
            TextField("", text: $text, prompt:
                Text(placeholder).foregroundColor(Theme.silverDim))
                .foregroundStyle(Theme.textPrimary)
                .keyboardType(keyboard)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(submitLabel)
                .onSubmit { onSubmit?() }
            if !text.isEmpty {
                Button {
                    text = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(Theme.silverDim)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Șterge textul")
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .background(Capsule().fill(Theme.surfaceMuted))
        .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
    }
}

/// Logo de canal pătrat rotunjit, cu înlocuitor argintiu dacă lipsește.
struct ChannelLogo: View {
    let channel: Channel
    var size: CGFloat = 64
    var circular = false

    var body: some View {
        AsyncImage(url: channel.logo.flatMap(URL.init(string:))) { phase in
            switch phase {
            case .success(let image):
                image.resizable().scaledToFit().padding(size * 0.08)
            default:
                Image(systemName: "tv.fill")
                    .font(.system(size: size * 0.38))
                    .foregroundStyle(Theme.silver)
            }
        }
        .frame(width: size, height: size)
        .background(
            RoundedRectangle(cornerRadius: circular ? size / 2 : size * 0.22,
                             style: .continuous)
                .fill(Theme.surfaceDeep))
        .overlay(
            RoundedRectangle(cornerRadius: circular ? size / 2 : size * 0.22,
                             style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
        .clipShape(RoundedRectangle(
            cornerRadius: circular ? size / 2 : size * 0.22,
            style: .continuous))
    }
}

/// Bară de progres subțire accent (program curent / film).
struct ThinProgressBar: View {
    let value: Double
    var height: CGFloat = 3

    var body: some View {
        GeometryReader { geometry in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.silver.opacity(0.25))
                Capsule().fill(Theme.accent)
                    .frame(width: geometry.size.width
                           * CGFloat(min(1, max(0, value))))
            }
        }
        .frame(height: height)
    }
}

/// Rând plat de canal, ca în poze: logo pătrat rotunjit ~64 stânga, nume
/// (+ insignă HD), program curent cu ore început–sfârșit și bară de
/// progres EPG subțire când există, stea dreapta, separator fin dedesubt.
/// Fără card, fără chevron.
struct ChannelRow: View {
    @EnvironmentObject var app: AppState
    let channel: Channel
    var showGroup = true
    let onTap: () -> Void

    private var isHD: Bool {
        channel.name.uppercased()
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .contains("HD")
    }

    var body: some View {
        HStack(spacing: 14) {
            Button(action: onTap) {
                HStack(spacing: 14) {
                    ChannelLogo(channel: channel, size: 64)
                    VStack(alignment: .leading, spacing: 4) {
                        HStack(alignment: .top, spacing: 8) {
                            Text(channel.name)
                                .font(.body.weight(.semibold))
                                .foregroundStyle(Theme.textPrimary)
                                .lineLimit(2)
                                .multilineTextAlignment(.leading)
                            if isHD {
                                Text("HD")
                                    .font(.caption2.weight(.bold))
                                    .foregroundStyle(Theme.accent)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(
                                        RoundedRectangle(cornerRadius: 5,
                                                         style: .continuous)
                                            .fill(Theme.accentSoft))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 5,
                                                         style: .continuous)
                                            .stroke(Theme.accent.opacity(0.5),
                                                    lineWidth: 1))
                            }
                        }
                        if channel.section == .live {
                            if let programme = app.nowProgramme(for: channel) {
                                Text(programme.title)
                                    .font(.caption)
                                    .foregroundStyle(Theme.silver)
                                    .lineLimit(1)
                                HStack(spacing: 8) {
                                    Text("\(EpgTime.format(programme.start))–\(EpgTime.format(programme.stop))")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(Theme.silverDim)
                                    ThinProgressBar(
                                        value: programme.progress(Date()))
                                }
                            } else {
                                Text(showGroup
                                     ? "\(channel.group) · Program indisponibil"
                                     : "Program indisponibil")
                                    .font(.caption)
                                    .foregroundStyle(Theme.silverDim)
                                    .lineLimit(1)
                            }
                        } else if showGroup {
                            Text(channel.group)
                                .font(.caption)
                                .foregroundStyle(Theme.silverDim)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Button {
                app.toggleFavorite(channel)
            } label: {
                Image(systemName: app.isFavorite(channel) ? "heart.fill" : "heart")
                    .font(.title3)
                    .foregroundStyle(app.isFavorite(channel)
                                     ? Theme.accent : Theme.silverDim)
                    .frame(width: 40, height: 48)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(app.isFavorite(channel)
                ? "Scoate de la favorite" : "Adaugă la favorite")
        }
        .padding(.vertical, 12)
        .overlay(alignment: .bottom) {
            Rectangle().fill(Theme.hairline).frame(height: 0.5)
        }
    }
}

/// Cât mai rămâne din programul curent, pentru bara EPG.
enum EpgRemaining {
    static func label(stop: Date, now: Date = Date()) -> String {
        let minutes = max(0, Int(ceil(stop.timeIntervalSince(now) / 60)))
        if minutes < 1 { return "se termină acum" }
        return minutes == 1 ? "mai rămâne 1 min"
            : "mai rămân \(minutes) min"
    }
}

/// Card de canal live ca în mockupul aprobat: logo circular, nume,
/// program + ore, insignă LIVE și inimă de favorite.
struct LiveChannelCard: View {
    @EnvironmentObject var app: AppState
    let channel: Channel
    let onTap: () -> Void

    var body: some View {
        HStack(spacing: 14) {
            Button(action: onTap) {
                HStack(spacing: 14) {
                    ChannelLogo(channel: channel, size: 56, circular: true)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(channel.name)
                            .font(.body.weight(.semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(1)
                        if let programme = app.nowProgramme(for: channel) {
                            Text(programme.title)
                                .font(.caption)
                                .foregroundStyle(Theme.silver)
                                .lineLimit(1)
                            HStack(spacing: 8) {
                                Text("\(EpgTime.format(programme.start)) – \(EpgTime.format(programme.stop))")
                                    .font(.caption2.monospacedDigit())
                                    .foregroundStyle(Theme.silverDim)
                                ThinProgressBar(
                                    value: programme.progress(Date()))
                                Text(EpgRemaining.label(
                                    stop: programme.stop))
                                    .font(.caption2)
                                    .foregroundStyle(Theme.silverDim)
                                    .lineLimit(1)
                            }
                        } else {
                            Text(channel.group)
                                .font(.caption)
                                .foregroundStyle(Theme.silverDim)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            VStack(alignment: .trailing, spacing: 8) {
                Text("● LIVE")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Capsule().fill(Color.red.opacity(0.8)))
                Button { app.toggleFavorite(channel) } label: {
                    Image(systemName: app.isFavorite(channel)
                          ? "heart.fill" : "heart")
                        .foregroundStyle(app.isFavorite(channel)
                                         ? Theme.accent : Theme.silverDim)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(app.isFavorite(channel)
                    ? "Scoate de la favorite" : "Adaugă la favorite")
            }
        }
        .padding(14)
        .glassCard(cornerRadius: 18)
    }
}

/// Rând plat de grup, ca în poze: folder outline argintiu, nume,
/// „N elemente” dedesubt, separator fin. Fără card, fără chevron.
struct GroupRow: View {
    let group: ChannelGroup
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 14) {
                Image(systemName: "folder")
                    .font(.system(size: 30, weight: .light))
                    .foregroundStyle(Theme.silver)
                    .frame(width: 44)
                VStack(alignment: .leading, spacing: 3) {
                    Text(group.name)
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                    Text(group.count == 1 ? "1 element" : "\(group.count) elemente")
                        .font(.caption)
                        .foregroundStyle(Theme.silverDim)
                }
                Spacer(minLength: 0)
            }
            .padding(.vertical, 14)
            .contentShape(Rectangle())
            .overlay(alignment: .bottom) {
                Rectangle().fill(Theme.hairline).frame(height: 0.5)
            }
        }
        .buttonStyle(.plain)
    }
}

/// Stare goală simplă: SF Symbol mare cu gradient albastru-argintiu.
struct EmptyStateView: View {
    let systemImage: String
    let title: String
    let message: String

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: systemImage)
                .font(.system(size: 64, weight: .light))
                .foregroundStyle(Theme.accentGradient)
                .padding(.bottom, 4)
            Text(title)
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
            Text(message)
                .font(.subheadline)
                .foregroundStyle(Theme.silver)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 32)
        .padding(.vertical, 40)
    }
}

/// Titlu mare de ecran, alb, pe fundal albastru-negru.
struct ScreenTitle: View {
    let title: String
    var subtitle: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.largeTitle.bold())
                .foregroundStyle(Theme.textPrimary)
            if let subtitle {
                Text(subtitle)
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Tab de secțiune cu text accent + subliniere accent când e selectat
/// (Catalog „Canale”, Favorite „Canale (N)”, ca în poze).
struct UnderlineTab: View {
    let title: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 6) {
                Text(title)
                    .font(.headline.weight(selected ? .bold : .medium))
                    .foregroundStyle(selected ? Theme.accent : Theme.silverDim)
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(selected ? Theme.accent : Color.clear)
                    .frame(height: 3)
            }
            .fixedSize(horizontal: true, vertical: false)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// Ora locală a programelor EPG (fusul dispozitivului), respectând
/// comutatorul real „Format 24 de ore” din Setări.
enum EpgTime {
    static func format(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.dateFormat =
            SettingsKeys.boolDefaultTrue(SettingsKeys.use24HourFormat)
                ? "HH:mm" : "h:mm a"
        return formatter.string(from: date)
    }
}
