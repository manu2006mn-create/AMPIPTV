import SwiftUI
import UIKit

/// Rutele de navigație din fiecare tab (grup, player, setări…).
enum Route: Hashable {
    case group(name: String, section: ChannelSection?)
    case player(Channel)
    case mostWatched
    case settings
}

enum AppTab: String, CaseIterable {
    case home, catalog, guide, favorites, search

    var title: String {
        switch self {
        case .home: return "Acasă"
        case .catalog: return "Catalog"
        case .guide: return "Ghid TV"
        case .favorites: return "Favorite"
        case .search: return "Căutare"
        }
    }

    var systemImage: String {
        switch self {
        case .home: return "house.fill"
        case .catalog: return "square.grid.2x2.fill"
        case .guide: return "calendar.badge.clock"
        case .favorites: return "star.fill"
        case .search: return "magnifyingglass"
        }
    }
}

struct ContentView: View {
    @EnvironmentObject var app: AppState
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSplash = true

    var body: some View {
        ZStack {
            Group {
                switch app.phase {
                case .needsEmail:
                    ActivationView()
                case .working(let message):
                    StatusView(title: "AMPIPTV", message: message, showSpinner: true)
                case .waitingApproval:
                    WaitingView(
                        title: "În așteptarea aprobării",
                        message: "Cererea ta a ajuns la administrator. După aprobare, lista se încarcă automat.")
                case .waitingPlaylist:
                    WaitingView(
                        title: "Aprobat",
                        message: "Administratorul îți pune lista. O primești automat, fără să faci nimic.")
                case .inactive(let message):
                    WaitingView(title: "Abonament expirat", message: message)
                case .ready:
                    MainTabView()
                }
            }

            if showSplash {
                SplashView()
                    .transition(.opacity)
                    .zIndex(1)
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { app.appBecameActive() }
        }
        .preferredColorScheme(.dark)
        .tint(Theme.accent)
        .task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            withAnimation(.easeOut(duration: 0.35)) { showSplash = false }
        }
        .alert("Actualizare disponibilă", isPresented: Binding(
            get: { app.updateAvailable != nil },
            set: { if !$0 { app.snoozeUpdate() } })) {
            Button("Deschide release-ul") {
                if let url = URL(string: UpdateChecker.releaseURL) {
                    UIApplication.shared.open(url)
                }
                app.snoozeUpdate()
            }
            Button("Mai târziu", role: .cancel) { app.snoozeUpdate() }
        } message: {
            Text("Există AMPIPTV \(app.updateAvailable?.versionName ?? "") " +
                 "(acum ai \(app.installedVersionName)). Pe iPhone actualizarea " +
                 "se instalează prin AltStore/SideStore: descarcă AMPIPTV.ipa " +
                 "din release-ul ios-test și deschide-l cu AltStore.")
        }
        .alert("AMPIPTV", isPresented: Binding(
            get: { app.errorMessage != nil },
            set: { if !$0 { app.errorMessage = nil } })) {
            Button("OK", role: .cancel) { app.errorMessage = nil }
        } message: {
            Text(app.errorMessage ?? "")
        }
    }
}

/// Splash: logo AMPIPTV centrat pe albastru profund.
struct SplashView: View {
    var body: some View {
        ZStack {
            AppBackground()
            VStack(spacing: 18) {
                AmpLogo(markSize: 88, showWordmark: false)
                // Textul separat doar fără logo-ul-imagine (care îl conține deja).
                if !AmpLogoAsset.hasFullLogo {
                    HStack(spacing: 0) {
                        Text("AMP").foregroundStyle(Theme.textPrimary)
                        Text("IPTV").foregroundStyle(Theme.accent)
                    }
                    .font(.system(size: 38, weight: .heavy, design: .rounded))
                    .tracking(1)
                }
                ProgressView()
                    .tint(Theme.silver)
            }
        }
        .ignoresSafeArea()
    }
}

// MARK: - Activare (flux neschimbat: e-mail -> aprobare -> listă din panou)

struct ActivationView: View {
    @EnvironmentObject var app: AppState
    @State private var email = ""

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(spacing: 22) {
                    Spacer(minLength: 48)
                    AmpLogo(markSize: 76, showWordmark: false)
                    if !AmpLogoAsset.hasFullLogo {
                        HStack(spacing: 0) {
                            Text("AMP").foregroundStyle(Theme.textPrimary)
                            Text("IPTV").foregroundStyle(Theme.accent)
                        }
                        .font(.system(size: 34, weight: .heavy, design: .rounded))
                    }
                    Text("Scrie e-mailul tău. Cererea ajunge la administrator, iar după aprobare primești lista automat.")
                        .multilineTextAlignment(.center)
                        .foregroundStyle(Theme.silver)

                    AppTextField(placeholder: "E-mail", text: $email,
                                 systemImage: "envelope.fill",
                                 keyboard: .emailAddress, submitLabel: .send) {
                        app.submitEmail(email)
                    }

                    Button("Trimite cererea de activare") {
                        app.submitEmail(email)
                    }
                    .buttonStyle(PrimaryButtonStyle(
                        enabled: !email.trimmingCharacters(in: .whitespaces).isEmpty))
                    .disabled(email.trimmingCharacters(in: .whitespaces).isEmpty)

                    Text("Device ID: \(app.deviceId)")
                        .font(.footnote)
                        .foregroundStyle(Theme.silverDim)
                        .textSelection(.enabled)
                        .multilineTextAlignment(.center)
                    Spacer(minLength: 24)
                }
                .padding(.horizontal, 24)
            }
        }
    }
}

struct WaitingView: View {
    @EnvironmentObject var app: AppState
    let title: String
    let message: String

    var body: some View {
        ZStack {
            AppBackground()
            VStack(spacing: 20) {
                Spacer()
                AmpLogo(markSize: 56, wordmarkSize: 26)
                ProgressView()
                    .controlSize(.large)
                    .tint(Theme.accent)
                Text(title)
                    .font(.title2.bold())
                    .foregroundStyle(Theme.textPrimary)
                Text(message)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(Theme.silver)
                if let email = app.ownerEmail {
                    Text("Cont: \(email)")
                        .font(.subheadline)
                        .foregroundStyle(Theme.silver)
                }
                Text("Device ID: \(app.deviceId)")
                    .font(.footnote)
                    .foregroundStyle(Theme.silverDim)
                    .textSelection(.enabled)
                    .multilineTextAlignment(.center)
                Button("Verifică acum") { app.checkNow() }
                    .buttonStyle(PrimaryButtonStyle())
                Button("Schimbă e-mailul") { app.changeEmail() }
                    .foregroundStyle(Theme.silver)
                Spacer()
            }
            .padding(.horizontal, 24)
        }
    }
}

struct StatusView: View {
    let title: String
    let message: String
    var showSpinner = false

    var body: some View {
        ZStack {
            AppBackground()
            VStack(spacing: 20) {
                Spacer()
                AmpLogo(markSize: 64, showWordmark: false)
                Text(title)
                    .font(.title.bold())
                    .foregroundStyle(Theme.textPrimary)
                if showSpinner {
                    ProgressView()
                        .controlSize(.large)
                        .tint(Theme.accent)
                }
                Text(message)
                    .foregroundStyle(Theme.silver)
                    .multilineTextAlignment(.center)
                Spacer()
            }
            .padding(.horizontal, 24)
        }
    }
}

// MARK: - Shell principal: bară jos plutitoare + mini-player

struct MainTabView: View {
    @EnvironmentObject var app: AppState
    @State private var selectedTab: AppTab = .home
    @State private var showAddPlaylist = false
    @State private var homePath: [Route] = []
    @State private var catalogPath: [Route] = []
    @State private var guidePath: [Route] = []
    @State private var favoritesPath: [Route] = []
    @State private var searchPath: [Route] = []

    var body: some View {
        ZStack(alignment: .bottom) {
            AppBackground()

            ZStack {
                tabStack(path: $homePath) {
                    HomeView(showAddPlaylist: $showAddPlaylist,
                             openRoute: { homePath.append($0) })
                }
                .opacity(selectedTab == .home ? 1 : 0)
                .allowsHitTesting(selectedTab == .home)

                tabStack(path: $catalogPath) {
                    CatalogView(openRoute: { catalogPath.append($0) })
                }
                .opacity(selectedTab == .catalog ? 1 : 0)
                .allowsHitTesting(selectedTab == .catalog)

                tabStack(path: $guidePath) {
                    GuideView(openRoute: { guidePath.append($0) })
                }
                .opacity(selectedTab == .guide ? 1 : 0)
                .allowsHitTesting(selectedTab == .guide)

                tabStack(path: $favoritesPath) {
                    FavoritesView(openRoute: { favoritesPath.append($0) },
                                  goToCatalog: { selectedTab = .catalog })
                }
                .opacity(selectedTab == .favorites ? 1 : 0)
                .allowsHitTesting(selectedTab == .favorites)

                tabStack(path: $searchPath) {
                    SearchView(openRoute: { searchPath.append($0) })
                }
                .opacity(selectedTab == .search ? 1 : 0)
                .allowsHitTesting(selectedTab == .search)
            }

            VStack(spacing: 10) {
                if !isPlayerOpen {
                    MiniPlayerView(playback: app.playback) { channel in
                        openPlayer(channel)
                    }
                }
                floatingTabBar
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 10)
        }
        .onReceive(NotificationCenter.default.publisher(
            for: .ampRestorePictureInPicture)) { _ in
            if let channel = app.playback.channel {
                openPlayer(channel)
            }
        }
        .sheet(isPresented: $showAddPlaylist) {
            AddPlaylistView()
                .environmentObject(app)
        }
    }

    private func tabStack<Content: View>(
        path: Binding<[Route]>,
        @ViewBuilder content: () -> Content
    ) -> some View {
        NavigationStack(path: path) {
            content()
                .navigationDestination(for: Route.self) { route in
                    RouteDestinationView(route: route, path: path)
                }
        }
    }

    /// Mini-playerul se ascunde cât timp ecranul de redare e deschis.
    private var isPlayerOpen: Bool {
        let path: [Route]
        switch selectedTab {
        case .home: path = homePath
        case .catalog: path = catalogPath
        case .guide: path = guidePath
        case .favorites: path = favoritesPath
        case .search: path = searchPath
        }
        if case .player = path.last { return true }
        return false
    }

    /// Deschide playerul în tab-ul curent (din mini-player).
    private func openPlayer(_ channel: Channel) {
        switch selectedTab {
        case .home:
            if homePath.last != .player(channel) { homePath.append(.player(channel)) }
        case .catalog:
            if catalogPath.last != .player(channel) { catalogPath.append(.player(channel)) }
        case .guide:
            if guidePath.last != .player(channel) { guidePath.append(.player(channel)) }
        case .favorites:
            if favoritesPath.last != .player(channel) { favoritesPath.append(.player(channel)) }
        case .search:
            if searchPath.last != .player(channel) { searchPath.append(.player(channel)) }
        }
    }

    private var floatingTabBar: some View {
        HStack(spacing: 0) {
            tabButton(.home)
            tabButton(.catalog)

            Button {
                showAddPlaylist = true
            } label: {
                Image(systemName: "plus")
                    .font(.system(size: 24, weight: .bold))
                    .foregroundStyle(Theme.onAccent)
                    .frame(width: 56, height: 56)
                    .background(Circle().fill(Theme.accentGradient))
                    .overlay(Circle().stroke(Theme.silver, lineWidth: 1.5))
                    .shadow(color: Theme.accent.opacity(0.45), radius: 10, y: 3)
            }
            .buttonStyle(.plain)
            .frame(maxWidth: .infinity)
            .offset(y: -14)
            .accessibilityLabel("Adaugă playlist")

            tabButton(.guide)
            tabButton(.favorites)
            tabButton(.search)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(Theme.surface.opacity(0.96)))
        .overlay(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .stroke(Theme.silverBorder, lineWidth: 1))
        .shadow(color: Color.black.opacity(0.4), radius: 16, y: 6)
    }

    private func tabButton(_ tab: AppTab) -> some View {
        let selected = selectedTab == tab
        return Button {
            selectedTab = tab
        } label: {
            VStack(spacing: 3) {
                Image(systemName: tab.systemImage)
                    .font(.system(size: 20, weight: .semibold))
                Text(tab.title)
                    .font(.caption2.weight(selected ? .bold : .medium))
            }
            .foregroundStyle(selected ? Theme.accent : Theme.silverDim)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6)
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(selected ? Theme.accentSoft : Color.clear))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(selected ? Theme.silverBorder : Color.clear, lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tab.title)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// Destinațiile comune tuturor tab-urilor.
struct RouteDestinationView: View {
    @EnvironmentObject var app: AppState
    let route: Route
    @Binding var path: [Route]

    var body: some View {
        switch route {
        case .group(let name, let section):
            GroupChannelsView(groupName: name, section: section,
                              openRoute: { path.append($0) })
        case .player(let channel):
            PlayerView(playback: app.playback, channel: channel)
        case .mostWatched:
            MostWatchedView(openRoute: { path.append($0) })
        case .settings:
            SettingsView()
        }
    }
}

/// Padding de jos pentru conținut, ca bara plutitoare și mini-playerul
/// să nu acopere ultimele rânduri.
struct BottomBarSpacer: View {
    var body: some View {
        Color.clear.frame(height: 150)
    }
}
