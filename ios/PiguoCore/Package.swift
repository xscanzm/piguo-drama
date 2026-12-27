// swift-tools-version: 5.9
// SPDX-License-Identifier: GPL-3.0-only
import PackageDescription

let package = Package(
    name: "PiguoCore",
    platforms: [
        .iOS(.v16),
        .macOS(.v13)
    ],
    products: [
        .library(
            name: "PiguoCore",
            targets: ["PiguoCore"]
        )
    ],
    targets: [
        .target(
            name: "PiguoCore",
            linkerSettings: [
                .linkedLibrary("z"),
                .linkedFramework("Security")
            ]
        ),
        .testTarget(
            name: "PiguoCoreTests",
            dependencies: ["PiguoCore"]
        )
    ]
)
