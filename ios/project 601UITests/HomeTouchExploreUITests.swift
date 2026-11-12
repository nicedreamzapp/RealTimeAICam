//
//  HomeTouchExploreUITests.swift
//  AppleVis 11/12 (LaBoheme): with VoiceOver on, touching anywhere on Home read
//  "SplashScreen, Screenshot" and then every word on the screen, so no single
//  button could be found by touch. The background picture must never be an
//  element, and each tool must be its own element at its own spot.
//

import XCTest

final class HomeTouchExploreUITests: XCTestCase {
    @MainActor
    func testBackgroundIsNotAnElementAndAuditPasses() throws {
        let app = XCUIApplication()
        app.launchArguments += ["-hasShownInstructions", "YES"]
        app.launch()
        XCTAssertTrue(app.buttons[T("Settings")].firstMatch.waitForExistence(timeout: 20), "home did not load")
        sleep(4)
        print("AXTREE-BEGIN\n\(app.debugDescription)\nAXTREE-END")
        let splash = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] 'splash' OR identifier CONTAINS[c] 'splash'"))
        XCTAssertEqual(splash.count, 0, "the background picture is reachable by VoiceOver")
        try app.performAccessibilityAudit(for: [.elementDetection, .hitRegion, .sufficientElementDescription])
    }
}
