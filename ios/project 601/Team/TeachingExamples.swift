import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Step 3 of the team: "Every time the describer names something new, we save that picture and the name. Later
/// we use those saved pictures to teach the spotter."
///
/// Our users are blind: a picture from their camera is never kept unless they turned this on. The switch
/// ("Save new objects to teach the camera", Settings) is OFF by default for everyone. Pictures stay on this
/// phone, out of iCloud backup, and leave it only when the person shares them from Settings. Nothing uploads.
final class TeachingExamples: @unchecked Sendable {
    static let enabledKey = "teamSaveTeachingExamples"
    static let shared = TeachingExamples()

    private let defaults: UserDefaults
    let folder: URL
    private let lock = NSLock()

    init(folder: URL? = nil, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.folder = folder ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("TeachingExamples", isDirectory: true)
    }

    /// Off unless the person turned it on.
    var isEnabled: Bool {
        get { defaults.bool(forKey: Self.enabledKey) }
        set { defaults.set(newValue, forKey: Self.enabledKey) }
    }

    var labelsFile: URL { folder.appendingPathComponent("labels.jsonl") }

    /// Where the share sheet's zip is made. Deleted when the sheet closes and with "Delete saved pictures".
    var exportFile: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("RealTimeAICam-teaching-examples-\(folder.lastPathComponent).zip")
    }

    func removeExport() { try? FileManager.default.removeItem(at: exportFile) }

    /// Saves one named crop when the switch is on. Returns the picture's file, or nil when nothing was saved.
    @discardableResult
    func save(jpeg: Data, name: String, box: CGRect, level: String, date: Date = Date()) -> URL? {
        guard isEnabled, !jpeg.isEmpty else { return nil }
        lock.lock(); defer { lock.unlock() }
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: folder, withIntermediateDirectories: true)
            var dir = folder
            var rv = URLResourceValues(); rv.isExcludedFromBackup = true
            try? dir.setResourceValues(rv)
            let stamp = Int(date.timeIntervalSince1970 * 1000)
            let slug = name.lowercased().map { $0.isLetter || $0.isNumber ? $0 : "-" }.reduce(into: "") { $0.append($1) }
            let file = folder.appendingPathComponent("\(stamp)-\(slug.prefix(24)).jpg")
            try jpeg.write(to: file, options: .atomic)
            let line: [String: Any] = [
                "file": file.lastPathComponent, "name": name, "time": ISO8601DateFormatter().string(from: date),
                "box": [box.minX, box.minY, box.width, box.height].map { ($0 * 1000).rounded() / 1000 },
                "describer": level,
            ]
            let data = try JSONSerialization.data(withJSONObject: line, options: [.sortedKeys]) + Data("\n".utf8)
            if let h = try? FileHandle(forWritingTo: labelsFile) {
                h.seekToEndOfFile(); h.write(data); try? h.close()
            } else {
                try data.write(to: labelsFile, options: .atomic)
            }
            return file
        } catch {
            return nil
        }
    }

    /// How many pictures are saved.
    var count: Int {
        lock.lock(); defer { lock.unlock() }
        let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        return files.filter { $0.hasSuffix(".jpg") }.count
    }

    /// Deletes every saved picture and name.
    func deleteAll() {
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.removeItem(at: folder)
        removeExport()
    }

    /// One zip of the pictures and labels.jsonl, in the temporary folder, for the share sheet. The system zips
    /// a folder when it is read "for uploading" (no third-party zip code). Nil when nothing is saved.
    func exportZip() -> URL? {
        guard count > 0 else { return nil }
        lock.lock(); defer { lock.unlock() }
        var result: URL?
        var coordError: NSError?
        NSFileCoordinator().coordinate(readingItemAt: folder, options: .forUploading, error: &coordError) { zipped in
            let out = exportFile
            try? FileManager.default.removeItem(at: out)
            if (try? FileManager.default.copyItem(at: zipped, to: out)) != nil { result = out }
        }
        return result
    }
}
