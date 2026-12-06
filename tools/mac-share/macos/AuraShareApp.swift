import AppKit
import Combine
import SwiftUI

@main
struct AuraShareApp {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        let delegate = ShareAppDelegate()
        app.delegate = delegate
        app.setActivationPolicy(.accessory)
        withExtendedLifetime(delegate) { app.run() }
    }
}

@MainActor
private final class ShareAppDelegate: NSObject, NSApplicationDelegate {
    private let model = ShareModel(client: ShareClient())
    private let popover = NSPopover()
    private var statusItem: NSStatusItem?
    private var statusUpdates: AnyCancellable?

    func applicationDidFinishLaunching(_ notification: Notification) {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.button?.target = self
        item.button?.action = #selector(toggleShare)
        statusItem = item
        statusUpdates = model.$status.sink { [weak self] status in self?.updateIcon(status) }
        popover.behavior = .transient
        popover.contentViewController = NSHostingController(
            rootView: SharePopover(model: model, chooseFolders: openFolderPicker)
        )
        model.open()
        showShare()
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        showShare()
        return true
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        Task {
            let stopped = await model.shutDown()
            sender.reply(toApplicationShouldTerminate: stopped)
        }
        return .terminateLater
    }

    @objc private func toggleShare() {
        if popover.isShown { popover.performClose(nil) }
        else { showShare() }
    }

    private func showShare() {
        guard let button = statusItem?.button, !popover.isShown else { return }
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
    }

    private func updateIcon(_ status: ShareStatus) {
        let recentContact = status.lastContact.map { Date().timeIntervalSince1970 - $0 < 45 } ?? false
        let symbol = status.streaming ? "play.circle.fill" : "dot.radiowaves.left.and.right"
        let state = if !status.running { "Sharing stopped" }
            else if status.streaming { "Aura streaming" }
            else if recentContact { "Aura connected" }
            else { "Sharing" }
        let label = "Aura Share · " + state
        let image = NSImage(systemSymbolName: symbol, accessibilityDescription: label)
        image?.isTemplate = true
        statusItem?.button?.image = image
        statusItem?.button?.toolTip = label
        statusItem?.button?.setAccessibilityLabel(label)
    }

    private func openFolderPicker() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.allowsMultipleSelection = true
        panel.prompt = "Share"
        panel.title = "Choose media folders"
        NSApp.activate(ignoringOtherApps: true)
        panel.begin { [weak self] response in
            guard let self else { return }
            if response == .OK { self.model.add(panel.urls) }
            self.showShare()
        }
    }
}
