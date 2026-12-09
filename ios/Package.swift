// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Sparrow",
    platforms: [.iOS(.v17)],
    products: [.library(name: "Sparrow", targets: ["Sparrow"])],
    targets: [
        .binaryTarget(name: "SparrowPlayer", path: "Frameworks/SparrowPlayer.xcframework"),
        .target(name: "Sparrow", dependencies: ["SparrowPlayer"])
    ]
)
