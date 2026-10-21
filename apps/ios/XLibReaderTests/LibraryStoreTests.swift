import Foundation
import XCTest
@testable import XLibReader

final class LibraryStoreTests: XCTestCase {
    func testSingleBookDeletionRemovesOnlyItsLocalFileProgressBookmarksAndTOC() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = testLibraryStore(root: root)
        let source = root.appending(path: "source.txt")
        try Data("第一章\n本地删除验证。".utf8).write(to: source)
        let target = try await store.importBook(from: source)
        let other = try await store.importBook(from: source)
        for book in [target, other] {
            try await store.saveProgress(bookID: book.id, offset: 3, updatedAt: Date(timeIntervalSince1970: 1_700_000_000))
            _ = try await store.addBookmark(bookID: book.id, offset: 3, excerpt: "书签")
            try await store.saveTOC([TocEntry(id: UUID(), title: "第一章", offset: 0, level: 0)], for: book)
        }
        let targetURL = await store.url(for: target)
        let otherURL = await store.url(for: other)
        try await store.deleteBooks(ids: [target.id])
        let remaining = try await store.load()
        let deletedMarks = try await store.bookmarks(for: target.id)
        let deletedTOC = try await store.cachedTOC(for: target)
        let otherMarks = try await store.bookmarks(for: other.id)
        let otherTOC = try await store.cachedTOC(for: other)
        XCTAssertEqual(remaining.map(\.id), [other.id])
        XCTAssertEqual(remaining.first?.offset, 3)
        XCTAssertEqual(remaining.first?.updatedAt, Date(timeIntervalSince1970: 1_700_000_000))
        XCTAssertFalse(FileManager.default.fileExists(atPath: targetURL.path))
        XCTAssertTrue(deletedMarks.isEmpty)
        XCTAssertNil(deletedTOC)
        XCTAssertTrue(FileManager.default.fileExists(atPath: otherURL.path))
        XCTAssertEqual(otherMarks.count, 1)
        XCTAssertEqual(otherTOC?.count, 1)
    }

    func testImportAndReloadPreserveUnknownAndRealReadingTimes() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        let source = root.appending(path: "source.txt")
        try Data("阅读时间测试正文".utf8).write(to: source)
        let libraryRoot = root.appending(path: "library")
        let store = testLibraryStore(root: libraryRoot)
        var book = try await store.importBook(from: source)
        XCTAssertEqual(book.updatedAt.timeIntervalSince1970, 0)
        book.title = "编辑不产生阅读时间"
        try await store.updateBook(book)
        let unread = try await testLibraryStore(root: libraryRoot).load()
        XCTAssertEqual(unread.first?.updatedAt.timeIntervalSince1970, 0)
        let realTime = Date(timeIntervalSince1970: 1_700_000_000)
        try await store.saveProgress(bookID: book.id, offset: 3, updatedAt: realTime)
        let read = try await testLibraryStore(root: libraryRoot).load()
        XCTAssertEqual(read.first?.updatedAt, realTime)
        XCTAssertEqual(read.first?.offset, 3)
    }

    func testBookmarkUniquenessPreservesOriginalAndOtherPositions() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = testLibraryStore(root: root)
        let firstSource = root.appending(path: "first.txt")
        let secondSource = root.appending(path: "second.txt")
        try Data("first".utf8).write(to: firstSource)
        try Data("second".utf8).write(to: secondSource)
        let bookID = try await store.importBook(from: firstSource).id
        let otherBookID = try await store.importBook(from: secondSource).id
        let original = try await store.addBookmark(bookID: bookID, offset: 100, excerpt: "原摘要")
        do {
            _ = try await store.addBookmark(bookID: bookID, offset: 100, excerpt: "新摘要")
            XCTFail("Duplicate position accepted")
        } catch BookmarkError.duplicatePosition { }
        let adjacent = try await store.addBookmark(bookID: bookID, offset: 101, excerpt: "邻近位置")
        let other = try await store.addBookmark(bookID: otherBookID, offset: 100, excerpt: "另一书")
        let reopened = testLibraryStore(root: root)
        let marks = try await reopened.bookmarks(for: bookID)
        XCTAssertEqual(marks.map(\.id), [original.id, adjacent.id])
        XCTAssertEqual(marks.first?.excerpt, "原摘要")
        XCTAssertEqual(try XCTUnwrap(marks.first).createdAt.timeIntervalSince1970, original.createdAt.timeIntervalSince1970, accuracy: 1)
        try await reopened.removeBookmark(id: original.id)
        let remaining = try await reopened.bookmarks(for: bookID)
        let otherMarks = try await reopened.bookmarks(for: other.bookID)
        XCTAssertEqual(remaining.map(\.id), [adjacent.id])
        XCTAssertEqual(otherMarks.map(\.id), [other.id])
        try await reopened.removeBookmark(id: adjacent.id)
        let empty = try await reopened.bookmarks(for: bookID)
        XCTAssertTrue(empty.isEmpty)
    }

    func testImportEditProgressBookmarkAndDelete() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let source = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        try "第一章\n你好，世界🙂\n".data(using: .utf8)!.write(to: source)
        defer { try? FileManager.default.removeItem(at: root); try? FileManager.default.removeItem(at: source) }
        let store = testLibraryStore(root: root)
        var book = try await store.importBook(from: source)
        let importedBooks = try await store.load()
        XCTAssertEqual(importedBooks.count, 1)
        XCTAssertEqual(book.encoding, .utf8)
        book.title = "新书名"
        try await store.updateBook(book)
        try await store.saveProgress(bookID: book.id, offset: 4)
        let mark = try await store.addBookmark(bookID: book.id, offset: 4, excerpt: "你好")
        let marks = try await store.bookmarks(for: book.id)
        let updatedBooks = try await store.load()
        XCTAssertEqual(marks.map(\.id), [mark.id])
        XCTAssertEqual(marks.first?.bookID, mark.bookID)
        XCTAssertEqual(marks.first?.offset, mark.offset)
        XCTAssertEqual(marks.first?.excerpt, mark.excerpt)
        XCTAssertEqual(
            try XCTUnwrap(marks.first).createdAt.timeIntervalSince1970,
            mark.createdAt.timeIntervalSince1970,
            accuracy: 0.001
        )
        XCTAssertEqual(updatedBooks.first?.title, "新书名")
        XCTAssertEqual(updatedBooks.first?.offset, 4)
        try await store.deleteBooks(ids: [book.id])
        let remainingBooks = try await store.load()
        XCTAssertTrue(remainingBooks.isEmpty)
    }

    func testSettingsNormalization() async {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let database = testDatabase(root: root)
        await MainActor.run {
            let store = SettingsStore(database: database)
            store.update { $0.fontSize = 100; $0.autoPageSeconds = 1 }
            XCTAssertEqual(store.settings.fontSize, 34)
            XCTAssertEqual(store.settings.autoPageSeconds, 3)
        }
    }

    func testScreenLockIconMatchesEnabledState() {
        var settings = ReaderSettings()
        XCTAssertEqual(settings.screenLockIconName, "lock.open")

        settings.keepScreenAwake = true
        XCTAssertEqual(settings.screenLockIconName, "lock.fill")
    }

    func testTOCCachePresenceAndDeletion() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let source = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        try "第一章 开始\n正文\n".data(using: .utf8)!.write(to: source)
        defer { try? FileManager.default.removeItem(at: root); try? FileManager.default.removeItem(at: source) }

        let store = testLibraryStore(root: root)
        let book = try await store.importBook(from: source)
        var cachedBookIDs = try await store.booksWithCachedTOC([book])
        XCTAssertTrue(cachedBookIDs.isEmpty)

        try await store.saveTOC([], for: book)
        cachedBookIDs = try await store.booksWithCachedTOC([book])
        let emptyTOC = try await store.cachedTOC(for: book)
        XCTAssertEqual(cachedBookIDs, [book.id])
        XCTAssertEqual(emptyTOC, [])

        try await store.deleteTOC(for: book.id)
        cachedBookIDs = try await store.booksWithCachedTOC([book])
        let deletedTOC = try await store.cachedTOC(for: book)
        XCTAssertTrue(cachedBookIDs.isEmpty)
        XCTAssertNil(deletedTOC)
    }

    @MainActor
    func testLibraryModelGeneratesAndDeletesTOC() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let source = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        try "第一章 开始\n正文\n第二章 继续\n".data(using: .utf8)!.write(to: source)
        defer { try? FileManager.default.removeItem(at: root); try? FileManager.default.removeItem(at: source) }

        let store = testLibraryStore(root: root)
        let book = try await store.importBook(from: source)
        let model = LibraryModel(store: store)
        await model.load()

        await model.generateTOC(ids: [book.id])
        let generatedTOC = try await store.cachedTOC(for: book)
        XCTAssertEqual(model.booksWithTOC, [book.id])
        XCTAssertEqual(generatedTOC?.count, 2)

        await model.deleteTOC(ids: [book.id])
        let deletedTOC = try await store.cachedTOC(for: book)
        XCTAssertTrue(model.booksWithTOC.isEmpty)
        XCTAssertNil(deletedTOC)
    }
}
