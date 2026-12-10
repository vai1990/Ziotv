package com.example.player

import android.media.MediaCodec
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.drm.DummyExoMediaDrm
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkCryptoConfig
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.UUID

/**
 * Fire OS 5 (Android 5.1.1 / API 22, MediaTek MT8127) DRM & MediaCodec compatibility helpers.
 *
 * On Fire TV Stick 2nd Gen (AFTT / tank), requesting a secure video decoder
 * (`OMX.MTK.VIDEO.DECODER.AVC.secure`) triggers:
 *   E/uree.so : UREE_OpenFd open fd fail, err = Permission denied
 *   E/[MALI][Gralloc-ERROR]: gralloc_sec_init(): uree open fail, ret = -65536
 *   E/MediaCodec: queueCSDInputBuffer failed w/ error -2006 (MediaCodec$CryptoException)
 *
 * This helper forces Widevine securityLevel="L3", marks ClearKey/L3 sessions as non-secure
 * (`requiresSecureDecoder = false` + `forceAllowInsecureDecoderComponents = true`), and
 * filters `.secure` decoders out of `MediaCodecSelector` so the non-secure hardware decoder
 * (`OMX.MTK.VIDEO.DECODER.AVC`) or software decoder (`OMX.google.h264.decoder`) is used instead.
 */
@OptIn(UnstableApi::class)
object FireTvCompatDrm {

    fun shouldForceNonSecureL3ByDefault(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return true
        }
        return Build.MANUFACTURER.equals("Amazon", ignoreCase = true) &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.P
    }

    fun createCompatExoMediaDrmProvider(forceNonSecureL3: Boolean): ExoMediaDrm.Provider {
        return ExoMediaDrm.Provider { uuid: UUID ->
            try {
                val frameworkDrm = FrameworkMediaDrm.newInstance(uuid)
                if (forceNonSecureL3 && uuid == C.WIDEVINE_UUID) {
                    runCatching {
                        frameworkDrm.setPropertyString("securityLevel", "L3")
                    }
                }
                val isClearKey = uuid == C.CLEARKEY_UUID || uuid == C.COMMON_PSSH_UUID
                if (forceNonSecureL3 || isClearKey) {
                    NonSecureCompatExoMediaDrm(frameworkDrm)
                } else {
                    frameworkDrm
                }
            } catch (_: Exception) {
                DummyExoMediaDrm()
            }
        }
    }

    fun createNonSecureMediaCodecSelector(): MediaCodecSelector {
        return MediaCodecSelector { mimeType, _, requiresTunnelingDecoder ->
            val nonSecure = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                /* requiresSecureDecoder = */ false,
                requiresTunnelingDecoder,
            )
            nonSecure.filterNot { info: MediaCodecInfo ->
                info.secure || info.name.endsWith(".secure", ignoreCase = true)
            }
        }
    }

    fun isSecureDecoderCryptoError(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth < 10) {
            if (current is MediaCodec.CryptoException) return true
            if (current is PlaybackException &&
                (current.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    current.errorCode == PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
                    current.errorCode == PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION)
            ) {
                return true
            }
            val msg = current.message.orEmpty()
            if (msg.contains("CryptoException", ignoreCase = true) ||
                msg.contains("UREE", ignoreCase = true) ||
                msg.contains("gralloc_sec", ignoreCase = true) ||
                msg.contains(".secure", ignoreCase = true) ||
                msg.contains("queueCSDInputBuffer", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private class NonSecureCompatExoMediaDrm(
        private val delegate: FrameworkMediaDrm,
    ) : ExoMediaDrm by delegate {

        override fun requiresSecureDecoder(sessionId: ByteArray, mimeType: String): Boolean {
            // ClearKey & Widevine L3 do not require TrustZone/TEE secure video paths.
            // Returning false prevents Media3 from selecting OMX.MTK.VIDEO.DECODER.AVC.secure.
            return false
        }

        override fun createCryptoConfig(sessionId: ByteArray): CryptoConfig {
            val base = delegate.createCryptoConfig(sessionId)
            return FrameworkCryptoConfig(
                base.uuid,
                base.sessionId,
                /* forceAllowInsecureDecoderComponents = */ true,
            )
        }
    }
}
