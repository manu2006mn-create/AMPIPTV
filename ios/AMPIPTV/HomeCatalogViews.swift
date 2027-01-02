import SwiftUI

// MARK: - Acasă

/// Acasă din mockupul aprobat de Manu (2027-01-02): antet AMPIPTV +
/// căutare/setări/cont, salut, card mare „Continuă vizionarea”,
/// chips Live / Filme / Desene / Muzică, listă scurtă „Canale live”
/// cu logo, program, bară EPG și insignă LIVE. Filmele populare
/// rămân dedesubt, la scroll; grupurile complete sunt în taburile
/// Canale/Filme, căutarea în antet.
struct HomeView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let goToChannels: () -> Void
    let goToMovies: () -> Void
    let openAccount: () -> Void
    @State private var selectedChip = "Live"

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    TopBar(isRefreshing: app.isRefreshing,
                           onRefresh: {
                               Task { await app.refreshFromServer() }
                           },
                           onSettings: { openRoute(.settings) },
                           onAccount: openAccount,
                           onSearch: { openRoute(.search) })
                    greeting
                    continueCard
                    chips
                    liveSection
                    moviesSection
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
            .refreshable { await app.refreshFromServer(silent: true) }
        }
        .navigationBarHidden(true)
    }

    private var greeting: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(Self.todayLabel())
                .font(.caption.weight(.semibold))
                .foregroundStyle(Theme.accent)
            Text(Self.greetingText())
                .font(.system(size: 32, weight: .bold))
                .foregroundStyle(Theme.textPrimary)
            Text("Ce vrei să urmărești astăzi?")
                .font(.subheadline)
                .foregroundStyle(Theme.silver)
        }
    }

    private static func greetingText() -> String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5..<12: return "Bună dimineața"
        case 12..<18: return "Bună ziua"
        default: return "Bună seara"
        }
    }

    private static func todayLabel() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "ro")
        f.dateFormat = "EEEE, d MMMM"
        return f.string(from: Date()).capitalized
    }

    private var continueChannel: Channel? {
        if let current = app.playback.channel { return current }
        if app.hasWatchHistory, let first = app.mostWatched(limit: 1).first {
            return first
        }
        return app.channels.first { $0.section == .movies && $0.logo != nil }
            ?? app.channels.first
    }

    @ViewBuilder
    private var continueCard: some View {
        if let channel = continueChannel {
            Button { openRoute(.player(channel)) } label: {
                ZStack(alignment: .bottomLeading) {
                    AsyncImage(
                        url: channel.logo.flatMap(URL.init(string:))) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFill()
                        } else {
                            LinearGradient(
                                colors: [Theme.surface, Theme.surfaceDeep],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 190,
                           maxHeight: 190)
                    .clipped()
                    LinearGradient(
                        colors: [.clear, Color.black.opacity(0.88)],
                        startPoint: .center, endPoint: .bottom)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(app.hasWatchHistory || app.playback.channel != nil
                             ? "Continuă vizionarea" : "Începe vizionarea")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Theme.silver)
                        Text(channel.name)
                            .font(.title2.bold())
                            .foregroundStyle(.white)
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                        Text(continueSubtitle(for: channel))
                            .font(.caption)
                            .foregroundStyle(Theme.silver)
                            .lineLimit(1)
                        if let record = Store.shared.resumeRecord(
                            forKey: channel.favoriteKey) {
                            ThinProgressBar(value: record.progress, height: 5)
                            Text("Ai rămas la \(Int(record.progress * 100))%")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(Theme.accent)
                        } else if let programme = app.nowProgramme(for: channel) {
                            ThinProgressBar(
                                value: programme.progress(Date()), height: 4)
                        }
                    }
                    .padding(16)
                    .padding(.trailing, 64)
                    VStack {
                        Spacer()
                        HStack {
                            Spacer()
                            Image(systemName: "play.fill")
                                .font(.system(size: 18, weight: .bold))
                                .foregroundStyle(.white)
                                .frame(width: 48, height: 48)
                                .background(Circle().fill(
                                    Color.black.opacity(0.45)))
                                .overlay(Circle().stroke(
                                    Theme.silverBorder, lineWidth: 1))
                        }
                    }
                    .padding(16)
                }
                .frame(height: 190)
                .clipShape(RoundedRectangle(cornerRadius: 20,
                                            style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 20,
                                          style: .continuous)
                    .stroke(LinearGradient(
                        colors: [Theme.silver.opacity(0.5),
                                  Theme.accent.opacity(0.2)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing), lineWidth: 1))
                .shadow(color: Color.black.opacity(0.5), radius: 18, y: 9)
                .shadow(color: Theme.accent.opacity(0.16), radius: 22, y: 2)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Continuă vizionarea \(channel.name)")
        }
    }

    private func continueSubtitle(for channel: Channel) -> String {
        if let programme = app.nowProgramme(for: channel) {
            return "\(programme.title) · \(EpgRemaining.label(stop: programme.stop))"
        }
        return "\(channel.group) · \(channel.section.title)"
    }

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                chip("Live", "dot.radiowaves.left.and.right") {
                    goToChannels()
                }
                chip("Filme", "film") { goToMovies() }
                chip("Desene", "play.rectangle") {
                    openGroupIfExists(["Desene Animate", "Desene"])
                }
                chip("Muzică", "music.note") {
                    openGroupIfExists(["Muzică & Radio", "Muzica", "Muzică"])
                }
            }
            .padding(.vertical, 2)
        }
    }

    private func chip(_ title: String, _ icon: String,
                      action: @escaping () -> Void) -> some View {
        let selected = selectedChip == title
        return Button {
            selectedChip = title
            action()
        } label: {
            Label(title, systemImage: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(selected ? .white : Theme.silver)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(Capsule().fill(selected
                    ? LinearGradient(
                        colors: [Color(red: 0.10, green: 0.62, blue: 1.0),
                                 Color(red: 0.03, green: 0.32, blue: 0.92)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)
                    : LinearGradient(
                        colors: [Theme.surface, Theme.surfaceMuted],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing)))
                .overlay(Capsule().stroke(
                    selected ? Theme.silver.opacity(0.55)
                        : Theme.silverBorder, lineWidth: 1))
                .shadow(color: selected
                        ? Theme.accent.opacity(0.45) : .clear,
                        radius: 10, y: 3)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }

    private func openGroupIfExists(_ names: [String]) {
        if let group = app.groups().first(where: { names.contains($0.name) }) {
            openRoute(.group(name: group.name, section: nil))
        } else {
            goToChannels()
        }
    }

    private var liveChannels: [Channel] {
        var seen = Set<String>()
        var result: [Channel] = []
        for channel in app.mostWatched(limit: 20)
        where channel.section == .live {
            if seen.insert(channel.favoriteKey).inserted {
                result.append(channel)
            }
        }
        for channel in app.channels where channel.section == .live {
            if result.count >= 4 { break }
            if seen.insert(channel.favoriteKey).inserted {
                result.append(channel)
            }
        }
        return Array(result.prefix(4))
    }

    private var liveSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Canale live")
                    .font(.title3.bold())
                    .foregroundStyle(Theme.textPrimary)
                Spacer()
                Button("Vezi tot") { goToChannels() }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Theme.accent)
            }
            if liveChannels.isEmpty {
                Text("Lista este goală deocamdată. Trage în jos pentru reîmprospătare.")
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
            } else {
                VStack(spacing: 10) {
                    ForEach(liveChannels) { channel in
                        LiveChannelCard(channel: channel) {
                            openRoute(.player(channel))
                        }
                    }
                }
            }
        }
    }

    private var moviesSection: some View {
        let items = Array(app.channels.filter { $0.section == .movies }
            .prefix(15))
        return Group {
            if !items.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Filme")
                            .font(.title3.bold())
                            .foregroundStyle(Theme.textPrimary)
                        Spacer()
                        Button("Vezi tot") { goToMovies() }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Theme.accent)
                    }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(alignment: .top, spacing: 12) {
                            ForEach(items) { channel in
                                Button { openRoute(.player(channel)) } label: {
                                    VStack(alignment: .leading, spacing: 6) {
                                        AsyncImage(
                                            url: channel.logo
                                                .flatMap(URL.init(string:))) { phase in
                                            if let image = phase.image {
                                                image.resizable().scaledToFill()
                                            } else {
                                                ZStack {
                                                    Theme.surfaceDeep
                                                    Image(systemName: "film")
                                                        .foregroundStyle(Theme.silver)
                                                }
                                            }
                                        }
                                        .frame(width: 104, height: 150)
                                        .clipped()
                                        .clipShape(RoundedRectangle(
                                            cornerRadius: 12))
                                        .overlay(alignment: .bottom) {
                                            if let record = Store.shared
                                                .resumeRecord(
                                                    forKey: channel.favoriteKey) {
                                                ThinProgressBar(
                                                    value: record.progress,
                                                    height: 5)
                                                    .padding(6)
                                            }
                                        }
                                        .overlay(RoundedRectangle(
                                            cornerRadius: 12)
                                            .stroke(Theme.silverBorder,
                                                    lineWidth: 1))
                                        .shadow(color: Color.black.opacity(0.45),
                                                radius: 10, y: 5)
                                        Text(channel.name)
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(Theme.textPrimary)
                                            .lineLimit(2)
                                            .multilineTextAlignment(.leading)
                                        Text(channel.group)
                                            .font(.caption2)
                                            .foregroundStyle(Theme.silverDim)
                                            .lineLimit(1)
                                    }
                                    .frame(width: 104, alignment: .leading)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.vertical, 2)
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
    let title: String
    let allowedSections: [ChannelSection]
    let openRoute: (Route) -> Void
    let openAccount: () -> Void
    @State private var section: ChannelSection
    @State private var searchText = ""

    init(title: String, allowedSections: [ChannelSection],
         openRoute: @escaping (Route) -> Void,
         openAccount: @escaping () -> Void) {
        self.title = title
        self.allowedSections = allowedSections
        self.openRoute = openRoute
        self.openAccount = openAccount
        _section = State(initialValue: allowedSections.first ?? .live)
    }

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
                           onAccount: openAccount,
                           onSearch: { openRoute(.search) })
                    ScreenTitle(title: title)
                    sectionTabs
                    AppTextField(placeholder: "Caută un grup", text: $searchText)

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
            ForEach(allowedSections, id: \.self) { item in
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

    private var isPosterGroup: Bool {
        section == .movies
            || channels.contains { $0.section == .movies }
            || ["Filme", "Desene Animate", "Desene"].contains(groupName)
    }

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
                    } else if isPosterGroup {
                        // Perete de postere 3D pentru Filme/Desene.
                        LazyVGrid(
                            columns: [GridItem(.flexible(), spacing: 14),
                                      GridItem(.flexible(), spacing: 14),
                                      GridItem(.flexible(), spacing: 14)],
                            spacing: 18) {
                            ForEach(channels) { channel in
                                PosterCard(channel: channel) {
                                    openRoute(.player(channel))
                                }
                            }
                        }
                        .padding(.top, 4)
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

/// Card poster 3D pentru peretele Filme/Desene: poster mare,
/// adâncime de sticlă, titlu sub poster, progres Continuă vizionarea,
/// inimă de favorite.
struct PosterCard: View {
    @EnvironmentObject var app: AppState
    let channel: Channel
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 7) {
                ZStack(alignment: .topTrailing) {
                    AsyncImage(url: channel.logo.flatMap(URL.init(string:))) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFill()
                        } else {
                            ZStack {
                                LinearGradient(
                                    colors: [Theme.surface, Theme.surfaceDeep],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing)
                                Image(systemName: "film")
                                    .font(.title)
                                    .foregroundStyle(Theme.silver)
                            }
                        }
                    }
                    .aspectRatio(2 / 3, contentMode: .fit)
                    .clipped()
                    .clipShape(RoundedRectangle(cornerRadius: 14,
                                                style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 14,
                                              style: .continuous)
                        .stroke(LinearGradient(
                            colors: [Theme.silver.opacity(0.55),
                                     Theme.accent.opacity(0.2)],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing), lineWidth: 1))
                    .overlay(alignment: .bottom) {
                        if let record = Store.shared.resumeRecord(
                            forKey: channel.favoriteKey) {
                            ThinProgressBar(value: record.progress, height: 5)
                                .padding(7)
                        }
                    }
                    .shadow(color: Color.black.opacity(0.55), radius: 12, y: 6)
                    .shadow(color: Theme.accent.opacity(0.14), radius: 14, y: 2)
                    if app.isFavorite(channel) {
                        Image(systemName: "heart.fill")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(.white)
                            .padding(6)
                            .background(Circle().fill(Theme.accent.opacity(0.85)))
                            .padding(6)
                    }
                }
                Text(channel.name)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                if let record = Store.shared.resumeRecord(
                    forKey: channel.favoriteKey) {
                    Text("Continuă · \(Int(record.progress * 100))%")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(Theme.accent)
                        .lineLimit(1)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(channel.name)
    }
}
