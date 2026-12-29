import SwiftUI
import VCRXCore

/// Signs the TV in without a user name or a password: the server gives a code,
/// and an admin approves it on a phone. Only the server's address is typed, on
/// the Apple TV's keyboard or on an iPhone nearby.
struct PairScreen: View {
    let signedIn: (ServerAPI) -> Void

    @State private var address = ""
    @State private var problem = ""
    @State private var code: PairingCode?
    @State private var asking: Task<Void, Never>?

    var body: some View {
        VStack(spacing: 40) {
            Image("Wordmark").resizable().scaledToFit().frame(maxWidth: 480).accessibilityLabel("VCRX")
            if let code {
                HStack(spacing: 60) {
                    if let data = Data(base64Encoded: code.qrPng), let picture = UIImage(data: data) {
                        Image(uiImage: picture).interpolation(.none).resizable().scaledToFit().frame(width: 320)
                            .accessibilityLabel("QR code of the page that approves this TV")
                    }
                    VStack(alignment: .leading, spacing: 20) {
                        Text("Scan the code with your phone, or approve this code in VCRX:")
                        Text(code.userCode).font(.system(size: 76, weight: .bold, design: .monospaced)).accessibilityIdentifier("code")
                        Button("Use another server") { cancel() }
                    }
                }
            } else {
                TextField("Server address, such as 192.168.1.20", text: $address)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .onSubmit(start)
                    .frame(maxWidth: 900)
                    .accessibilityIdentifier("address")
                Button("Get a code") { start() }.disabled(address.isEmpty || asking != nil).accessibilityIdentifier("get-code")
            }
            if !problem.isEmpty { Text(problem).foregroundStyle(.secondary).accessibilityIdentifier("problem") }
        }
        .padding(80)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.black)
        .onDisappear { asking?.cancel() }
    }

    private func start() {
        guard asking == nil, !address.isEmpty else { return }
        guard let base = ServerAddress.normalize(address) else {
            problem = "That is not a server address."
            return
        }
        problem = ""
        asking = Task {
            defer { (asking, code) = (nil, nil) }
            do {
                let server = ServerAPI(base: base, token: nil)
                guard try await server.info().product == "vcrx-media-server" else {
                    problem = "There is no VCRX server at that address."
                    return
                }
                let token = try await server.pair(device: .this) { code = $0 }
                let api = ServerAPI(base: base, token: token)
                TokenStore.save(api)
                signedIn(api)
            } catch is CancellationError {
            } catch {
                problem = error.localizedDescription
            }
        }
    }

    private func cancel() {
        asking?.cancel()
        (asking, code) = (nil, nil)
    }
}

extension Device {
    @MainActor static var this: Device {
        Device.current(name: UIDevice.current.name, model: "Apple TV", platform: "tvos", client: "vcrx-tvos")
    }
}
