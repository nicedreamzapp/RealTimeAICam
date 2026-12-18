import SwiftUI
import UIKit

/// Settings, under Models: the team's "Save new objects to teach the camera" switch (off by default), how many
/// pictures are kept, and a way to share or delete them. Nothing is ever uploaded by the app.
struct TeachingExamplesCard: View {
    @AppStorage(TeachingExamples.enabledKey) private var saving = false
    @ObservedObject private var appLang = AppLangObserver.shared
    @State private var count = 0
    @State private var shareURL: URL?
    @State private var confirmDelete = false
    @State private var zipping = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Toggle(isOn: $saving) {
                HStack {
                    Image(systemName: "graduationcap").font(.system(size: 20)).foregroundStyle(.indigo)
                    Text(L("Save new objects to teach the camera")).font(.headline)
                }
            }
            .accessibilityLabel(L("Save new objects to teach the camera"))
            .accessibilityHint(L("When on, each time the vision model names something the object camera did not know, that picture and its name are kept on this phone"))

            Text(L("When the vision model names something the object camera did not know, keep that picture and its name on this phone, so a future update can teach the camera. Off unless you turn it on. Nothing is uploaded."))
                .font(.caption)
                .foregroundStyle(.secondary)

            if count > 0 {
                Text(count == 1 ? L("1 picture saved") : L("%ld pictures saved", count))
                    .font(.subheadline)
                HStack(spacing: 12) {
                    Button(L("Share saved pictures")) {
                        guard !zipping else { return }
                        zipping = true
                        // Zipping many pictures takes a moment: off the main thread, the sheet opens when it's ready.
                        Task.detached(priority: .userInitiated) {
                            let url = TeachingExamples.shared.exportZip()
                            await MainActor.run { shareURL = url; zipping = false }
                        }
                    }
                    .buttonStyle(.bordered)
                    .disabled(zipping)
                    Button(L("Delete saved pictures"), role: .destructive) { confirmDelete = true }
                        .buttonStyle(.bordered)
                }
            }
        }
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(.ultraThinMaterial.opacity(0.3)))
        .task { await refreshCount() }
        .onChange(of: saving) { _ in Task { await refreshCount() } }
        // The zip in the temporary folder goes as soon as the share sheet closes.
        .sheet(isPresented: Binding(get: { shareURL != nil }, set: { if !$0 { shareURL = nil } }),
               onDismiss: { TeachingExamples.shared.removeExport() }) {
            if let shareURL { TeachingShareSheet(items: [shareURL]) }
        }
        .alert(L("Delete saved pictures?"), isPresented: $confirmDelete) {
            Button(L("Delete"), role: .destructive) {
                TeachingExamples.shared.deleteAll()
                count = 0
            }
            Button(L("Cancel"), role: .cancel) {}
        }
    }
}

extension TeachingExamplesCard {
    private func refreshCount() async {
        let n = await Task.detached(priority: .utility) { TeachingExamples.shared.count }.value
        count = n
    }
}

private struct TeachingShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context _: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_: UIActivityViewController, context _: Context) {}
}
