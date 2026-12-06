package me.weishu.kernelsu.ui.component

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import me.weishu.kernelsu.R
import kotlin.math.max

@Composable
fun NyxWallpaper(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val playerRef = remember { arrayOfNulls<MediaPlayer>(1) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                playerRef[0]?.stop()
                playerRef[0]?.release()
            }
            playerRef[0] = null
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            runCatching {
                                val mp = MediaPlayer()
                                val afd = ctx.resources.openRawResourceFd(R.raw.nyx_bg)
                                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                                afd.close()
                                mp.setSurface(Surface(st))
                                mp.isLooping = true
                                mp.setVolume(0f, 0f)
                                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                                    if (vw > 0 && vh > 0 && width > 0 && height > 0) {
                                        val scale = max(width.toFloat() / vw, height.toFloat() / vh)
                                        val matrix = Matrix()
                                        matrix.setScale(scale, scale)
                                        matrix.postTranslate((width - vw * scale) / 2f, (height - vh * scale) / 2f)
                                        setTransform(matrix)
                                    }
                                }
                                mp.prepare()
                                mp.start()
                                playerRef[0] = mp
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 0.62f }
        ) {
            content()
        }
    }
}
