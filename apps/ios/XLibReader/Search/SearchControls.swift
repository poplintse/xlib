import SwiftUI
import UIKit

struct SearchOriginActions: View {
    let theme: AppTheme
    let identifier: String
    let current: () -> Void
    let beginning: () -> Void
    var body: some View {
        HStack(spacing: 2) {
            action(fromBeginning: false, run: current)
                .accessibilityIdentifier(identifier == "search" ? "search.start" : "document.searchStart")
            action(fromBeginning: true, run: beginning)
                .accessibilityIdentifier(identifier == "search" ? "search.fromBeginning" : "document.searchFromBeginning")
        }
    }
    private func action(fromBeginning: Bool, run: @escaping () -> Void) -> some View {
        Button(action: run) {
            HStack(spacing: 2) {
                if fromBeginning { Rectangle().frame(width: 2, height: 12) }
                Image(systemName: "play.fill").font(.system(size: 11))
                Image(systemName: "magnifyingglass").font(.system(size: 15, weight: .semibold))
            }.frame(width: 44, height: 48).contentShape(Rectangle())
        }.buttonStyle(.plain).foregroundStyle(theme.accent)
            .accessibilityLabel(fromBeginning ? "从书首搜索" : "从当前位置搜索")
    }
}

struct SearchExcerptLabel: View {
    let excerpt: String
    let highlights: [Range<Int>]
    let progress: Double
    let theme: AppTheme
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(String(format: "%.2f%%", min(1, max(0, progress)) * 100))
                .font(.caption.monospacedDigit()).foregroundStyle(theme.accent)
            Text(attributed).font(.system(size: 17)).foregroundStyle(theme.text).lineSpacing(4)
        }.frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
            .accessibilityElement(children: .combine)
    }
    private var attributed: AttributedString {
        let value = NSMutableAttributedString(string: excerpt)
        for range in highlights {
            let lower = min(value.length, max(0, range.lowerBound))
            let upper = min(value.length, max(lower, range.upperBound))
            value.addAttribute(.backgroundColor, value: UIColor(theme == .dark ? Color.rgb(126, 92, 0) : Color.rgb(255, 224, 130)), range: NSRange(location: lower, length: upper - lower))
        }
        return AttributedString(value)
    }
}

/// Consume the first list tap while a keyboard is actually visible. Focus alone
/// is insufficient when the keyboard has been dismissed using a system gesture.
struct SearchKeyboardShield: View {
    let visible: Bool
    let dismiss: () -> Void
    var body: some View {
        if visible {
            Color.clear.contentShape(Rectangle()).onTapGesture(perform: dismiss)
                .accessibilityLabel("收起搜索键盘").accessibilityAddTraits(.isButton)
                .accessibilityIdentifier("search.dismissKeyboard")
        }
    }
}
