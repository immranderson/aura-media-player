import Foundation

struct SharedFolder: Decodable, Identifiable {
    let id: String
    let name: String
    let path: String
    let available: Bool
}

struct ShareStatus: Decodable {
    let running: Bool
    let folders: [SharedFolder]
    let trustedDevices: Int
    let streaming: Bool
    let lastContact: TimeInterval?
    let lastPairedOffer: String?

    static let initial = ShareStatus(
        running: false, folders: [], trustedDevices: 0, streaming: false,
        lastContact: nil, lastPairedOffer: nil
    )
}

struct PairingDetails: Decodable, Identifiable {
    let id: String
    let code: String
    let qrPayload: String
    let remainingSeconds: Int
}

actor ShareClient {
    private let python: URL
    private let script: URL
    private let settings: [String]
    private let local: LocalShareSocket

    init(bundle: Bundle = .main, settingsDirectory: URL? = nil) {
        let resources = bundle.resourceURL!
        python = resources.appendingPathComponent("Python/bin/python3")
        script = resources.appendingPathComponent("Share/share.py")
        settings = settingsDirectory.map { ["--state-dir", $0.path] } ?? []
        let location = settingsDirectory ?? FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/Application Support/Aura Media Player/Share", isDirectory: true)
        local = LocalShareSocket(directory: location)
    }

    func status() async throws -> ShareStatus {
        let current = try await localRequest("STATUS")
        if let current { return try JSONDecoder().decode(ShareStatus.self, from: current) }
        return try JSONDecoder().decode(ShareStatus.self, from: await run(["--menu-status"]))
    }

    func add(_ folder: URL) async throws {
        _ = try await run(["--add-folder", folder.path])
    }

    func remove(_ folder: SharedFolder) async throws {
        _ = try await run(["--remove-folder", folder.path])
    }

    func pairingDetails() async throws -> PairingDetails {
        guard let data = try await localRequest("PAIR_DETAILS") else {
            throw HelperError("Start sharing before pairing an Aura.")
        }
        return try JSONDecoder().decode(PairingDetails.self, from: data)
    }

    func start() async throws {
        if try await status().running { return }
        let child = configuredProcess(["--menu-server"])
        let errors = Pipe()
        child.standardOutput = FileHandle.nullDevice
        child.standardError = errors
        try child.run()
        for _ in 0..<35 {
            try await Task.sleep(nanoseconds: 200_000_000)
            if let current = try? await status(), current.running { return }
            if !child.isRunning {
                throw HelperError(errors.fileHandleForReading.readDataToEndOfFile(), fallback: "Aura Share could not start.")
            }
        }
        if child.isRunning { child.terminate() }
        throw HelperError("Aura Share took too long to start.")
    }

    func stop() async throws {
        _ = try await localRequest("STOP")
        for _ in 0..<20 {
            if try await !status().running { return }
            try await Task.sleep(nanoseconds: 150_000_000)
        }
        throw HelperError("Aura Share took too long to stop.")
    }

    private func configuredProcess(_ arguments: [String]) -> Process {
        let process = Process()
        process.executableURL = python
        process.arguments = ["-B", script.path] + settings + arguments
        return process
    }

    private func localRequest(_ command: String) async throws -> Data? {
        let local = local
        return try await offMain { try local.request(command) }
    }

    private func run(_ arguments: [String]) async throws -> Data {
        let process = configuredProcess(arguments)
        return try await offMain {
            let stdout = Pipe()
            let stderr = Pipe()
            process.standardOutput = stdout
            process.standardError = stderr
            try process.run()
            let data = stdout.fileHandleForReading.readDataToEndOfFile()
            let errors = stderr.fileHandleForReading.readDataToEndOfFile()
            process.waitUntilExit()
            if process.terminationStatus != 0 {
                throw HelperError(errors, fallback: "Aura Share could not finish that action.")
            }
            return data
        }
    }

    private func offMain<T: Sendable>(_ operation: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                continuation.resume(with: Result(catching: operation))
            }
        }
    }

}

struct HelperError: LocalizedError {
    let errorDescription: String?

    init(_ message: String) {
        errorDescription = message
    }

    init(_ data: Data, fallback: String) {
        let message = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        self.init(message.isEmpty ? fallback : message)
    }
}
