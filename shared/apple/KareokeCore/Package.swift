// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "KareokeCore",
    platforms: [
        .iOS(.v17),
        .macOS(.v14)
    ],
    products: [
        .library(
            name: "KareokeCore",
            targets: ["KareokeCore"]
        )
    ],
    targets: [
        .target(
            name: "KareokeCore",
            linkerSettings: [
                .linkedLibrary("sqlite3")
            ]
        ),
        .testTarget(
            name: "KareokeCoreTests",
            dependencies: ["KareokeCore"]
        )
    ]
)
