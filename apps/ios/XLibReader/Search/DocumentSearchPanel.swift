import SwiftUI
import UIKit

struct DocumentSearchPanel: View {
    @Bindable var model: DocumentReaderModel
    let theme: AppTheme
    let selected: () -> Void
    @FocusState private var queryFocused: Bool
    @State private var keyboardVisible = false

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 4) {
                TextField("2–32 个字素簇", text: $model.query)
                    .textFieldStyle(.roundedBorder).accessibilityIdentifier("document.searchQuery")
                    .focused($queryFocused).submitLabel(.search).onSubmit { start() }
                SearchOriginActions(theme: theme, identifier: "document", current: { start() }, beginning: { start(fromBeginning: true) })
            }.padding(.horizontal, 12)
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(model.hits) { hit in
                        Button {
                            if keyboardVisible { hideKeyboard() }
                            else { model.showHit(hit); selected() }
                        } label: {
                            SearchExcerptLabel(excerpt: hit.excerpt, highlights: hit.snippet.highlights, progress: model.searchLocator(hit)?.progress ?? 0, theme: theme)
                                .padding(12).background(theme.surface, in: RoundedRectangle(cornerRadius: 16))
                        }.buttonStyle(.plain).id(hit.id)
                            .accessibilityIdentifier("document.searchHit.\(hit.unit).\(hit.offset)")
                    }
                    if model.searching { ProgressView(); Button("停止搜索") { model.cancelSearch() } }
                    else if !model.hits.isEmpty || model.searchExhausted {
                        if !model.searchExhausted { Button("继续加载 200 条") { model.search() } }
                        else if model.searchCanWrap {
                            Button("已到书尾，从书首回绕") { model.search(wrap: true) }.accessibilityIdentifier("document.searchWrap")
                        } else { Text("已完成一轮搜索").font(.caption).accessibilityIdentifier("document.searchComplete") }
                    }
                }.scrollTargetLayout().padding(.horizontal, 12).padding(.bottom, 12)
            }.scrollPosition(id: $model.searchResultAnchor, anchor: .top)
                .scrollDismissesKeyboard(.interactively)
                .overlay { SearchKeyboardShield(visible: keyboardVisible, dismiss: hideKeyboard) }
            Text(model.searching ? "正在搜索…" : "\(model.hits.count) 条结果")
                .font(.caption).accessibilityIdentifier("document.searchStatus")
        }.navigationTitle("搜索原文").preferredColorScheme(theme.colorScheme)
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboardVisible = true }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in queryFocused = false }
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidHideNotification)) { _ in keyboardVisible = false }
    }
    private func hideKeyboard() {
        queryFocused = false
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
    private func start(fromBeginning: Bool = false) {
        hideKeyboard(); model.search(reset: true, fromBeginning: fromBeginning)
    }
}
