// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "Entitlements",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Entitlements", targets: ["Entitlements"]),
    ],
    targets: [
        .target(name: "Entitlements"),
    ]
)
