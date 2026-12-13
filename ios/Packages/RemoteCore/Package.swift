// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "RemoteCore",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "RemoteCore", targets: ["RemoteCore"]),
    ],
    targets: [
        .target(name: "RemoteCore"),
        .testTarget(name: "RemoteCoreTests", dependencies: ["RemoteCore"]),
    ]
)
