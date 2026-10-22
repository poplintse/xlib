import AppleShared
import Foundation
import Security
import XCTest
@testable import XLibReader

/// Opt-in: native iOS transport and reader session against the disposable HTTPS/PostgreSQL harness.
@MainActor final class DocumentInteropTests:XCTestCase {
    private func waitUntil(_ condition:() -> Bool) async throws {
        for _ in 0..<100 {if condition(){return};try await Task.sleep(for:.milliseconds(100))}
        throw DocumentError.unsupported("Document interop operation timed out")
    }
    func testAndroidIOSRoundTripAndSessionDeletion() async throws {
        let env = ProcessInfo.processInfo.environment
        guard let address = env["XLIB_DOC_INTEROP_URL"],let run = env["XLIB_DOC_INTEROP_RUN"],let cert = env["XLIB_DOC_INTEROP_CERT"],let certificate = Data(base64Encoded:cert) else {throw XCTSkip("Requires disposable HTTPS/PostgreSQL interop harness")}
        guard let url = URL(string:address),url.scheme == "https",url.host == "localhost" else {throw SyncAPIError.notConfigured}
        let phase = env["XLIB_DOC_INTEROP_PHASE"] ?? "1"
        let session = URLSession(configuration:.ephemeral,delegate:LocalCertificate(certificate:certificate),delegateQueue:nil)
        defer {session.invalidateAndCancel()}
        let api = SyncAPIClient.live(address:address,session:session)
        let root = FileManager.default.temporaryDirectory.appending(path:"DocInterop-"+UUID().uuidString)
        defer {try? FileManager.default.removeItem(at:root)}
        let database = testDatabase(root:root)
        try database.setSyncString(address,for:SyncServerConfiguration.storageKey)
        let credentials = try await api.startSync(.init(email:run+"@example.com",device:.init(deviceId:UUID(),deviceName:"iOS interoperability",platform:"ios",appVersion:"0.12.0"))).credentials
        let store = LibraryStore(root:root,database:database)
        let sync = ProgressSyncCoordinator(api:api,vault:.init(load:{credentials},save:{_ in},clear:{}),stateStore:SyncStateStore(database:database),connectivity:SyncConnectivityMonitor(started:false),database:database)
        await sync.start()
        for name in ["text-rotated.pdf","reflow.epub"] {
            let fixture = try XCTUnwrap(Bundle(for:Self.self).url(forResource:name,withExtension:nil,subdirectory:"fixtures/documents"))
            let book = try await store.importBook(from:fixture)
            let key = try await store.documentIdentity(book:book)
            let model = DocumentReaderModel(book:book,store:store,sync:sync);await model.open()
            let initial = try XCTUnwrap(model.command);model.rendererCompleted(initial.id,success:true)
            try await waitUntil{model.remote != nil}
            let received = try XCTUnwrap(model.remote)
            XCTAssertEqual(received.device.platform,"android")
            let expected:DocumentLocator
            if book.format == "pdf" {expected = .pdf(page:1,pageCount:2,y:phase == "1" ? 0.123457 : 0)}
            else {expected = try XCTUnwrap(model.epub).locator(chapter:0,offset:8)}
            XCTAssertEqual(received.locator,expected)
            model.acceptRemote();model.rendererCompleted(try XCTUnwrap(model.command).id,success:true)
            try await waitUntil{model.remote == nil && !model.preparingSync}
            XCTAssertEqual(model.formal,expected);XCTAssertEqual(FormalReadingProgress.milliseconds(model.readAt),received.readAtMs)
            let target:DocumentLocator = book.format == "pdf" ? .pdf(page:0,pageCount:2,y:0.5) : try XCTUnwrap(model.epub).locator(chapter:1,offset:3)
            if phase == "1" {
                model.navigate(target);model.rendererCompleted(try XCTUnwrap(model.command).id,success:true)
                try await waitUntil{model.formal == target && !model.preparingSync}
                let state = try await api.pullDocument(key,credentials.authorization)
                XCTAssertEqual(state.items.first?.locator,target);XCTAssertEqual(state.items.first?.device.platform,"ios")
                XCTAssertGreaterThan(FormalReadingProgress.milliseconds(model.readAt),received.readAtMs)
            } else {
                let before = model.formal
                await model.deleteCloud()
                let deleted = try await api.pullDocument(key,credentials.authorization);XCTAssertTrue(deleted.items.isEmpty)
                XCTAssertEqual(model.formal,before)
                model.navigate(target);model.rendererCompleted(try XCTUnwrap(model.command).id,success:true)
                try await waitUntil{model.formal == target && !model.preparingSync}
                await model.compare()
                let remainsDeleted = try await api.pullDocument(key,credentials.authorization);XCTAssertTrue(remainsDeleted.items.isEmpty)
                model.close()
                let books = try await store.load();let updated = try XCTUnwrap(books.first(where:{$0.id == book.id}))
                let reopened = DocumentReaderModel(book:updated,store:store,sync:sync);await reopened.open()
                reopened.rendererCompleted(try XCTUnwrap(reopened.command).id,success:true)
                try await waitUntil{reopened.syncMessage == "同步比较完成"}
                let restored = try await api.pullDocument(key,credentials.authorization);XCTAssertEqual(restored.items.first?.locator,target)
                reopened.close()
            }
            model.close()
        }
        let old = try await api.pullProgress(credentials.authorization);XCTAssertTrue(old.items.isEmpty)
    }
}
private final class LocalCertificate:NSObject,URLSessionDelegate,@unchecked Sendable {
    let certificate:Data
    init(certificate:Data){self.certificate = certificate}
    func urlSession(_ session:URLSession,didReceive challenge:URLAuthenticationChallenge,completionHandler:@escaping (URLSession.AuthChallengeDisposition,URLCredential?)->Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust else {completionHandler(.performDefaultHandling,nil);return}
        guard challenge.protectionSpace.host == "localhost",let trust = challenge.protectionSpace.serverTrust,
              let anchor = SecCertificateCreateWithData(nil,certificate as CFData) else {XCTFail("Missing temporary localhost trust");completionHandler(.cancelAuthenticationChallenge,nil);return}
        SecTrustSetAnchorCertificates(trust,[anchor] as CFArray);SecTrustSetAnchorCertificatesOnly(trust,true)
        var trustError:CFError?
        guard SecTrustEvaluateWithError(trust,&trustError),
              let leaf = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first,
              SecCertificateCopyData(leaf) as Data == certificate else {XCTFail("Temporary localhost certificate failed: \(String(describing:trustError))");completionHandler(.cancelAuthenticationChallenge,nil);return}
        completionHandler(.useCredential,URLCredential(trust:trust))
    }
}
