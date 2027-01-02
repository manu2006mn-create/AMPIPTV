import SwiftUI

// MARK: - Ghid TV (EPG)

/// Ecranul „Ghid TV”: canalele live cu programul curent real din EPG,
/// bara de progres și orele început–sfârșit; fără date, „Program
/// indisponibil”. Nu mai e tab în bara de jos: se deschide din foaia +
/// („Cont și listă”) și din Setări, cu antet propriu înapoi + pastilă.
struct GuideView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    @State private var searchText = ""

    private var channels: [Channel] {
        var seen = Set<String>()
        let live = app.channels.filter {
            $0.section == .live && seen.insert($0.favoriteKey).inserted
        }
        let source = ChannelOrdering.sortedWithinGroup(
            live.isEmpty ? app.channels : live)
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return source }
        return source.filter { $0.name.localizedCaseInsensitiveContains(query) }
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    BackHeader(title: "Ghid TV") {
                        HeaderPill {
                            Button {
                                app.loadEpgInBackground(force: true)
                            } label: {
                                Image(systemName: "arrow.clockwise")
                                    .font(.system(size: 17, weight: .semibold))
                            }
                            .accessibilityLabel("Reîmprospătează ghidul TV")
                            Button {
                                openRoute(.settings)
                            } label: {
                                Image(systemName: "gearshape.fill")
                                    .font(.system(size: 17, weight: .semibold))
                            }
                            .accessibilityLabel("Setări")
                        }
                    }
                    Text("Ce se difuzează acum, pe fiecare canal")
                        .font(.subheadline)
                        .foregroundStyle(Theme.silver)
                    Text(app.epgStatus)
                        .font(.caption)
                        .foregroundStyle(Theme.silverDim)
                    AppTextField(placeholder: "Caută un canal", text: $searchText)

                    if channels.isEmpty {
                        EmptyStateView(
                            systemImage: "calendar.badge.clock",
                            title: "Niciun canal",
                            message: searchText.isEmpty
                                ? "Lista este goală deocamdată."
                                : "Niciun canal cu acest nume.")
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
            .refreshable {
                app.loadEpgInBackground(force: true)
            }
        }
        .navigationBarHidden(true)
        .onAppear { app.loadEpgInBackground() }
    }
}
