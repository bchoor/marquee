// SPDX-License-Identifier: GPL-3.0-or-later
#if !targetEnvironment(simulator)
#error("Simulator rotation only")
#endif
import XCTest

final class Rotate: XCTestCase {
    @MainActor func testLandscape() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SMOKE_LANDSCAPE":"1"]
        for mode in ["","-check-resume","-check-provider","-reopen-provider"] {
            app.launchArguments = ["-synthetic-store","-run-smoke","-await-screenshot"] + (mode.isEmpty ? [] : [mode])
            app.launch()
            XCTAssertTrue(app.wait(for:.runningForeground,timeout:15))
            XCUIDevice.shared.orientation = .landscapeRight
            let wide = NSPredicate { object,_ in
                guard let element = object as? XCUIElement else { return false }
                let bounds = element.frame
                return bounds.width > bounds.height && bounds.height > 0
            }
            let rotated = XCTNSPredicateExpectation(predicate:wide,object:app)
            XCTAssertEqual(XCTWaiter.wait(for:[rotated],timeout:15),.completed)
            // The shell captures stage images and terminates each phase after its checks.
            XCTAssertTrue(app.wait(for:.notRunning,timeout:480))
        }
    }
}

// Run separately from Rotate.testLandscape with ios/travel.sh.
final class MarqueeTimeline: XCTestCase {
    private struct Reading {
        let state:String
        let time:Double
        let duration:Double
        var fraction:Double { time / duration }
        init?(_ label:String) {
            let values = label.split(separator:" ")
            guard values.count == 3, let milliseconds = Double(values[1]),
                  let total = Double(values[2]), (99000...101000).contains(total),
                  (0...total).contains(milliseconds) else { return nil }
            state = String(values[0])
            time = milliseconds / 1000
            duration = total / 1000
        }
    }

    @MainActor private func evidence(_ name:String,_ app:XCUIApplication) {
        let shot = XCTAttachment(screenshot:app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor private func sample(_ clock:XCUIElement,seconds:Double,
                                   until condition:(Reading)->Bool) -> Reading? {
        let deadline = Date().addingTimeInterval(seconds)
        repeat {
            if clock.exists, let current = Reading(clock.label), condition(current) { return current }
            Thread.sleep(forTimeInterval:0.15)
        } while Date() < deadline
        print("SCRUB clock timeout " + (clock.exists ? clock.label : "missing"))
        return nil
    }

    @MainActor private func track(_ app:XCUIApplication) throws -> XCUIElement {
        // Identify the timeline from the actual accessibility frame, never the screen width.
        let minimum = app.frame.width * 0.45
        for attempt in 0..<12 {
            let sliders = app.descendants(matching:.any).matching(identifier:"marquee-timeline").allElementsBoundByIndex.filter {
                $0.isHittable && $0.frame.width >= minimum && $0.frame.height > 0 &&
                    !$0.label.lowercased().contains("volume")
            }
            if sliders.count == 1 { return sliders[0] }
            if attempt == 5 {
                // Reveal controls if Marquee hid them during setup.
                app.coordinate(withNormalizedOffset:CGVector(dx:0.24,dy:0.48)).tap()
            }
            Thread.sleep(forTimeInterval:0.2)
        }
        let tree = XCTAttachment(string:app.debugDescription)
        tree.name = "Unresolved Marquee timeline"
        tree.lifetime = .keepAlways
        add(tree)
        throw NSError(domain:"Timeline not uniquely exposed as a wide slider",code:1)
    }

}

extension MarqueeTimeline {
    private struct Motion {
        let label:String
        let from:CGFloat
        let to:CGFloat
        let above:Bool
        let dwell:TimeInterval
        init(_ label:String,_ from:CGFloat,_ to:CGFloat,above:Bool = false,dwell:TimeInterval = 0.12) {
            self.label = label
            self.from = from
            self.to = to
            self.above = above
            self.dwell = dwell
        }
    }

    @MainActor private func measure(_ motion:Motion) throws -> Double {
        let app = XCUIApplication()
        app.launchArguments = ["-mpv-travel","-AppleLanguages","(en)","-AppleLocale","en_US"]
        app.launch()
        defer { app.terminate() }
        XCUIDevice.shared.orientation = .portrait
        let clock = app.staticTexts["sample-clock"]
        let prepared = try XCTUnwrap(sample(clock,seconds:15) {
            $0.state == "paused" && abs($0.fraction - 0.20) <= 0.005
        })
        let slider = try track(app)
        let frame = slider.frame
        let start = slider.coordinate(withNormalizedOffset:CGVector(dx:motion.from,dy:0.5))
        let end = slider.coordinate(withNormalizedOffset:CGVector(dx:motion.to,dy:0.5))
            .withOffset(CGVector(dx:0,dy:motion.above ? -max(72,frame.height/2+30) : 0))
        let a = start.screenPoint
        let b = end.screenPoint
        XCTAssertTrue(frame.contains(a))
        XCTAssertTrue(app.frame.contains(b))
        XCTAssertEqual(frame.contains(b),!motion.above)
        if motion.above { XCTAssertLessThan(b.y,frame.minY) }
        let before = try XCTUnwrap(Reading(clock.label))
        XCTAssertEqual(before.state,"paused")
        XCTAssertEqual(before.time,prepared.time,accuracy:0.25)
        evidence(motion.label+"-prepared",app)
        // Hold horizontal velocity at 25% of the track per second, including the diagonal.
        let seconds = (motion.to-motion.from)/0.25
        let speed = XCUIGestureVelocity(rawValue:hypot(b.x-a.x,b.y-a.y)/seconds)
        start.press(forDuration:motion.dwell,thenDragTo:end,withVelocity:speed,thenHoldForDuration:0.15)
        Thread.sleep(forTimeInterval:0.75)
        let released = try XCTUnwrap(sample(clock,seconds:5) { _ in true })
        evidence(motion.label+"-released",app)
        let detail = "SCRUB \(motion.label) from=\(a) to=\(b) frame=\(frame) dwell=\(motion.dwell) initial=\(before.time) release=\(released.time) duration=\(released.duration) state=\(released.state)"
        print(detail)
        // A moving clock would bias comparisons by the delay after release.
        XCTAssertEqual(released.state,"paused","Release measurement was not stationary")
        if released.state == "paused" { app.buttons["Play"].tap() }
        let first = try XCTUnwrap(sample(clock,seconds:8) {
            $0.state == "playing" && $0.time >= released.time+1
        })
        let last = try XCTUnwrap(sample(clock,seconds:5) {
            $0.state == "playing" && $0.time >= first.time+0.75
        })
        evidence(motion.label+"-resumed",app)
        let result = detail+" resumed=\(first.time)->\(last.time)"
        print(result)
        let receipt = XCTAttachment(string:result)
        receipt.name = motion.label+"-measurements"
        receipt.lifetime = .keepAlways
        add(receipt)
        return released.fraction
    }

    private func classify(long:Double,shifted:Double,short:Double) -> String {
        // long and shifted have equal travel. long and short end at the same coordinate.
        let followsTravel = abs(long-shifted) <= 0.04 && long-short >= 0.075 && short > 0.23
        let followsEndpoint = abs(long-short) <= 0.04 && shifted-long >= 0.075 &&
            abs(long-0.65) <= 0.06 && abs(shifted-0.80) <= 0.06 && abs(short-0.65) <= 0.06
        if followsTravel { return "relative-like" }
        if followsEndpoint { return "absolute-like" }
        return "inconclusive"
    }

    @MainActor func testTravelVersusEndpoint() throws {
        let motions = [
            Motion("base",0.35,0.65), Motion("shifted",0.50,0.80), Motion("short",0.50,0.65),
            Motion("above",0.35,0.65,above:true),
            Motion("held",0.35,0.65,dwell:0.80), Motion("held-shifted",0.50,0.80,dwell:0.80),
            Motion("held-short",0.50,0.65,dwell:0.80), Motion("held-above",0.35,0.65,above:true,dwell:0.80)
        ]
        var readings = [String:Double]()
        for motion in motions {
            do { readings[motion.label] = try measure(motion) }
            catch { XCTFail("Missing \(motion.label) measurement: \(error)") }
        }
        for names in [["base","shifted","short","above"],["held","held-shifted","held-short","held-above"]] {
            guard let base = readings[names[0]], let shifted = readings[names[1]],
                  let short = readings[names[2]], let above = readings[names[3]] else {
                XCTFail("Incomplete \(names[0]) group"); continue
            }
            let model = classify(long:base,shifted:shifted,short:short)
            let summary = "SCRUB model \(names[0]) \(model) base=\(base) shifted=\(shifted) short=\(short) above=\(above) elevationDelta=\(above-base)"
            print(summary)
            let receipt = XCTAttachment(string:summary)
            receipt.name = names[0]+"-comparison"
            receipt.lifetime = .keepAlways
            add(receipt)
            XCTAssertEqual(model,"relative-like")
            XCTAssertEqual(base,0.434,accuracy:0.035)
            XCTAssertEqual(shifted,0.435,accuracy:0.035)
            XCTAssertEqual(short,0.300,accuracy:0.035)
            XCTAssertEqual(above,0.431,accuracy:0.035)
            XCTAssertGreaterThan(above,0.30,"Elevated drag did not move far enough")
            XCTAssertEqual(above,base,accuracy:0.04,"Elevation changed the release position")
        }
    }
}

final class LiveTests:XCTestCase {
    @MainActor func testGuide() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-live-check","-AppleLanguages","(en)","-AppleLocale","en_US"]
        app.launch()
        func tap(_ element:XCUIElement) {
            XCTAssertTrue(element.waitForExistence(timeout:12))
            element.tap()
        }
        func shot(_ name:String) {
            let image = XCTAttachment(screenshot:app.screenshot())
            image.name = name
            image.lifetime = .keepAlways
            self.add(image)
        }
        func enter(_ field:String,_ value:String) {
            let input = app.textFields[field]
            tap(input)
            input.typeText(value)
        }
        func settings() {
            tap(app.tabBars.buttons["Settings"])
            if !app.navigationBars["Live TV"].exists {
                tap(app.buttons["settings-live"])
            }
            XCTAssertTrue(app.buttons["Add playlist"].waitForExistence(timeout:8))
        }
        func addPlaylist(_ url:String,_ guide:Bool) {
            tap(app.buttons["Add playlist"])
            let toggle = app.switches["Show addresses"].firstMatch
            XCTAssertTrue(toggle.waitForExistence(timeout:8))
            toggle.coordinate(withNormalizedOffset:CGVector(dx:0.92,dy:0.5)).tap()
            enter("live-name","Lab")
            enter("Playlist URL",url)
            if guide { enter("XMLTV URL (optional)","https://fixture.invalid/guide") }
            tap(app.buttons["Save"])
        }
        let live = app.tabBars.buttons["Live TV"]
        tap(live)
        XCTAssertTrue(app.staticTexts["Your guide is empty"].waitForExistence(timeout:8))
        XCTAssertFalse(app.buttons["Add direct channel"].exists)
        shot("Empty guide")
        settings()
        addPlaylist("https://fixture.invalid/hls",false)
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format:"label CONTAINS 'single HLS'")).firstMatch.waitForExistence(timeout:8))
        shot("HLS rejected")
        tap(app.buttons["Cancel"])
        addPlaylist("https://fixture.invalid/lab",true)
        XCTAssertTrue(app.buttons["Refresh"].waitForExistence(timeout:10))
        tap(app.buttons["Refresh"])
        shot("Settings")
        tap(live)
        let row = app.buttons["live-play-Signal"]
        XCTAssertTrue(row.waitForExistence(timeout:8))
        XCTAssertTrue(row.label.contains("Moving Shapes"))
        shot("Programs")
        tap(app.buttons["live-groups"])
        tap(app.buttons["Science"])
        Thread.sleep(forTimeInterval:0.6)
        XCTAssertFalse(app.buttons["live-play-Still Life"].exists)
        tap(app.buttons["live-groups"])
        tap(app.buttons["All groups"])
        let search = app.searchFields.firstMatch
        tap(search)
        search.typeText("Moving")
        Thread.sleep(forTimeInterval:0.6)
        XCTAssertTrue(row.exists)
        XCTAssertFalse(app.buttons["live-play-Still Life"].exists)
        shot("Program search")
        // iOS 27 exposes Close for the search overlay. The editor still uses Cancel.
        let clear = app.buttons["Clear text"].firstMatch
        if clear.exists && clear.isHittable { tap(clear) }
        let close = app.buttons["Close"].firstMatch
        tap(close.waitForExistence(timeout:2) ? close : app.buttons["Cancel"].firstMatch)
        XCTAssertTrue(app.buttons["live-play-Still Life"].waitForExistence(timeout:8))
        XCTAssertTrue(row.waitForExistence(timeout:8))
        shot("Both channels restored")
        tap(app.buttons["Favorite Signal"])
        XCTAssertTrue(app.buttons["Unfavorite Signal"].waitForExistence(timeout:8))
        tap(app.buttons["Favorites"])
        Thread.sleep(forTimeInterval:0.6)
        XCTAssertFalse(app.buttons["live-play-Still Life"].exists)
        tap(row)
        let clock = app.staticTexts["fixture-time"]
        XCTAssertTrue(clock.waitForExistence(timeout:30))
        func time() throws -> Double {
            let fields = clock.label.split(separator:" ")
            XCTAssertEqual(fields.first,"hls")
            return try XCTUnwrap(fields.last.flatMap { Double($0) })
        }
        let start = try time()
        Thread.sleep(forTimeInterval:1.6)
        let end = try time()
        XCTAssertGreaterThan(end,start+0.6)
        shot("Bundled live playback")
        print("LIVE HLS \(start) -> \(end)")
        app.terminate()
        app.launchArguments.append("-legacy-channel")
        app.launch()
        tap(live)
        XCTAssertTrue(app.buttons["Unfavorite Signal"].waitForExistence(timeout:10))
        settings()
        tap(app.buttons["Edit"])
        let name = app.textFields["live-name"]
        XCTAssertTrue(name.waitForExistence(timeout:8))
        name.coordinate(withNormalizedOffset:CGVector(dx:0.80,dy:0.5)).tap()
        name.typeText(" Plus")
        tap(app.buttons["Save"])
        XCTAssertTrue(app.staticTexts["Lab Plus"].waitForExistence(timeout:8))
        tap(app.buttons["Remove"])
        tap(app.alerts.buttons["Remove"])
        Thread.sleep(forTimeInterval:0.7)
        tap(live)
        XCTAssertTrue(app.buttons["live-play-Legacy"].waitForExistence(timeout:8))
        XCTAssertFalse(row.exists)
        shot("Direct channel retained")
    }
}
