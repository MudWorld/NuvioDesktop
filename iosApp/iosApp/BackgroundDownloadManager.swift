import ComposeApp
import Foundation
import UIKit

private struct BgTaskMeta: Codable {
    let id: String
    let dest: String
    let expected: Int64
}

private final class ActiveBgEntry {
    let meta: BgTaskMeta
    let task: URLSessionDownloadTask
    let callback: IosBackgroundTransferCallback
    var lastProgressAt: Date = Date()
    var lastNotifiedAt: Date = .distantPast
    var lastNotifiedBytes: Int64 = -1
    var stalled: Bool = false
    var finishedWithOutcome: Bool = false

    init(meta: BgTaskMeta, task: URLSessionDownloadTask, callback: IosBackgroundTransferCallback) {
        self.meta = meta
        self.task = task
        self.callback = callback
    }
}

/// Runs MP4 block transfers through Apple's background URLSession daemon (nsurlsessiond) so downloads
/// keep progressing even when the iPhone/iPad screen is locked, while applying an 8s stall reset in foreground.
final class BackgroundDownloadManager: NSObject, IosBackgroundTransferHost, URLSessionDownloadDelegate {
    static let shared = BackgroundDownloadManager()
    static let sessionIdentifier = "space.mudworld.watchparty.bgdownloads"

    private let lock = NSLock()
    private var entriesByTaskId: [Int: ActiveBgEntry] = [:]
    private var taskIdByTransferId: [String: Int] = [:]
    private var pendingBackgroundCompletionHandlers: [() -> Void] = []
    private var isAppInBackground = false
    private var stallTimer: DispatchSourceTimer?
    private var installed = false

    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: Self.sessionIdentifier)
        config.isDiscretionary = false
        config.sessionSendsLaunchEvents = true
        config.httpMaximumConnectionsPerHost = 8
        config.timeoutIntervalForRequest = 45
        config.timeoutIntervalForResource = 24 * 60 * 60
        config.allowsCellularAccess = true
        config.allowsExpensiveNetworkAccess = true
        config.allowsConstrainedNetworkAccess = true
        let queue = OperationQueue()
        queue.name = "space.mudworld.watchparty.bgdownloads.delegate"
        queue.maxConcurrentOperationCount = 1
        return URLSession(configuration: config, delegate: self, delegateQueue: queue)
    }()

    private override init() {
        super.init()
    }

    func install() {
        lock.lock()
        let alreadyInstalled = installed
        installed = true
        lock.unlock()
        if alreadyInstalled { return }

        BackgroundDownloadBridge.shared.host = self
        _ = self.session

        let center = NotificationCenter.default
        center.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.setBackgroundState(true)
        }
        center.addObserver(
            forName: UIApplication.willEnterForegroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.setBackgroundState(false)
        }

        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + 1.0, repeating: 1.0)
        timer.setEventHandler { [weak self] in
            self?.checkForStalledForegroundTransfers()
        }
        timer.resume()
        lock.lock()
        self.stallTimer = timer
        lock.unlock()
    }

    func canHandleBackgroundSession(identifier: String) -> Bool {
        identifier == Self.sessionIdentifier
    }

    func handleBackgroundEvents(completionHandler: @escaping () -> Void) {
        install()
        lock.lock()
        pendingBackgroundCompletionHandlers.append(completionHandler)
        lock.unlock()
    }

    private func setBackgroundState(_ inBackground: Bool) {
        lock.lock()
        isAppInBackground = inBackground
        if !inBackground {
            let now = Date()
            for entry in entriesByTaskId.values {
                entry.lastProgressAt = now
            }
        }
        lock.unlock()
    }

    private func checkForStalledForegroundTransfers() {
        let now = Date()
        var tasksToCancel: [ActiveBgEntry] = []
        lock.lock()
        if !isAppInBackground {
            for entry in entriesByTaskId.values {
                if !entry.stalled && !entry.finishedWithOutcome && now.timeIntervalSince(entry.lastProgressAt) >= 8.0 {
                    entry.stalled = true
                    tasksToCancel.append(entry)
                }
            }
        }
        lock.unlock()

        for entry in tasksToCancel {
            entry.task.cancel()
        }
    }

    // MARK: - IosBackgroundTransferHost

    func startTransfer(
        transferId: String,
        url: String,
        headersJson: String,
        destinationPath: String,
        expectedBytes: Int64,
        callback: IosBackgroundTransferCallback
    ) {
        install()
        guard let nsUrl = URL(string: url) else {
            callback.onComplete(success: false, statusCode: 0, errorMessage: "Ungültige Download-URL")
            return
        }

        var request = URLRequest(url: nsUrl, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 45)
        request.httpMethod = "GET"
        request.allowsCellularAccess = true
        request.allowsExpensiveNetworkAccess = true
        request.allowsConstrainedNetworkAccess = true

        if let data = headersJson.data(using: .utf8),
           let dict = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            for (key, rawVal) in dict {
                if let value = rawVal as? String, !key.isEmpty, !value.isEmpty {
                    request.setValue(value, forHTTPHeaderField: key)
                }
            }
        }

        let meta = BgTaskMeta(id: transferId, dest: destinationPath, expected: expectedBytes)
        let task = session.downloadTask(with: request)
        if let metaData = try? JSONEncoder().encode(meta),
           let metaString = String(data: metaData, encoding: .utf8) {
            task.taskDescription = metaString
        }

        let entry = ActiveBgEntry(meta: meta, task: task, callback: callback)
        var staleTask: URLSessionDownloadTask?
        lock.lock()
        if let oldId = taskIdByTransferId.removeValue(forKey: transferId),
           let oldEntry = entriesByTaskId.removeValue(forKey: oldId) {
            staleTask = oldEntry.task
        }
        entriesByTaskId[task.taskIdentifier] = entry
        taskIdByTransferId[transferId] = task.taskIdentifier
        lock.unlock()

        staleTask?.cancel()
        task.resume()
    }

    func cancelTransfer(transferId: String) {
        lock.lock()
        let taskId = taskIdByTransferId.removeValue(forKey: transferId)
        let entry = taskId.flatMap { entriesByTaskId.removeValue(forKey: $0) }
        lock.unlock()
        entry?.task.cancel()
    }

    // MARK: - URLSessionDownloadDelegate

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        lock.lock()
        guard let entry = entriesByTaskId[downloadTask.taskIdentifier] else {
            lock.unlock()
            return
        }
        let now = Date()
        entry.lastProgressAt = now
        let shouldReport = entry.lastNotifiedBytes < 0 ||
            (now.timeIntervalSince(entry.lastNotifiedAt) >= 0.35 &&
                totalBytesWritten - entry.lastNotifiedBytes >= 256 * 1024)
        if shouldReport {
            entry.lastNotifiedAt = now
            entry.lastNotifiedBytes = totalBytesWritten
        }
        let cb = shouldReport ? entry.callback : nil
        lock.unlock()

        cb?.onProgress(bytesWritten: totalBytesWritten)
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        let httpStatus = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 200
        let decodedMeta: BgTaskMeta? = {
            lock.lock()
            let existing = entriesByTaskId[downloadTask.taskIdentifier]?.meta
            lock.unlock()
            if let existing { return existing }
            guard let desc = downloadTask.taskDescription?.data(using: .utf8) else { return nil }
            return try? JSONDecoder().decode(BgTaskMeta.self, from: desc)
        }()

        guard let meta = decodedMeta else {
            try? FileManager.default.removeItem(at: location)
            return
        }

        if !(200...299).contains(httpStatus) || (meta.expected > 0 && httpStatus != 206) {
            try? FileManager.default.removeItem(at: location)
            finishEntry(
                taskId: downloadTask.taskIdentifier,
                success: false,
                statusCode: httpStatus,
                errorMessage: "HTTP \(httpStatus)"
            )
            return
        }

        let destURL = URL(fileURLWithPath: meta.dest)
        do {
            try FileManager.default.createDirectory(
                at: destURL.deletingLastPathComponent(),
                withIntermediateDirectories: true,
                attributes: nil
            )
            if FileManager.default.fileExists(atPath: destURL.path) {
                try? FileManager.default.removeItem(at: destURL)
            }
            try FileManager.default.moveItem(at: location, to: destURL)

            if meta.expected > 0 {
                let attrs = try? FileManager.default.attributesOfItem(atPath: destURL.path)
                let movedSize = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
                if movedSize < meta.expected {
                    finishEntry(
                        taskId: downloadTask.taskIdentifier,
                        success: false,
                        statusCode: httpStatus,
                        errorMessage: "Unvollständiges Teilstück (\(movedSize)/\(meta.expected))"
                    )
                    return
                }
            }

            finishEntry(
                taskId: downloadTask.taskIdentifier,
                success: true,
                statusCode: httpStatus,
                errorMessage: nil
            )
        } catch {
            try? FileManager.default.removeItem(at: location)
            finishEntry(
                taskId: downloadTask.taskIdentifier,
                success: false,
                statusCode: httpStatus,
                errorMessage: error.localizedDescription
            )
        }
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didCompleteWithError error: Error?
    ) {
        lock.lock()
        guard let entry = entriesByTaskId.removeValue(forKey: task.taskIdentifier) else {
            lock.unlock()
            return
        }
        if taskIdByTransferId[entry.meta.id] == task.taskIdentifier {
            taskIdByTransferId.removeValue(forKey: entry.meta.id)
        }
        let alreadyHandled = entry.finishedWithOutcome
        let wasStalled = entry.stalled
        entry.finishedWithOutcome = true
        lock.unlock()

        if alreadyHandled { return }

        let httpStatus = (task.response as? HTTPURLResponse)?.statusCode ?? 0
        if let error {
            let nsErr = error as NSError
            if nsErr.domain == NSURLErrorDomain && nsErr.code == NSURLErrorCancelled && !wasStalled {
                entry.callback.onComplete(success: false, statusCode: Int32(httpStatus), errorMessage: nil)
                return
            }
            let msg = wasStalled ? "Verbindung hing 8s ohne Daten" : error.localizedDescription
            entry.callback.onComplete(
                success: false,
                statusCode: Int32(wasStalled ? 408 : httpStatus),
                errorMessage: msg
            )
        } else {
            entry.callback.onComplete(success: false, statusCode: Int32(httpStatus), errorMessage: "Download ohne Ergebnis beendet")
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        lock.lock()
        let handlers = pendingBackgroundCompletionHandlers
        pendingBackgroundCompletionHandlers.removeAll()
        lock.unlock()
        if handlers.isEmpty { return }
        DispatchQueue.main.async {
            handlers.forEach { $0() }
        }
    }

    private func finishEntry(taskId: Int, success: Bool, statusCode: Int, errorMessage: String?) {
        lock.lock()
        guard let entry = entriesByTaskId.removeValue(forKey: taskId) else {
            lock.unlock()
            return
        }
        if taskIdByTransferId[entry.meta.id] == taskId {
            taskIdByTransferId.removeValue(forKey: entry.meta.id)
        }
        let alreadyHandled = entry.finishedWithOutcome
        entry.finishedWithOutcome = true
        lock.unlock()

        if alreadyHandled { return }
        entry.callback.onComplete(
            success: success,
            statusCode: Int32(statusCode),
            errorMessage: errorMessage
        )
    }
}
