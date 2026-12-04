# CAP-SEARCH

Status: active
Type: Product Capability
Introduced From: 既有产品愿景/功能文档及当前实现，初始抽象于 2026-09-14；见 Source。

## Purpose

在当前书籍内定位文字而不丢失正式阅读位置。

## Business Behavior

在书内查找文本，展示结果并允许进入临时阅读。可从当前阅读位置向后查找，提供书首起搜入口的客户端也可以从头查找整本书。从当前位置查到书末后，由用户决定是否补查书首至本次原起点。书首起搜到书末即结束。

## Rules

实现覆盖 TXT 及允许提取的 PDF、EPUB 和无 DRM Kindle 正文。按格式阅读顺序检索，保留格式原生定位。TXT 使用原文字节位置，PDF 使用页面及页内位置，EPUB 使用正文资源及内容锚点，Kindle 使用规范正文位置。图像漫画、无可用文本层或禁止提取的内容禁用适用的入口，保持正文区域简洁。页码导航独立可用，OCR 和绕过保护超出能力范围。见 [格式扩展计划](../plans/0.14.1.md)。

临时阅读不覆盖正式进度、不作为正式进度上传。

书内搜索统一不区分大小写，例如 hello 匹配 Hello 和 HELLO；命中仍定位到对应格式原文位置并保留原文，见 [Decision 0006](../decisions/0006-search-case-insensitive.md)。

搜索不重叠命中：每次从上一命中的结束位置继续查找，相邻但不重叠的命中正常保留；分段和分批不改变此语义，见 [Decision 0007](../decisions/0007-search-non-overlapping-matches.md)。

每批最多 200 条，允许继续加载直到当前搜索范围结束，200 条不是总结果上限；必须区分已加载数量与全部结果，分批不重复或遗漏命中，见 [Decision 0012](../decisions/0012-search-results-in-batches.md)。

Android 0.15.0 与本轮 iOS 对齐实现按结果行计数。同一上下文内的完整命中保留高亮并合为一行，以首个命中定位和计算百分比。分组沿用非重叠匹配，独立位置的命中继续呈现。详情见 [Android 搜索规格](../../features/reader.md#8-书内搜索)、[iOS 验收](../clients/ios-interaction-requirements.md#android-0150-行为对照与-ios-验收)及[本轮记录](../plans/0.15.0-ios-interaction-alignment.md)。

到达书末后，若本次搜索并非从书首开始，提供从开头继续的选择；确认后搜索书首至本次固定原起点的部分，不自动回绕或重复后半部分，见 [Decision 0013](../decisions/0013-search-wrap-with-user-choice.md)。

关键词去除首尾空白后按用户感知字符（Unicode 扩展字素簇）计数，允许 2–32 个，包含上下界；内部空格保留。无效长度提示要求、不执行查询，不静默截断，见 [Decision 0014](../decisions/0014-search-query-character-count.md)。

## Data

查询文本、固定搜索起点、范围与续查位置、命中的格式定位、上下文及临时阅读位置。Android/iOS TXT 还在当前会话内记录结果列表滚动位置，不写正式进度。

## API / Contract

本地能力，无搜索 API。

HTTP 字段以 [OpenAPI](../../../contracts/openapi.yaml) 为准；能力描述不复制 Schema。

## Edge Cases

跨读取边界命中、无结果、Unicode、重复查询及加载失败；既有匹配/分批/回绕差异已补齐，自动化不代替完整字符集与真机验收。

## Client Implementations

| Client | Status | Notes |
|---|---|---|
| Android | implemented | TXT、受支持 PDF/EPUB/Kindle 共用两个起搜动作、位置百分比和上下文分组。TXT 有专用列表续载、回绕、键盘和滚动恢复。 |
| iOS | implemented | TXT/PDF/EPUB/Kindle 双起搜、原位置百分比和上下文分组；TXT 自动续载、尾部回绕、键盘与预览返回滚动恢复，文档原生面板显式续载。见[本轮记录](../plans/0.15.0-ios-interaction-alignment.md)；历史 PDF 页内起点/回绕证据仍见[搜索补齐记录](../plans/0.13.0-ios-search-completion.md)。 |
| Backend | unsupported | 服务端职责，不是阅读客户端 |

未评估端见 [矩阵](../matrix/capability-matrix.md)；partial 表示存在范围缺口或未决业务差异，不等于整个功能不可用。

## Source

- 用户确认先 PDF，密码输入及 PDF/EPUB 搜索/书签/复制/同步纳入 0.13.0；见 [Decision 0017](../decisions/0017-multi-format-release-scope.md)。

- [apps/ios/XLibReader/Search/SearchService.swift](../../../apps/ios/XLibReader/Search/SearchService.swift)
- [apps/ios/XLibReader/Search/SearchView.swift](../../../apps/ios/XLibReader/Search/SearchView.swift)
- [apps/ios/XLibReader/Documents/DocumentReaderModel.swift](../../../apps/ios/XLibReader/Documents/DocumentReaderModel.swift)
- [apps/ios/XLibReader/Documents/DocumentReaderView.swift](../../../apps/ios/XLibReader/Documents/DocumentReaderView.swift)
- [apps/ios/XLibReaderTests/DocumentReaderTests.swift](../../../apps/ios/XLibReaderTests/DocumentReaderTests.swift)
- [apps/android/app/src/main/java/com/xlib/txtreader/ReaderTextSearch.java](../../../apps/android/app/src/main/java/com/xlib/txtreader/ReaderTextSearch.java)
- [Android 上下文分组](../../../apps/android/app/src/main/java/com/xlib/txtreader/SearchSnippet.java) 和 [文档搜索](../../../apps/android/app/src/main/java/com/xlib/txtreader/DocumentSearch.java)

## Related Capabilities

CAP-READING，参见 [能力索引](README.md)；未决差异见 [初始化决策](../decisions/0001-capability-baseline-and-open-questions.md)。

2026-10-21 开发实现及验证证据：[0.13 开发验证记录](../plans/0.13.0-validation.md)。实现状态不表示发布或真机性能验收。
