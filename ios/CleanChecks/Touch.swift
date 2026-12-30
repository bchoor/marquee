// SPDX-License-Identifier: GPL-3.0-or-later
import XCTest
final class Touch:XCTestCase {
    @MainActor func testNormal() {
        continueAfterFailure = false
        let app = XCUIApplication(bundleIdentifier:"dev.icaruslab.MarqueePhone")
        XCUIDevice.shared.orientation = .portrait
        func b(_ label:String) -> XCUIElement { app.buttons[label].firstMatch }
        func tap(_ el:XCUIElement) {
            XCTAssertTrue(el.waitForExistence(timeout:10))
            XCTAssertTrue(el.isHittable)
            el.tap()
        }
        func shot(_ name:String) {
            let a = XCTAttachment(screenshot:XCUIScreen.main.screenshot())
            a.name = name
            a.lifetime = .keepAlways
            self.add(a)
        }
        app.launch()
        tap(app.tabBars.buttons["Live TV"])
        let row = b("live-play-Apple Test")
        let close = b("player-close")
        let pause = b("Pause")
        let play = b("Play")
        tap(b("live-play-Offline Test"))
        XCTAssertTrue(b("Retry").waitForExistence(timeout:22))
        shot("Verified error exit")
        tap(close)
        tap(row)
        let opening = app.staticTexts["Opening video…"]
        XCTAssertTrue(opening.exists || opening.waitForExistence(timeout:3))
        close.tap()
        XCTAssertTrue(row.waitForExistence(timeout:5))
        for wide in [false,true] {
            tap(row)
            XCTAssertTrue(pause.waitForExistence(timeout:30))
            if wide { XCUIDevice.shared.orientation = .landscapeLeft }
            XCTAssertTrue(pause.waitForNonExistence(timeout:8))
            XCTAssertEqual(app.frame.width > app.frame.height,wide)
            let clear = app.coordinate(withNormalizedOffset:CGVector(dx:0.5,dy:wide ? 0.31 : 0.42))
            clear.tap()
            tap(pause)
            XCTAssertTrue(play.waitForExistence(timeout:3))
            shot(wide ? "Live landscape" : "Live portrait")
            tap(b("Stats for Nerds"))
            tap(b("Done"))
            tap(b("Audio and subtitles"))
            tap(b("Done"))
            XCTAssertTrue(play.waitForExistence(timeout:3))
            clear.tap()
            XCTAssertTrue(play.waitForNonExistence(timeout:3))
            shot("Paused hidden")
            tap(close)
            XCTAssertTrue(row.waitForExistence(timeout:6))
        }
    }
}
