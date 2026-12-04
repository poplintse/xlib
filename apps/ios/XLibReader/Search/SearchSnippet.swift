import Foundation

/// Display-only grouping. Positions remain offsets into the unmodified source.
struct SearchSnippet: Hashable, Sendable {
    let text: String
    let highlights: [Range<Int>]
    let matches: [NSRange]
    var matchedThrough: Int { NSMaxRange(matches.last!) }

    init(source: NSString, first: NSRange, query: String, lowerBound: Int, upperBound: Int) {
        var left = first.location, right = NSMaxRange(first)
        // Count extended grapheme clusters, never split an emoji/combining mark.
        for _ in 0..<20 where left > lowerBound {
            left = max(lowerBound, source.rangeOfComposedCharacterSequence(at: left - 1).location)
        }
        for _ in 0..<20 where right < upperBound {
            let next = NSMaxRange(source.rangeOfComposedCharacterSequence(at: right))
            if next > upperBound { break }
            right = next
        }
        var ranges = [first], cursor = NSMaxRange(first)
        while cursor < right {
            let match = source.range(of: query, options: [.caseInsensitive], range: NSRange(location: cursor, length: right - cursor))
            guard match.location != NSNotFound else { break }
            ranges.append(match); cursor = NSMaxRange(match)
        }
        text = source.substring(with: NSRange(location: left, length: right - left))
        matches = ranges
        highlights = ranges.map { ($0.location - left)..<(NSMaxRange($0) - left) }
    }
}

struct ReaderSearchHit: Identifiable, Hashable, Sendable {
    let unit: Int
    let offset: Int
    let length: Int
    let snippet: SearchSnippet
    var id: String { "\(unit).\(offset)" }
    var excerpt: String { snippet.text }
}

/// iOS result-row cursor, independent of the shared raw-match compatibility API.
struct ReaderDocumentSearch {
    private var unit: Int
    private var offset: Int
    private let originUnit: Int
    private let originOffset: Int
    private var wrapping = false
    private(set) var exhausted = false
    init(unit: Int, offset: Int) {
        self.unit = unit; self.offset = offset; originUnit = unit; originOffset = offset
    }
    mutating func wrap() { unit = 0; offset = 0; wrapping = true; exhausted = false }
    mutating func next(query: String, count: Int, limit: Int = 200, unitBudget: Int = 4, text: (Int) throws -> String) throws -> [ReaderSearchHit] {
        guard (2...32).contains(query.count) else { throw SearchError.invalidQuery }
        guard !exhausted else { return [] }
        var hits: [ReaderSearchHit] = [], scanned = 0
        while unit < count {
            try Task.checkCancellation()
            if wrapping && unit > originUnit { break }
            let source = try text(unit) as NSString
            let end = wrapping && unit == originUnit ? min(source.length, originOffset) : source.length
            while offset < end {
                try Task.checkCancellation()
                let first = source.range(of: query, options: [.caseInsensitive], range: NSRange(location: offset, length: end - offset))
                guard first.location != NSNotFound else { break }
                let snippet = SearchSnippet(source: source, first: first, query: query, lowerBound: offset, upperBound: end)
                hits.append(ReaderSearchHit(unit: unit, offset: first.location, length: first.length, snippet: snippet))
                offset = snippet.matchedThrough
                if hits.count == min(200, max(1, limit)) { return hits }
            }
            unit += 1; offset = 0; scanned += 1
            if scanned >= unitBudget && unit < count { return hits }
        }
        exhausted = true
        return hits
    }
}
