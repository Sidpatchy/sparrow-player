import XCTest

final class MobileLaunchTests: XCTestCase {
    func testSharedSignInSurvivesRotation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
        app.launch()
        let server = app.descendants(matching: .any)["login-server-url"]
        XCTAssertTrue(server.waitForExistence(timeout: 30), app.debugDescription)
        server.tap()
        let url = "https://example.invalid"
        app.typeText(url)
        XCUIDevice.shared.orientation = .landscapeLeft
        let retainedURL = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value == %@", url), object: server
        )
        XCTAssertEqual(XCTWaiter.wait(for: [retainedURL], timeout: 10), .completed, app.debugDescription)
    }
}
