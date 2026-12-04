import SwiftUI
import UIKit
import OSLog

@MainActor
private enum SearchPerformanceDiagnostics {
#if XLIB_P8_DEVICE_PERFORMANCE
    private static let signposter = OSSignposter(
        subsystem: Bundle.main.bundleIdentifier ?? "XLibReader",
        category: "ReaderPerformance"
    )
    private static var firstResultInterval: OSSignpostIntervalState?
    private static var completionInterval: OSSignpostIntervalState?
#endif

    static func begin() {
#if XLIB_P8_DEVICE_PERFORMANCE
        firstResultInterval = signposter.beginInterval("SearchFirstResult")
        completionInterval = signposter.beginInterval("SearchOver200Completion")
#endif
    }

    static func received(totalResultCount: Int) {
#if XLIB_P8_DEVICE_PERFORMANCE
        if totalResultCount > 0, let interval = firstResultInterval {
            signposter.endInterval("SearchFirstResult", interval)
            firstResultInterval = nil
        }
        if totalResultCount > 200, let interval = completionInterval {
            signposter.endInterval("SearchOver200Completion", interval)
            completionInterval = nil
        }
#endif
    }

    static func cancel() {
#if XLIB_P8_DEVICE_PERFORMANCE
        firstResultInterval = nil
        completionInterval = nil
#endif
    }
}

struct SearchView: View {
    let book: Book
    let store: LibraryStore
    @Bindable var settings: SettingsStore
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var results: [SearchResult] = []
    @State private var searching = false
    @State private var errorMessage: String?
    @State private var activeQuery = ""
    @State private var originalOffset: Int64 = 0
    @State private var nextOffset: Int64 = 0
    @State private var rangeEnd: Int64 = 0
    @State private var exhausted = false
    @State private var wrapped = false
    @State private var searchTask: Task<Void, Never>?
    @State private var generation = UUID()
    @State private var searchID = UUID()
    @State private var selectedResult: SearchResult?
    @State private var visibleResult: Int64?
    @State private var keyboardVisible = false
    @FocusState private var queryFocused: Bool
    private let service = SearchService()
    private var theme: AppTheme { settings.settings.theme }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            XLPageHeader(title: "书内搜索", subtitle: book.title, theme: theme).padding(.bottom, 18)
            XLGlassActionGroup {
                HStack(spacing: 10) {
                    XLIconButton(theme: theme, foreground: theme.text, action: { dismiss() }) { Image(systemName: "chevron.left") }
                        .accessibilityLabel("返回阅读")
                    TextField("搜索当前书籍", text: $query)
                        .accessibilityIdentifier("search.query")
                        .focused($queryFocused)
                        .font(.system(size: 17)).foregroundStyle(theme.text).submitLabel(.search).onSubmit { runSearch() }
                        .padding(.horizontal, 12).frame(height: 52).frame(minWidth: 70)
                        .xlGlassSurface(theme: theme, cornerRadius: 17, interactive: true)
                    SearchOriginActions(theme: theme, identifier: "search", current: { runSearch() }, beginning: { runSearch(fromBeginning: true) })
                }
            }
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(Array(results.enumerated()), id: \.element.id) { index, result in
                        Button {
                            if keyboardVisible { hideKeyboard() }
                            else { selectedResult = result }
                        } label: {
                            SearchExcerptLabel(excerpt: result.excerpt, highlights: result.highlights, progress: Double(result.offset) / Double(max(1, book.fileSize)), theme: theme)
                                .padding(16).background(theme.surface, in: RoundedRectangle(cornerRadius: 18))
                                .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                        }.buttonStyle(.plain).accessibilityIdentifier("search.result.\(result.offset)")
                            .id(result.id)
                            .onAppear { if index >= results.count - 5 { loadNearBottom() } }
                    }
                    if !searching && exhausted && results.isEmpty && !activeQuery.isEmpty {
                        Text("没有找到相关内容").font(.system(size: 15)).foregroundStyle(theme.secondaryText).padding(.top, 48)
                    }
                    if searching {
                        ProgressView().accessibilityLabel("正在搜索")
                    } else if !activeQuery.isEmpty {
                        if !exhausted {
                            Button("继续加载", action: loadBatch)
                                .accessibilityIdentifier("search.loadMore")
                        } else if !wrapped && originalOffset > 0 {
                            Text("已到书末，是否从开头继续？").foregroundStyle(theme.secondaryText)
                            Button("从开头继续") {
                                wrapped = true
                                nextOffset = 0
                                rangeEnd = originalOffset
                                exhausted = false
                                loadBatch()
                            }.accessibilityIdentifier("search.wrap")
                        }
                    }
                }.scrollTargetLayout().padding(.top, 12).padding(.bottom, 16)
            }
            .scrollPosition(id: $visibleResult, anchor: .top)
            .scrollDismissesKeyboard(.interactively)
            .id(searchID)
            .overlay { SearchKeyboardShield(visible: keyboardVisible, dismiss: hideKeyboard) }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                Text(statusText).font(.system(size: 13)).foregroundStyle(theme.secondaryText)
                    .lineLimit(1).minimumScaleFactor(0.8).frame(maxWidth: .infinity).padding(10)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
                    .padding(.vertical, 6).accessibilityIdentifier("search.status")
            }
        }
        .padding(.horizontal, 20).padding(.top, 16)
        .background(theme.background.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
        .preferredColorScheme(theme.colorScheme)
        .background(XLInteractivePopGestureEnabler())
        .navigationDestination(item: $selectedResult) { result in
            ReaderView(book: temporaryBook(offset: result.offset), store: store, settings: settings, persistsProgress: false)
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboardVisible = true }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in queryFocused = false }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidHideNotification)) { _ in keyboardVisible = false }
        .onDisappear {
            // Pushing a temporary reader must not discard an in-flight batch.
            guard selectedResult == nil else { return }
            searchTask?.cancel()
            SearchPerformanceDiagnostics.cancel()
            generation = UUID()
            searching = false
        }
        .alert("搜索失败", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) { Button("好") {} } message: { Text(errorMessage ?? "未知错误") }
    }

    private var statusText: String {
        let text: String
        if searching { text = results.isEmpty ? "正在搜索…" : "已找到\(results.count)条，正在续载" }
        else if activeQuery.isEmpty { text = "选择当前位置或书首起搜" }
        else if exhausted { text = "已经到底，找到\(results.count)条结果" }
        else { text = "已找到\(results.count)条记录，下滑继续" }
        return String(text.prefix(15))
    }

    private func hideKeyboard() {
        queryFocused = false
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    private func loadNearBottom() {
        guard selectedResult == nil, !activeQuery.isEmpty, !exhausted, errorMessage == nil else { return }
        loadBatch()
    }

    private func runSearch(fromBeginning: Bool = false) {
        hideKeyboard()
        searchTask?.cancel()
        generation = UUID()
        searching = false
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (2...32).contains(value.count) else { errorMessage = "请输入 2–32 个字符"; return }
        activeQuery = value
        SearchPerformanceDiagnostics.begin()
        results = []
        visibleResult = nil; searchID = UUID()
        originalOffset = fromBeginning ? 0 : min(book.fileSize, max(0, book.offset))
        nextOffset = originalOffset
        rangeEnd = book.fileSize
        wrapped = false
        exhausted = false
        loadBatch()
    }

    private func loadBatch() {
        guard !searching else { return }
        searching = true
        errorMessage = nil
        let requestGeneration = UUID()
        generation = requestGeneration
        let value = activeQuery
        let start = nextOffset
        let end = rangeEnd
        searchTask = Task {
            do {
                let url = await store.url(for: book)
                let batch = try await service.searchBatch(url: url, book: book, query: value, from: start, to: end)
                guard !Task.isCancelled, generation == requestGeneration else { return }
                results.append(contentsOf: batch.results)
                SearchPerformanceDiagnostics.received(totalResultCount: results.count)
                nextOffset = batch.nextOffset
                exhausted = batch.exhausted
            } catch is CancellationError { return } catch {
                guard generation == requestGeneration else { return }
                errorMessage = error.localizedDescription
            }
            searching = false
#if XLIB_P8_DEVICE_PERFORMANCE
            if results.count == 200,
               !exhausted,
               ProcessInfo.processInfo.environment["XLIB_P8_AUTO_CONTINUE_SEARCH"] == "1" {
                loadBatch()
            }
#endif
        }
    }

    private func temporaryBook(offset: Int64) -> Book { var copy = book; copy.offset = offset; return copy }
}
