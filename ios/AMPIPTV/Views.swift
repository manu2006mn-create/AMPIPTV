import SwiftUI
import UIKit

/// Rutele de navigație din fiecare tab (grup, player, ghid, setări…).
/// Ghidul TV nu mai e tab în bara de jos: se deschide din foaia +
/// („Cont și listă”) și din Setări.
enum Route: Hashable {
    case group(name: String, section: ChannelSection?)
    case player(Channel)
    case mostWatched
    case guide
    case settings
    case search
}

/// Bara de jos din mockupul aprobat: exact 4 taburi — Acasă, Canale,
/// Filme, Favorite. Căutarea e pictograma din antet, Setări/contul
/// sunt tot în antet (rotiță + profil), deci nimic nu se pierde.
enum AppTab: String, CaseIterable {
    case home, channels, movies, favorites
    var title: String {
        switch self {
        case .home: return "Acasă"
        case .channels: return "Canale"
        case .movies: return "Filme"
        case .favorites: return "Favorite"
        }
    }
    var systemImage: String {
        switch self {
        case .home: return "house.fill"
        case .channels: return "tv.fill"
        case .movies: return "film.fill"
        case .favorites: return "heart.fill"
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
        .onOpenURL { url in
            app.handleDeepLink(url)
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
            Button("Descarcă IPA") {
                if let url = URL(string: UpdateChecker.releaseURL) {
                    UIApplication.shared.open(url)
                }
                app.snoozeUpdate()
            }
            Button("Mai târziu", role: .cancel) { app.snoozeUpdate() }
        } message: {
            Text("Există AMPIPTV \(app.updateAvailable?.versionName ?? "") " +
                 "(acum ai \(app.installedVersionName)). Pe iPhone actualizarea " +
                 "se instalează fără cablu cu SideStore: descarcă " +
                 "AMPIPTV.ipa pe iPhone, apoi în SideStore apasă + și " +
                 "alege fișierul (Wi-Fi + VPN local pornit). Fără " +
                 "SideStore, importă-l în iloader de pe PC.")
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

/// Splash: logo AMPIPTV centrat pe albastru-negru.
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

// MARK: - Activare (flux neschimbat: doar e-mail -> aprobare -> listă din panou)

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

// MARK: - Shell principal: bară jos plutitoare pastilă + mini-player

struct MainTabView: View {
    @EnvironmentObject var app: AppState
    @State private var selectedTab: AppTab = .home
    @State private var showAccountSheet = false
    /// Rută cerută din foaia „Cont și listă”, împinsă după închiderea ei
    /// (împingerea în timpul foii deschise intră în conflict cu ea).
    @State private var pendingRoute: Route?
    @State private var homePath: [Route] = []
    @State private var channelsPath: [Route] = []
    @State private var moviesPath: [Route] = []
    @State private var favoritesPath: [Route] = []

    var body: some View {
        ZStack(alignment: .bottom) {
            AppBackground()

            ZStack {
                tabStack(path: $homePath) {
                    HomeView(openRoute: { homePath.append($0) },
                             goToChannels: { selectedTab = .channels },
                             goToMovies: { selectedTab = .movies },
                             openAccount: { showAccountSheet = true })
                }
                .opacity(selectedTab == .home ? 1 : 0)
                .allowsHitTesting(selectedTab == .home)
                tabStack(path: $channelsPath) {
                    CatalogView(title: "Canale", allowedSections: [.live],
                                openRoute: { channelsPath.append($0) },
                                openAccount: { showAccountSheet = true })
                }
                .opacity(selectedTab == .channels ? 1 : 0)
                .allowsHitTesting(selectedTab == .channels)
                tabStack(path: $moviesPath) {
                    CatalogView(title: "Filme",
                                allowedSections: [.movies, .series],
                                openRoute: { moviesPath.append($0) },
                                openAccount: { showAccountSheet = true })
                }
                .opacity(selectedTab == .movies ? 1 : 0)
                .allowsHitTesting(selectedTab == .movies)
                tabStack(path: $favoritesPath) {
                    FavoritesView(openRoute: { favoritesPath.append($0) },
                                  goToCatalog: { selectedTab = .channels },
                                  openAccount: { showAccountSheet = true })
                }
                .opacity(selectedTab == .favorites ? 1 : 0)
                .allowsHitTesting(selectedTab == .favorites)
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
        .onAppear { applyPendingWidgetDestination() }
        .onChange(of: app.pendingWidgetDestination) { _ in
            applyPendingWidgetDestination()
        }
        .onChange(of: app.channels.count) { _ in
            applyPendingWidgetDestination()
        }
        .onReceive(NotificationCenter.default.publisher(
            for: .ampRestorePictureInPicture)) { _ in
            // PiP cere revenirea în aplicație: redeschidem ecranul
            // canalului redat (dacă nu suntem deja în player).
            if !isPlayerOpen, let channel = app.playback.channel {
                openPlayer(channel)
            }
        }
        .sheet(isPresented: $showAccountSheet, onDismiss: {
            if let route = pendingRoute {
                pendingRoute = nil
                appendToCurrentTab(route)
            }
        }) {
            AccountListSheet(
                openRoute: { route in
                    pendingRoute = route
                    showAccountSheet = false
                })
                .environmentObject(app)
        }
    }

    /// Aplică destinația din widget o singură dată. Muzică și
    /// Continuă vizionarea așteaptă lista, ca să poată găsi grupul /
    /// ultimul canal; restul deschid direct tabul cerut, de la rădăcină.
    private func applyPendingWidgetDestination() {
        guard let destination = app.pendingWidgetDestination else { return }
        if (destination == .music || destination == .continueWatching),
           app.channels.isEmpty {
            return
        }
        app.pendingWidgetDestination = nil
        showAccountSheet = false
        switch destination {
        case .home:
            selectedTab = .home
            homePath = []
        case .live:
            selectedTab = .channels
            channelsPath = []
        case .music:
            selectedTab = .channels
            if let group = musicGroup {
                channelsPath = [.group(name: group.name, section: .live)]
            } else {
                channelsPath = []
            }
        case .movies:
            selectedTab = .movies
            moviesPath = []
        case .favorites:
            selectedTab = .favorites
            favoritesPath = []
        case .continueWatching:
            selectedTab = .home
            if let channel = app.playback.channel
                ?? app.mostWatched(limit: 1).first {
                homePath = [.player(channel)]
            } else {
                homePath = []
            }
        }
    }

    private var musicGroup: ChannelGroup? {
        let groups = app.groups(in: .live)
        let exact = ["Muzică & Radio", "Muzica & Radio", "Muzică", "Muzica"]
        if let group = groups.first(where: { exact.contains($0.name) }) {
            return group
        }
        return groups.first {
            ChannelOrdering.normalized($0.name).contains("muzic")
        }
    }

    private func tabStack<Content: View>(
        path: Binding<[Route]>,
        @ViewBuilder content: () -> Content
    ) -> some View {
        NavigationStack(path: path) {
            content()
                .navigationDestination(for: Route.self) { route in
                    RouteDestinationView(route: route, path: path,
                        openAccount: { showAccountSheet = true })
                }
        }
    }

    private var currentPath: [Route] {
        switch selectedTab {
        case .home: return homePath
        case .channels: return channelsPath
        case .favorites: return favoritesPath
        case .movies: return moviesPath
        }
    }

    private func appendToCurrentTab(_ route: Route) {
        switch selectedTab {
        case .home: homePath.append(route)
        case .channels: channelsPath.append(route)
        case .favorites: favoritesPath.append(route)
        case .movies: moviesPath.append(route)
        }
    }

    /// Mini-playerul se ascunde cât timp ecranul de redare e deschis.
    private var isPlayerOpen: Bool {
        if case .player = currentPath.last { return true }
        return false
    }

    /// Deschide playerul în tab-ul curent (din mini-player / PiP).
    private func openPlayer(_ channel: Channel) {
        if currentPath.last != .player(channel) {
            appendToCurrentTab(.player(channel))
        }
    }

    /// Bara jos plutitoare, pastilă închisă: Acasă, Catalog, + mare
    /// circular central, Favorite, Căutare. Activul e pastilă mai
    /// închisă, cu icon accent și text alb.
    private var floatingTabBar: some View {
        HStack(spacing: 0) {
            tabButton(.home)
            tabButton(.channels)
            tabButton(.movies)


            tabButton(.favorites)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 32, style: .continuous)
                .fill(LinearGradient(
                    colors: [Theme.pill.opacity(0.98),
                             Theme.surfaceDeep.opacity(0.97)],
                    startPoint: .top, endPoint: .bottom)))
        .overlay(
            RoundedRectangle(cornerRadius: 32, style: .continuous)
                .stroke(LinearGradient(
                    colors: [Theme.silver.opacity(0.45),
                              Theme.accent.opacity(0.15)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing), lineWidth: 1))
        .shadow(color: Color.black.opacity(0.55), radius: 18, y: 8)
        .shadow(color: Theme.accent.opacity(0.14), radius: 20, y: 2)
    }

    private func tabButton(_ tab: AppTab) -> some View {
        let selected = selectedTab == tab
        return Button {
            selectedTab = tab
        } label: {
            VStack(spacing: 3) {
                Image(systemName: tab.systemImage)
                    .font(.system(size: 20, weight: .semibold))
                    .foregroundStyle(selected ? .white : Theme.silverDim)
                Text(tab.title)
                    .font(.caption2.weight(selected ? .bold : .medium))
                    .foregroundStyle(selected ? .white : Theme.silverDim)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 7)
            .background(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .fill(selected
                          ? LinearGradient(
                            colors: [Color(red: 0.10, green: 0.62, blue: 1.0),
                                     Color(red: 0.03, green: 0.32, blue: 0.92)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing)
                          : LinearGradient(colors: [.clear, .clear],
                                           startPoint: .top,
                                           endPoint: .bottom)))
            .shadow(color: selected ? Theme.accent.opacity(0.5) : .clear,
                    radius: 10, y: 3)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tab.title)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// Foaia butonului + central: „Cont și listă”, doar lucruri reale.
/// Fără adăugare playlist, fără Xtream, fără cod TV, fără Premium:
/// activarea rămâne doar prin e-mail, lista vine din panou.
struct AccountListSheet: View {
    @EnvironmentObject var app: AppState
    @Environment(\.dismiss) private var dismiss
    let openRoute: (Route) -> Void

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    HStack {
                        ScreenTitle(title: "Cont și listă")
                        Spacer()
                        Button {
                            dismiss()
                        } label: {
                            Image(systemName: "xmark")
                                .font(.footnote.weight(.bold))
                                .foregroundStyle(Theme.silver)
                                .frame(width: 34, height: 34)
                                .background(Circle().fill(Theme.pill))
                                .overlay(Circle().stroke(Theme.silverBorder,
                                                         lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Închide")
                    }

                    VStack(spacing: 0) {
                        infoRow(icon: "envelope.fill", title: "E-mail cont",
                                value: app.ownerEmail ?? "—")
                        infoRow(icon: "list.bullet.rectangle.fill",
                                title: "Lista afișată",
                                value: app.isCustomPlaylist
                                    ? "Playlist personalizat"
                                    : "Lista din panou")
                        infoRow(icon: "tv.fill", title: "Canale",
                                value: "\(app.channels.count)")
                    }

                    VStack(spacing: 0) {
                        actionRow(icon: "arrow.clockwise",
                                  title: "Reîmprospătează lista",
                                  showSpinner: app.isRefreshing) {
                            Task { await app.refreshFromServer() }
                        }
                        actionRow(icon: "calendar.badge.clock",
                                  title: "Ghid TV") {
                            openRoute(.guide)
                        }
                        actionRow(icon: "gearshape.fill", title: "Setări") {
                            openRoute(.settings)
                        }
                    }
                }
                .padding(20)
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func infoRow(icon: String, title: String, value: String) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundStyle(Theme.accent)
                .frame(width: 30)
            Text(title)
                .font(.body)
                .foregroundStyle(Theme.silver)
            Spacer(minLength: 8)
            Text(value)
                .font(.body.weight(.semibold))
                .foregroundStyle(Theme.textPrimary)
                .lineLimit(1)
                .multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 13)
        .overlay(alignment: .bottom) {
            Rectangle().fill(Theme.hairline).frame(height: 0.5)
        }
    }

    private func actionRow(icon: String, title: String,
                           showSpinner: Bool = false,
                           action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: icon)
                    .font(.title3)
                    .foregroundStyle(Theme.accent)
                    .frame(width: 30)
                Text(title)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: 8)
                if showSpinner {
                    ProgressView().tint(Theme.accent)
                } else {
                    Image(systemName: "chevron.right")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Theme.silverDim)
                }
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

/// Destinațiile comune tuturor tab-urilor.
struct RouteDestinationView: View {
    @EnvironmentObject var app: AppState
    let route: Route
    @Binding var path: [Route]
    var openAccount: () -> Void = {}

    var body: some View {
        switch route {
        case .group(let name, let section):
            GroupChannelsView(groupName: name, section: section,
                              openRoute: { path.append($0) })
        case .player(let channel):
            PlayerView(playback: app.playback, channel: channel)
        case .mostWatched:
            MostWatchedView(openRoute: { path.append($0) })
        case .guide:
            GuideView(openRoute: { path.append($0) })
        case .settings:
            SettingsView(openRoute: { path.append($0) })
        case .search:
            SearchView(openRoute: { path.append($0) },
                       openAccount: openAccount)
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
