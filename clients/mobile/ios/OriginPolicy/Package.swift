// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "OriginPolicy",
    products: [.library(name: "OriginPolicy", targets: ["OriginPolicy"])],
    targets: [.target(name: "OriginPolicy"), .testTarget(name: "OriginPolicyTests", dependencies: ["OriginPolicy"])]
)
