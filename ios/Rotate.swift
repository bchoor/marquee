// SPDX-License-Identifier: GPL-3.0-or-later
import XCTest

final class TouchTests:XCTestCase {
    @MainActor func testLive() throws { try exercise(true) }
    @MainActor func testMovie() throws { try exercise(false) }

    @MainActor private func exercise(_ live:Bool) throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
        app.launchArguments = ["-touch-test","-AppleLanguages","(en)","-AppleLocale","en_US"]
        app.launch()
        func button(_ name:String) -> XCUIElement { app.buttons[name].firstMatch }
        func tap(_ el:XCUIElement) {
            XCTAssertTrue(el.waitForExistence(timeout:6))
            XCTAssertTrue(el.isHittable)
            el.tap()
        }
        let close = button("player-close")
        func state() -> [String] {
            let value = close.value as? String ?? ""
            print("TOUCH",value)
            return value.components(separatedBy:" ") + Array(repeating:"?",count:6)
        }
        func number(_ index:Int) -> Double { Double(state()[index]) ?? -999 }
        func shot(_ tag:String) {
            let a = XCTAttachment(screenshot:app.screenshot())
            a.name = (live ? "live-" : "movie-")+tag
            a.lifetime = .keepAlways
            self.add(a)
        }
        func point(_ x:CGFloat,_ y:CGFloat) -> XCUICoordinate {
            app.coordinate(withNormalizedOffset:CGVector(dx:x,dy:y))
        }
        tap(app.tabBars.buttons[live ? "Live TV" : "My List"])
        if !live { tap(button("Signal")) }
        let entry = button(live ? "live-play-Legacy" : "source-play")
        for wide in [false,true] {
            if !entry.waitForExistence(timeout:5) || !entry.isHittable { app.swipeUp() }
            tap(entry)
            XCTAssertTrue(button("Pause").waitForExistence(timeout:18))
            if wide {
                XCUIDevice.shared.orientation = .landscapeLeft
                Thread.sleep(forTimeInterval:0.8)
            }
            XCTAssertEqual(app.frame.width > app.frame.height,wide)
            let tag = wide ? "landscape" : "portrait"
            let left = point(0.22,0.47), right = point(0.78,0.47)
            let clear = point(0.5,wide ? 0.33 : 0.425)
            let pause = button("Pause"), play = button("Play")
            let time = number(1)
            Thread.sleep(forTimeInterval:0.65)
            XCTAssertGreaterThan(number(1),time+0.25)
            if !pause.exists { clear.tap() }
            tap(pause)
            XCTAssertTrue(play.waitForExistence(timeout:3))
            shot(tag+"-paused")
            XCTAssertEqual(state()[0],live ? "hls" : "mkv")
            let seeks = number(2)
            XCTAssertGreaterThanOrEqual(seeks,0)
            let boosts = number(3)
            let initial = number(1)
            for x in [0.10,0.90] as [CGFloat] {
                for y in [0.055,0.945] as [CGFloat] {
                    let corner = point(x,y)
                    // Keep the portrait bottom taps outside the timeline.
                    if !wide && y > 0.9 { point(x,0.975).tap() } else { corner.tap() }
                }
            }
            XCTAssertEqual(number(2),seeks)
            if !play.exists { clear.tap() }
            tap(button("Audio and subtitles"))
            if !live {
                tap(button("Off"))
                tap(app.buttons.matching(NSPredicate(format:"label CONTAINS 'English' AND label CONTAINS '#'")).firstMatch)
            }
            shot(tag+"-tracks")
            tap(button("Done"))
            tap(button("Stats for Nerds"))
            shot(tag+"-stats")
            tap(button("Done"))
            tap(button("Fill"))
            tap(button("Fit"))
            if !live {
                tap(button("Playback speed"))
                tap(button("1.25×"))
            }
            XCTAssertEqual(number(2),seeks)
            XCTAssertEqual(number(1),initial,accuracy:0.4)
            clear.tap()
            XCTAssertTrue(play.waitForNonExistence(timeout:2))
            XCTAssertTrue(close.isHittable)
            shot(tag+"-hidden")
            clear.tap()
            XCTAssertTrue(play.waitForExistence(timeout:2))
            XCTAssertEqual(number(2),seeks)
            if !live {
                tap(button("Forward 10 seconds"))
                Thread.sleep(forTimeInterval:0.6)
                XCTAssertEqual(number(1),initial+10,accuracy:0.6)
                tap(button("Back 10 seconds"))
                Thread.sleep(forTimeInterval:0.6)
                XCTAssertEqual(number(1),initial,accuracy:0.6)
                clear.tap()
                XCTAssertTrue(play.waitForNonExistence(timeout:2))
                right.doubleTap()
                Thread.sleep(forTimeInterval:0.55)
                XCTAssertEqual(number(1),initial+10,accuracy:0.6)
                left.doubleTap()
                Thread.sleep(forTimeInterval:0.55)
                XCTAssertEqual(number(1),initial,accuracy:0.6)
                XCTAssertEqual(number(2),seeks+4)
                clear.tap()
                XCTAssertTrue(play.waitForExistence(timeout:2))
                let track = app.descendants(matching:.any)["marquee-timeline"].firstMatch
                XCTAssertTrue(track.waitForExistence(timeout:3))
                let anchor = track.coordinate(withNormalizedOffset:CGVector(dx:0.35,dy:0.36))
                anchor.tap()
                Thread.sleep(forTimeInterval:0.6)
                XCTAssertEqual(number(1),initial,accuracy:0.6)
                anchor.press(forDuration:0.3,thenDragTo:anchor.withOffset(CGVector(dx:track.frame.width*0.30,dy:-72)))
                Thread.sleep(forTimeInterval:0.6)
                XCTAssertEqual(number(1),initial+23.5,accuracy:2)
                shot(tag+"-scrubbed")
            } else {
                XCTAssertFalse(button("Forward 10 seconds").exists)
                XCTAssertFalse(button("Playback speed").exists)
                XCTAssertTrue(app.staticTexts["LIVE"].exists)
                right.doubleTap()
                XCTAssertEqual(number(2),seeks)
            }
            tap(play)
            let before = number(1)
            clear.press(forDuration:1.2)
            Thread.sleep(forTimeInterval:0.5)
            XCTAssertGreaterThan(number(1),before+0.5)
            XCTAssertEqual(number(3),boosts+(live ? 0 : 1))
            XCTAssertEqual(number(4),live ? 1 : 1.25,accuracy:0.01)
            XCTAssertTrue(pause.waitForNonExistence(timeout:6))
            shot(tag+"-playing")
            tap(close)
            XCTAssertTrue(close.waitForNonExistence(timeout:4))
            XCTAssertTrue(entry.waitForExistence(timeout:4))
            shot(tag+"-returned")
        }
        tap(entry)
        XCTAssertTrue(button("Pause").waitForExistence(timeout:12))
        tap(close)
        XCTAssertTrue(entry.waitForExistence(timeout:5))
    }
}
