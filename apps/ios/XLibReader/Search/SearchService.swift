import AppleShared
import Foundation

struct SearchResult: Identifiable, Hashable, Sendable {
    let id: Int64
    let offset: Int64
    let excerpt: String
    let highlights: [Range<Int>]
    let matchOffsets: [Int64]
    var highlight: Range<Int> { highlights[0] }
}

actor SearchService {
    func search(url: URL, book: Book, query: String, from startOffset: Int64, limit: Int = 200) throws -> [SearchResult] {
        try searchBatch(url: url, book: book, query: query, from: startOffset, limit: limit).results
    }

    struct Batch: Sendable {
        let results: [SearchResult]
        let nextOffset: Int64
        let exhausted: Bool
    }

    func searchBatch(url: URL, book: Book, query: String, from startOffset: Int64, to endOffset: Int64? = nil, limit: Int = 200) throws -> Batch {
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (2...32).contains(needle.count) else { throw SearchError.invalidQuery }
        let end = min(book.fileSize, max(0, endOffset ?? book.fileSize))
        let batchLimit = min(200, max(1, limit))
        var offset = max(0, startOffset)
        var results: [SearchResult] = []
        var carry = ""
        var nextMatchOffset = offset
        while offset < end {
            try Task.checkCancellation()
            let segment = try SegmentSource.read(from: url, offset: offset, maximumBytes: 64 * 1_024, encoding: book.encoding)
            guard segment.byteCount > 0 else { break }
            let carryBytes = book.encoding.encodedByteCount(of: carry) ?? 0
            let combinedStart = segment.startOffset - Int64(carryBytes)
            let combined = carry + segment.text
            let combinedMap = try ByteOffsetMap(text: combined, encoding: book.encoding)
            let text = combined as NSString
            // Delay the trailing query and right context until the next read.
            // Retain left context too, without changing original byte offsets.
            let suffix = String(combined.suffix(needle.count + 40))
            let pending = String(combined.suffix(needle.count + 20))
            let safeEnd = segment.endOffset >= end ? text.length : text.length - pending.utf16.count
            var range = NSRange(location: 0, length: text.length)
            while range.length > 0 {
                try Task.checkCancellation()
                let found = text.range(of: needle, options: [.caseInsensitive], range: range)
                if found.location == NSNotFound { break }
                if found.location >= safeEnd { break }
                let byte = try combinedMap.byteOffset(forUTF16Index: found.location)
                let absoluteOffset = combinedStart + Int64(byte)
                let overlapsPrevious = absoluteOffset < nextMatchOffset
                let matchEnd = combinedStart + Int64(try combinedMap.byteOffset(forUTF16Index: found.location + found.length))
                if absoluteOffset >= end { break }
                if absoluteOffset >= nextMatchOffset && matchEnd <= end {
                    let lower = try combinedMap.utf16Index(forByteOffset: Int(max(0, nextMatchOffset - combinedStart)))
                    let upper = try combinedMap.utf16Index(forByteOffset: Int(min(Int64(combinedMap.totalBytes), end - combinedStart)))
                    let snippet = SearchSnippet(source: text, first: found, query: needle, lowerBound: lower, upperBound: upper)
                    let positions = try snippet.matches.map { combinedStart + Int64(try combinedMap.byteOffset(forUTF16Index: $0.location)) }
                    nextMatchOffset = combinedStart + Int64(try combinedMap.byteOffset(forUTF16Index: snippet.matchedThrough))
                    results.append(SearchResult(id: absoluteOffset, offset: absoluteOffset, excerpt: snippet.text, highlights: snippet.highlights, matchOffsets: positions))
                    if results.count == batchLimit {
                        return Batch(results: results, nextOffset: nextMatchOffset, exhausted: nextMatchOffset >= end)
                    }
                    let next = snippet.matchedThrough
                    range = NSRange(location: next, length: text.length - next)
                    continue
                }
                // Overlap retained from an earlier segment may begin before
                // the last accepted match; do not let it skip the next match.
                let next = overlapsPrevious
                    ? found.location + 1 : found.location + max(1, found.length)
                range = NSRange(location: next, length: text.length - next)
            }
            carry = suffix
            offset = segment.endOffset
        }
        return Batch(results: results, nextOffset: end, exhausted: true)
    }
}

enum SearchError: LocalizedError {
    case invalidQuery
    var errorDescription: String? { "请输入 2–32 个字符" }
}
