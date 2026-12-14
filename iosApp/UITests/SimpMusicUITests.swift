import XCTest

final class SimpMusicUITests: XCTestCase {
    private let bundleId = "com.maxrave.simpmusic"
    private let shotsDir = "/tmp/simpmusic-ui-shots"

    override func setUpWithError() throws {
        continueAfterFailure = false
        try? FileManager.default.createDirectory(atPath: shotsDir, withIntermediateDirectories: true)
    }

    private func saveShot(_ name: String) {
        let shot = XCUIScreen.main.screenshot()
        let url = URL(fileURLWithPath: "\(shotsDir)/\(name).png")
        try? shot.pngRepresentation.write(to: url)
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func assertAlive(_ app: XCUIApplication, _ step: String) {
        XCTAssertEqual(
            app.state,
            .runningForeground,
            "CRASH DETECTED after step '\(step)': app state became \(app.state.rawValue)"
        )
    }

    private func tapNormalized(_ app: XCUIApplication, dx: CGFloat, dy: CGFloat) {
        app.coordinate(withNormalizedOffset: CGVector(dx: dx, dy: dy)).tap()
    }

    private func dismissOnboardingDialogs(_ app: XCUIApplication) {
        // Dismiss any initial lyrics database / disclaimer dialogs cleanly.
        for _ in 0..<4 {
            let later = app.buttons["Later"]
            if later.waitForExistence(timeout: 1.5) {
                later.tap()
                sleep(1)
                continue
            }
            let ok = app.buttons["OK"]
            if ok.waitForExistence(timeout: 1.0) {
                ok.tap()
                sleep(1)
                continue
            }
            let understand = app.buttons["I understand"]
            if understand.waitForExistence(timeout: 0.8) {
                understand.tap()
                sleep(1)
                continue
            }
            // Fallback coordinate tap on standard Material3 AlertDialog "Later" / "OK" buttons
            if app.staticTexts["Help SimpMusic lyrics build the lyrics database"].exists {
                tapNormalized(app, dx: 0.60, dy: 0.60)
                sleep(1)
                continue
            }
            if app.staticTexts["Warning"].exists {
                tapNormalized(app, dx: 0.75, dy: 0.65)
                sleep(1)
                continue
            }
            break
        }
    }

    func testFullAppWalkthroughAndTimings() throws {
        let app = XCUIApplication(bundleIdentifier: bundleId)
        var timings: [(String, Int)] = []

        // 1. Cold launch + Home screen load
        let tLaunch = Date()
        app.launch()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 15), "App failed to enter foreground")
        sleep(6)
        dismissOnboardingDialogs(app)
        sleep(3)
        assertAlive(app, "Home launch")
        timings.append(("Home launch + feed", Int(Date().timeIntervalSince(tLaunch) * 1000)))
        saveShot("kmp-01-home")

        // 2. Tap Settings gear icon (top-right) — previously crashed immediately on iPhone 11!
        let tSettings = Date()
        let settingsBtn = app.buttons["Settings"]
        if settingsBtn.waitForExistence(timeout: 2.0) {
            settingsBtn.tap()
        } else {
            tapNormalized(app, dx: 0.91, dy: 0.10)
        }
        sleep(3)
        assertAlive(app, "Open Settings")
        timings.append(("Open Settings", Int(Date().timeIntervalSince(tSettings) * 1000)))
        saveShot("kmp-02-settings")

        // Scroll Settings down & back up to stress-test all setting rows
        let tScroll = Date()
        app.swipeUp()
        sleep(1)
        assertAlive(app, "Scroll Settings down")
        saveShot("kmp-02b-settings-scrolled")
        app.swipeDown()
        sleep(1)
        assertAlive(app, "Scroll Settings up")
        timings.append(("Settings scroll", Int(Date().timeIntervalSince(tScroll) * 1000)))

        // Navigate back from Settings (top-left back arrow)
        let backBtn = app.buttons["Back"]
        if backBtn.exists {
            backBtn.tap()
        } else {
            tapNormalized(app, dx: 0.08, dy: 0.10)
        }
        sleep(2)
        assertAlive(app, "Back from Settings")

        // 3. Tap Library tab
        let tLibrary = Date()
        let libraryBtn = app.buttons["Library"]
        if libraryBtn.exists {
            libraryBtn.tap()
        } else {
            tapNormalized(app, dx: 0.54, dy: 0.91)
        }
        sleep(2)
        assertAlive(app, "Open Library")
        timings.append(("Open Library", Int(Date().timeIntervalSince(tLibrary) * 1000)))
        saveShot("kmp-03-library")

        // 4. Tap Search button
        let tSearch = Date()
        let searchBtn = app.buttons["Search"]
        if searchBtn.exists {
            searchBtn.tap()
        } else {
            tapNormalized(app, dx: 0.77, dy: 0.91)
        }
        sleep(2)
        assertAlive(app, "Open Search")
        timings.append(("Open Search", Int(Date().timeIntervalSince(tSearch) * 1000)))
        saveShot("kmp-04-search")

        // 5. Return to Home and tap a song card to trigger live playback + mini-player
        let homeBtn = app.buttons["Home"]
        if homeBtn.exists {
            homeBtn.tap()
        } else {
            tapNormalized(app, dx: 0.29, dy: 0.91)
        }
        sleep(2)
        assertAlive(app, "Return Home")

        let tPlay = Date()
        tapNormalized(app, dx: 0.25, dy: 0.48)
        sleep(5)
        assertAlive(app, "Tap song & start playback")
        timings.append(("Tap song & play", Int(Date().timeIntervalSince(tPlay) * 1000)))
        saveShot("kmp-05-playing")

        print("=== SIM_UI_TIMINGS ===")
        for (name, ms) in timings {
            print("SIM_UI_TIMING: \(name) = \(ms)ms")
        }
        print("SIM_UI_WALKTHROUGH: PASS")
    }
}
