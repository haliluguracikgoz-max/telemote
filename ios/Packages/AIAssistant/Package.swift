// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "AIAssistant",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "AIAssistant", targets: ["AIAssistant"]),
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
    ],
    targets: [
        .target(
            name: "AIAssistant",
            dependencies: [.product(name: "RemoteCore", package: "RemoteCore")]
        ),
    ]
)
