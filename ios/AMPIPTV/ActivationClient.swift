import Foundation

enum ActivationResult {
    /// Cererea e la administrator, în așteptarea aprobării.
    case pending
    /// Dispozitiv aprobat; `accessActive` spune dacă abonamentul e activ.
    case active(accessActive: Bool)
    case revoked
    case unknownDevice
    /// Lista pusă de administrator în panou, descărcată de pe server.
    case playlist(String)
    /// Aprobat, dar administratorul nu a pus încă lista.
    case waitingPlaylist
    case error(String)
}

/// Activarea ca în aplicația Android, pe același server existent:
///   POST /api/device/register  { deviceId, deviceSecret, deviceName,
///                                ownerEmail, platform, mac }
///     -> cererea apare în panoul administratorului, cu e-mailul
///   GET  /api/device/status?deviceId=…    (antet X-Device-Secret)
///   GET  /api/device/playlist?deviceId=…  (antet X-Device-Secret)
struct ActivationClient {
    let store: Store

    func register(email: String) async -> ActivationResult {
        let body: [String: Any] = [
            "deviceId": store.deviceId(),
            "deviceSecret": store.deviceSecret(),
            "deviceName": "AMPIPTV",
            "ownerEmail": email.trimmingCharacters(in: .whitespaces).lowercased(),
            "platform": "ios",
            "mac": ""
        ]
        guard let (status, data) = await request(
            path: "/api/device/register", method: "POST", jsonBody: body) else {
            return .error("Nu mă pot conecta la serverul de activare. Verifică internetul și încearcă din nou.")
        }
        switch status {
        case 200, 201:
            if jsonString(data, "status") == "active" {
                return await self.status()
            }
            return .pending
        case 400:
            return .error(jsonString(data, "error") ?? "Datele de activare nu sunt valide.")
        case 409:
            return .error("Acest dispozitiv e deja înregistrat cu altă cheie. Spune-i administratorului Device ID-ul de pe ecran.")
        default:
            return .error("Serverul a refuzat cererea de activare (HTTP \(status)). Încearcă din nou.")
        }
    }

    func status() async -> ActivationResult {
        guard let (status, data) = await request(
            path: "/api/device/status?deviceId=\(encodedDeviceId())", method: "GET") else {
            return .error("Nu mă pot conecta la serverul de activare. Verifică internetul.")
        }
        switch status {
        case 200 where jsonString(data, "status") == "active":
            return .active(accessActive: jsonBool(data, "accessActive"))
        case 200:
            return .pending
        case 403 where jsonString(data, "status") == "revoked":
            return .revoked
        case 401:
            return .unknownDevice
        case 404:
            // Client șters din panou: blocare totală, ca dispozitiv șters.
            return .unknownDevice
        default:
            return .error("Serverul de activare a răspuns cu HTTP \(status). Încearcă din nou.")
        }
    }

    /// Lista pusă de administrator în panou:
    /// 200 text M3U, 202 încă fără listă / în așteptare, 403 expirat/revocat.
    func downloadPlaylist() async -> ActivationResult {
        guard let (status, data) = await request(
            path: "/api/device/playlist?deviceId=\(encodedDeviceId())", method: "GET") else {
            return .error("Nu mă pot conecta la server pentru listă. Verifică internetul.")
        }
        let text = String(data: data, encoding: .utf8) ?? ""
        switch status {
        case 200 where text.contains("#EXTM3U"):
            return .playlist(text)
        case 202:
            return .waitingPlaylist
        case 401, 404:
            return .unknownDevice
        case 403:
            return jsonString(data, "status") == "revoked"
                ? .revoked
                : .active(accessActive: false)
        default:
            return .error("Serverul a răspuns cu HTTP \(status) la descărcarea listei.")
        }
    }

    // MARK: - Privat

    private func encodedDeviceId() -> String {
        store.deviceId().addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed)
            ?? store.deviceId()
    }

    private func request(path: String, method: String,
                         jsonBody: [String: Any]? = nil) async -> (Int, Data)? {
        guard let url = URL(string: Config.serverBaseURL + path) else { return nil }
        var req = URLRequest(url: url, timeoutInterval: Config.httpTimeoutSeconds)
        req.httpMethod = method
        req.setValue(store.deviceSecret(), forHTTPHeaderField: "X-Device-Secret")
        req.setValue(Config.userAgent, forHTTPHeaderField: "User-Agent")
        if let jsonBody {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try? JSONSerialization.data(withJSONObject: jsonBody)
        }
        do {
            let (data, response) = try await URLSession.shared.data(for: req)
            guard let http = response as? HTTPURLResponse else { return nil }
            return (http.statusCode, data)
        } catch {
            return nil
        }
    }

    private func jsonString(_ data: Data, _ key: String) -> String? {
        (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?[key] as? String
    }

    private func jsonBool(_ data: Data, _ key: String) -> Bool {
        (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?[key] as? Bool ?? false
    }
}
