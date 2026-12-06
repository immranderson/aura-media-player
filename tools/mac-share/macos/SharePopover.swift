import SwiftUI

struct SharePopover: View {
    @ObservedObject var model: ShareModel
    let chooseFolders: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            header
            if let error = model.error {
                Label(error, systemImage: "exclamationmark.circle")
                    .font(.callout)
                    .foregroundStyle(Color.red)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("shareError")
            }
            folders
            Divider()
            pairing
            Divider()
            actions
        }
        .padding(16)
        .frame(width: 420)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var header: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 5) {
                Text("Aura Share").font(.title2.weight(.semibold))
                ShareConnectionStatus(status: model.status)
            }
            Spacer()
            if model.busy {
                ProgressView().controlSize(.small).accessibilityLabel("Working")
            }
        }
    }

    private var folders: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                Text("Shared folders").font(.headline)
                Spacer()
                Button(action: chooseFolders) {
                    Label("Add Folder", systemImage: "plus")
                }
                .disabled(model.busy)
            }
            if model.status.folders.isEmpty {
                Text("Choose a folder to share with Aura.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .padding(.vertical, 6)
            } else if model.status.folders.count > 4 {
                ScrollView { folderRows }
                    .frame(height: 170)
            } else {
                folderRows
            }
        }
    }

    private var folderRows: some View {
        VStack(spacing: 3) {
            ForEach(model.status.folders) { folder in folderRow(folder) }
        }
    }

    private func folderRow(_ folder: SharedFolder) -> some View {
        HStack(spacing: 9) {
            Image(systemName: folder.available ? "folder" : "folder.badge.questionmark")
                .foregroundStyle(.secondary)
                .frame(width: 20)
            VStack(alignment: .leading, spacing: 2) {
                Text(folder.name).lineLimit(1)
                Text(folder.available ? (folder.path as NSString).abbreviatingWithTildeInPath : "Folder unavailable")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            Spacer()
            Button { model.remove(folder) } label: {
                Image(systemName: "minus.circle")
            }
            .buttonStyle(.borderless)
            .disabled(model.busy)
            .help("Stop sharing \(folder.name)")
            .accessibilityLabel("Stop sharing \(folder.name)")
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 5)
    }

    @ViewBuilder private var pairing: some View {
        if let card = model.pairing {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                let remaining = Int(ceil(card.expires.timeIntervalSince(context.date)))
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("Pair an Aura").font(.headline)
                        Spacer()
                        Button("Done", action: model.dismissPairing)
                    }
                    if remaining > 0 {
                        HStack(spacing: 14) {
                            if let image = card.image {
                                Image(decorative: image, scale: 1)
                                    .resizable()
                                    .interpolation(.none)
                                    .scaledToFit()
                                    .frame(width: 168, height: 168)
                                    .padding(6)
                                    .background(.white, in: RoundedRectangle(cornerRadius: 8))
                                    .accessibilityLabel("Aura pairing QR code")
                            }
                            VStack(alignment: .leading, spacing: 7) {
                                Text(card.details.code)
                                    .font(.system(size: 30, weight: .semibold, design: .monospaced))
                                    .textSelection(.enabled)
                                    .accessibilityLabel("Pairing code \(card.details.code)")
                                Text("In Mac media, choose this Mac to enter the code. To scan the QR, use Other ways to pair.")
                                    .font(.callout)
                                    .foregroundStyle(.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                                Text("Expires in \(remaining / 60):\(String(format: "%02d", remaining % 60))")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(.secondary)
                            }
                        }
                    } else {
                        Text("This pairing code expired.").foregroundStyle(.secondary)
                        Button("Get a new code", action: model.pair).disabled(model.busy)
                    }
                }
            }
        } else {
            HStack {
                if let message = model.message {
                    Label(message, systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                } else {
                    Text(trustedDevices).foregroundStyle(.secondary)
                }
                Spacer()
                Button(model.message == nil ? "Pair an Aura" : "Pair another Aura", action: model.pair)
                    .disabled(model.busy || !model.status.running || model.status.folders.isEmpty)
            }
            .font(.callout)
        }
    }

    private var actions: some View {
        HStack {
            if model.status.running {
                Button("Stop Sharing", action: model.stop)
            } else {
                Button("Start Sharing", action: model.start)
                    .disabled(model.status.folders.isEmpty)
            }
            Spacer()
            Button("Quit") { NSApp.terminate(nil) }.keyboardShortcut("q")
        }
        .disabled(model.busy)
    }

    private var trustedDevices: String {
        switch model.status.trustedDevices {
        case 0: "No paired Auras"
        case 1: "1 paired Aura"
        default: "\(model.status.trustedDevices) paired Auras"
        }
    }
}

private struct ShareConnectionStatus: View {
    let status: ShareStatus

    var body: some View {
        if !status.running {
            Label("Sharing stopped", systemImage: "circle")
                .foregroundStyle(.secondary)
        } else if status.streaming {
            Label("Aura streaming", systemImage: "play.circle.fill")
                .foregroundStyle(.green)
        } else if let timestamp = status.lastContact {
            TimelineView(.periodic(from: .now, by: 5)) { context in
                let seen = Date(timeIntervalSince1970: timestamp)
                if context.date.timeIntervalSince(seen) < 45 {
                    Label("Aura connected", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                } else {
                    Label {
                        HStack(spacing: 4) {
                            Text("Aura last seen")
                            Text(seen, style: .relative)
                            Text("ago")
                        }
                    } icon: {
                        Image(systemName: "clock")
                    }
                    .foregroundStyle(.secondary)
                }
            }
        } else {
            Label("Sharing · Waiting for Aura", systemImage: "dot.radiowaves.left.and.right")
                .foregroundStyle(.secondary)
        }
    }
}
