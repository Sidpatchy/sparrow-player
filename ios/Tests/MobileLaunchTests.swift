import XCTest

final class MobileLaunchTests: XCTestCase {
    func testSharedSignInSurvivesRotation() {
        let app = XCUIApplication()
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
        app.launch()
        let server = app.textFields.firstMatch
        XCTAssertTrue(server.waitForExistence(timeout: 30))
        server.tap()
        server.typeText("https://example.invalid")
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertEqual(server.value as? String, "https://example.invalid")
    }
}
