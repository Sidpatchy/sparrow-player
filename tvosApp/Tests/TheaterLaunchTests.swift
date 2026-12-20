import XCTest

final class TheaterLaunchTests: XCTestCase {
    func testRemoteReachesDeviceSignIn() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let elements = app.descendants(matching: .any)
        XCTAssertTrue(elements["theater-server"].waitForExistence(timeout: 30), app.debugDescription)

        // Initial focus is the empty server field. Select on the button below
        // it should validate locally, without requiring a server or credentials.
        XCUIRemote.shared.press(.down)
        XCUIRemote.shared.press(.select)
        let error = elements["theater-login-error"]
        XCTAssertTrue(error.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertEqual(error.label, "Enter your server address.")
    }
}
