package com.sentinelcam.cctv

import android.content.Context
import org.webrtc.*

class WebRtcVideoPublisher(private val context: Context) {
    private val eglBase: EglBase = EglBase.create()
    private lateinit var factory: PeerConnectionFactory
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var localVideoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null

    fun init(useFrontCamera: Boolean = false) {
        val options = PeerConnectionFactory.InitializationOptions.builder(context)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(options)

        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        videoCapturer = createCameraCapturer(Camera2Enumerator(context), useFrontCamera)
            ?: throw IllegalStateException("No camera found")

        surfaceTextureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
        localVideoSource = factory.createVideoSource(videoCapturer!!.isScreencast)
        videoCapturer!!.initialize(surfaceTextureHelper, context, localVideoSource!!.capturerObserver)
        videoCapturer!!.startCapture(640, 480, 24)

        localVideoTrack = factory.createVideoTrack("FABSTECH_VIDEO_0", localVideoSource)
        localVideoTrack?.setEnabled(true)
    }

    private fun createCameraCapturer(enumerator: CameraEnumerator, front: Boolean): VideoCapturer? {
        val names = enumerator.deviceNames
        for (name in names) {
            if (front && enumerator.isFrontFacing(name)) return enumerator.createCapturer(name, null)
            if (!front && enumerator.isBackFacing(name)) return enumerator.createCapturer(name, null)
        }
        return names.firstOrNull()?.let { enumerator.createCapturer(it, null) }
    }

    fun attachToPeerConnection(peerConnection: PeerConnection) {
        localVideoTrack?.let { track ->
            peerConnection.addTrack(track, listOf("FABSTECH_STREAM"))
        }
    }

    fun release() {
        try {
            videoCapturer?.stopCapture()
            videoCapturer?.dispose()
        } catch (_: Exception) {}
        surfaceTextureHelper?.dispose()
        localVideoSource?.dispose()
        localVideoTrack?.dispose()
        eglBase.release()
    }
}
