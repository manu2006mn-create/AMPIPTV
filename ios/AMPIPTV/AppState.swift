import Foundation
import SwiftUI

/// Starea aplicației și fluxul de activare, ca în aplicația Android:
/// e-mail -> cerere în panoul administratorului -> aprobare + listă din
/// panou -> aplicația primește lista automat și intră în canale.
@MainActor
final class AppState: ObservableObject {

    enum Phase: Equatable {
        case needsEmail
        case working(String)
        case waitingApproval
        case waitingPlaylist
        case inactive(String)
        case ready
    }

    @Published var phase: Phase = .needsEmail
    @Published var channels: [Channel] = []
    @Published var favorites: Set<String> = []
    @Published var errorMessage: String?
    @Published var isRefreshing = false

    let store = Store.shared
    private var client: ActivationClient { ActivationClient(store: store) }
    private var pollTask: Task<Void, Never>?

    var deviceId: String { store.deviceId() }
    var ownerEmail: String? { store.ownerEmail }

    func start() {
        favorites = store.favorites()
        if let email = store.ownerEmail, !email.isEmpty {
            if store.isApprovedCached, let content = store.readPlaylist() {
                channels = M3uParser.parse(content)
                phase = .ready
                Task { await refreshFromServer(silent: true) }
            } else {
                phase = .working("Verific activarea…")
                Task { await checkStatusFlow() }
            }
        } else {
            phase = .needsEmail
        }
    }

    func submitEmail(_ email: String) {
        let cleaned = email.trimmingCharacters(in: .whitespaces).lowercased()
        guard cleaned.contains("@"), cleaned.contains(".") else {
            errorMessage = "Scrie un e-mail valid."
            return
        }
        errorMessage = nil
        store.ownerEmail = cleaned
        phase = .working("Trimit cererea de activare…")
        Task {
            let result = await client.register(email: cleaned)
            await handle(result)
        }
    }

    func checkNow() {
        Task { await checkStatusFlow() }
    }

    func changeEmail() {
        stopPolling()
        store.ownerEmail = nil
        store.isApprovedCached = false
        phase = .needsEmail
    }

    func resetActivation() {
        stopPolling()
        store.resetActivation()
        channels = []
        errorMessage = nil
        phase = .needsEmail
    }

    func refreshFromServer(silent: Bool = false) async {
        if !silent { isRefreshing = true }
        defer { isRefreshing = false }
        let result = await client.downloadPlaylist()
        switch result {
        case .playlist(let content):
            store.savePlaylist(content)
            store.isApprovedCached = true
            channels = M3uParser.parse(content)
            phase = .ready
            stopPolling()
        case .waitingPlaylist:
            if phase != .ready { phase = .waitingPlaylist; startPolling() }
        case .active(let accessActive) where !accessActive:
            store.isApprovedCached = false
            phase = .inactive("Abonament inactiv sau expirat. Vorbește cu administratorul.")
            startPolling()
        case .revoked:
            store.isApprovedCached = false
            phase = .inactive("Dispozitivul a fost dezactivat de administrator.")
            stopPolling()
        case .unknownDevice:
            if let email = store.ownerEmail {
                await handle(await client.register(email: email))
            }
        case .error(let message):
            if !silent { errorMessage = message }
        case .pending, .active:
            break
        }
    }

    func toggleFavorite(_ channel: Channel) {
        let key = channel.favoriteKey
        let isFavorite = !favorites.contains(key)
        store.setFavorite(key, isFavorite)
        favorites = store.favorites()
    }

    func isFavorite(_ channel: Channel) -> Bool {
        favorites.contains(channel.favoriteKey)
    }

    // MARK: - Privat

    private func checkStatusFlow() async {
        await handle(await client.status())
    }

    private func handle(_ result: ActivationResult) async {
        switch result {
        case .pending:
            phase = .waitingApproval
            startPolling()
        case .active(let accessActive):
            if accessActive {
                store.isApprovedCached = true
                phase = .waitingPlaylist
                await refreshFromServer(silent: true)
            } else {
                store.isApprovedCached = false
                phase = .inactive("Abonament inactiv sau expirat. Vorbește cu administratorul.")
                startPolling()
            }
        case .revoked:
            store.isApprovedCached = false
            phase = .inactive("Dispozitivul a fost dezactivat de administrator.")
            stopPolling()
        case .unknownDevice:
            if let email = store.ownerEmail {
                phase = .working("Trimit cererea de activare…")
                await handle(await client.register(email: email))
            } else {
                phase = .needsEmail
            }
        case .playlist(let content):
            store.savePlaylist(content)
            store.isApprovedCached = true
            channels = M3uParser.parse(content)
            phase = .ready
            stopPolling()
        case .waitingPlaylist:
            phase = .waitingPlaylist
            startPolling()
        case .error(let message):
            errorMessage = message
            if store.ownerEmail != nil {
                phase = .waitingApproval
                startPolling()
            } else {
                phase = .needsEmail
            }
        }
    }

    private func startPolling() {
        guard pollTask == nil else { return }
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Config.activationPollSeconds * 1_000_000_000)
                guard let self, !Task.isCancelled else { return }
                switch self.phase {
                case .waitingApproval, .inactive:
                    await self.checkStatusFlow()
                case .waitingPlaylist:
                    await self.refreshFromServer(silent: true)
                default:
                    self.stopPolling()
                    return
                }
            }
        }
    }

    private func stopPolling() {
        pollTask?.cancel()
        pollTask = nil
    }
}
