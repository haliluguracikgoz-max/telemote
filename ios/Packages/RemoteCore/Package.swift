// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "RemoteCore",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "RemoteCore", targets: ["RemoteCore"]),
        // Shared fakes (controller, factory, kill switches, waker, pairing UI) for the tests of
        // RemoteCore, Features and the app. Test code only: never link it into the app target.
        .library(name: "RemoteCoreTesting", targets: ["RemoteCoreTesting"]),
    ],
    targets: [
        .target(name: "RemoteCore"),
        .target(name: "RemoteCoreTesting", dependencies: ["RemoteCore"]),
        .testTarget(name: "RemoteCoreTests", dependencies: ["RemoteCore", "RemoteCoreTesting"]),
    ]
)
