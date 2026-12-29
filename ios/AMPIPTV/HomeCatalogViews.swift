import SwiftUI

// MARK: - Acasă

struct HomeView: View {
    @EnvironmentObject var app: AppState
    @Binding var showAddPlaylist: Bool
    let openRoute: (Route) -> Void

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    header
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

    private var header: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                AmpLogo(markSize: 36, wordmarkSize: 19)
                Spacer()
                headerIconButton("gearshape.fill", label: "Setări") {
                    openRoute(.settings)
                }
                headerIconButton("person.crop.circle.fill", label: "Cont") {
                    openRoute(.settings)
                }
            }
            playlistSelector
        }
    }

    private func headerIconButton(_ systemImage: String, label: String,
                                  action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.title3)
                .foregroundStyle(Theme.silver)
                .frame(width: 42, height: 42)
                .background(Circle().fill(Theme.surfaceMuted))
                .overlay(Circle().stroke(Theme.silverBorder, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    /// Selector playlist: lista din panou (principală, cu e-mailul contului)
    /// sau playlistul personalizat adăugat cu butonul +.
    private var playlistSelector: some View {
        Menu {
            Button {
                app.usePanelPlaylist()
            } label: {
                Label("Lista din panou", systemImage: app.isCustomPlaylist
                      ? "list.bullet.rectangle" : "checkmark.circle.fill")
            }
            if app.hasCustomPlaylist {
                Button {
                    app.useCustomPlaylist()
                } label: {
                    Label(app.store.customPlaylistName ?? "Playlist personalizat",
                          systemImage: app.isCustomPlaylist
                              ? "checkmark.circle.fill" : "list.bullet.rectangle")
                }
            }
            Divider()
            Button {
                showAddPlaylist = true
            } label: {
                Label("Adaugă playlist…", systemImage: "plus.circle")
            }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: "list.bullet.rectangle.fill")
                    .foregroundStyle(Theme.accent)
                VStack(alignment: .leading, spacing: 1) {
                    Text(app.playlistName)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Theme.textPrimary)
                        .lineLimit(1)
                    if let email = app.ownerEmail {
                        Text(email)
                            .font(.caption)
                            .foregroundStyle(Theme.silverDim)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Theme.silverDim)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(Theme.surfaceMuted))
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(Theme.silverBorder, lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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
                                        .fill(Theme.surface))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                                        .stroke(Theme.silverBorder.opacity(0.6), lineWidth: 1))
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
        return VStack(alignment: .leading, spacing: 12) {
            Text("Grupuri de canale")
                .font(.title3.bold())
                .foregroundStyle(Theme.textPrimary)
            if groups.isEmpty {
                Text("Niciun grup încă.")
                    .font(.subheadline)
                    .foregroundStyle(Theme.silver)
            } else {
                LazyVStack(spacing: 10) {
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

/// „Vezi tot” pentru Cele mai vizionate / Recomandate.
struct MostWatchedView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(app.mostWatched(limit: 100)) { channel in
                        ChannelRow(channel: channel) {
                            openRoute(.player(channel))
                        }
                    }
                    BottomBarSpacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
            }
        }
        .navigationTitle(app.hasWatchHistory ? "Cele mai vizionate" : "Recomandate")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Theme.background, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbarColorScheme(.dark, for: .navigationBar)
    }
}

// MARK: - Catalog

struct CatalogView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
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
                        LazyVStack(spacing: 10) {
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

    /// Tab-uri de secțiune; cel selectat e subliniat cu accent albastru deschis.
    private var sectionTabs: some View {
        HStack(spacing: 22) {
            ForEach(ChannelSection.allCases, id: \.self) { item in
                let selected = section == item
                Button {
                    section = item
                } label: {
                    VStack(spacing: 6) {
                        Text(item == .live ? "Canale" : item.title)
                            .font(.headline.weight(selected ? .bold : .medium))
                            .foregroundStyle(selected ? Theme.textPrimary : Theme.silverDim)
                        RoundedRectangle(cornerRadius: 2, style: .continuous)
                            .fill(selected ? Theme.accent : Color.clear)
                            .frame(height: 3)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? [.isSelected] : [])
            }
            Spacer()
        }
    }
}

// MARK: - Canalele unui grup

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
                VStack(alignment: .leading, spacing: 16) {
                    AppTextField(placeholder: "Caută în grup", text: $searchText)
                    if channels.isEmpty {
                        EmptyStateView(
                            systemImage: "tv.slash",
                            title: "Niciun canal",
                            message: searchText.isEmpty
                                ? "Grupul este gol."
                                : "Niciun canal cu acest nume în grup.")
                    } else {
                        LazyVStack(spacing: 10) {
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
        .navigationTitle(groupName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Theme.background, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbarColorScheme(.dark, for: .navigationBar)
    }
}
