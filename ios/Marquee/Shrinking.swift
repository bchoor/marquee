// SPDX-License-Identifier: GPL-3.0-or-later
import BackgroundTasks
import UIKit

/// Runs one shrink at a time on its own queue. While the system allows it, it goes on after the app is left.
@MainActor final class ShrinkDesk {
    struct Outcome { let file:String, bytes:Int64, battery:Int? }
    enum Ending { case done(Outcome), stopped, failed }
    private final class Flag:@unchecked Sendable {
        private let lock = NSLock()
        private var up = false
        var raised:Bool { lock.withLock { up } }
        func raise() { lock.withLock { up = true } }
    }
    private let queue = DispatchQueue(label:"shrink",qos:.utility)
    private var flag:Flag?
    private(set) var current:String?
    /// The app was left during this run, which can take the video chip away
    private(set) var left = false

    /// Heavy work waits for a charger when the battery is low or being saved
    static var power:Bool {
        let device = UIDevice.current
        device.isBatteryMonitoringEnabled = true
        if [.charging,.full].contains(device.batteryState) || device.batteryLevel < 0 { return true }
        return device.batteryLevel > 0.2 && !ProcessInfo.processInfo.isLowPowerModeEnabled
    }
    nonisolated static func part(_ id:String) -> String { Transfers.safe(id) + ".small.mkv" }
    func leave() { left = true }
    func stop(_ id:String) { if current == id { flag?.raise() } }

    func start(_ item:Download,_ goal:Double,step:@escaping @MainActor (Double) -> Void,end:@escaping @MainActor (Ending) -> Void) {
        guard current == nil, let name = item.file else { return }
        let flag = Flag(), source = Transfers.folder.appending(path:name), small = Self.part(item.id)
        let target = Transfers.folder.appending(path:small), before = UIDevice.current.batteryLevel
        self.flag = flag
        current = item.id
        left = false
        queue.async {
            var bytes:Int64?
            do {
                try Shrinker.run(from:source,to:target,.init(gigabytesAnHour:goal)) { part in
                    DispatchQueue.main.async {
                        guard self.current == item.id, !flag.raised else { return }
                        step(part)
                    }
                    return !flag.raised
                }
                bytes = (try target.resourceValues(forKeys:[.fileSizeKey]).fileSize).map(Int64.init)
            } catch { try? FileManager.default.removeItem(at:target) }
            DispatchQueue.main.async {
                let after = UIDevice.current.batteryLevel, used = before > 0 && after > 0 && after < before ? Int(((before-after)*100).rounded()) : nil
                self.current = nil
                end(bytes.map { .done(.init(file:small,bytes:$0,battery:used)) } ?? (flag.raised ? .stopped : .failed))
            }
        }
    }
}

/// The system's own live view of the work, on the Lock Screen and in the Dynamic Island. While it stands, the app may go on after it is left.
/// Its Stop button and the system running out of room look the same from here: downloads go on without it, shrinking waits for the app.
@MainActor final class WorkCard {
    private struct Words:Equatable { var title,text:String; var part:Double }
    private var task:BGContinuedProcessingTask?
    private var asked:String?
    private var words = Words(title:"",text:"",part:0)
    private var told = Words(title:"",text:"",part:0)
    private var stopped:() -> Void = {}

    func show(_ title:String,_ text:String,_ part:Double,_ ask:Bool,stopped:@escaping () -> Void) {
        words = Words(title:title,text:text,part:min(1,max(0,part)))
        self.stopped = stopped
        if task == nil, asked == nil, ask, UIApplication.shared.applicationState != .background { begin() }
        tell()
    }
    private func tell() {
        guard let task, words != told else { return }
        task.progress.completedUnitCount = Int64(words.part*1000)
        if words.title != told.title || words.text != told.text { task.updateTitle(words.title,subtitle:words.text) }
        told = words
    }
    func finish() {
        if let asked, task == nil { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier:asked) }
        task?.progress.completedUnitCount = 1000
        task?.setTaskCompleted(success:true)
        task = nil; asked = nil
    }
    private func begin() {
        let id = "\(Bundle.main.bundleIdentifier ?? "").work.\(UUID().uuidString)"
        BGTaskScheduler.shared.register(forTaskWithIdentifier:id,using:.main) { task in
            MainActor.assumeIsolated {
                guard let task = task as? BGContinuedProcessingTask, self.asked == id else { task.setTaskCompleted(success:true); return }
                task.progress.totalUnitCount = 1000
                task.expirationHandler = {
                    Task { @MainActor in
                        guard self.asked == id else { return }
                        self.stopped()
                        self.task = nil; self.asked = nil
                        task.setTaskCompleted(success:false)
                    }
                }
                self.task = task
                self.told = Words(title:"",text:"",part:0)
                self.tell()
            }
        }
        let request = BGContinuedProcessingTaskRequest(identifier:id,title:words.title,subtitle:words.text)
        request.strategy = .fail
        if BGTaskScheduler.supportedResources.contains(.gpu) { request.requiredResources = .gpu }
        asked = id
        do { try BGTaskScheduler.shared.submit(request) } catch { asked = nil }
    }
}
