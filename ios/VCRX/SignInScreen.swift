import SwiftUI

struct SignInScreen: View {
    let signedIn: (ServerAPI) -> Void

    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var problem = ""
    @State private var busy = false

    var body: some View {
        VStack(spacing: 16) {
            Image("Wordmark").resizable().scaledToFit().frame(maxWidth: 260).accessibilityLabel("VCRX")
            Group {
                TextField("Server address, such as 192.168.1.20", text: $address)
                    .keyboardType(.URL).accessibilityIdentifier("address")
                TextField("User name", text: $username)
                    .textContentType(.username).accessibilityIdentifier("username")
                SecureField("Password", text: $password)
                    .textContentType(.password).accessibilityIdentifier("password")
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .padding(12)
            .background(Color(white: 0.1), in: .rect(cornerRadius: 8))
            Button("Sign in") { Task { await signIn() } }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(.black)
                .disabled(busy || address.isEmpty || username.isEmpty || password.isEmpty)
                .accessibilityIdentifier("sign-in")
            if busy { BlinkingCursor() }
            if !problem.isEmpty { Text(problem).foregroundStyle(.secondary).accessibilityIdentifier("problem") }
        }
        .frame(maxWidth: 420)
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black)
        .onSubmit { Task { await signIn() } }
    }

    private func signIn() async {
        guard !busy else { return }
        guard let base = ServerAddress.normalize(address) else {
            problem = "That is not a server address."
            return
        }
        busy = true
        problem = ""
        defer { busy = false }
        do {
            let server = ServerAPI(base: base, token: nil)
            guard try await server.info().product == "vcrx-media-server" else {
                problem = "There is no VCRX server at that address."
                return
            }
            let answer = try await server.login(username: username, password: password, device: .this)
            let api = ServerAPI(base: base, token: answer.token)
            TokenStore.save(api)
            password = ""
            signedIn(api)
        } catch {
            problem = error.localizedDescription
        }
    }
}

extension Device {
    @MainActor static var this: Device {
        let key = "device"
        let id = UserDefaults.standard.string(forKey: key) ?? UUID().uuidString
        UserDefaults.standard.set(id, forKey: key)
        let device = UIDevice.current
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
        return Device(id: id, name: device.name, model: device.model, platform: device.userInterfaceIdiom == .pad ? "ipados" : "ios",
                      client: "vcrx-ios", clientVersion: version ?? "0")
    }
}
