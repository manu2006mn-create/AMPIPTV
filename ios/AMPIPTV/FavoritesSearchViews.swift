import SwiftUI

// MARK: - Favorite

/// Favorite ca în poze: bară sus, titlu, „Canale (N)” accent subliniat;
/// gol = ilustrație mare folder gradient albastru-argintiu cu stea albă
/// + text centrat; cu favorite = rânduri plate.
struct FavoritesView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let goToCatalog: () -> Void
    let openAccount: () -> Void

    var body: some View {
        let favorites = app.favoriteChannels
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
                    ScreenTitle(title: "Favorite")
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Canale (\(favorites.count))")
                            .font(.headline.bold())
                            .foregroundStyle(Theme.accent)
                        RoundedRectangle(cornerRadius: 2, style: .continuous)
                            .fill(Theme.accent)
                            .frame(width: 64, height: 3)
                    }

                    if favorites.isEmpty {
                        VStack(spacing: 18) {
                            FavoritesEmptyIllustration()
                                .padding(.top, 36)
                            Text("Nu ai favorite încă")
                                .font(.title3.bold())
                                .foregroundStyle(Theme.textPrimary)
                                .multilineTextAlignment(.center)
                            Text("Apasă inima de lângă un canal ca să-l găsești aici, la îndemână.")
                                .font(.subheadline)
                                .foregroundStyle(Theme.silver)
                                .multilineTextAlignment(.center)
                            Button("Descoperă canale") { goToCatalog() }
                                .buttonStyle(PrimaryButtonStyle())
                                .padding(.top, 6)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 24)
                    } else {
                        LazyVStack(spacing: 0) {
                            ForEach(favorites) { channel in
                                ChannelRow(channel: channel) {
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

/// Folder mare în gradient albastru-argintiu cu stea albă, desenat cu
/// SwiftUI shapes (starea goală Favorite, ca în poză dar fără roz).
struct FavoritesEmptyIllustration: View {
    var body: some View {
        ZStack {
            Circle()
                .fill(Theme.accent.opacity(0.14))
                .frame(width: 220, height: 220)
            // Clapa folderului.
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(Theme.silver.opacity(0.85))
                .frame(width: 96, height: 34)
                .offset(x: -52, y: -62)
            // Corpul folderului.
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .fill(Theme.accentGradient)
                .frame(width: 210, height: 150)
                .overlay(
                    RoundedRectangle(cornerRadius: 24, style: .continuous)
                        .stroke(Theme.silverBorder, lineWidth: 1))
                .shadow(color: Theme.accent.opacity(0.35), radius: 16, y: 6)
            Image(systemName: "heart.fill")
                .font(.system(size: 62, weight: .bold))
                .foregroundStyle(Color.white)
        }
        .accessibilityHidden(true)
    }
}

// MARK: - Căutare

/// Căutare ca în poze: bară sus, titlu mare, câmp pastilă „Canal sau
/// grup de canale”; gol inițial = spațiu gol (fără ilustrație mare),
/// rezultate grupuri + canale rânduri plate.
struct SearchView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let openAccount: () -> Void
    @State private var searchText = ""

    private var query: String {
        searchText.trimmingCharacters(in: .whitespaces)
    }

    private var matchingGroups: [ChannelGroup] {
        guard !query.isEmpty else { return [] }
        return app.groups().filter {
            $0.name.localizedCaseInsensitiveContains(query)
        }
    }

    private var matchingChannels: [Channel] {
        guard !query.isEmpty else { return [] }
        return Array(ChannelOrdering.sortedWithinGroup(
            app.channels.filter {
                $0.name.localizedCaseInsensitiveContains(query)
            }).prefix(100))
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
                    ScreenTitle(title: "Căutare")
                    AppTextField(placeholder: "Canal sau grup de canale",
                                 text: $searchText)

                    if query.isEmpty {
                        // Ca în poză: spațiu gol generos, fără ilustrație.
                        Color.clear.frame(height: 320)
                    } else if matchingGroups.isEmpty && matchingChannels.isEmpty {
                        Text("Niciun rezultat pentru „\(query)”.")
                            .font(.subheadline)
                            .foregroundStyle(Theme.silver)
                            .frame(maxWidth: .infinity, alignment: .center)
                            .padding(.top, 48)
                    } else {
                        if !matchingGroups.isEmpty {
                            sectionHeader("Grupuri")
                            LazyVStack(spacing: 0) {
                                ForEach(matchingGroups) { group in
                                    GroupRow(group: group) {
                                        openRoute(.group(name: group.name, section: nil))
                                    }
                                }
                            }
                        }
                        if !matchingChannels.isEmpty {
                            sectionHeader("Canale")
                            LazyVStack(spacing: 0) {
                                ForEach(matchingChannels) { channel in
                                    ChannelRow(channel: channel) {
                                        openRoute(.player(channel))
                                    }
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

    private func sectionHeader(_ title: String) -> some View {
        Text(title)
            .font(.title3.bold())
            .foregroundStyle(Theme.textPrimary)
    }
}

// MARK: - Setări

/// Setări ca în poze: antet înapoi + titlu centrat, listă simplă de
/// rânduri închise plate, secțiuni cu etichete mici gri, chevron dreapta,
/// comutatoare accent albastru doar reale. Doar setări reale existente:
/// fără Device ID pe ecranul principal, fără URL playlist, fără
/// Premium/DNS. Activarea rămâne doar prin e-mail.
struct SettingsView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    @State private var confirmReset = false
    /// Comutator real: schimbă afișarea orelor EPG peste tot (EpgTime).
    @AppStorage(SettingsKeys.use24HourFormat) private var use24HourFormat = true
    /// Comutator real: subtitrarea externă română pornește automat
    /// la filme (PlaybackController citește aceeași cheie).
    @AppStorage(SettingsKeys.autoSubtitles) private var autoSubtitles = true

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    BackHeader(title: "Setări") {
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
                        }
                    }

                    section("CONT") {
                        if let email = app.ownerEmail {
                            valueRow(icon: "envelope.fill",
                                     title: "E-mail cont", value: email)
                        }
                        valueRow(icon: "list.bullet.rectangle.fill",
                                 title: "Listă afișată",
                                 value: app.isCustomPlaylist
                                     ? "Playlist personalizat"
                                     : "Lista din panou")
                        valueRow(icon: "tv.fill", title: "Canale",
                                 value: "\(app.channels.count)")
                    }

                    section("PREFERINȚE") {
                        toggleRow(icon: "clock.fill",
                                  title: "Format 24 de ore",
                                  subtitle: "Orele din ghidul TV",
                                  isOn: $use24HourFormat)
                        toggleRow(icon: "captions.bubble.fill",
                                  title: "Subtitrări automate",
                                  subtitle: "Traducerea română pornește singură la filme",
                                  isOn: $autoSubtitles)
                        valueRow(icon: "globe", title: "Limbă",
                                 value: "Română")
                    }

                    section("LISTĂ ȘI GHID TV") {
                        actionRow(icon: "arrow.clockwise",
                                  title: "Reîmprospătează lista",
                                  showSpinner: app.isRefreshing) {
                            Task { await app.refreshFromServer() }
                        }
                        if app.isCustomPlaylist {
                            actionRow(icon: "list.bullet.rectangle",
                                      title: "Revino la lista din panou") {
                                app.usePanelPlaylist()
                            }
                        }
                        actionRow(icon: "calendar.badge.clock",
                                  title: "Ghid TV") {
                            openRoute(.guide)
                        }
                        actionRow(icon: "arrow.triangle.2.circlepath",
                                  title: "Reîmprospătează ghidul TV (EPG)") {
                            app.loadEpgInBackground(force: true)
                        }
                        Text(app.epgStatus)
                            .font(.footnote)
                            .foregroundStyle(Theme.silverDim)
                            .padding(.horizontal, 4)
                    }

                    section("ACTUALIZARE") {
                        valueRow(icon: "info.circle.fill", title: "Versiune",
                                 value: app.installedVersionDisplay)
                        actionRow(icon: "arrow.down.circle.fill",
                                  title: "Verifică actualizări") {
                            app.checkForUpdate(manual: true)
                        }
                        Text("Pe iPhone actualizarea se instalează prin iloader: descarcă AMPIPTV.ipa din release-ul ios-test de pe GitHub și importă-l în iloader (Import IPA).")
                            .font(.footnote)
                            .foregroundStyle(Theme.silverDim)
                            .padding(.horizontal, 4)
                    }

                    section("ACTIVARE") {
                        actionRow(icon: "envelope",
                                  title: "Schimbă e-mailul") {
                            app.changeEmail()
                        }
                        actionRow(icon: "arrow.counterclockwise",
                                  title: "Resetează activarea",
                                  destructive: true) {
                            confirmReset = true
                        }
                    }

                    Text("AMPIPTV pentru iPhone. Activarea e doar prin e-mail: lista vine automat din panoul administratorului după aprobare.")
                        .font(.footnote)
                        .foregroundStyle(Theme.silverDim)
                        .padding(.horizontal, 4)

                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
        }
        .navigationBarHidden(true)
        .confirmationDialog(
            "Resetezi activarea? Vei avea nevoie de o aprobare nouă de la administrator.",
            isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Resetează", role: .destructive) { app.resetActivation() }
            Button("Anulează", role: .cancel) {}
        }
    }

    private func section<Content: View>(
        _ title: String, @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.caption.weight(.bold))
                .foregroundStyle(Theme.silverDim)
                .padding(.horizontal, 4)
            VStack(spacing: 0) {
                content()
            }
            .padding(.horizontal, 14)
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(Theme.surfaceMuted))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
        }
    }

    private func rowIcon(_ icon: String, destructive: Bool = false) -> some View {
        Image(systemName: icon)
            .font(.title3)
            .foregroundStyle(destructive ? Color.red : Theme.accent)
            .frame(width: 30)
    }

    private func valueRow(icon: String, title: String, value: String) -> some View {
        HStack(spacing: 12) {
            rowIcon(icon)
            Text(title)
                .font(.body)
                .foregroundStyle(Theme.textPrimary)
            Spacer(minLength: 8)
            Text(value)
                .font(.body)
                .foregroundStyle(Theme.silver)
                .lineLimit(1)
                .multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 13)
        .overlay(alignment: .bottom) {
            Rectangle().fill(Theme.hairline).frame(height: 0.5)
        }
    }

    private func toggleRow(icon: String, title: String, subtitle: String,
                           isOn: Binding<Bool>) -> some View {
        HStack(spacing: 12) {
            rowIcon(icon)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.body)
                    .foregroundStyle(Theme.textPrimary)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(Theme.silverDim)
            }
            Spacer(minLength: 8)
            Toggle("", isOn: isOn)
                .labelsHidden()
                .tint(Theme.accent)
        }
        .padding(.vertical, 11)
        .overlay(alignment: .bottom) {
            Rectangle().fill(Theme.hairline).frame(height: 0.5)
        }
    }

    private func actionRow(icon: String, title: String,
                           showSpinner: Bool = false,
                           destructive: Bool = false,
                           action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                rowIcon(icon, destructive: destructive)
                Text(title)
                    .font(.body)
                    .foregroundStyle(destructive ? Color.red : Theme.textPrimary)
                Spacer(minLength: 8)
                if showSpinner {
                    ProgressView().tint(Theme.accent)
                } else {
                    Image(systemName: "chevron.right")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Theme.silverDim)
                }
            }
            .padding(.vertical, 13)
            .contentShape(Rectangle())
            .overlay(alignment: .bottom) {
                Rectangle().fill(Theme.hairline).frame(height: 0.5)
            }
        }
        .buttonStyle(.plain)
    }
}
