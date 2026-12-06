import AppKit
import CoreImage.CIFilterBuiltins
import SwiftUI

struct PairingCard {
    let details: PairingDetails
    let expires: Date
    let image: CGImage?
}

@MainActor
final class ShareModel: ObservableObject {
    @Published private(set) var status = ShareStatus.initial
    @Published private(set) var pairing: PairingCard?
    @Published private(set) var message: String?
    @Published private var actionError: String?
    @Published private var statusError: String?
    @Published private(set) var busy = false
    var error: String? { actionError ?? statusError }

    private let client: ShareClient
    private var monitor: Task<Void, Never>?
    private var refreshing = false

    init(client: ShareClient) {
        self.client = client
    }

    func open() {
        guard monitor == nil else { return }
        monitor = Task { [weak self] in
            await self?.refresh()
            self?.resumeSavedLibrary()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                if !Task.isCancelled { await self?.refresh() }
            }
        }
    }

    private func resumeSavedLibrary() {
        if !status.running && !status.folders.isEmpty && error == nil { start() }
    }

    func start() {
        perform { try await self.client.start() }
    }

    func stop() {
        perform {
            try await self.client.stop()
            self.pairing = nil
            self.message = nil
        }
    }

    func pair() {
        perform {
            let details = try await self.client.pairingDetails()
            self.pairing = PairingCard(
                details: details,
                expires: Date().addingTimeInterval(Double(details.remainingSeconds)),
                image: Self.qrImage(details.qrPayload)
            )
            self.message = nil
        }
    }

    func dismissPairing() {
        pairing = nil
    }

    func add(_ urls: [URL]) {
        perform {
            for url in urls {
                try await self.client.add(url)
            }
            if !self.status.running { try await self.client.start() }
        }
    }

    func remove(_ folder: SharedFolder) {
        perform { try await self.client.remove(folder) }
    }

    func shutDown() async -> Bool {
        guard !busy else { return false }
        do {
            if try await client.status().running { try await client.stop() }
            return true
        } catch {
            self.actionError = error.localizedDescription
            return false
        }
    }

    private func perform(_ work: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        actionError = nil
        Task {
            do { try await work() }
            catch { self.actionError = error.localizedDescription }
            await refresh(force: true)
            busy = false
        }
    }

    private func refresh(force: Bool = false) async {
        guard force || (!busy && !refreshing) else { return }
        refreshing = true
        defer { refreshing = false }
        do {
            let latest = try await client.status()
            // A status request that started before a mutation can complete after it.
            guard force || !busy else { return }
            status = latest
            statusError = nil
            if let pairing, latest.lastPairedOffer == pairing.details.id {
                self.pairing = nil
                message = "Aura paired and connected."
            } else if !latest.running {
                pairing = nil
            }
        } catch {
            statusError = error.localizedDescription
        }
    }

    private static func qrImage(_ payload: String) -> CGImage? {
        let generator = CIFilter.qrCodeGenerator()
        generator.message = Data(payload.utf8)
        generator.correctionLevel = "M"
        guard let image = generator.outputImage else { return nil }
        let paper = CIImage(color: .white).cropped(to: image.extent.insetBy(dx: -4, dy: -4))
        let scaled = image.composited(over: paper).transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        return CIContext().createCGImage(scaled, from: scaled.extent)
    }
}
