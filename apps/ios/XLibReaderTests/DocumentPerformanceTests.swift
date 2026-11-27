import AppleShared
import Darwin
import PDFKit
import SwiftUI
import WebKit
import XCTest
@testable import XLibReader

private final class DocumentMemorySample: @unchecked Sendable {
    private let lock = NSLock()
    private var peak: Double = 0
    static func footprint() -> Double {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
        let code = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return code == KERN_SUCCESS ? Double(info.phys_footprint) / 1_048_576 : 0
    }
    func sample() { let current = Self.footprint(); lock.withLock { peak = max(peak,current) } }
    var value: Double { lock.withLock { peak } }
}

@MainActor final class DocumentPerformanceTests: XCTestCase {
    private func now() -> Double { ProcessInfo.processInfo.systemUptime * 1000 }
    private func deviceModel() -> String {
        var system = utsname()
        guard uname(&system) == 0 else {return "unknown"}
        return withUnsafeBytes(of:&system.machine) {String(decoding:$0.prefix {$0 != 0},as:UTF8.self)}
    }
    private func waitUntil(_ condition: () -> Bool) async throws {
        let deadline = now() + 120_000
        while now() < deadline {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Document performance operation timed out")
        throw DocumentError.unsupported("performance timeout")
    }
    private func host(_ model: DocumentReaderModel) throws -> UIWindow {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        if let document = model.reflowDocument {
            window.rootViewController = UIHostingController(rootView: EPUBReadingSurface(document: document,model:model,settings:ReaderSettings(),link:{_ in}))
        } else if let document = model.comic {
            window.rootViewController = UIHostingController(rootView: ComicReadingSurface(document:document,model:model,fitWidth:true,theme:.light,tapped:{_ in},swiped:{_ in}))
        } else {
            window.rootViewController = UIHostingController(rootView: PDFReadingSurface(document:try XCTUnwrap(model.pdf),model:model))
        }
        window.makeKeyAndVisible()
        return window
    }
    private func webView(_ view: UIView) -> WKWebView? {
        if let web = view as? WKWebView { return web }
        return view.subviews.lazy.compactMap { self.webView($0) }.first
    }
    private func comicCanvas(_ view: UIView) -> ComicReadingSurface.Canvas? {
        if let canvas = view as? ComicReadingSurface.Canvas { return canvas }
        return view.subviews.lazy.compactMap { self.comicCanvas($0) }.first
    }
    private func captureDisplay(_ window:UIWindow, name:String) async throws {
        let image:UIImage
        if let web = webView(window) {
            let configuration = WKSnapshotConfiguration()
            configuration.afterScreenUpdates = true
            image = try await web.takeSnapshot(configuration:configuration)
        } else {
            window.layoutIfNeeded()
            image = UIGraphicsImageRenderer(bounds:window.bounds).image { _ in
                XCTAssertTrue(window.drawHierarchy(in:window.bounds,afterScreenUpdates:true))
            }
        }
        XCTAssertGreaterThan(try XCTUnwrap(image.cgImage).width,0)
        let attachment = XCTAttachment(image:image);attachment.name = name;attachment.lifetime = .keepAlways;add(attachment)
    }
    private func target(_ model: DocumentReaderModel, unit: Int, chapterStart: Bool = false) throws -> DocumentLocator {
        if let document = model.reflowDocument {
            // NSString offsets are UTF-16, as are both reflow coordinate profiles.
            let text = document.chapters[unit].text as NSString
            var offset = chapterStart ? 0 : text.length / 2
            if offset > 0, (0xDC00...0xDFFF).contains(text.character(at:offset)) { offset -= 1 }
            return document.locator(chapter:unit,offset:offset)
        }
        if let document = model.comic { return try document.manifest.locator(format:document.format,page:unit) }
        return .pdf(page:unit,pageCount:model.count,y:0)
    }
    private func assertVisible(_ model: DocumentReaderModel, _ window: UIWindow) async throws {
        if model.comic != nil {
            let canvas = try XCTUnwrap(comicCanvas(window))
            let image = try XCTUnwrap(canvas.image.image?.cgImage)
            XCTAssertLessThanOrEqual(image.width * image.height,8_100_000,"Display must downsample giant source images")
            let formal = model.formal, readAt = model.readAt
            canvas.setZoomScale(2,animated:false)
            try await Task.sleep(for:.milliseconds(50))
            canvas.setZoomScale(1,animated:false)
            XCTAssertEqual(model.formal,formal);XCTAssertEqual(model.readAt,readAt)
            return
        }
        guard let document = model.reflowDocument, let formal = model.formal,
              let chapter = document.chapterIndex(for:formal), let offset = document.localOffset(for:formal) else { return }
        let web = try XCTUnwrap(webView(window))
        if document.chapters[chapter].text.utf16.count > 262_144 {
            if document.isKindle {
                let chunks = try await web.evaluateJavaScript("document.querySelectorAll('.xlib-text-chunk').length") as? Int
                XCTAssertGreaterThan(try XCTUnwrap(chunks),1)
            } else {
                let containment = try await web.evaluateJavaScript("Array.from(document.querySelectorAll('body>p')).some(p=>getComputedStyle(p).contentVisibility==='auto')") as? Bool
                XCTAssertEqual(containment,false,"Do not reintroduce costly per-paragraph EPUB containment")
                let chunks = try await web.evaluateJavaScript("document.querySelectorAll('.xlib-text-chunk').length") as? Int
                XCTAssertGreaterThan(try XCTUnwrap(chunks),1,"The fixed unstyled stress chapter must use coarse layout blocks")
            }
            let text = try await web.evaluateJavaScript("window.xlibNodes.map(n=>n.data).join('')") as? String
            XCTAssertEqual(text,document.chapters[chapter].text,"Display layout must not change canonical UTF-16 text")
        }
        try await Task.sleep(for:.milliseconds(50))
        let top = try await web.evaluateJavaScript("(function(){var offset=\(offset),sum=0;for(var n of window.xlibNodes){if(sum+n.length>offset){var r=document.createRange();r.setStart(n,offset-sum);r.setEnd(n,Math.min(n.length,offset-sum+1));return r.getBoundingClientRect().top;}sum+=n.length;}return -9999;})()") as? Double
        XCTAssertEqual(try XCTUnwrap(top),16,accuracy:60,"Restored text must actually be visible, including deferred paragraphs")
        let text = document.chapters[chapter].text as NSString
        let match = text.range(of:"DOCNEEDLE",range:NSRange(location:offset,length:text.length-offset))
        if match.location != NSNotFound {
            _ = try await web.evaluateJavaScript("window.xlibHighlight(\(match.location),\(match.length))")
            try await waitUntil { model.selection == "DOCNEEDLE" }
            _ = try await web.evaluateJavaScript("window.getSelection().removeAllRanges()")
            try await waitUntil { model.selection.isEmpty }
        }
        let imagesReady = try await web.evaluateJavaScript("Array.from(document.images).every(i=>i.complete && i.naturalWidth>0)") as? Bool
        XCTAssertEqual(imagesReady,true,"Local Kindle/EPUB images must finish loading")
    }
    private func measureDocument(_ name: String) async throws {
        let env = ProcessInfo.processInfo.environment
        guard let folder = env["XLIB_DOCUMENT_PERF_FIXTURES"] else { throw XCTSkip("Opt-in document performance test") }
#if targetEnvironment(simulator)
        let platform = "ios\(UIDevice.current.systemVersion)-simulator"
#else
        guard env["XLIB_DOCUMENT_PERF_DEVICE"] == "1" else { throw XCTSkip("Physical-device measurements require explicit opt-in") }
        let platform = "ios\(UIDevice.current.systemVersion)-physical"
#endif
#if DEBUG
        let configuration = "debug"
#else
        let configuration = "release"
#endif
        let runs = Int(env["XLIB_DOCUMENT_PERF_RUNS"] ?? "3") ?? 3
        guard (1...10).contains(runs) else { throw DocumentError.unsupported("Performance runs must be in 1...10") }
        // A Mac absolute path cannot be used in the phone's sandbox. The device
        // runner transfers only generated samples to this dedicated cache folder.
        let fixtures = folder == "device-cache"
            ? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appending(path: "XLibDocumentPerformance")
            : URL(fileURLWithPath: folder)
        let source = fixtures.appending(path:name.contains(".") ? name : name + (name.hasPrefix("epub") ? ".epub" : ".pdf"))
        XCTAssertTrue(FileManager.default.fileExists(atPath:source.path),"Generate fixtures before running this opt-in test")
        for run in 1...runs {
            let root = FileManager.default.temporaryDirectory.appending(path:"DocumentPerformance-" + UUID().uuidString)
            let database = testDatabase(root:root)
            let store = LibraryStore(root:root,database:database)
            let sync = ProgressSyncCoordinator(api:.unconfigured,vault:.init(load:{nil},save:{_ in},clear:{}),stateStore:SyncStateStore(database:database),connectivity:SyncConnectivityMonitor(started:false),database:database)
            let memory = DocumentMemorySample()
            let timer = DispatchSource.makeTimerSource(queue:DispatchQueue.global(qos:.utility))
            timer.schedule(deadline:.now(),repeating:.milliseconds(50));timer.setEventHandler { memory.sample() };timer.resume()
            var mainGap: Double = 0
            let pulse = Task { @MainActor in
                var previous = now()
                while !Task.isCancelled {
                    do { try await Task.sleep(for:.milliseconds(20)) } catch { return }
                    let current = now();mainGap = max(mainGap,current-previous);previous = current
                }
            }
            defer { timer.cancel();pulse.cancel();database.closeForTesting();try? FileManager.default.removeItem(at:root) }
            var result: [String:Any] = ["platform":"\(platform)-\(configuration)","device_model":deviceModel(),"sample":name,"run":run,"source_bytes":try source.resourceValues(forKeys:[.fileSizeKey]).fileSize ?? 0]
            let capacity = try root.deletingLastPathComponent().resourceValues(forKeys:[.volumeAvailableCapacityForImportantUsageKey,.volumeAvailableCapacityKey])
            let available = capacity.volumeAvailableCapacityForImportantUsage ?? capacity.volumeAvailableCapacity.map(Int64.init) ?? 0
            print("XLIB_PERF_STORAGE_BYTES \(available)")
            let sourceBytes = try source.resourceValues(forKeys:[.fileSizeKey]).fileSize ?? 0
            guard available > Int64(sourceBytes) + 512 * 1024 * 1024 else { throw XCTSkip("Keep at least 512 MiB free after the isolated import; never fill the user's phone") }
            result["available_storage_bytes"] = available
            var start = now()
            let book = try await store.importBook(from:source)
            result["import_ms"] = now()-start
            var model: DocumentReaderModel? = DocumentReaderModel(book:book,store:store,sync:sync)
            start = now();await model!.open()
            XCTAssertNil(model!.error)
            var window: UIWindow? = try host(model!)
            defer { model?.close();window?.isHidden = true;window?.rootViewController = nil }
            try await waitUntil { model!.ready || model!.openFailure != nil }
            XCTAssertNil(model!.openFailure)
            guard model!.ready else { throw DocumentError.unsupported(model!.openFailure ?? "Not ready") }
            await Task.yield() // renderer acknowledgement, not a frame-presentation signpost
            result["open_ms"] = now()-start
            // Includes an actual post-update viewport capture. This is a
            // reproducible first-display proxy, not hardware first-pixel time.
            try await captureDisplay(window!,name:"\(name)-first-display-\(run)")
            result["first_display_ms"] = now()-start
            result["thermal_state"] = ProcessInfo.processInfo.thermalState.rawValue
            result["low_power_mode"] = ProcessInfo.processInfo.isLowPowerModeEnabled
            result["source_sha256"] = try await store.documentIdentity(book:book).bookHash
            XCTAssertEqual(model!.readAt.timeIntervalSince1970,0)
            let count = model!.count
            var navigation: [Double] = []
            for index in 0..<10 {
                let target = index.isMultiple(of:2) ? count-1 : 0
                // One-unit KF8/mixed publications still perform ten real
                // moves: alternate chapter start/middle, never time no-ops.
                let locator = try self.target(model!,unit:target,chapterStart:!index.isMultiple(of:2))
                start = now();model!.navigate(locator)
                try await waitUntil { model!.formal == locator && !model!.rendering }
                navigation.append(now()-start)
            }
            result["navigation_ms"] = navigation
            // Repeat a far navigation in this same session to measure the page
            // extraction cache separately from a newly opened reader session.
            let cachedTarget = try target(model!,unit:count-1)
            start = now();model!.navigate(cachedTarget)
            try await waitUntil { model!.formal == cachedTarget && !model!.rendering }
            result["cache_hit_jump_ms"] = now()-start
            try await assertVisible(model!,window!)
            let formal = model!.formal, time = model!.readAt
            if model!.comic == nil {
            model!.query = "DOCNEEDLE";start = now();model!.search(reset:true,fromBeginning:true)
            try await waitUntil { !model!.searching }
            result["search_first_ms"] = now()-start;result["first_hits"] = model!.hits.count
            if ["pdf-small","pdf-large","epub-large","epub-long-chapter","kindle-performance-long.mobi","kindle-performance-images.mobi"].contains(name) { XCTAssertEqual(model!.hits.count,200) }
            let first = model!.hits.count;start = now();model!.search()
            try await waitUntil { !model!.searching }
            result["search_second_ms"] = now()-start;result["second_hits"] = model!.hits.count-first
            model!.query = "ABSENTPERFTOKEN";start = now();model!.search(reset:true,fromBeginning:true)
            try await waitUntil { !model!.searching }
            result["miss_ms"] = now()-start;XCTAssertTrue(model!.hits.isEmpty);XCTAssertTrue(model!.searchExhausted)
            // Replace an in-flight full scan; stale results must not overwrite the new query.
            model!.query = "ABSENTPERFTOKEN";model!.search(reset:true,fromBeginning:true)
            try await Task.sleep(for:.milliseconds(20));start = now()
            model!.query = "DOCNEEDLE";model!.search(reset:true,fromBeginning:true)
            try await waitUntil { !model!.searching }
            result["cancel_replace_ms"] = now()-start
            if !["pdf-images","kindle-huff.mobi","kindle-kf8.azw3","kindle-mixed.mobi"].contains(name) { XCTAssertFalse(model!.hits.isEmpty) }
            }
            XCTAssertEqual(model!.formal,formal);XCTAssertEqual(model!.readAt,time)
            weak var closedPDF = model!.pdf
            weak var closedWeb = webView(window!)
            weak var closedImage = comicCanvas(window!)?.image.image
            model!.close();window!.isHidden = true;window!.rootViewController = nil;window = nil;model = nil
            start = now()
            let saved = try await store.load()
            model = DocumentReaderModel(book:try XCTUnwrap(saved.first),store:store,sync:sync)
            await model!.open();window = try host(model!);try await waitUntil { model!.ready }
            result["reopen_ms"] = now()-start
            XCTAssertEqual(model!.formal,formal);XCTAssertEqual(model!.readAt.timeIntervalSince1970,time.timeIntervalSince1970,accuracy:0.001)
            try await assertVisible(model!,window!)
            weak var lastPDF = model!.pdf
            weak var lastWeb = webView(window!)
            weak var lastImage = comicCanvas(window!)?.image.image
            model!.close();window!.isHidden = true;window!.rootViewController = nil;window = nil;model = nil
            let closedAt = now()
            repeat { try await Task.sleep(for:.milliseconds(100)) }
            while (closedPDF != nil || lastPDF != nil || closedWeb != nil || lastWeb != nil || closedImage != nil || lastImage != nil) && now()-closedAt < 5000
            result["close_settle_ms"] = now()-closedAt
            result["closed_app_mib"] = DocumentMemorySample.footprint();result["peak_app_mib"] = memory.value;result["main_gap_ms"] = mainGap
            result["pdfs_released_after_close"] = closedPDF == nil && lastPDF == nil
            result["webviews_released_after_close"] = closedWeb == nil && lastWeb == nil
            result["images_released_after_close"] = closedImage == nil && lastImage == nil
            XCTAssertNil(closedWeb);XCTAssertNil(lastWeb);XCTAssertNil(closedImage);XCTAssertNil(lastImage)
            let data = try JSONSerialization.data(withJSONObject:result,options:[.sortedKeys])
            print("XLIB_DOC_PERF " + String(decoding:data,as:UTF8.self))
            let attachment = XCTAttachment(data:data,uniformTypeIdentifier:"public.json");attachment.name = "\(name)-\(run)";attachment.lifetime = .keepAlways;add(attachment)
        }
    }
    func testPDFSmall() async throws { try await measureDocument("pdf-small") }
    func testPDFLarge() async throws { try await measureDocument("pdf-large") }
    func testPDFImages() async throws { try await measureDocument("pdf-images") }
    func testEPUBSmall() async throws { try await measureDocument("epub-small") }
    func testEPUBLarge() async throws { try await measureDocument("epub-large") }
    func testEPUBLongChapter() async throws { try await measureDocument("epub-long-chapter") }
    // Opt-in diagnostic: compare layout strategies without changing source HTML
    // or publishing any library item. Not part of the accepted measurement set.
    func testEPUBLayoutStrategies() async throws {
        guard ProcessInfo.processInfo.environment["XLIB_DOCUMENT_PERF_LAYOUT"] == "1" else {throw XCTSkip("Opt-in layout diagnostic")}
        let folder = FileManager.default.urls(for:.cachesDirectory,in:.userDomainMask)[0].appending(path:"XLibDocumentPerformance")
        let document = try EPUBDocument(url:folder.appending(path:"epub-long-chapter.epub"))
        let chapter = try XCTUnwrap(document.chapters.first)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let window = UIWindow(windowScene:scene);window.frame = scene.coordinateSpace.bounds
        window.rootViewController = UIViewController();window.makeKeyAndVisible()
        defer {window.isHidden = true;window.rootViewController = nil}
        for mode in ["paragraphs","uncontained","groups"] {
            let configuration = WKWebViewConfiguration();configuration.websiteDataStore = .nonPersistent()
            var setup = ""
            if mode == "groups" { setup = "var fragment=document.createDocumentFragment(),block=null,size=0;for(var n of Array.from(document.body.childNodes)){if(!block||size>=8192){block=document.createElement('div');block.className='layout-chunk';fragment.appendChild(block);size=0;}block.appendChild(n);size+=(n.textContent||'').length;}document.body.replaceChildren(fragment);" }
            configuration.userContentController.addUserScript(WKUserScript(source:setup+EPUBReadingSurface.script,injectionTime:.atDocumentEnd,forMainFrameOnly:true))
            let web = WKWebView(frame:window.bounds,configuration:configuration);window.rootViewController!.view.addSubview(web)
            defer {web.stopLoading();web.removeFromSuperview();configuration.userContentController.removeAllUserScripts()}
            let selector = mode == "paragraphs" ? "body>p" : mode == "groups" ? ".layout-chunk" : ".never"
            let start = now()
            web.loadHTMLString("<html data-xlib-generation='diagnostic'><head><meta name='viewport' content='width=device-width,initial-scale=1'><style>body{margin:8px;padding:16px;font-size:20px;line-height:1.4}\(selector){content-visibility:auto;contain-intrinsic-size:auto 100px}</style></head>\(chapter.html)</html>",baseURL:nil)
            var ready = false
            for _ in 0..<12000 {
                if (try? await web.evaluateJavaScript("!!window.xlibNodes")) as? Bool == true {ready = true;break}
                try await Task.sleep(for:.milliseconds(10))
            }
            XCTAssertTrue(ready)
            let loaded = now()-start
            let actual = try await web.evaluateJavaScript("window.xlibNodes.map(n=>n.data).join('')") as? String
            XCTAssertEqual(actual,chapter.text)
            var jumps:[Double] = []
            for offset in [chapter.text.utf16.count/2,0,chapter.text.utf16.count*3/4,0] {
                let jump = now();_ = try await web.evaluateJavaScript("window.xlibGo(\(offset))");jumps.append(now()-jump)
            }
            let data = try JSONSerialization.data(withJSONObject:["mode":mode,"load_ms":loaded,"jump_ms":jumps],options:[.sortedKeys])
            print("XLIB_LAYOUT " + String(decoding:data,as:UTF8.self))
        }
    }
    func testComicSmall() async throws { try await measureDocument("comic-basic.cbz") }
    func testComicRAR5() async throws { try await measureDocument("comic-basic-rar5.cbr") }
    func testComicLarge() async throws { try await measureDocument("comic-large.cbz") }
    func testComicSolidLarge() async throws { try await measureDocument("comic-solid-large.cbr") }
    func testComicGiant() async throws { try await measureDocument("comic-giant.cbz") }
    func testKindleLong() async throws { try await measureDocument("kindle-performance-long.mobi") }
    func testKindleImages() async throws { try await measureDocument("kindle-performance-images.mobi") }
    func testKindleIllustrated() async throws { try await measureDocument("kindle-performance-illustrated.mobi") }
    func testKindleHuff() async throws { try await measureDocument("kindle-huff.mobi") }
    func testKindleKF8() async throws { try await measureDocument("kindle-kf8.azw3") }
    func testKindleMixed() async throws { try await measureDocument("kindle-mixed.mobi") }

    func testRemoveTransferredPerformanceFixtures() throws {
        let env = ProcessInfo.processInfo.environment
        guard env["XLIB_DOCUMENT_PERF_DEVICE"] == "1", env["XLIB_DOCUMENT_PERF_FIXTURES"] == "device-cache" else { throw XCTSkip("Explicit opt-in cleanup of generated performance samples only") }
        let fixtures = FileManager.default.urls(for:.cachesDirectory,in:.userDomainMask)[0].appending(path:"XLibDocumentPerformance")
        if FileManager.default.fileExists(atPath:fixtures.path) { try FileManager.default.removeItem(at:fixtures) }
        let capacity = try fixtures.deletingLastPathComponent().resourceValues(forKeys:[.volumeAvailableCapacityKey])
        print("XLIB_PERF_CLEANUP_AVAILABLE_BYTES \(capacity.volumeAvailableCapacity ?? 0)")
    }

    func testKindleResourceBoundary() async throws {
        let env = ProcessInfo.processInfo.environment
        guard env["XLIB_DOCUMENT_PERF_DEVICE"] == "1", env["XLIB_DOCUMENT_PERF_FIXTURES"] == "device-cache" else { throw XCTSkip("Opt-in physical-device resource-boundary sample") }
        let fixtures = FileManager.default.urls(for:.cachesDirectory,in:.userDomainMask)[0].appending(path:"XLibDocumentPerformance")
        let root = FileManager.default.temporaryDirectory.appending(path:"KindleBoundary-"+UUID().uuidString)
        let database = testDatabase(root:root)
        let store = LibraryStore(root:root,database:database)
        defer { database.closeForTesting();try? FileManager.default.removeItem(at:root) }
        let started = now()
        do {
            _ = try await store.importBook(from:fixtures.appending(path:"kindle-performance-limit.mobi"))
            XCTFail("An over-budget source must not publish a partial book")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("映射超过限额"),"Expected the existing mapping budget, not a storage/decoding failure: \(error)")
        }
        let books = try await store.load()
        XCTAssertTrue(books.isEmpty)
        let result:[String:Any] = ["elapsed_ms":now()-started,"published_books":books.count,"rejected":books.isEmpty]
        print("XLIB_KINDLE_BOUNDARY "+String(decoding:try JSONSerialization.data(withJSONObject:result,options:[.sortedKeys]),as:UTF8.self))
    }

    func testRepeatedMixedDocumentSessions() async throws {
        let env = ProcessInfo.processInfo.environment
        guard env["XLIB_DOCUMENT_PERF_DEVICE"] == "1", env["XLIB_DOCUMENT_PERF_FIXTURES"] == "device-cache" else {
            throw XCTSkip("Opt-in physical-device mixed-session stress test")
        }
        let fixtures = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appending(path: "XLibDocumentPerformance")
        let root = FileManager.default.temporaryDirectory.appending(path: "DocumentChurn-" + UUID().uuidString)
        let database = testDatabase(root: root)
        let store = LibraryStore(root: root, database: database)
        let sync = ProgressSyncCoordinator(api: .unconfigured, vault: .init(load: {nil}, save: {_ in}, clear: {}), stateStore: SyncStateStore(database: database), connectivity: SyncConnectivityMonitor(started: false), database: database)
        defer { database.closeForTesting(); try? FileManager.default.removeItem(at: root) }
        let names = env["XLIB_DOCUMENT_PERF_EXTENDED"] == "1"
            ? ["comic-basic.cbz","comic-solid-large.cbr","comic-giant.cbz","kindle-performance-long.mobi","kindle-performance-illustrated.mobi","pdf-large.pdf","epub-long-chapter.epub"]
            : ["pdf-large.pdf","epub-long-chapter.epub"]
        var books: [Book] = []
        for name in names { books.append(try await store.importBook(from:fixtures.appending(path:name))) }
        let started = now()
        var observations: [[String: Any]] = []
        for cycle in 0..<30 {
            let book = books[cycle % books.count]
            var model: DocumentReaderModel? = DocumentReaderModel(book: book, store: store, sync: sync)
            await model!.open()
            XCTAssertNil(model!.error)
            var window: UIWindow? = try host(model!)
            try await waitUntil { model!.ready }
            let unit = cycle.isMultiple(of: 4) ? model!.count - 1 : 0
            let target = try target(model!,unit:unit)
            if model!.formal == target {
                // A freshly imported first page intentionally has no saved
                // reading event. Actually move before asserting persistence.
                let other = try self.target(model!,unit:unit == 0 ? model!.count-1 : 0)
                model!.navigate(other)
                try await waitUntil { model!.formal == other && !model!.rendering }
            }
            model!.navigate(target)
            try await waitUntil { model!.formal == target && !model!.rendering }
            try await assertVisible(model!, window!)
            let saved = try await store.load()
            XCTAssertEqual(saved.first(where: { $0.id == book.id })?.documentLocator, target)
            weak var releasedWeb = webView(window!)
            weak var releasedPDF = model!.pdf
            weak var releasedImage = comicCanvas(window!)?.image.image
            model!.close()
            window!.isHidden = true
            window!.rootViewController = nil
            window = nil
            model = nil
            // Give asynchronous WebKit/PDFKit teardown a bounded settling period.
            let closed = now()
            repeat { try await Task.sleep(for: .milliseconds(100)) }
            while (releasedWeb != nil || releasedPDF != nil || releasedImage != nil) && now() - closed < 5000
            XCTAssertNil(releasedWeb, "The app must release the chapter WebView when leaving the reader")
            XCTAssertNil(releasedImage,"The app must release the displayed comic UIImage when leaving the reader")
            observations.append(["cycle": cycle + 1, "format": book.format, "closed_app_mib": DocumentMemorySample.footprint(), "pdf_released": releasedPDF == nil, "web_released": releasedWeb == nil,"image_released":releasedImage == nil])
        }
        let result: [String: Any] = ["cycles": observations, "elapsed_ms": now() - started]
        let data = try JSONSerialization.data(withJSONObject: result, options: [.sortedKeys])
        print("XLIB_DOC_CHURN " + String(decoding: data, as: UTF8.self))
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "mixed-document-sessions"; attachment.lifetime = .keepAlways; add(attachment)
    }
}
