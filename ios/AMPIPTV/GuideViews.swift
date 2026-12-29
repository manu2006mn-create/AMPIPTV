import SwiftUI

// MARK: - Ghid TV (EPG)

/// Ecranul „Ghid TV”: canalele live cu programul curent real din EPG,
/// bara de progres și ora de final; fără date, „Program indisponibil”.
struct GuideView: View {
    @EnvironmentObject var app: AppState
    let openRoute: (Route) -> Void
    @State private var searchText = ""

    private var channels: [Channel] {
        var seen = Set<String>()
        let live = app.channels.filter {
            $0.section == .live && seen.insert($0.favoriteKey).inserted
        }
        let source = live.isEmpty ? app.channels : live
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return source }
        return source.filter { $0.name.localizedCaseInsensitiveContains(query) }
    }

    var body: some View {
        ZStack {
            AppBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    ScreenTitle(title: "Ghid TV",
                                subtitle: "Ce se difuzează acum, pe fiecare canal")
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
            .refreshable {
                app.loadEpgInBackground(force: true)
            }
        }
        .navigationBarHidden(true)
        .onAppear { app.loadEpgInBackground() }
    }
}
