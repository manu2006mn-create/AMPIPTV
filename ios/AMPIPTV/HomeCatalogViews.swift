import SwiftUI

// MARK: - Acasă

/// Acasă ca în poze: bară sus (logo + pastilă), pastilă lată cu lista,
/// ilustrație mare TV cu play în gradient albastru-argintiu, titlu,
/// subtitlu, buton mare „Începe vizionarea”, spațiu generos; dedesubt,
/// la scroll, Cele mai vizionate/Recomandate + Grupuri (funcții păstrate).
struct HomeView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let goToCatalog: () -> Void
    let openAccount: () -> Void

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    TopBar(isRefreshing: app.isRefreshing,
                           onRefresh: {
                               Task { await app.refreshFromServer() }
                           },
                           onSettings: { openRoute(.settings) },
                           onAccount: openAccount)
                    playlistSelector
                    hero
                    mostWatchedSection
                    groupsSection
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
            .refreshable { await app.refreshFromServer(silent: true) }
        }
        .navigationBarHidden(true)
    }

    /// Pastilă lată „Lista: Lista din panou”, fără URL brut. Meniul are
    /// doar comutarea panou / playlist personalizat deja salvat și
    /// revenirea la panou; fără „Adaugă playlist”.
    private var playlistSelector: some View {
        Menu {
            Button {
                app.usePanelPlaylist()
            } label: {
                Label("Lista din panou",
                      systemImage: app.isCustomPlaylist
                          ? "list.bullet.rectangle" : "checkmark.circle.fill")
            }
            if app.hasCustomPlaylist {
                Button {
                    app.useCustomPlaylist()
                } label: {
                    Label("Playlist personalizat",
                          systemImage: app.isCustomPlaylist
                              ? "checkmark.circle.fill" : "list.bullet.rectangle")
                }
            }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "list.bullet.rectangle.fill")
                    .foregroundStyle(Theme.accent)
                Text(app.isCustomPlaylist
                     ? "Lista: Playlist personalizat"
                     : "Lista: Lista din panou")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(1)
                Spacer(minLength: 0)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Theme.silverDim)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .background(Capsule().fill(Theme.surfaceMuted))
            .overlay(Capsule().stroke(Theme.silverBorder, lineWidth: 1))
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var hero: some View {
        VStack(spacing: 20) {
            HeroTVIllustration()
                .padding(.top, 12)
            Text("Toate canalele tale preferate într-o singură aplicație")
                .font(.title2.bold())
                .foregroundStyle(Theme.textPrimary)
                .multilineTextAlignment(.center)
            Text("Răsfoiește canalele preferate și descoperă conținut nou.")
                .font(.subheadline)
                .foregroundStyle(Theme.silver)
                .multilineTextAlignment(.center)
            Button("Începe vizionarea") { goToCatalog() }
                .buttonStyle(PrimaryButtonStyle())
                .padding(.top, 4)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 8)
        .padding(.bottom, 24)
    }

    private var mostWatchedSection: some View {
        let channels = app.mostWatched()
        return VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                Text(app.hasWatchHistory ? "Cele mai vizionate" : "Recomandate")
                    .font(.title3.bold())
                    .foregroundStyle(Theme.textPrimary)
                Spacer()
                if !channels.isEmpty {
                    Button("Vezi tot") { openRoute(.mostWatched) }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.accent)
                }
            }

            if channels.isEmpty {
                Text("Lista este goală deocamdată. Trage în jos pentru reîmprospătare.")
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(channels) { channel in
                            Button {
                                openRoute(.player(channel))
                            } label: {
                                VStack(alignment: .leading, spacing: 10) {
                                    ChannelLogo(channel: channel, size: 64)
                                    Text(channel.name)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Theme.textPrimary)
                                        .lineLimit(2)
                                        .multilineTextAlignment(.leading)
                                    if app.hasWatchHistory {
                                        Text(watchLabel(for: channel))
                                            .font(.caption)
                                            .foregroundStyle(Theme.silverDim)
                                            .lineLimit(1)
                                    }
                                    Spacer(minLength: 0)
                                }
                                .padding(14)
                                .frame(width: 150, height: 168, alignment: .topLeading)
                                .background(
                                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                                        .fill(Theme.surfaceMuted))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                                        .stroke(Theme.silverBorder, lineWidth: 1))
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
        }
    }

    private func watchLabel(for channel: Channel) -> String {
        let count = app.playCount(for: channel)
        return count == 1 ? "Vizionat o dată" : "Vizionat de \(count) ori"
    }

    private var groupsSection: some View {
        let groups = app.groups()
        return VStack(alignment: .leading, spacing: 8) {
            Text("Grupuri de canale")
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
            if groups.isEmpty {
                Text("Niciun grup încă.")
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
            } else {
                LazyVStack(spacing: 0) {
                    ForEach(groups) { group in
                        GroupRow(group: group) {
                            openRoute(.group(name: group.name, section: nil))
                        }
                    }
                }
            }
        }
    }
}

/// Ilustrație mare TV cu play, desenată cu SwiftUI shapes + logo AMPIPTV,
/// în gradient albastru-argintiu (ca poza, fără roz).
struct HeroTVIllustration: View {
    var body: some View {
        ZStack {
            // Halouri decorative albastru-argintiu.
            Circle()
                .fill(Theme.accent.opacity(0.16))
                .frame(width: 230, height: 230)
                .offset(x: -70, y: -30)
            Circle()
                .fill(Theme.silver.opacity(0.10))
                .frame(width: 180, height: 180)
                .offset(x: 90, y: 50)

            VStack(spacing: 0) {
                // Antene.
                HStack(spacing: 46) {
                    Capsule()
                        .fill(Theme.silverDim)
                        .frame(width: 4, height: 44)
                        .rotationEffect(.degrees(-24))
                    Capsule()
                        .fill(Theme.silverDim)
                        .frame(width: 4, height: 44)
                        .rotationEffect(.degrees(24))
                }
                .offset(y: 10)

                // Ecranul TV.
                ZStack {
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .fill(LinearGradient(
                            colors: [Theme.surface, Theme.surfaceDeep],
                            startPoint: .topLeading, endPoint: .bottomTrailing))
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .stroke(Theme.accentGradient, lineWidth: 3)
                    // Buton play central.
                    ZStack {
                        Circle()
                            .fill(Theme.accentGradient)
                            .frame(width: 76, height: 76)
                            .shadow(color: Theme.accent.opacity(0.5),
                                    radius: 14, y: 4)
                        Image(systemName: "play.fill")
                            .font(.system(size: 32, weight: .bold))
                            .foregroundStyle(Theme.onAccent)
                            .offset(x: 3)
                    }
                    // Logo AMPIPTV în colțul ecranului.
                    VStack {
                        HStack {
                            AmpLogo(markSize: 20, wordmarkSize: 13)
                            Spacer()
                        }
                        Spacer()
                    }
                    .padding(14)
                }
                .frame(width: 270, height: 176)

                // Piciorul TV-ului.
                Capsule()
                    .fill(Theme.silverDim)
                    .frame(width: 10, height: 22)
                Capsule()
                    .fill(Theme.silver.opacity(0.7))
                    .frame(width: 110, height: 8)
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityHidden(true)
    }
}

/// „Vezi tot” pentru Cele mai vizionate / Recomandate.
struct MostWatchedView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    BackHeader(
                        title: app.hasWatchHistory
                            ? "Cele mai vizionate" : "Recomandate") {
                        HeaderPill {
                            Button {
                                Task { await app.refreshFromServer() }
                            } label: {
                                if app.isRefreshing {
                                    ProgressView()
                                        .tint(Theme.silver)
                                        .frame(width: 20, height: 20)
                                } else {
                                    Image(systemName: "arrow.clockwise")
                                        .font(.system(size: 17, weight: .semibold))
                                }
                            }
                            .accessibilityLabel("Reîmprospătează lista")
                            Button {
                                openRoute(.settings)
                            } label: {
                                Image(systemName: "gearshape.fill")
                                    .font(.system(size: 17, weight: .semibold))
                            }
                            .accessibilityLabel("Setări")
                        }
                    }
                    LazyVStack(spacing: 0) {
                        ForEach(app.mostWatched(limit: 100)) { channel in
                            ChannelRow(channel: channel) {
                                openRoute(.player(channel))
                            }
                        }
                    }
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
        }
        .navigationBarHidden(true)
    }
}

// MARK: - Catalog

/// Catalog ca în poze: bară sus, titlu mare, tab „Canale” accent
/// subliniat (Filme/Seriale rămân tab-uri), câmp pastilă „Numele
/// grupului”, grupuri rânduri simple plate.
struct CatalogView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let openAccount: () -> Void
    @State private var section: ChannelSection = .live
    @State private var searchText = ""

    private var visibleGroups: [ChannelGroup] {
        let groups = app.groups(in: section)
        guard !searchText.isEmpty else { return groups }
        return groups.filter {
            $0.name.localizedCaseInsensitiveContains(searchText)
        }
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    TopBar(isRefreshing: app.isRefreshing,
                           onRefresh: {
                               Task { await app.refreshFromServer() }
                           },
                           onSettings: { openRoute(.settings) },
                           onAccount: openAccount)
                    ScreenTitle(title: "Catalog")
                    sectionTabs
                    AppTextField(placeholder: "Numele grupului", text: $searchText)

                    if visibleGroups.isEmpty {
                        EmptyStateView(
                            systemImage: "folder",
                            title: searchText.isEmpty
                                ? "Niciun grup aici" : "Niciun grup găsit",
                            message: searchText.isEmpty
                                ? "În această secțiune nu sunt canale în lista ta."
                                : "Încearcă alt nume de grup.")
                    } else {
                        LazyVStack(spacing: 0) {
                            ForEach(visibleGroups) { group in
                                GroupRow(group: group) {
                                    openRoute(.group(name: group.name, section: section))
                                }
                            }
                        }
                    }
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
        }
        .navigationBarHidden(true)
    }

    private var sectionTabs: some View {
        HStack(spacing: 26) {
            ForEach(ChannelSection.allCases, id: \.self) { item in
                UnderlineTab(title: item == .live ? "Canale" : item.title,
                             selected: section == item) {
                    section = item
                }
            }
            Spacer()
        }
    }
}

// MARK: - Canalele unui grup

/// Lista unui grup ca în poze: antet propriu cu înapoi circular stânga,
/// titlul grupului centrat, pastilă dreapta cu reîmprospătare + setări
/// (acțiuni reale), căutare pastilă sub antet, rânduri înalte plate.
struct GroupChannelsView: View {
    @EnvironmentObject var app: AppState
    let groupName: String
    let section: ChannelSection?
    let openRoute: (Route) -> Void
    @State private var searchText = ""

    private var channels: [Channel] {
        let all = app.channels(inGroup: groupName, section: section)
        guard !searchText.isEmpty else { return all }
        return all.filter { $0.name.localizedCaseInsensitiveContains(searchText) }
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    BackHeader(title: groupName) {
                        HeaderPill {
                            Button {
                                Task { await app.refreshFromServer() }
                            } label: {
                                if app.isRefreshing {
                                    ProgressView()
                                        .tint(Theme.silver)
                                        .frame(width: 20, height: 20)
                                } else {
                                    Image(systemName: "arrow.clockwise")
                                        .font(.system(size: 17, weight: .semibold))
                                }
                            }
                            .accessibilityLabel("Reîmprospătează lista")
                            Button {
                                openRoute(.settings)
                            } label: {
                                Image(systemName: "gearshape.fill")
                                    .font(.system(size: 17, weight: .semibold))
                            }
                            .accessibilityLabel("Setări")
                        }
                    }
                    AppTextField(placeholder: "Caută în grup", text: $searchText)
                    if channels.isEmpty {
                        EmptyStateView(
                            systemImage: "tv.slash",
                            title: "Niciun canal",
                            message: searchText.isEmpty
                                ? "Grupul este gol."
                                : "Niciun canal cu acest nume în grup.")
                    } else {
                        LazyVStack(spacing: 0) {
                            ForEach(channels) { channel in
                                ChannelRow(channel: channel, showGroup: false) {
                                    openRoute(.player(channel))
                                }
                            }
                        }
                    }
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
        }
        .navigationBarHidden(true)
    }
}
