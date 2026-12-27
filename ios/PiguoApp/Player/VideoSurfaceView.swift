// SPDX-License-Identifier: GPL-3.0-only
import AVFoundation
import AVKit
import SwiftUI
import UIKit

final class PlayerLayerContainerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}

struct VideoSurfaceView: UIViewRepresentable {
    let player: AVPlayer
    var fillScreen: Bool = false
    var autoPip: Bool = true
    var pipTrigger: Int = 0

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> PlayerLayerContainerView {
        let view = PlayerLayerContainerView()
        view.backgroundColor = .black
        view.playerLayer.player = player
        view.playerLayer.videoGravity = fillScreen ? .resizeAspectFill : .resizeAspect
        if AVPictureInPictureController.isPictureInPictureSupported() {
            let pip = AVPictureInPictureController(playerLayer: view.playerLayer)
            pip?.canStartPictureInPictureAutomaticallyFromInline = autoPip
            context.coordinator.pipController = pip
        }
        return view
    }

    func updateUIView(_ uiView: PlayerLayerContainerView, context: Context) {
        if uiView.playerLayer.player !== player {
            uiView.playerLayer.player = player
        }
        uiView.playerLayer.videoGravity = fillScreen ? .resizeAspectFill : .resizeAspect
        context.coordinator.pipController?.canStartPictureInPictureAutomaticallyFromInline = autoPip
        if pipTrigger != context.coordinator.lastPipTrigger {
            context.coordinator.lastPipTrigger = pipTrigger
            if let pip = context.coordinator.pipController, !pip.isPictureInPictureActive {
                pip.startPictureInPicture()
            }
        }
    }

    final class Coordinator {
        var pipController: AVPictureInPictureController?
        var lastPipTrigger: Int = 0
    }
}
