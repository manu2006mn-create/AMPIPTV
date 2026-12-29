import SwiftUI

struct ContentView: View {
    @EnvironmentObject var app: AppState

    var body: some View {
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
                WaitingView(title: "Acces inactiv", message: message)
            case .ready:
                MainTabView()
            }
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

// MARK: - Activare

struct ActivationView: View {
    @EnvironmentObject var app: AppState
    @State private var email = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Spacer()
                Image(systemName: "tv.fill")
                    .font(.system(size: 64))
                    .foregroundStyle(.blue)
                Text("AMPIPTV")
                    .font(.largeTitle.bold())
                Text("Scrie e-mailul tău. Cererea ajunge la administrator, iar după aprobare primești lista automat.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                TextField("E-mail", text: $email)
                    .textFieldStyle(.roundedBorder)
                    .keyboardType(.emailAddress)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Button("Trimite cererea de activare") {
                    app.submitEmail(email)
                }
                .buttonStyle(.borderedProminent)
                .disabled(email.trimmingCharacters(in: .whitespaces).isEmpty)
                Text("Device ID: \(app.deviceId)")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
                Spacer()
            }
            .padding()
        }
    }
}

struct WaitingView: View {
    @EnvironmentObject var app: AppState
    let title: String
    let message: String

    var body: some View {
        VStack(spacing: 20) {
            Spacer()
            ProgressView()
                .controlSize(.large)
            Text(title).font(.title2.bold())
            Text(message)
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
            if let email = app.ownerEmail {
                Text("Cont: \(email)").font(.subheadline)
            }
            Text("Device ID: \(app.deviceId)")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .textSelection(.enabled)
            Button("Verifică acum") { app.checkNow() }
                .buttonStyle(.borderedProminent)
            Button("Schimbă e-mailul") { app.changeEmail() }
            Spacer()
        }
        .padding()
    }
}

struct StatusView: View {
    let title: String
    let message: String
    var showSpinner = false

    var body: some View {
        VStack(spacing: 20) {
            Spacer()
            if showSpinner { ProgressView().controlSize(.large) }
            Text(title).font(.title.bold())
            Text(message).foregroundStyle(.secondary)
            Spacer()
        }
        .padding()
    }
}

// MARK: - Meniul principal

struct MainTabView: View {
    var body: some View {
        TabView {
            ChannelListView(section: .live)
                .tabItem { Label(Section.live.title, systemImage: Section.live.systemImage) }
            ChannelListView(section: .movies)
                .tabItem { Label(Section.movies.title, systemImage: Section.movies.systemImage) }
            ChannelListView(section: .series)
                .tabItem { Label(Section.series.title, systemImage: Section.series.systemImage) }
            FavoritesView()
                .tabItem { Label("Favorite", systemImage: "star.fill") }
            SearchView()
                .tabItem { Label("Căutare", systemImage: "magnifyingglass") }
            SettingsView()
                .tabItem { Label("Setări", systemImage: "gearshape.fill") }
        }
    }
}

struct ChannelListView: View {
    @EnvironmentObject var app: AppState
    let section: Section
    @State private var selectedGroup: String?
    @State private var searchText = ""

    private var sectionChannels: [Channel] {
        app.channels.filter { $0.section == section }
    }

    private var groups: [String] {
        var seen = Set<String>()
        return sectionChannels.compactMap { channel in
            seen.insert(channel.group).inserted ? channel.group : nil
        }
    }

    private var visible: [Channel] {
        sectionChannels.filter { channel in
            (selectedGroup == nil || channel.group == selectedGroup) &&
            (searchText.isEmpty ||
             channel.name.localizedCaseInsensitiveContains(searchText))
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if groups.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            groupChip(title: "Toate", group: nil)
                            ForEach(groups, id: \.self) { group in
                                groupChip(title: group, group: group)
                            }
                        }
                        .padding(.horizontal)
                        .padding(.vertical, 8)
                    }
                }
                channelList(visible, emptyText: "Niciun canal aici încă.")
            }
            .navigationTitle(section.title)
            .searchable(text: $searchText, prompt: "Caută canal")
        }
    }

    private func groupChip(title: String, group: String?) -> some View {
        Button(title) { selectedGroup = group }
            .buttonStyle(.bordered)
            .tint(selectedGroup == group ? .blue : .gray)
    }
}

struct FavoritesView: View {
    @EnvironmentObject var app: AppState

    var body: some View {
        NavigationStack {
            channelList(
                app.channels.filter { app.isFavorite($0) },
                emptyText: "Nu ai favorite încă. Apasă steaua la un canal.")
                .navigationTitle("Favorite")
        }
    }
}

struct SearchView: View {
    @EnvironmentObject var app: AppState
    @State private var searchText = ""

    var body: some View {
        NavigationStack {
            channelList(
                searchText.isEmpty ? [] : app.channels.filter {
                    $0.name.localizedCaseInsensitiveContains(searchText)
                },
                emptyText: searchText.isEmpty
                    ? "Scrie numele canalului, filmului sau serialului."
                    : "Niciun rezultat.")
                .navigationTitle("Căutare")
                .searchable(text: $searchText, prompt: "Caută în toată lista")
        }
    }
}

/// Listă de canale reutilizabilă, cu redare la apăsare.
@ViewBuilder
func channelList(_ channels: [Channel], emptyText: String) -> some View {
    if channels.isEmpty {
        VStack(spacing: 12) {
            Spacer()
            Image(systemName: "tv.slash")
                .font(.system(size: 40))
                .foregroundStyle(.secondary)
            Text(emptyText)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Spacer()
        }
        .padding()
    } else {
        List(channels) { channel in
            NavigationLink {
                PlayerView(channel: channel)
            } label: {
                ChannelRow(channel: channel)
            }
        }
        .listStyle(.plain)
    }
}

struct ChannelRow: View {
    @EnvironmentObject var app: AppState
    let channel: Channel

    var body: some View {
        HStack(spacing: 12) {
            AsyncImage(url: channel.logo.flatMap(URL.init(string:))) { image in
                image.resizable().scaledToFit()
            } placeholder: {
                Image(systemName: "tv")
                    .foregroundStyle(.secondary)
            }
            .frame(width: 56, height: 40)

            VStack(alignment: .leading, spacing: 2) {
                Text(channel.name)
                    .lineLimit(2)
                Text(channel.group)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer()
            Button {
                app.toggleFavorite(channel)
            } label: {
                Image(systemName: app.isFavorite(channel) ? "star.fill" : "star")
                    .foregroundStyle(app.isFavorite(channel) ? .yellow : .secondary)
            }
            .buttonStyle(.borderless)
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Setări

struct SettingsView: View {
    @EnvironmentObject var app: AppState
    @State private var confirmReset = false

    var body: some View {
        NavigationStack {
            List {
                Section("Cont") {
                    if let email = app.ownerEmail {
                        LabeledContent("E-mail", value: email)
                    }
                    LabeledContent("Device ID", value: app.deviceId)
                        .textSelection(.enabled)
                    LabeledContent("Canale", value: "\(app.channels.count)")
                }
                Section("Listă") {
                    Button {
                        Task { await app.refreshFromServer() }
                    } label: {
                        HStack {
                            Text("Reîmprospătează lista de pe server")
                            if app.isRefreshing {
                                Spacer()
                                ProgressView()
                            }
                        }
                    }
                    .disabled(app.isRefreshing)
                }
                Section("Activare") {
                    Button("Schimbă e-mailul") { app.changeEmail() }
                    Button("Resetează activarea", role: .destructive) {
                        confirmReset = true
                    }
                }
                Section {
                    Text("AMPIPTV pentru iPhone. Lista vine automat din panoul administratorului.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Setări")
            .confirmationDialog(
                "Resetezi activarea? Vei avea nevoie de o aprobare nouă de la administrator.",
                isPresented: $confirmReset, titleVisibility: .visible) {
                Button("Resetează", role: .destructive) { app.resetActivation() }
                Button("Anulează", role: .cancel) {}
            }
        }
    }
}
