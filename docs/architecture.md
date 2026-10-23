# XLib 架构

下一版本的待实施设计见 [0.14.1 电子书格式架构](architecture/0.14.1-ebook-formats.md)：CBZ/CBR 页面管线与无 DRM Kindle 正文管线，配合版本化定位、无损 SQLite 迁移及拟议 v2 扩展。它是设计，下面现有架构和现行 API 不据此视为已经支持新格式。

系统重构提案见 [重构计划](refactoring-plan.md)；P0–P6.4 已完成代码实现与本地自动化验证，P6 的历史输入见 [移动端本地存储审计](architecture/local-storage-audit.md)，当前约束见 [Local Storage Contract](architecture/local-storage-contract.md)。验证边界见 CURRENT，下文描述当前架构。

本文记录当前实现的稳定边界。共同业务语义以 [产品能力](product/README.md) 为准，客户端覆盖与差距见 [CURRENT](CURRENT.md)。第 1–7 节主要描述 Android 技术结构，不约束其他客户端界面，也不代表已完成最新业务规则的验收。

## 0. Monorepo 边界

- `apps/android` 与 `apps/ios` 是独立原生客户端；`apps/macos` 当前为 planned。
- `packages/apple-shared` 只提供不依赖平台 UI 的 Swift 编码与 byte-offset 核心。
- `services/backend` 提供可选的同步能力，客户端离线时仍可完整阅读。
- `contracts/openapi.yaml` 是 Backend、Android 与 iOS 之间的 HTTP 合同。
- 客户端只同步 TXT 哈希、文件大小、阅读 offset、时间和设备元数据，不上传正文、书名或本地路径。

下面第 1–7 节记录当前 Android 阅读器实现；iOS 当前功能与同步边界分别见
[`features/ios.md`](features/ios.md)、[`features/sync-client.md`](features/sync-client.md)
和 [`features/sync-server.md`](features/sync-server.md)。

## 1. 页面与状态边界

应用由单个 `MainActivity` 装配书架、阅读、搜索、目录/书签和设置的原生 View。导入、书库、搜索及目录/书签分别委托 `BookImportController`、`LibraryController`、`BookSearchController`、`CatalogController`；`ReadingPreferences` 管理偏好键与归一化。`ReaderTaskScope` 管理阅读工作队列与取消代次，`ReaderCacheStore` 管理 XLI2 文件。页面切换前必须显式处理阅读位置、自动翻页和临时搜索状态。

- 书架、设置、目录/书签、搜索和阅读共用全局浅色/深色主题。
- 正式阅读使用 `Book.offset` 作为主位置；搜索结果阅读使用 `SearchSession` 保存进入搜索前的位置，临时阅读不得覆盖正式进度。
- 目录或书签跳转会清除搜索临时阅读状态，更新 `Book.offset` 后重新进入正式阅读框架。
- 自动翻页属于纯运行时状态，不持久化。进入搜索、目录/书签、设置、书架、后台或离开阅读框架时立即关闭。
- 自动翻页关闭时使用实心播放三角，运行时使用实心停止方块；图标只表示运行状态，不改变调度边界。

### 1.1 书架卡片滑动状态

- 书架卡片的水平位移只存在于当前 View，不持久化；位移范围限制在操作层全宽到 `0` 之间。
- 每次按下都记录卡片当时的水平位移，后续移动量叠加到该起点并限制在有效范围内。已打开卡片的右滑关闭必须从当前位移连续计算，不能重新从 `0` 计算而造成瞬间关闭。
- 松手后按操作层半宽吸附到完全打开或完全关闭；关闭动画完成后隐藏操作层，避免圆角边缘残留底色。
- 书籍卡片和两个操作项共用 `22dp` 圆角。操作项保持独立点击目标，“更多”进入编辑，“删除”进入确认流程。

### 1.2 Window Insets、输入法与模态界面

- 设置页根布局同时处理系统栏、显示缺口和 IME Insets；Android 15 edge-to-edge 下以 `WindowInsets.Type.ime()` 的实际底部范围缩小内容可用区，旧版本由 `adjustResize` 兼容；
- 输入框定位使用其在 ScrollView 内容坐标中的完整矩形，不能用被 IME 裁切后的全局可见矩形计算滚动距离；
- 仅在同步会话已启动且当前配置与已应用配置一致时，进入同步页才预加载设备列表；设备管理弹窗先渲染内存缓存或本机信息，再异步刷新并原位更新；未同步时只显示同步设置中的当前设备名称，不访问服务端；
- 确认弹窗统一由主题化 `Dialog` 卡片构建，不依赖会在不同系统版本和主题下退化为旧式白框的默认 AlertDialog 样式。

### 1.3 同步用例边界

`ProgressSyncCoordinator` 保留外部入口、生命周期和副作用编排。`ReadingSyncPhase` 集中阅读比较状态与定位/上传门控，`SyncRules` 保持纯业务规则；单书删除暂停不随配置重建解除。`SyncConfigurationSession` 管理已配置身份、凭据失效和配置代次，`SyncExecution` 保持 API 串行执行、独立哈希队列与恢复定时。

`SyncTransport`、`SyncClock` 及执行器由构造参数注入；生产适配为 `SyncApiClient`、系统时钟与单线程队列。`ReadingProgressRecorder` 是正式阅读进度提交入口，负责位移时间、远端时间保留和本地快照发布；页面不生成阅读时间或修改同步业务状态。会话标识、配置代次及请求代次共同阻止过期结果回写，取消线程本身不代表已发出的 HTTP 请求未执行。

## 2. 持久化模型

### 2.1 书籍 metadata

`BookStore` 把书籍列表保存到 `SharedPreferences` 的 `books` JSON 数组。每本书包含：

- `id`、可编辑书名 `title`、导入时完整文件名 `sourceName`、作者 `author`；
- 本地副本路径 `path`、文件大小 `fileSize`、编码 `encoding`；
- 权威阅读位置 `offset`、派生显示进度 `progress`、最后阅读时间 `updatedAt`。

历史数据若只有百分比而没有 offset，加载时允许用 `fileSize * progress` 做一次迁移；迁移完成后仍以 offset 为权威。

普通翻页只在主线程更新内存中的 offset；连续翻页产生的 metadata 保存以约 `600 ms` 防抖合并。页面切换和 `onPause()` 仍执行即时保存，防抖不得造成退出时丢失进度。

### 2.2 全局设置

以下设置直接保存在同一个 `SharedPreferences` 中，不再写入单本书：

- 应用主题；
- TXT 自动生成目录；
- 阅读时锁屏；
- 自动翻页间隔；
- 触摸灵敏度；
- 字体、字号和行间距。

`ReaderSettingsOptions` 负责范围归一化，`ReaderDisplayPolicy` 负责把设置转换为触摸阈值、字体和行距等显示参数，`ReaderRuntimePolicy` 负责自动翻页和亮屏的运行条件。旧版单书主题、字号等字段不再是有效数据源。

| 偏好键 | 默认值与有效范围 | 实际消费方式 |
| --- | --- | --- |
| `app_theme` | 浅色；浅色/深色 | 所有页面重建时应用颜色令牌和系统栏颜色。旧值“跟随系统”只在启动迁移一次，按当时系统外观写为固定浅色或深色。 |
| `auto_toc` | 关闭 | 开启时安排缺失目录的后台扫描；关闭后待执行任务在读取和写入前再次检查开关，不再写入自动生成结果。 |
| `keep_screen_on` | 关闭 | 仅在正式阅读框架显示时添加 `FLAG_KEEP_SCREEN_ON`；离开阅读、进入后台或设置页时清除，返回阅读或恢复前台时按偏好恢复。 |
| `auto_page_interval` | 15 秒；10–30 秒，步长 1 秒 | 阅读页点击自动翻页按钮后换算为主线程延迟；自动翻页开关本身不保存。 |
| `sensitivity` | 中；高/中/低 | 分别影响点击容差 20/16/12dp 和滑动阈值 48/72/96dp。 |
| `font_family` | 系统；系统/黑体/宋体/仿宋/等宽 | 映射到正文 `Typeface`；当前“仿宋”使用系统 `serif` 的斜体近似，未内置字体文件。 |
| `font_size` | 20sp；14–34sp | 应用于正文 `setTextSize()`，随后重新适配完整文本行与当前阅读位置。 |
| `line_spacing` | 18%；10%–40% | 换算为额外行距后调用正文 `setLineSpacing()`。 |

### 2.3 目录与书签

- `TocStore` 将每本书的目录保存到应用内部 `files/toc/<bookId>.json`。文件记录源文件大小、修改时间、编码以及每个目录项的层级、标题和绝对字节 offset。
- 读取目录时必须校验源文件大小和修改时间；不一致就视为无有效目录。
- `BookmarkStore` 将书签保存到 `SharedPreferences` 的 `bookmarks` JSON 数组。书签包含 `id`、`bookId`、绝对字节 offset 和创建时间。
- 同一本书的同一 offset 只保存一个书签。删除书籍时同时删除对应目录、书签、阅读缓存和 TXT 本地副本。

## 3. 精确阅读位置

百分比只负责显示和滑杆跳转，不能承担精确恢复。当前两位小数显示不会损失阅读位置，因为存储与恢复使用绝对字节 offset。

翻页时暂不显示调试 offset 浮层，也不计算“当前页 / 总页数”。字体、字号、行距、视口和系统 Insets 都会使分页总数失效；在没有低成本、可失效重建的完整分页索引前，UI 不得展示不准确页码。

保存位置流程：

1. `ReaderPageWindow.current()` 是唯一当前页来源；每个 `ReaderPage` 在后台分页时已经保存绝对 `startOffset` 和 `endOffset`；
2. 保存当前页的 `startOffset`，并用 `startOffset / fileSize` 更新显示进度；
3. 页面窗口重建时，目标 offset 必须被新分页结果中的某一页覆盖，否则拒绝整批结果，不能回退到第一页。

恢复位置先取得覆盖目标 offset 的连续 cache，再由 `ByteOffsetMap.charIndexForByteOffset()` 找到布局行并生成当前页及前后预读页。不得使用“字节比例等于页面高度比例”的近似算法。

UTF-8、UTF-16LE、UTF-16BE、GB18030 等多字节编码必须在完整字符边界读取和切分；`ByteOffsetMap` 是字符位置与源文件字节位置之间的唯一映射层。

## 4. 阅读缓存

阅读器使用“连续组合 cache stack + 多页阅读滑动窗口 + 磁盘读取段 LRU + 持久化最近窗口”。磁盘访问只在初始化、显式跳转、后台补段和持久化读写时发生；屏幕显示始终只读取已经分页完成的阅读滑动窗口。

### 4.1 Cache segment

- 每段名义大小为 `128 KiB`。
- segment 从完整字符边界开始和结束，保存源文件起始 offset、实际字节数、解码文本和 `ByteOffsetMap`。
- `ReaderSegmentSource` 独立负责磁盘读取、可读起点、完整字符解码和稀疏索引；无法证明 `offsetMap.totalBytes() == bytesRead` 时必须拒绝该 segment，不能用替换字符继续发布。
- 反向补段为了与当前窗口严格连续，遇到换行或字符边界对齐时允许略大于名义大小。
- 内存 segment LRU 最多保留 6 段；key 包含文件、文件大小、修改时间、编码、起始 offset 和读取长度，避免源文件同大小更新后错误复用。

### 4.2 Cache combine stack

`CacheCombineStack` 对阅读框架只暴露一个连续、不可变的 cache 快照；它不是 segment 容器，也不是 FIFO/Deque。segment 只作为后台磁盘读取和补充的输入，必须先与旧 cache 合并、裁剪，再为最终文本构建统一 `ByteOffsetMap`，阅读框架不得观察到 segment 边界。不可变快照及其 map 可安全共享，不能仅为后台副本重复构建。

`CacheSegment`、`CombinedCacheSnapshot` 和持久化窗口恢复都必须验证 byte map 与实际字节数一致，且 `[offset, endOffset]` 不超出当前源文件；不一致的缓存只能丢弃或重新读取，不能进入分页器。

- 单个磁盘 segment 名义大小为 `128 KiB`，组合窗口名义容量为两个 segment，即约 `256 KiB`，通常覆盖当前页前后很多页，而不是只预读下一页。
- 打开书籍或显式跳转时，读取目标 offset 附近共两个连续 segment，并先合并成一个 cache 快照后再交给阅读框架。
- 每次普通翻页后都检查 cache stack 的 byte 水位；阅读位置距 stack 任一边缘不超过约 10% 时，后台读取对应方向的新 segment，执行“旧 cache + 新 segment -> 新连续 cache”，再从远端淘汰超出容量的内容。
- 磁盘读取、文本合并、统一字节映射重建和远端淘汰全部在后台执行；主线程不能在准备显示某一页时临时读盘或拼接 segment。
- 用户在读取期间改变方向时，后台结果必须再次校验书籍、加载请求和窗口代次；过期结果不能推动活动窗口。
- 新 cache 快照发布只替换后台 stack 引用，不调用 `TextView.setText()`、不修改 `scrollY`、不触发画面换绑，也不改变当前页面。

### 4.3 阅读页面滑动窗口

- `ReaderPageWindow` 保存前后多页已经排版完成、带绝对起止 byte offset 的不可变页面；`ReaderPageTextView` 直接裁剪绘制分页器生成的同一个 `StaticLayout`，不能再把单页字符串交给普通 `TextView` 二次排版。这样断词、连字符和双向文字都不会改变分页边界。
- 首次定位或排版参数变化时，从最新连续 cache 快照预排版当前页两侧各最多 8 页，形成最多 17 页的初始窗口。
- 此后正常每向前翻一页，就异步从 cache stack 排版一个新的下一页并 append 到窗口尾部；每向后翻一页则排版一个新的上一页并 prepend 到窗口头部。后台任务执行期间的多次快速翻页只累计缺口，下一任务把缺少的多页合并为一个批次补齐；任一侧低于 4 页时进入紧急补充，并优先恢复到 8 页。
- 页面窗口最多保留 17 页；每追加一页就淘汰相反方向离当前页最远的一页，当前页对象和当前 byte offset 不变。
- 普通翻页只把窗口的 current index 前移或后移，然后显示已经就绪的单页；它不读取磁盘、不合并 cache、不重新绑定整份 cache，也不依赖 segment 边界。
- cache stack 即使在后台合并和滑动，已进入页面窗口的页面仍由窗口独立持有，因此显示链路不存在 cache 换绑、中间布局帧或 segment 边界感，也不需要原子画面提交。
- 后台分页结果只有在书籍、不可变 cache 快照、排版代次和请求边界均仍匹配时才能进入窗口；新增页面内部及其与窗口边界之间的 byte offset 必须严格连续。旧批次、空洞和重叠结果全部丢弃并按当前状态重试。
- `ReaderPageWindow.reset/append/prepend` 采用先验证候选窗口、再整体提交的事务式更新；重建结果没有覆盖目标 offset 时保留原窗口，不能回退到候选第一页。
- cache 滑动后如果全文布局不再把已有窗口边界识别为行首，分页器只对该方向使用精确边界切片布局，确保新增批次仍从预期 byte offset 开始或结束，不能跳到相邻行。

### 4.4 持久化最近窗口与打开策略

最近阅读窗口延迟约 `800 ms` 在后台写入，不能在每次翻页时同步写盘。缓存包含源文件大小、窗口范围、解码文本和必要校验信息。

打开书籍时，最近窗口文件的读取、解码、校验和 `ByteOffsetMap` 构建全部在 I/O 执行器完成，主线程只接收已经准备好的不可变结果：

1. 如果有效缓存覆盖保存的目标 offset，直接在该窗口内精确恢复，不再按同一 offset 重复初始化窗口；
2. 如果缓存不覆盖目标 offset，或源文件大小、修改时间不匹配，则不展示错误位置的缓存预览，直接在后台读取覆盖目标的双段窗口；
3. 两条路径都只向页面滑动窗口提交一次正确位置；覆盖判断不会停止接近边缘时的后台相邻段续读。

## 5. 大文件索引、目录与搜索

- 阅读定位索引按约 `64 KiB` 间隔在后台构建可读字节边界，帮助大文件进度跳转；它不替代最终的字符/字节精确映射。
- `TocGenerator` 流式逐行扫描 TXT，不把整本书载入内存。它识别卷、章、节标题，按文件实际存在的标题类型把层级归一化到一至三级，并记录标题行起始绝对 offset。
- 目录自动生成由全局开关控制；手工生成不依赖该开关。生成过程使用单线程后台执行器，写入成功后才刷新目录页面。
- `ReaderTextSearch` 使用字符边界安全的 segment 流式解码和匹配，每批最多 200 条，并通过 `ByteOffsetMap` 生成字符边界上的绝对 offset；不得直接用原始字节匹配结果作为阅读位置。搜索结果只用于临时阅读；返回搜索时恢复 `SearchSession` 保存的正式阅读位置。

## 6. 并发与生命周期

- TXT 导入、文件复制和编码检测使用独立 library I/O executor，并通过临时文件完整写入后再发布书籍 metadata；大文件复制不能占用主线程或 reader cache executor。Activity 销毁后完成的未发布导入必须清理本地文件，不能形成无 metadata 的孤立副本。
- UTF-8 编码探测允许后台采样停在未完成的多字节字符中，但只接受此前完整且合法的 UTF-8 前缀；不能因此把整本 UTF-8 误判为 GB18030。
- 正文窗口读取（包括持久缓存恢复）、阅读缓存写入、搜索和目录生成使用相互独立的单线程执行器，避免同类任务乱序。
- 磁盘补段与页面预分页使用独立单线程执行器和独立请求代次。segment 合并结果先形成不可变 cache 快照；页面结果形成不可变 page 列表，两者都不能原地修改前端当前页。
- 离开阅读页时统一递增磁盘加载、cache stack 和页面构建三组代次并清除加载标志；搜索、目录和设置页面不能接收旧阅读任务的回写。
- `onPause()` 停止自动翻页、撤销阅读时亮屏、保存正式进度并刷新待写缓存。
- 自动翻页每次触发时只在阅读框架空闲时调用一次真实 `pageForward()`，随后按已保存的间隔重新安排；动画、窗口加载或进度冻结期间不强行翻页。
- 从阅读页进入设置会停止自动翻页并撤销亮屏；返回时重新创建阅读框架，若上下菜单原本可见则直接恢复可见状态，不再播放一次菜单滑入动画。
- `onDestroy()` 移除 Handler 回调并关闭全部执行器。
- 自动翻页只有在 Activity 前台、正式阅读视图就绪、无搜索/临时阅读、无动画、无窗口加载且未冻结进度写入时才允许执行。

## 7. 构建边界

- `apps/android/version.properties` 是 Android `versionCode` 和 `versionName` 的唯一来源。
- Android 和 iOS 每次构建递增 build 号；未传 `VERSION` 时保持版本名，显式传入不同 `VERSION` 时才更新版本名。Backend 仅在显式 `VERSION` 时更新 package 版本。
- 根 `Makefile` 与 `scripts/` 是本地和 CI 的统一入口，组件内部仍保留各自原生工具链。
- `releases/<version>.yaml` 记录 monorepo 发布与组件版本映射，不重置组件自己的版本历史。

## iOS 同步与阅读会话边界

ProgressSyncCoordinator 在 MainActor 上编排 UI 状态与异步副作用。ReadingSyncSession 是阅读比较及位移规则的模型；SyncConfigurationSession 是可观察的身份配置与配置代次，沿用现有 UserDefaults 键；SyncRequestExecution 保持上传/删除互斥和凭据写入顺序。网络、文件哈希/缓存、Keychain 仍由现有异步客户端及 actor 承接，不将阻塞 I/O 搬入页面。

FormalReadingProgress 由 ReaderEngine 与同步会话共同使用；正式位移产生单调时间，远端定位保留时间，恢复和临时阅读不制造阅读事件。阅读页 @State 中的会话 ID 跨子页面导航保持，暂停可见阅读与关闭重开采用不同语义。本次激活标识拒绝同会话旧准备任务；定位/进度/退出回调按会话 ID 校验。单书删除暂停独立于身份重建，不因页面返回或网络恢复解除。

原 HTTP 合同、本地书库和同步缓存 Schema、Keychain 编码、SwiftUI 导航和组件版本保持不变。验证状态见 CURRENT。

## Backend PostgreSQL 边界

Backend 仍是单个 TypeScript 服务，持久化继续使用 PostgreSQL。路由负责协议解析和认证入口，AuthService/ProgressService 负责编排与事务，IdentityRepository/ProgressRepository 只在调用方提供的 Pool 或 transaction client 上执行 SQL。Repository 不自行创建事务或切换连接。

身份级写入先锁定 active user，再用新的查询复查请求设备。进度上传、容量检查、单书删除和设备撤销因此按身份串行，等待期间提交的撤销不会因旧 statement snapshot 被忽略。进度记录仍按 readAt 优先、设备 UUID 决胜；HTTP 与 PostgreSQL Schema 均未因 P5 改变。

本地 `make test-backend-postgres` 使用只绑定 Unix socket 的临时 PostgreSQL 17：owner 执行 migration，服务以受限 DML 角色运行。该入口验证真实事务回滚、并发容量、上传/删除顺序与撤销竞态；常规 Backend 测试不再是数据库事务正确性的唯一证据。

## P6 本地存储边界

Android/iOS 生产路径已经把 Book、Progress、Bookmark、TOC、非敏感 Setting 与 SyncState 收敛到各端 `xlib.db`，由 typed Store/Repository 和 `LocalDatabase` 访问。TXT 正文继续使用文件系统，Android Keystore 保护的凭据和 iOS Keychain 凭据继续使用 Secure Store。删书事务记录待删除相对路径，正文删除失败会在下次书库加载重试。

两端共享数据语义与约束，不共享平台数据库实现。0.10.0 曾在一个事务中把 legacy 正式数据迁入 Schema v1 并写入 ledger。当前 Schema v2 只使用 SQLite 业务运行时，并根据该 ledger 安全清理旧数据；新安装没有 ledger，不执行 legacy 清理。该工程迁移不新增 Capability，也不修改同步 API、Backend PostgreSQL Schema 或跨设备业务规则。

## P7 legacy 清理边界

P7 已在 0.11.0 draft 完成。业务 Store 没有 JSON/Preferences/UserDefaults 回退；Schema v2 的 `legacy_cleanup` 以 ledger、fingerprint、数据库完整性和受管 TXT 为删除前置条件，只删除 allowlist。Token/Keystore、Keychain、TXT、SQLite 和未知项永久排除。一次性旧格式 parser 与历史安装覆盖脚本已退役；发布清单强制 0.9.x 设备先经过含 migrator 的 0.10.0。详见 [Legacy Persistence Cleanup](architecture/legacy-persistence-cleanup.md) 和 [Pre-P7.1 Upgrade Validation](architecture/pre-p7-upgrade-validation.md)。

## P8 系统验收边界

P8 不改变产品能力或运行时分层。它把隔离 PostgreSQL 17、双端测试/构建、版本源不变和 tracked-sensitive-data 扫描收口为 Alpha 发布门禁，并用同一 SQLite 连接的容量限制验证 Android/iOS 写入失败时的原子回滚。真实双端真机接续、实际分发渠道版本下限及固定样本性能仍是独立证据，不能由本地自动化替代。详见 [P8 System Validation](architecture/p8-system-validation.md)。
