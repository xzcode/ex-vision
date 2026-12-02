import XCTest
@testable import OriginPolicy

final class ServerOriginTests: XCTestCase {
    func testCredentialsAndAmbiguousAddressesRejected() {
        for input in ["javascript:alert(1)", "file:///etc/passwd", "https://a:b@nvr.example", "https://nvr.example?password=x", "https://nvr.example/#live", "https://nvr.example/path", "https://nvr.example:0", "https://nvr.example:65536", "https://nvr.example\\@evil.test", "https://nvr.example\n", "https://nvr.example./"] {
            XCTAssertThrowsError(try ServerOrigin(input, allowLocalHTTP: true), input)
        }
    }
    func testHTTPNeedsPrivateLiteralAndExplicitConsent() {
        for input in ["http://10.2.3.4:8090", "http://172.31.2.3", "http://192.168.4.2", "http://127.0.0.1", "http://[fd12::5]", "http://[::1]"] {
            XCTAssertNoThrow(try ServerOrigin(input, allowLocalHTTP: true), input)
            XCTAssertThrowsError(try ServerOrigin(input, allowLocalHTTP: false), input)
        }
        for input in ["http://example.com", "http://nvr.local", "http://192.168.0.1.evil.test", "http://172.32.0.1", "http://169.254.169.254", "http://2130706433", "http://127.01.0.1", "http://[::ffff:192.168.1.2]", "http://[fe80::1%25en0]"] {
            XCTAssertThrowsError(try ServerOrigin(input, allowLocalHTTP: true), input)
        }
    }
    func testSameOriginRequiredForNavigationAndMicrophone() throws {
        let origin = try ServerOrigin("HTTPS://NVR.Example:443/", allowLocalHTTP: false)
        XCTAssertEqual(origin.origin, "https://nvr.example")
        XCTAssertTrue(origin.matches(URL(string: "https://nvr.example/api/recordings/123?ticket=opaque#fragment")!))
        XCTAssertTrue(origin.matches(scheme: "https", host: "nvr.example", port: 0))
        XCTAssertTrue(try ServerOrigin("https://[fd12:0:0:0:0:0:0:5]", allowLocalHTTP: false).matches(URL(string: "https://[fd12::5]/api")!))
        for input in ["https://nvr.example.evil.test/", "https://nvr.example:8443", "http://nvr.example", "https://user@nvr.example", "data:text/html,hello", "blob:https://nvr.example/x"] {
            XCTAssertFalse(origin.matches(URL(string: input)!), input)
        }
    }
}
