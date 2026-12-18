import SwiftUI
import UIKit

/// Settings, under Models: the team's "Save new objects to teach the camera" switch (off by default), how many
/// pictures are kept, and a way to share or delete them. Nothing is ever uploaded by the app.
struct TeachingExamplesCard: View {
    @AppStorage(TeachingExamples.enabledKey) private var saving = false
    @ObservedObject private var appLang = AppLangObserver.shared
    @State private var count = TeachingExamples.shared.count
    @State private var shareURL: URL?
    @State private var confirmDelete = false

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
                        shareURL = TeachingExamples.shared.exportZip()
                    }
                    .buttonStyle(.bordered)
                    Button(L("Delete saved pictures"), role: .destructive) { confirmDelete = true }
                        .buttonStyle(.bordered)
                }
            }
        }
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(.ultraThinMaterial.opacity(0.3)))
        .onAppear { count = TeachingExamples.shared.count }
        .sheet(isPresented: Binding(get: { shareURL != nil }, set: { if !$0 { shareURL = nil } })) {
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

private struct TeachingShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context _: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_: UIActivityViewController, context _: Context) {}
}
