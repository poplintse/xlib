import AppleShared
import Foundation
import PDFKit

enum BookmarkError: LocalizedError {
    case duplicatePosition
    var errorDescription: String? { "当前位置已有书签" }
}

actor LibraryStore {
    struct Paths: Sendable {
        let root: URL
        var books: URL { root.appending(path: "Books", directoryHint: .isDirectory) }
        var metadata: URL { root.appending(path: "Metadata", directoryHint: .isDirectory) }
    }

    private let paths: Paths
    private let database: LocalDatabase
    private var loaded = false

    init(root: URL? = nil, database: LocalDatabase) {
        self.database = database
        if let root {
            paths = Paths(root: root)
        } else {
            let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            paths = Paths(root: base.appending(path: "XLibReader", directoryHint: .isDirectory))
        }
    }

    func load() throws -> [Book] {
        try prepareIfNeeded()
        return try database.loadBooks()
    }

    func url(for book: Book) -> URL { paths.root.appending(path: book.relativePath) }
    func documentPosition(bookID: UUID) throws -> LocalDatabase.DocumentPosition? { try database.documentPosition(bookID: bookID) }
    func saveDocumentPosition(bookID: UUID, hash: String, locator: DocumentLocator, readAt: Date) throws { try database.saveDocumentPosition(bookID: bookID, hash: hash, locator: locator, readAt: readAt) }
    func documentBookmarks(bookID: UUID) throws -> [DocumentBookmark] { try database.documentBookmarks(bookID: bookID) }
    func addDocumentBookmark(bookID: UUID, locator: DocumentLocator, excerpt: String) throws { try database.addDocumentBookmark(bookID: bookID, locator: locator, excerpt: excerpt) }
    func removeDocumentBookmark(id: UUID) throws { try database.removeDocumentBookmark(id: id) }
    func documentIdentity(book: Book) async throws -> SyncBookKey { try await SyncStateStore(database: database).identity(for: book, fileURL: url(for: book)).key }
    func documentSyncConfiguration() -> (String, String?) {
        (database.syncString(for: SyncServerConfiguration.storageKey) ?? SyncServerConfiguration.resolvedAddress(), database.syncString(for: SyncServerConfiguration.credentialServerKey))
    }


    func importBook(from sourceURL: URL) throws -> Book {
        try prepareIfNeeded()
        let scoped = sourceURL.startAccessingSecurityScopedResource()
        defer { if scoped { sourceURL.stopAccessingSecurityScopedResource() } }

        let id = UUID()
        let temporary = paths.books.appending(path: ".\(id.uuidString).importing")
        do {
            try coordinatedCopy(from: sourceURL, to: temporary)
            let headerHandle = try FileHandle(forReadingFrom: temporary)
            let header = try headerHandle.read(upToCount: 5) ?? Data()
            try headerHandle.close()
            let format: String
            if header.starts(with: Data("%PDF-".utf8)) {
                format = "pdf"
                guard let pdf = PDFDocument(url: temporary), pdf.isLocked || (1...100_000).contains(pdf.pageCount) else { throw DocumentError.unsupported("PDF 损坏或页数不受支持") }
            } else if header.starts(with: Data([0x50,0x4b])) {
                format = "epub"
                _ = try EPUBDocument(url: temporary)
            } else {
                guard !["pdf","epub"].contains(sourceURL.pathExtension.lowercased()) else { throw DocumentError.unsupported("文件内容与格式不符") }
                format = "txt"
            }
            let destination = paths.books.appending(path: "\(id.uuidString).\(format)")
            let encoding = format == "txt" ? try TextEncoding.detect(at: temporary) : TextEncoding.utf8
            let values = try temporary.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            try FileManager.default.moveItem(at: temporary, to: destination)
            var book = Book(
                id: id,
                title: sourceURL.deletingPathExtension().lastPathComponent,
                sourceName: sourceURL.lastPathComponent,
                author: "",
                relativePath: "Books/\(id.uuidString).\(format)",
                fileSize: Int64(values.fileSize ?? 0),
                modifiedAt: values.contentModificationDate ?? .now,
                encoding: encoding,
                offset: 0,
                // Importing is not a reading event; retain the existing Date storage format.
                updatedAt: Date(timeIntervalSince1970: 0),
                schemaVersion: Book.schemaVersion
            )
            book.format = format
            book.title = book.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "未命名书籍" : book.title
            do { try database.insertBook(book) }
            catch {
                try? FileManager.default.removeItem(at: destination)
                throw error
            }
            return book
        } catch {
            try? FileManager.default.removeItem(at: temporary)
            throw error
        }
    }

    func updateBook(_ book: Book) throws {
        try prepareIfNeeded()
        try database.updateBook(book)
    }

    func saveProgress(bookID: UUID, offset: Int64, updatedAt: Date = .now) throws {
        try prepareIfNeeded()
        try database.saveProgress(bookID: bookID, offset: offset, updatedAt: updatedAt)
    }

    func deleteBooks(ids: Set<UUID>) throws {
        try prepareIfNeeded()
        try database.deleteBooks(ids: ids)
    }

    func bookmarks(for bookID: UUID) throws -> [Bookmark] {
        try prepareIfNeeded()
        return try database.bookmarks(bookID: bookID)
    }

    func addBookmark(bookID: UUID, offset: Int64, excerpt: String) throws -> Bookmark {
        try prepareIfNeeded()
        let bookmark = Bookmark(id: UUID(), bookID: bookID, offset: offset, excerpt: excerpt, createdAt: .now)
        try database.addBookmark(bookmark)
        return bookmark
    }

    func removeBookmark(id: UUID) throws {
        try prepareIfNeeded()
        try database.removeBookmark(id: id)
    }

    func cachedTOC(for book: Book) throws -> [TocEntry]? {
        try prepareIfNeeded()
        return try database.cachedTOC(for: book)
    }

    func booksWithCachedTOC(_ books: [Book]) throws -> Set<UUID> {
        try prepareIfNeeded()
        return try database.booksWithCachedTOC(books)
    }

    func saveTOC(_ entries: [TocEntry], for book: Book) throws {
        try prepareIfNeeded()
        let document = TocDocument(
            schemaVersion: TocDocument.schemaVersion,
            fileSize: book.fileSize,
            modifiedAt: book.modifiedAt,
            entries: entries
        )
        try database.saveTOC(document, bookID: book.id)
    }

    func deleteTOC(for bookID: UUID) throws {
        try prepareIfNeeded()
        try database.deleteTOC(bookID: bookID)
    }

    private func prepareIfNeeded() throws {
        guard !loaded else { return }
        try FileManager.default.createDirectory(at: paths.books, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: paths.metadata, withIntermediateDirectories: true)
        let references = Set(try database.loadBooks().map { URL(fileURLWithPath: $0.relativePath).lastPathComponent })
        let contents = try FileManager.default.contentsOfDirectory(at: paths.books, includingPropertiesForKeys: nil)
        for url in contents {
            let managed = UUID(uuidString: url.deletingPathExtension().lastPathComponent) != nil && ["txt","pdf","epub"].contains(url.pathExtension)
            if url.lastPathComponent.hasSuffix(".importing") || (managed && !references.contains(url.lastPathComponent)) { try? FileManager.default.removeItem(at: url) }
        }
        loaded = true
    }

    private func coordinatedCopy(from source: URL, to destination: URL) throws {
        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator().coordinate(readingItemAt: source, options: [], error: &coordinationError) { coordinatedURL in
            do {
                let input = try FileHandle(forReadingFrom: coordinatedURL)
                FileManager.default.createFile(atPath: destination.path, contents: nil)
                let output = try FileHandle(forWritingTo: destination)
                defer { try? input.close(); try? output.close() }
                var copied: Int64 = 0
                var documentLike = ["pdf","epub"].contains(source.pathExtension.lowercased())
                while true {
                    try Task.checkCancellation()
                    let chunk = try input.read(upToCount: 256 * 1_024) ?? Data()
                    if chunk.isEmpty { break }
                    if copied == 0, chunk.starts(with:Data("%PDF-".utf8)) || chunk.starts(with:Data([0x50,0x4b])) {documentLike = true}
                    copied += Int64(chunk.count)
                    if copied > 256 * 1024 * 1024, documentLike { throw DocumentError.unsupported("文档超过 256 MiB") }
                    try output.write(contentsOf: chunk)
                }
                try output.synchronize()
            } catch { copyError = error }
        }
        if let coordinationError { throw coordinationError }
        if let copyError { throw copyError }
    }
}
