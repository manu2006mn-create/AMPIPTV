import SwiftUI
import UIKit

/// Tema AMPIPTV: albastru profund + argintiu, peste tot (splash, tab bar,
/// butoane, stea de favorit, progres). Fără negru cu roz.
enum Theme {
    /// Fundal principal: albastru închis/profund.
    static let background = Color(red: 0.016, green: 0.075, blue: 0.165)      // #04132A
    static let backgroundTop = Color(red: 0.043, green: 0.165, blue: 0.353)   // #0B2A5A
    /// Suprafețe / carduri albastre.
    static let surface = Color(red: 0.063, green: 0.196, blue: 0.388)         // #103263
    static let surfaceMuted = Color(red: 0.043, green: 0.145, blue: 0.302)    // #0B254D
    static let surfaceDeep = Color(red: 0.027, green: 0.110, blue: 0.235)     // #071C3C
    /// Accent: albastru deschis (element selectat, butoane principale).
    static let accent = Color(red: 0.302, green: 0.639, blue: 1.0)            // #4DA3FF
    static let accentSoft = Color(red: 0.302, green: 0.639, blue: 1.0).opacity(0.22)
    /// Argintiu: text secundar, contururi, iconițe neselectate.
    static let silver = Color(red: 0.788, green: 0.839, blue: 0.894)          // #C9D6E4
    static let silverDim = Color(red: 0.576, green: 0.655, blue: 0.737)       // #93A7BC
    static let silverBorder = Color(red: 0.788, green: 0.839, blue: 0.894).opacity(0.35)
    static let textPrimary = Color.white
    /// Text lizibil pe butoanele albastru deschis / argintii.
    static let onAccent = Color(red: 0.016, green: 0.075, blue: 0.165)

    static var backgroundGradient: LinearGradient {
        LinearGradient(colors: [backgroundTop, background],
                       startPoint: .top, endPoint: .bottom)
    }

    static var accentGradient: LinearGradient {
        LinearGradient(colors: [accent, silver],
                       startPoint: .topLeading, endPoint: .bottomTrailing)
    }
}

/// Fundal albastru profund cu gradient, folosit pe toate ecranele.
struct AppBackground: View {
    var body: some View {
        Theme.backgroundGradient.ignoresSafeArea()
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

/// Buton principal mare: albastru deschis → argintiu, text albastru închis.
struct PrimaryButtonStyle: ButtonStyle {
    var enabled = true

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(Theme.onAccent)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 15)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Theme.accentGradient))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
            .opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.45)
    }
}

/// Câmp de căutare / text pe card albastru, cu contur argintiu.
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
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(Theme.surfaceMuted))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
    }
}

/// Logo de canal pătrat rotunjit, cu înlocuitor argintiu dacă lipsește.
struct ChannelLogo: View {
    let channel: Channel
    var size: CGFloat = 56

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
            RoundedRectangle(cornerRadius: size * 0.22, style: .continuous)
                .fill(Theme.surfaceDeep))
        .overlay(
            RoundedRectangle(cornerRadius: size * 0.22, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
        .clipShape(RoundedRectangle(cornerRadius: size * 0.22, style: .continuous))
    }
}

/// Rând de canal pe card albastru închis: logo stânga, nume, stea favorit dreapta.
struct ChannelRow: View {
    @EnvironmentObject var app: AppState
    let channel: Channel
    var showGroup = true
    let onTap: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Button(action: onTap) {
                HStack(spacing: 12) {
                    ChannelLogo(channel: channel)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(channel.name)
                            .font(.body.weight(.semibold))
                            .foregroundStyle(Theme.textPrimary)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        if channel.section == .live {
                            if let programme = app.nowProgramme(for: channel) {
                                Text("▶ \(programme.title) · până la \(EpgTime.format(programme.stop))")
                                    .font(.caption)
                                    .foregroundStyle(Theme.silver)
                                    .lineLimit(1)
                                ProgressView(value: programme.progress(Date()))
                                    .tint(Theme.accent)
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
                Image(systemName: app.isFavorite(channel) ? "star.fill" : "star")
                    .font(.title3)
                    .foregroundStyle(app.isFavorite(channel) ? Theme.accent : Theme.silverDim)
                    .frame(width: 40, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(app.isFavorite(channel)
                ? "Scoate de la favorite" : "Adaugă la favorite")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Theme.surfaceMuted))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Theme.silverBorder.opacity(0.5), lineWidth: 1))
    }
}

/// Rând de grup: iconiță folder, nume grup, număr de elemente.
struct GroupRow: View {
    let group: ChannelGroup
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 12) {
                Image(systemName: "folder.fill")
                    .font(.title3)
                    .foregroundStyle(Theme.accent)
                    .frame(width: 48, height: 48)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(Theme.surfaceDeep))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(Theme.silverBorder, lineWidth: 1))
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
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Theme.silverDim)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Theme.surfaceMuted))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(Theme.silverBorder.opacity(0.5), lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// Stare goală frumoasă: SF Symbol mare cu gradient albastru-argintiu.
struct EmptyStateView: View {
    let systemImage: String
    let title: String
    let message: String

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: systemImage)
                .font(.system(size: 72, weight: .light))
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

/// Titlu mare de ecran, alb, pe fundal albastru.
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


/// Ora locală HH:mm pentru programele EPG (fusul dispozitivului).
enum EpgTime {
    static func format(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm"
        return formatter.string(from: date)
    }
}
