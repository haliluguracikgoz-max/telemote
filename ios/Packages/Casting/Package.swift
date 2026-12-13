// swift-tools-version: 6.2
import PackageDescription

let package = Package(
    name: "Casting",
    platforms: [.iOS(.v18), .macOS(.v15), .watchOS(.v11)],
    products: [
        .library(name: "Casting", targets: ["Casting"]),
    ],
    dependencies: [
        .package(path: "../RemoteCore"),
        .package(path: "../Transport"),
    ],
    targets: [
        .target(
            name: "Casting",
            dependencies: [
                .product(name: "RemoteCore", package: "RemoteCore"),
                .product(name: "Transport", package: "Transport"),
            ]
        ),
    ]
)
