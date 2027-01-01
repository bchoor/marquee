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
        private var waits = false
        var raised:Bool { lock.withLock { up } }
        func raise() { lock.withLock { up = true } }
        func hold(_ on:Bool) { lock.withLock { waits = on } }
        /// Stands still while the run is held, and says whether to go on after it
        func go() -> Bool {
            while lock.withLock({ waits && !up }) { Thread.sleep(forTimeInterval:0.2) }
            return !raised
        }
    }
    private var queue = DispatchQueue(label:"shrink",qos:.userInitiated)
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
    /// For the log: how the device is powered
    static var supply:String {
        let device = UIDevice.current
        return "battery \(Int(device.batteryLevel*100))%\([.charging,.full].contains(device.batteryState) ? " charging" : "")\(ProcessInfo.processInfo.isLowPowerModeEnabled ? " low power mode" : "")"
    }
    nonisolated static func part(_ id:String) -> String { Transfers.safe(id) + ".small.mkv" }
    func leave() { left = true }
    /// Pauses the run where it is, or lets it go on
    func hold(_ on:Bool) { flag?.hold(on) }
    func stop(_ id:String) { if current == id { flag?.raise() } }
    /// Gives up on a run that doesn't answer any more
    func abandon() {
        flag?.raise()
        flag = nil; current = nil
        queue = DispatchQueue(label:"shrink",qos:.userInitiated)
    }

    func start(_ item:Download,_ goal:Double,step:@escaping @MainActor (Shrinker.Step) -> Void,end:@escaping @MainActor (Ending) -> Void) {
        guard current == nil, let name = item.file else { return }
        let flag = Flag(), source = Transfers.folder.appending(path:name), small = Self.part(item.id)
        let target = Transfers.folder.appending(path:small), before = UIDevice.current.batteryLevel
        self.flag = flag
        current = item.id
        left = false
        queue.async {
            var bytes:Int64?, why:String?
            do {
                try Shrinker.run(from:source,to:target,.init(gigabytesAnHour:goal)) { part in
                    DispatchQueue.main.async {
                        guard self.flag === flag, !flag.raised else { return }
                        step(part)
                    }
                    return flag.go()
                }
                bytes = (try target.resourceValues(forKeys:[.fileSizeKey]).fileSize).map(Int64.init)
            } catch { why = "\(error)" }
            DispatchQueue.main.async {
                guard self.flag === flag else { return }
                if let why { Diary.note("smaller: ended, \(why), app \(UIApplication.shared.applicationState == .active ? "open" : "away")") }
                let after = UIDevice.current.batteryLevel, used = before > 0 && after > 0 && after < before ? Int(((before-after)*100).rounded()) : nil
                self.current = nil
                end(bytes.map { .done(.init(file:small,bytes:$0,battery:used)) } ?? (flag.raised ? .stopped : .failed))
            }
        }
    }
}

/// A few plain lines about long work, kept beside the downloads, so that a fault on a device can be explained afterwards
enum Diary {
    private static let queue = DispatchQueue(label:"diary",qos:.utility)
    static func note(_ text:String) {
        let line = Date().formatted(.iso8601) + " " + text + "\n"
        queue.async {
            let file = Transfers.folder.appending(path:"work.log")
            let old = ((try? String(contentsOf:file,encoding:.utf8)) ?? "").split(separator:"\n").suffix(300)
            try? (old.map { $0 + "\n" }.joined() + line).write(to:file,atomically:true,encoding:.utf8)
        }
    }
}

/// The system's own live view of the work, on the Lock Screen and in the Dynamic Island. While it stands, the app may go on after it is left.
/// One card stands from the first byte to the finished file. Its Stop button and the system running out of room look the same from here.
@MainActor final class WorkCard {
    private struct Words:Equatable { var title,text:String; var part:Double }
    private var task:BGContinuedProcessingTask?
    private var asked:String?
    private var words = Words(title:"",text:"",part:0)
    private var told = Words(title:"",text:"",part:0)
    private var stopped:() -> Void = {}
    var stands:Bool { task != nil }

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
        if let task {
            task.progress.completedUnitCount = 1000
            // The app may be put to sleep the moment this ends, so what it has to write comes first
            Transfers.shared.settle { task.setTaskCompleted(success:true) }
        }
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
                        Diary.note("card: stopped at \(self.words.text), app \(UIApplication.shared.applicationState == .active ? "open" : "away")")
                        self.task = nil; self.asked = nil
                        self.stopped()
                        task.setTaskCompleted(success:false)
                    }
                }
                Diary.note("card: stands")
                self.task = task
                self.told = Words(title:"",text:"",part:0)
                self.tell()
            }
        }
        let request = BGContinuedProcessingTaskRequest(identifier:id,title:words.title,subtitle:words.text)
        request.strategy = .fail
        if BGTaskScheduler.supportedResources.contains(.gpu) { request.requiredResources = .gpu }
        asked = id
        do { try BGTaskScheduler.shared.submit(request); Diary.note("card: asked for") } catch { asked = nil; Diary.note("card: refused, \(error)") }
    }
}
