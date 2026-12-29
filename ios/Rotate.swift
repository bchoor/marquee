// SPDX-License-Identifier: GPL-3.0-or-later
#if !targetEnvironment(simulator)
#error("Simulator rotation only")
#endif
import XCTest

final class Rotate: XCTestCase {
    @MainActor func testLandscape() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        let port = try XCTUnwrap(ProcessInfo.processInfo.environment["SMOKE_PORT"])
        XCTAssertNotNil(UInt16(port))
        app.launchEnvironment = ["SMOKE_LANDSCAPE":"1","SMOKE_PORT":port]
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
