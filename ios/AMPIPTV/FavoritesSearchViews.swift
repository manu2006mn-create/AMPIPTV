import SwiftUI

// MARK: - Favorite

struct FavoritesView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    let goToCatalog: () -> Void

    var body: some View {
        let favorites = app.favoriteChannels
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    ScreenTitle(title: "Favorite")
                    Text("Canale (\(favorites.count))")
                        .font(.headline)
                        .foregroundStyle(Theme.silver)

                    if favorites.isEmpty {
                        EmptyStateView(
                            systemImage: "star",
                            title: "Nu ai favorite încă",
                            message: "Apasă steaua de lângă un canal ca să-l găsești aici, la îndemână.")
                        Button("Descoperă canale") { goToCatalog() }
                            .buttonStyle(PrimaryButtonStyle())
                    } else {
                        LazyVStack(spacing: 10) {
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

// MARK: - Căutare

struct SearchView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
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
        return Array(app.channels.filter {
            $0.name.localizedCaseInsensitiveContains(query)
        }.prefix(100))
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    ScreenTitle(title: "Căutare")
                    AppTextField(placeholder: "Canal sau grup de canale",
                                 text: $searchText)

                    if query.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "Ce cauți?",
                            message: "Scrie numele unui canal sau al unui grup de canale.")
                    } else if matchingGroups.isEmpty && matchingChannels.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "Niciun rezultat",
                            message: "Nu am găsit nimic pentru „\(query)”.")
                    } else {
                        if !matchingGroups.isEmpty {
                            sectionHeader("Grupuri")
                            LazyVStack(spacing: 10) {
                                ForEach(matchingGroups) { group in
                                    GroupRow(group: group) {
                                        openRoute(.group(name: group.name, section: nil))
                                    }
                                }
                            }
                        }
                        if !matchingChannels.isEmpty {
                            sectionHeader("Canale")
                            LazyVStack(spacing: 10) {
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

// MARK: - Adaugă playlist (opțiune secundară, după aprobare)

struct AddPlaylistView: View {
    @EnvironmentObject var app: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var urlText = ""
    @State private var errorText: String?

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    HStack {
                        ScreenTitle(title: "Adaugă playlist")
                        Spacer()
                        Button {
                            dismiss()
                        } label: {
                            Image(systemName: "xmark")
                                .font(.footnote.weight(.bold))
                                .foregroundStyle(Theme.silver)
                                .frame(width: 34, height: 34)
                                .background(Circle().fill(Theme.surfaceMuted))
                                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Închide")
                    }

                    Text("Opțiune secundară: lista principală rămâne cea primită automat din panoul administratorului. Aici poți adăuga propriul playlist M3U, după aprobare.")
                        .font(.subheadline)
                        .foregroundStyle(Theme.silver)

                    VStack(alignment: .leading, spacing: 8) {
                        Text("URL M3U")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Theme.textPrimary)
                        AppTextField(placeholder: "https://…/playlist.m3u",
                                     text: $urlText,
                                     systemImage: "link",
                                     keyboard: .URL,
                                     submitLabel: .go) {
                            submit()
                        }
                    }

                    if let errorText {
                        Label(errorText, systemImage: "exclamationmark.triangle.fill")
                            .font(.subheadline)
                            .foregroundStyle(Theme.silver)
                            .padding(12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(Theme.surfaceMuted))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(Theme.silverBorder, lineWidth: 1))
                    }

                    Button {
                        submit()
                    } label: {
                        if app.isAddingPlaylist {
                            HStack(spacing: 10) {
                                ProgressView().tint(Theme.onAccent)
                                Text("Se adaugă…")
                            }
                        } else {
                            Text("Adaugă playlist")
                        }
                    }
                    .buttonStyle(PrimaryButtonStyle(
                        enabled: !urlText.trimmingCharacters(in: .whitespaces).isEmpty
                            && !app.isAddingPlaylist))
                    .disabled(urlText.trimmingCharacters(in: .whitespaces).isEmpty
                              || app.isAddingPlaylist)

                    if app.isCustomPlaylist {
                        Button("Revino la lista din panou") {
                            app.usePanelPlaylist()
                            dismiss()
                        }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.accent)
                        .frame(maxWidth: .infinity)
                    }

                    Text("Playlistul personalizat se salvează doar pe acest dispozitiv și nu înlocuiește lista din panou: poți comuta oricând din selectorul de pe Acasă.")
                        .font(.footnote)
                        .foregroundStyle(Theme.silverDim)
                }
                .padding(20)
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func submit() {
        errorText = nil
        Task {
            if let error = await app.addCustomPlaylist(urlString: urlText) {
                errorText = error
            } else {
                dismiss()
            }
        }
    }
}

// MARK: - Setări

struct SettingsView: View {
    @EnvironmentObject var app: AppState
    @State private var confirmReset = false

    var body: some View {
        ZStack {
            AppBackground()
            List {
                Section("Cont") {
                    if let email = app.ownerEmail {
                        LabeledContent("E-mail", value: email)
                    }
                    LabeledContent("Device ID", value: app.deviceId)
                        .textSelection(.enabled)
                    LabeledContent("Listă afișată", value: app.playlistName)
                    LabeledContent("Canale", value: "\(app.channels.count)")
                }
                .listRowBackground(Theme.surfaceMuted)

                Section("Listă") {
                    Button {
                        Task { await app.refreshFromServer() }
                    } label: {
                        HStack {
                            Text("Reîmprospătează lista de pe server")
                            if app.isRefreshing {
                                Spacer()
                                ProgressView().tint(Theme.accent)
                            }
                        }
                    }
                    .disabled(app.isRefreshing)
                    if app.isCustomPlaylist {
                        Button("Revino la lista din panou") {
                            app.usePanelPlaylist()
                        }
                    }
                }
                .listRowBackground(Theme.surfaceMuted)

                Section("Ghid TV și actualizare") {
                    LabeledContent("Versiune", value: app.installedVersionName)
                    Text(app.epgStatus)
                        .font(.footnote)
                        .foregroundStyle(Theme.silver)
                    Button("Reîmprospătează ghidul TV (EPG)") {
                        app.loadEpgInBackground(force: true)
                    }
                    Button("Verifică actualizări") {
                        app.checkForUpdate(manual: true)
                    }
                    Text("Pe iPhone actualizarea se instalează prin AltStore/SideStore, din release-ul ios-test de pe GitHub.")
                        .font(.footnote)
                        .foregroundStyle(Theme.silver)
                }
                .listRowBackground(Theme.surfaceMuted)

                Section("Activare") {
                    Button("Schimbă e-mailul") { app.changeEmail() }
                    Button("Resetează activarea", role: .destructive) {
                        confirmReset = true
                    }
                }
                .listRowBackground(Theme.surfaceMuted)

                Section {
                    Text("AMPIPTV pentru iPhone. Lista principală vine automat din panoul administratorului; playlistul personalizat e opțional, după aprobare.")
                        .font(.footnote)
                        .foregroundStyle(Theme.silver)
                }
                .listRowBackground(Theme.surfaceMuted)
            }
            .scrollContentBackground(.hidden)
            .foregroundStyle(Theme.textPrimary)
            .tint(Theme.accent)
        }
        .navigationTitle("Setări")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Theme.background, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbarColorScheme(.dark, for: .navigationBar)
        .confirmationDialog(
            "Resetezi activarea? Vei avea nevoie de o aprobare nouă de la administrator.",
            isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Resetează", role: .destructive) { app.resetActivation() }
            Button("Anulează", role: .cancel) {}
        }
    }
}
