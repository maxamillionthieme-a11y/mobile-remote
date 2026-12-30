package za.co.maxtmedia.mobileremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView

/** Shows the video. Sits underneath [remote], which handles touch and decides where the desktop goes. */
@SuppressLint("ViewConstructor")
class VideoView(context: Context, private val session: Session, private val remote: RemoteView) :
    TextureView(context), TextureView.SurfaceTextureListener {

    private val matrix = Matrix()
    private var surface: Surface? = null

    init {
        surfaceTextureListener = this
        remote.onPlaced = ::place
    }

    private fun place() {
        remote.placement(matrix)
        setTransform(matrix)
        invalidate()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        place()
        session.setVideoSurface(surface)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = place()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        session.setVideoSurface(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}
