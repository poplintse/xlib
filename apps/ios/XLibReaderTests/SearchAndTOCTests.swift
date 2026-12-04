import AppleShared
import Foundation
import XCTest
@testable import XLibReader

final class SearchAndTOCTests: XCTestCase {
    func testGroupedBatchCursorsKeepOriginalOffsetsInAllSupportedEncodings() async throws {
        let prefix = String(repeating:"中",count:40_000)
        let group = "苹果 苹果" + String(repeating:"后",count:40)
        for encoding in TextEncoding.allCases {
            let url = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString+".txt")
            defer {try? FileManager.default.removeItem(at:url)}
            let bytes = try XCTUnwrap((prefix+group+"苹果").data(using:encoding.foundationEncoding))
            try bytes.write(to:url)
            let book = Book(id:UUID(),title:"encoding",sourceName:"test.txt",author:"",relativePath:"",fileSize:Int64(bytes.count),modifiedAt:.now,encoding:encoding,offset:0,updatedAt:.now,schemaVersion:Book.schemaVersion)
            let service = SearchService()
            let first = try await service.searchBatch(url:url,book:book,query:"苹果",from:0,limit:1)
            let last = try await service.searchBatch(url:url,book:book,query:"苹果",from:first.nextOffset)
            XCTAssertEqual(first.results.count,1)
            XCTAssertEqual(first.results.first?.matchOffsets,[Int64(try XCTUnwrap(encoding.encodedByteCount(of:prefix))),Int64(try XCTUnwrap(encoding.encodedByteCount(of:prefix+"苹果 ")))])
            XCTAssertEqual(last.results.map(\.offset),[Int64(try XCTUnwrap(encoding.encodedByteCount(of:prefix+group)))])
            XCTAssertTrue(last.exhausted)
        }
    }

    func testSnippetUsesTwentyWholeGraphemesAndHighlightsEveryCompleteMatch() {
        let context = String(repeating: "👨‍👩‍👧‍👦e\u{301}", count: 12)
        let source = (context + "needle NEEDLE" + context) as NSString
        let first = source.range(of: "needle")
        let snippet = SearchSnippet(source: source, first: first, query: "needle", lowerBound: 0, upperBound: source.length)
        XCTAssertEqual(snippet.text, String(context.suffix(20)) + "needle NEEDLE" + String(context.prefix(13)))
        XCTAssertEqual(snippet.matches.count, 2)
        for range in snippet.highlights {
            XCTAssertEqual((snippet.text as NSString).substring(with: NSRange(range)).lowercased(), "needle")
        }
        XCTAssertEqual(snippet.matchedThrough, first.location + 13)
    }

    func testDocumentRowsGroupNearbyHitsButKeepIndependentPositionsAndFixedWrapOrigin() throws {
        let row = "needle NEEDLE" + String(repeating: "中", count: 50)
        let text = String(repeating: row, count: 215)
        let origin = (row as NSString).length * 2
        var cursor = ReaderDocumentSearch(unit: 0, offset: origin)
        let first = try cursor.next(query: "needle", count: 1) { _ in text }
        XCTAssertEqual(first.count, 200)
        XCTAssertEqual(first.first?.offset, origin)
        let second = try cursor.next(query: "needle", count: 1) { _ in text }
        XCTAssertEqual(second.count, 13)
        XCTAssertTrue(cursor.exhausted)
        cursor.wrap()
        let prefix = try cursor.next(query: "needle", count: 1) { _ in text }
        XCTAssertEqual(prefix.count, 2)
        XCTAssertTrue(cursor.exhausted)
        let all = first + second + prefix
        XCTAssertEqual(Set(all.map(\.id)).count, 215)
        XCTAssertEqual(all.reduce(0) { $0 + $1.snippet.matches.count }, 430)
        XCTAssertThrowsError(try cursor.next(query: "", count: 1) { _ in text })
    }

    func testSegmentBoundaryIncludesWholeRightContextAndGroupedMatches() async throws {
        let prefix = String(repeating: "x", count: 65_525)
        let after = String(repeating: "😀e\u{301}", count: 30)
        try await withSearchBook(prefix + "needle NEEDLE" + after) { url, book in
            let batch = try await SearchService().searchBatch(url: url, book: book, query: "needle", from: 0)
            let result = try XCTUnwrap(batch.results.first)
            XCTAssertEqual(result.matchOffsets, [65_525, 65_532])
            XCTAssertEqual(result.excerpt, String(prefix.suffix(20)) + "needle NEEDLE" + String(after.prefix(13)))
            XCTAssertEqual(result.highlights.count, 2)
        }
    }

    func testBatchesPreserveNonOverlappingMatchesAcrossSegments() async throws {
        let text = String(repeating: "a", count: 65_541)
        try await withSearchBook(text) { url, book in
            let service = SearchService()
            var cursor: Int64 = 0
            var offsets: [Int64] = []
            while true {
                let batch = try await service.searchBatch(url: url, book: book, query: "AAA", from: cursor)
                XCTAssertLessThanOrEqual(batch.results.count, 200)
                offsets += batch.results.flatMap(\.matchOffsets)
                if batch.exhausted { break }
                XCTAssertGreaterThan(batch.nextOffset, cursor)
                cursor = batch.nextOffset
            }
            XCTAssertEqual(offsets, stride(from: Int64(0), to: Int64(text.utf8.count - 2), by: 3).map { $0 })
        }
    }

    func testExactlyTwoHundredResultsCanConfirmRangeEnd() async throws {
        try await withSearchBook(String(repeating: "Hello " + String(repeating:"中",count:40), count: 200)) { url, book in
            let service = SearchService()
            let first = try await service.searchBatch(url: url, book: book, query: "hello", from: 0)
            XCTAssertEqual(first.results.count, 200)
            XCTAssertFalse(first.exhausted)
            let last = try await service.searchBatch(url: url, book: book, query: "hello", from: first.nextOffset)
            XCTAssertTrue(last.exhausted)
            XCTAssertTrue(last.results.isEmpty)
        }
    }

    func testNonOverlappingMatchAtReadBoundary() async throws {
        try await withSearchBook(String(repeating: "x", count: 65_530) + "aaaaaaaaaaaa") { url, book in
            let batch = try await SearchService().searchBatch(url: url, book: book, query: "AAA", from: 0)
            XCTAssertEqual(batch.results.flatMap(\.matchOffsets), [65_530, 65_533, 65_536, 65_539])
        }
    }

    func testUTF16BatchCursorUsesBytes() async throws {
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        let data = try XCTUnwrap(("前苹果" + String(repeating:"中",count:40) + "苹果后").data(using: .utf16LittleEndian))
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let book = Book(id: UUID(), title: "UTF16", sourceName: "test.txt", author: "", relativePath: "", fileSize: Int64(data.count), modifiedAt: .now, encoding: .utf16LittleEndian, offset: 0, updatedAt: .now, schemaVersion: 1)
        let service = SearchService()
        let first = try await service.searchBatch(url: url, book: book, query: "苹果", from: 0, limit: 1)
        XCTAssertEqual(first.results.first?.offset, 2)
        XCTAssertEqual(first.nextOffset, 6)
        let second = try await service.searchBatch(url: url, book: book, query: "苹果", from: first.nextOffset)
        XCTAssertEqual(second.results.map(\.offset), [86])
    }

    func testWrapStopsAtOriginalStartWithoutRepeatingLaterResults() async throws {
        try await withSearchBook("Hello HELLO hello") { url, book in
            let service = SearchService()
            let tail = try await service.searchBatch(url: url, book: book, query: "hello", from: 6)
            let head = try await service.searchBatch(url: url, book: book, query: "hello", from: 0, to: 6)
            XCTAssertEqual(tail.results.flatMap(\.matchOffsets), [6, 12])
            XCTAssertEqual(head.results.map(\.offset), [0])
            XCTAssertTrue(head.exhausted)
            let cut = try await service.searchBatch(url: url, book: book, query: "hello", from: 0, to: 3)
            XCTAssertTrue(cut.results.isEmpty)
        }
    }

    func testGraphemeQueryLengthAndOriginalByteOffsets() async throws {
        let family = "👨‍👩‍👧‍👦"
        let queries = ["😀😀", "e\u{301}e\u{301}", family + family, String(repeating: "中", count: 32)]
        for query in queries {
            try await withSearchBook("前" + query + "后") { url, book in
                let batch = try await SearchService().searchBatch(url: url, book: book, query: "  " + query + " \n", from: 0)
                XCTAssertEqual(batch.results.map(\.offset), [3])
            }
        }
        try await withSearchBook("😀😀") { url, book in
            for query in ["😀", family, String(repeating: "中", count: 33)] {
                do {
                    _ = try await SearchService().searchBatch(url: url, book: book, query: query, from: 0)
                    XCTFail("Invalid query accepted")
                } catch SearchError.invalidQuery { }
            }
        }
    }

    private func withSearchBook(_ text: String, check: (URL, Book) async throws -> Void) async throws {
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        let data = Data(text.utf8)
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let book = Book(id: UUID(), title: "搜索", sourceName: "test.txt", author: "", relativePath: "", fileSize: Int64(data.count), modifiedAt: .now, encoding: .utf8, offset: 0, updatedAt: .now, schemaVersion: 1)
        try await check(url, book)
    }

    func testSearchAndTOCUseAbsoluteByteOffsets() async throws {
        let text = "序言\n第一章 开始\n苹果香蕉苹果\n第二章 继续\n结束"
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        try text.data(using: .utf8)!.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let size = Int64(try Data(contentsOf: url).count)
        let book = Book(id: UUID(), title: "测试", sourceName: "test.txt", author: "", relativePath: "", fileSize: size, modifiedAt: .now, encoding: .utf8, offset: 0, updatedAt: .now, schemaVersion: 1)
        let results = try await SearchService().search(url: url, book: book, query: "苹果", from: 0)
        XCTAssertEqual(results.count, 1)
        XCTAssertEqual(results[0].matchOffsets.count, 2)
        XCTAssertLessThan(results[0].matchOffsets[0], results[0].matchOffsets[1])
        let toc = try await TocService().build(url: url, book: book)
        XCTAssertEqual(toc.map(\.title), ["第一章 开始", "第二章 继续"])
        XCTAssertLessThan(toc[0].offset, toc[1].offset)
    }

    func testSearchFindsMatchAcrossSegmentBoundary() async throws {
        let prefix = String(repeating: "a", count: 64 * 1_024 - 1)
        let text = prefix + "苹果" + "结尾"
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        let data = text.data(using: .utf8)!
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let book = Book(id: UUID(), title: "边界", sourceName: "boundary.txt", author: "", relativePath: "", fileSize: Int64(data.count), modifiedAt: .now, encoding: .utf8, offset: 0, updatedAt: .now, schemaVersion: 1)
        let results = try await SearchService().search(url: url, book: book, query: "苹果", from: 0)
        XCTAssertEqual(results.count, 1)
        XCTAssertEqual(results.first?.offset, Int64(prefix.utf8.count))
    }

    func testTOCRecoversAfterAnInvalidLeadingByte() async throws {
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        var data = Data([0xFF])
        data.append("第一章 开始\n正文".data(using: .utf8)!)
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let book = Book(
            id: UUID(), title: "边界恢复", sourceName: "recovery.txt", author: "", relativePath: "",
            fileSize: Int64(data.count), modifiedAt: .now, encoding: .utf8, offset: 0, updatedAt: .now,
            schemaVersion: Book.schemaVersion
        )
        let toc = try await TocService().build(url: url, book: book)

        XCTAssertEqual(toc.map(\.title), ["第一章 开始"])
        XCTAssertEqual(toc.first?.offset, 1)
    }

    func testTOCUsesVolumeOnlyHeadingsForTopLevelStyling() async throws {
        let text = """
        第一卷 启程
        第一卷 第一章 初见
        第八十五章 继续
        第八十六章 卷土重来
        第二卷
        第八十七章 远行
        卷三：归途
        """
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        let data = try XCTUnwrap(text.data(using: .utf8))
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let book = Book(
            id: UUID(), title: "层级", sourceName: "levels.txt", author: "", relativePath: "",
            fileSize: Int64(data.count), modifiedAt: .now, encoding: .utf8, offset: 0, updatedAt: .now,
            schemaVersion: Book.schemaVersion
        )
        let toc = try await TocService().build(url: url, book: book)

        XCTAssertEqual(toc.map(\.level), [0, 1, 1, 1, 0, 1, 0])
    }
}
