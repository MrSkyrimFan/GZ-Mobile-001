package com.greenezone.gzphotoeditor

import android.app.Activity
import android.content.ClipData
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import com.greenezone.gzphotoeditor.editor.NativeProState
import com.greenezone.gzphotoeditor.editor.NativeRegularState
import com.greenezone.gzphotoeditor.editor.NativeWorkFailure
import com.greenezone.gzphotoeditor.editor.NativeWorkMode
import com.greenezone.gzphotoeditor.editor.NativeWorkResult
import com.greenezone.gzphotoeditor.editor.NativeWorkState
import com.greenezone.gzphotoeditor.editor.NativeWorkStore
import com.greenezone.gzphotoeditor.editor.RegularPrecisionSource
import com.greenezone.gzphotoeditor.editor.TextFont
import com.greenezone.gzphotoeditor.ui.LocalPhotoPackageFontVerifier
import com.greenezone.gzphotoeditor.ui.PhotoEditorScreen
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import android.util.Log
import android.view.Window
import java.lang.ref.WeakReference

internal object RegularDngTestBytes {
    val identity = RegularPrecisionSource.Identity(
        "9a99a34bbe477222463334344e368e561328a2014c082a0980e54606d99565f0", 498L, 3, 4
    )
    val losslessJpegIdentity = RegularPrecisionSource.Identity(
        "dd7a9fe00994a9a241ea6869afc3acc2a3ab56a46d3f7585f84e47bafcf31299", 540L, 3, 4
    )
    val individualCalibrationIdentity = RegularPrecisionSource.Identity(
        "8f931146b2a8d21076ee7bdcb6242a8a2cb9fb3b81c5f93e648deb6f5f89cea9", 912L, 3, 4
    )
    val forwardMatrixIdentity = RegularPrecisionSource.Identity(
        "b3a20e63d9681f88efad80be2a179befdc4242c4d82a887b26b625c58c37db51", 1_314L, 3, 4
    )
    val linearizationIdentity = RegularPrecisionSource.Identity(
        "d9194f9001b161ef81585e436eb9f7da086531b6702662ae260e2634778fafe6", 506L, 3, 4
    )
    val blackDeltasIdentity = RegularPrecisionSource.Identity(
        "47ac85eb2bafcddf6f99bfe5ef563c652ba8bb95659d039b45e601c39ca75616", 588L, 3, 4
    )
    // A 5 × 5 Bayer mosaic with 10-bit MSB-first samples and six set pad bits per row.
    val packedTenIdentity = RegularPrecisionSource.Identity(
        "e644527ac0a542d54b986465891e214f5dc1473ec5bc0b60b0115407e8611b04", 493L, 3, 4
    )

    private val packedTenFixture = """
        SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAACgAAAAMBAwABAAAAAQAAAAYB
        AwABAAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAAIgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAgAAABcB
        BAADAAAALgEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAYAAAAOgEAABrG
        AwABAAAAEAAAACDGBAACAAAAUgEAACHGCgAJAAAAWgEAACjGBQADAAAAogEAAFrGAwABAAAAFQAAAI3GBAAEAAAAugEAAAAA
        AADKAQAA2AEAAOYBAAAOAAAADgAAAAcAAABQYWNrZWQgMTAgYml0IHN0cmlwIERORwADAAAABAAAAAEAAAABAAAAAAAAAAEA
        AAAAAAAAAQAAAAAAAAABAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAEAAAACAAAAAQAAAAEA
        AAADAAAAAgAAAAEAAAABAAAABQAAAAQAAAD//1+v4fW/9gpk8Kb8v/0Tx0k88v/zCmTwpvn/+hPHSTzv/w==
    """.trimIndent()

    fun packedTen(): ByteArray = Base64.decode(packedTenFixture, Base64.DEFAULT)

    fun invalidPackedTenStrip(): ByteArray = packedTen().apply {
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(302, 13)
    }

    // Interleaved RGB10 stores distinct black and white levels and two set pad bits per row.
    val packedTenLinearRawIdentity = RegularPrecisionSource.Identity(
        "536f0a2f6236c049988a6b31aba18625b2e093488f9f61294eaf0b739803aab2", 596L, 3, 4
    )

    private val packedTenLinearRawFixture = """
        SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAIgEAAAMBAwABAAAAAQAAAAYB
        AwABAAAATIgAABEBBAADAAAAKAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAANAEAABwB
        AwABAAAAAQAAAFMBAwADAAAAQAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAZAAAARgEAABnGAwACAAAAAQABABrG
        AwADAAAAYAEAAB3GBAADAAAAZgEAACHGCgAJAAAAcgEAACjGBQADAAAAugEAAFrGAwABAAAAFQAAAI3GBAAEAAAA0gEAAAAA
        AAAKAAoACgDiAQAACAIAAC4CAAAmAAAAJgAAACYAAAABAAEAAQBQYWNrZWQgTGluZWFyUmF3IGZpeHR1cmUAACAAQACAAEAD
        AABgAwAAoAMAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEA
        AAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAABAAAAAEAAAABAAAABQAAAAQAAAD7vR8D7vR8D7vR8D7vR8D7vR8D+70f
        AbBCDkbBCDkbBCDk+70fA/u9HwNAdBSNAdBSNAdBSPu9HwP7vR8BsEIORsEIORsEIOT7vR8D+70fA0B0FI0B0FI0B0FI+70f
        A/u9HwPu9HwPu9HwPu9HwPu9HwM=
    """.trimIndent()

    fun packedTenLinearRaw(): ByteArray = Base64.decode(packedTenLinearRawFixture, Base64.DEFAULT)

    fun orientedPackedTenLinearRaw(orientation: Int): ByteArray = packedTenLinearRaw().apply {
        val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = tiff.getInt(4)
        val entries = tiff.getShort(ifd).toInt()
        val entry = (0 until entries).map { ifd + 2 + it * 12 }.single { tiff.getShort(it).toInt() == 274 }
        check(tiff.getShort(entry + 2).toInt() == 3 && tiff.getInt(entry + 4) == 1)
        tiff.putShort(entry + 8, orientation.toShort())
    }

    fun invalidPackedTenLinearRawStrip(): ByteArray = packedTenLinearRaw().apply {
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(308, 37)
    }

    val packedTwelveIdentity = RegularPrecisionSource.Identity(
        "d354f95e238ab844c15e808e866f9e191424e4fe4eb66e7674402c37505d5306", 498, 3, 4
    )
    val packedFourteenIdentity = RegularPrecisionSource.Identity(
        "2dc66eaa7c8822ac2f24eb2f925c1e5d08910bb5aa5daf90bd18bda20ac6be8e", 894, 3, 4
    )
    val subTileIdentity = RegularPrecisionSource.Identity(
        "2c5cd8c8135b388e4ed3a44a7ef82dd81550665bf67318f846f2ce7242cd480d", 984L, 3, 4
    )
    val linearRawIdentity = RegularPrecisionSource.Identity(
        "15b761972a32752d119bc1564b4988f59c1cac3067cce9852fcd354540298024", 694L, 3, 4
    )
    val packedTwelveLinearRawIdentity = RegularPrecisionSource.Identity(
        "5294c640413690939f7622698a038ddb7ff6a3712e4c8214b519da92f4bc75df", 620L, 3, 4
    )
    val packedFourteenLinearRawIdentity = RegularPrecisionSource.Identity(
        "36c5687d031f5831db17e28d88c4a4e919ae940fd9d725f7ba2b7fed00f2edfb", 644L, 3, 4
    )
    val losslessLinearRawIdentity = RegularPrecisionSource.Identity(
        "675f3d62ec6c76336187bbe11edfd038698df2e8da2c4d25db89e648f09cea6c", 856L, 3, 4
    )

    // Independently written 5 × 6 classic TIFF in three strips, with a 3 × 4 ActiveArea.
    // Each active input is [21000, 14500, 10500] over per-plane black/white levels.
    private val linearRawFixture = """
        SUkqAAgAAAAZAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAOgEAAAMBAwABAAAAAQAAAAYB
        AwABAAAATIgAABEBBAADAAAAQAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAATAEAABwB
        AwABAAAAAQAAAFMBAwADAAAAWAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgASAAAAXgEAABnGAwACAAAAAQABABrG
        AwADAAAAcAEAAB3GBAADAAAAdgEAAB/GBAACAAAAggEAACDGBAACAAAAigEAACHGCgAJAAAAkgEAACjGBQADAAAA2gEAAFrG
        AwABAAAAFQAAAI3GBAAEAAAA8gEAAAAAAAAQABAAEAACAgAAPgIAAHoCAAA8AAAAPAAAADwAAAABAAEAAQBMaW5lYXJSYXcg
        Zml4dHVyZQDoA9AHuAsooAAAIMsAABj2AAAAAAAAAAAAAAMAAAAEAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEA
        AAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAgAAAAEAAAAEAAAAAQAAAAEA
        AAAFAAAABAAAAGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDq
        uIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDquIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDquIhAnAhSpDgEKQhS
        pDgEKQhSpDgEKWDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnA==
    """.trimIndent()

    fun linearRaw(): ByteArray = Base64.decode(linearRawFixture, Base64.DEFAULT)

    fun invalidLinearRawPlane(): ByteArray = linearRaw().apply {
        // The independently written green WhiteLevel must be greater than its black level.
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(378, 2_000)
    }

    // Independently packed classic little-endian TIFF. Each 5-pixel RGB12 row holds 15
    // MSB-first samples in 23 bytes, including four pad bits. Active RGB is [1064, 753, 631].
    private val packedTwelveLinearRawFixture = """
        SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAIgEAAAMBAwABAAAAAQAA
        AAYBAwABAAAATIgAABEBBAADAAAAKAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAA
        NAEAABwBAwABAAAAAQAAAFMBAwADAAAAQAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAZAAAARgEAABnGAwAC
        AAAAAQABABrGAwADAAAAYAEAAB3GBAADAAAAZgEAACHGCgAJAAAAcgEAACjGBQADAAAAugEAAFrGAwABAAAAFQAAAI3G
        BAAEAAAA0gEAAAAAAAAMAAwADADiAQAAEAIAAD4CAAAuAAAALgAAAC4AAAABAAEAAQBQYWNrZWQgTGluZWFyUmF3IGZp
        eHR1cmUAAEAAgAAAARAIAABECgAAuAwAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAQAAAAEAAAAAAAAA
        AQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAABAAAAAEAAAABAAAABQAAAAQAAAC7
        jQX5O7jQX5O7jQX5O7jQX5O7jQX5MLuNBfk0KC8Sd0KC8Sd0KC8Sd7uNBfkwu40F+TQoLxJ3QoLxJ3QoLxJ3u40F+TC7
        jQX5NCgvEndCgvEndCgvEne7jQX5MLuNBfk0KC8Sd0KC8Sd0KC8Sd7uNBfkwu40F+Tu40F+Tu40F+Tu40F+Tu40F+TA=
    """.trimIndent()

    // Two Stage 2 maps over the same sensor planes. Absolute plane indexing gives all three channels half gain.
    val gainMappedLinearRawIdentity = RegularPrecisionSource.Identity(
        "1a4e63d84ba023b99ebc535f840e1d0b1680952dbd4b12444eb8c8beb1422064", 1216L, 3, 4
    )

    private val gainMappedLinearRawFixture = """
        SUkqALYCAAAZAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAOgEAAAMBAwABAAAAAQAAAAYB
        AwABAAAATIgAABEBBAADAAAAQAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAATAEAABwB
        AwABAAAAAQAAAFMBAwADAAAAWAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgASAAAAXgEAABnGAwACAAAAAQABABrG
        AwADAAAAcAEAAB3GBAADAAAAdgEAAB/GBAACAAAAggEAACDGBAACAAAAigEAACHGCgAJAAAAkgEAACjGBQADAAAA2gEAAFrG
        AwABAAAAFQAAAI3GBAAEAAAA8gEAAAAAAAAQABAAEAACAgAAPgIAAHoCAAA8AAAAPAAAADwAAAABAAEAAQBMaW5lYXJSYXcg
        Zml4dHVyZQDoA9AHuAsooAAAIMsAABj2AAAAAAAAAAAAAAMAAAAEAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEA
        AAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAgAAAAEAAAAEAAAAAQAAAAEA
        AAAFAAAABAAAAGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDq
        uIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDquIhAnAhSpDgEKQhSpDgEKQhSpDgEKWDquIhAnGDquIhAnAhSpDgEKQhS
        pDgEKQhSpDgEKWDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnGDquIhAnBoA/gAEAAEAAAAAAAAAAAEEAAEAAAAFAAAA
        AQEEAAEAAAAGAAAAAgEDAAMAAAA6AQAAAwEDAAEAAAABAAAABgEDAAEAAABMiAAAEQEEAAMAAABAAQAAEgEDAAEAAAABAAAA
        FQEDAAEAAAADAAAAFgEEAAEAAAACAAAAFwEEAAMAAABMAQAAHAEDAAEAAAABAAAAUwEDAAMAAABYAQAAEsYBAAQAAAABBwEA
        E8YBAAQAAAABAwAAFMYCABIAAABeAQAAGcYDAAIAAAABAAEAGsYDAAMAAABwAQAAHcYEAAMAAAB2AQAAH8YEAAIAAACCAQAA
        IMYEAAIAAACKAQAAIcYKAAkAAACSAQAAKMYFAAMAAADaAQAAWsYDAAEAAAAVAAAAjcYEAAQAAADyAQAAQccHAMwAAAD0AwAA
        AAAAAAAAAAIAAAAJAQMAAAAAAAAAAABUAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAADAAAAAQAAAAEAAAABAAAAAT/wAAAAAAAA
        P/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAj8AAAA+gAAAAAAACQEDAAAAAAAAAAAAVAAAAAAAAAAAAAAAAAAAAAAAAAAB
        AAAAAgAAAAEAAAABAAAAAQAAAAE/8AAAAAAAAD/wAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAI/gAAAQAAAAA==
    """.trimIndent()

    fun gainMappedLinearRaw(): ByteArray = Base64.decode(gainMappedLinearRawFixture, Base64.DEFAULT)

    fun invalidGainMappedLinearRawPlane(): ByteArray = gainMappedLinearRaw().apply {
        ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN).putInt(1148, 3)
    }

    fun packedTwelveLinearRaw(): ByteArray = Base64.decode(packedTwelveLinearRawFixture, Base64.DEFAULT)

    fun invalidPackedTwelveLinearRawStrip(): ByteArray = packedTwelveLinearRaw().apply {
        // Each strip has two 23-byte rows. Shorten the first declared strip by one byte.
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(308, 45)
    }

    // Interleaved RGB14 in a little-endian TIFF. Its five-pixel rows are MSB-first with six set pad bits.
    // The active stored plane codes alternate [4256, 3012, 2524] and [8256, 5512, 4024] by row.
    private val packedFourteenLinearRawFixture = """
        SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAIgEAAAMBAwABAAAAAQAA
        AAYBAwABAAAATIgAABEBBAADAAAAKAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAA
        NAEAABwBAwABAAAAAQAAAFMBAwADAAAAQAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAZAAAARgEAABnGAwAC
        AAAAAQABABrGAwADAAAAYAEAAB3GBAADAAAAZgEAACHGCgAJAAAAcgEAACjGBQADAAAAugEAAFrGAwABAAAAFQAAAI3G
        BAAEAAAA0gEAAAAAAAAOAA4ADgDiAQAAGAIAAE4CAAA2AAAANgAAADYAAAABAAEAAQBQYWNrZWQgTGluZWFyUmF3IGZp
        eHR1cmUAAAABAAIABEAgAAAQKQAA4DIAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAQAAAAEAAAAAAAAA
        AQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAABAAAAAEAAAABAAAABQAAAAQAAAC7
        g0FPky7g0FPky7g0FPky7g0FPky7g0FPkz+7g0FPkxCgLxCdxCgLxCdxCgLxCdy7g0FPkz+7g0FPkyBAViD7iBAViD7i
        BAViD7i7g0FPkz+7g0FPkxCgLxCdxCgLxCdxCgLxCdy7g0FPkz+7g0FPkyBAViD7iBAViD7iBAViD7i7g0FPkz+7g0FP
        ky7g0FPky7g0FPky7g0FPky7g0FPkz8=
    """.trimIndent()

    fun packedFourteenLinearRaw(): ByteArray = Base64.decode(packedFourteenLinearRawFixture, Base64.DEFAULT)

    fun invalidPackedFourteenLinearRawStrip(): ByteArray = packedFourteenLinearRaw().apply {
        // A complete strip has two 27-byte rows.
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(308, 53)
    }

    // The same independently specified calibrated planes, encoded as three complete 5 × 2 SOF3 scans.
    private val losslessLinearRawFixture = """
        SUkqAAgAAAAZAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAOgEAAAMBAwABAAAABwAA
        AAYBAwABAAAATIgAABEBBAADAAAAQAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcBBAADAAAA
        TAEAABwBAwABAAAAAQAAAFMBAwADAAAAWAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgASAAAAXgEAABnGAwAC
        AAAAAQABABrGAwADAAAAcAEAAB3GBAADAAAAdgEAAB/GBAACAAAAggEAACDGBAACAAAAigEAACHGCgAJAAAAkgEAACjG
        BQADAAAA2gEAAFrGAwABAAAAFQAAAI3GBAAEAAAA8gEAAAAAAAAQABAAEAACAgAAcAIAAOoCAABuAAAAegAAAG4AAAAB
        AAEAAQBMaW5lYXJSYXcgZml4dHVyZQDoA9AHuAsooAAAIMsAABj2AAAAAAAAAAAAAAMAAAAEAAAAAQAAAAEAAAAAAAAA
        AQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAAQAAAAEAAAAB
        AAAAAgAAAAEAAAAEAAAAAQAAAAEAAAAFAAAABAAAAP/Y/8QAJAAAAAAAEQAAAAAAAAAAAAAAAAECAwQFBgcICQoLDA0O
        DxD/wwAREAACAAUDAREAAhEAAxEA/9oADAMBAAIAAwABAAB+pgZFw3iAAAAAAAAAAAAAH56h6/reMwwAAAAHmFd9AUfz
        PP/Z/9j/xAAkAAAAAAARAAAAAAAAAAAAAAAAAQIDBAUGBwgJCgsMDQ4PEP/DABEQAAIABQMBEQACEQADEQD/2gAMAwEA
        AgADAAEAAH6mBkXDeID89Q9f1vGYYAAAADzCu+gKP5ngAAfnqHr+t4zDAAAAAeYV30BR/M8//9n/2P/EACQAAAAAABEA
        AAAAAAAAAAAAAAABAgMEBQYHCAkKCwwNDg8Q/8MAERAAAgAFAwERAAIRAAMRAP/aAAwDAQACAAMAAQAAfqYGRcN4gPz1
        D1/W8ZhgAAAAPMK76Ao/meAAAAAAAAAAAAD/2Q==
    """.trimIndent()

    fun losslessLinearRaw(): ByteArray = Base64.decode(losslessLinearRawFixture, Base64.DEFAULT)

    fun mismatchedLosslessLinearRawBlock(): ByteArray = losslessLinearRaw().apply {
        // The first JPEG frame still declares 30 samples, but reshapes the registered 5 × 2 block to 10 × 1.
        val jpeg = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
        jpeg.putShort(559, 1)
        jpeg.putShort(561, 10)
    }

    val predictorFiveLinearRawIdentity = RegularPrecisionSource.Identity(
        "85855f1db61a00783d4290fc2cec0708fa10a5e51b8f0086b2850ae1196ac063", 886L, 3, 4
    )

    // Scan selector 5. At the first active pixel, the left RGB codes are 60000/35000/40000
    // and the above minus diagonal codes are -10001/-14001/-12003. The odd negative
    // gradients exercise signed prediction; all active samples retain the same calibrated white.
    private val predictorFiveLinearRawFixture = """
        SUkqAAgAAAAZAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABgAAAAIBAwADAAAAOgEAAAMBAwABAAAA
        BwAAAAYBAwABAAAATIgAABEBBAADAAAAQAEAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAAAgAAABcB
        BAADAAAATAEAABwBAwABAAAAAQAAAFMBAwADAAAAWAEAABLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgASAAAA
        XgEAABnGAwACAAAAAQABABrGAwADAAAAcAEAAB3GBAADAAAAdgEAAB/GBAACAAAAggEAACDGBAACAAAAigEAACHG
        CgAJAAAAkgEAACjGBQADAAAA2gEAAFrGAwABAAAAFQAAAI3GBAAEAAAA8gEAAAAAAAAQABAAEAACAgAAhAIAAP0C
        AACCAAAAeQAAAHkAAAABAAEAAQBMaW5lYXJSYXcgZml4dHVyZQDoA9AHuAsooAAAIMsAABj2AAAAAAAAAAAAAAMA
        AAAEAAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAA
        AQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAgAAAAEAAAAEAAAAAQAAAAEAAAAFAAAABAAAAP/Y/8QAJAAAAAAAEQAA
        AAAAAAAAAAAAAAECAwQFBgcICQoLDA0ODxD/wwAREAACAAUDAREAAhEAAxEA/9oADAMBAAIAAwAFAAB/IxbhZdIJ
        uY7nEpzkRxv0B04g6cQAAAAAWC5gLywWP9mLi0R6Q1YC+1ju1juAAHmFd9AUfzPP/9n/2P/EACQAAAAAABEAAAAA
        AAAAAAAAAAABAgMEBQYHCAkKCwwNDg8Q/8MAERAAAgAFAwERAAIRAAMRAP/aAAwDAQACAAMABQAAfqYGRcN4gPz1
        D1/W8ZhgAAAAPMK76Ao/meAAB7PTcv6uGYQAAAAHzCx1AU7me//Z/9j/xAAkAAAAAAARAAAAAAAAAAAAAAAAAQID
        BAUGBwgJCgsMDQ4PEP/DABEQAAIABQMBEQACEQADEQD/2gAMAwEAAgADAAUAAH6mBkXDeID89Q9f1vGYYAAAADzC
        u+gKP5ngAAfMLHUBTuZ4AAAAB7PTcv6uGYf/2Q==
    """.trimIndent()

    fun predictorFiveLinearRaw(): ByteArray = Base64.decode(predictorFiveLinearRawFixture, Base64.DEFAULT)

    fun unsupportedLinearRawPointTransform(): ByteArray = predictorFiveLinearRaw().apply {
        // The first scan's point transform byte is zero in the independently encoded fixture.
        check(this[584] == 5.toByte() && this[586] == 0.toByte())
        this[586] = 1
    }

    val destinationSentinel get() = byteArrayOf(17, 31, 47, 83)
    val standardMinusOneEv get() = intArrayOf(25_939, 35_834, 49_786)

    fun supported(): ByteArray = Base64.decode(FIXTURE, Base64.DEFAULT)

    fun subTileBlocks(): ByteArray = Base64.decode(SUB_TILE_FIXTURE, Base64.DEFAULT)

    fun losslessJpeg(): ByteArray = Base64.decode(LOSSLESS_JPEG_FIXTURE, Base64.DEFAULT)

    fun individualCalibration(): ByteArray = Base64.decode(INDIVIDUAL_CALIBRATION_FIXTURE, Base64.DEFAULT)

    fun forwardMatrix(): ByteArray = Base64.decode(FORWARD_MATRIX_FIXTURE, Base64.DEFAULT)

    fun linearizedSensor(): ByteArray = Base64.decode(LINEARIZATION_FIXTURE, Base64.DEFAULT)

    fun packedTwelve(): ByteArray = Base64.decode(PACKED_TWELVE_FIXTURE, Base64.DEFAULT)

    fun packedFourteen(): ByteArray = Base64.decode(PACKED_FOURTEEN_FIXTURE, Base64.DEFAULT)

    fun invalidPackedTile(): ByteArray = packedFourteen().apply {
        // This full 16 × 16 tile occupies 448 bytes at 14 bits. Leave the bytes
        // and all source metadata in place, but declare one byte too few.
        ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN).putInt(162, 447)
    }

    fun blackDeltas(): ByteArray = Base64.decode(BLACK_DELTAS_FIXTURE, Base64.DEFAULT)

    fun invalidBlackDeltas(): ByteArray = blackDeltas().apply {
        // Zero denominator in the first signed horizontal delta. The rest of the TIFF is identical.
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(366, 0)
    }

    fun unsupportedOutputReferred(): ByteArray = supported().apply {
        val tiff = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
        check((tiff.getShort(262).toInt() and 0xffff) == 50_778)
        check((tiff.getShort(274).toInt() and 0xffff) == 50_829)
        copyOfRange(274, 286).copyInto(this, 262)
        tiff.putShort(274, 50_879.toShort()).putShort(276, 3).putInt(278, 1).putInt(282, 1)
    }

    fun regularPng(): ByteArray {
        val image = Bitmap.createBitmap(3, 4, Bitmap.Config.ARGB_8888)
        return try {
            image.eraseColor(Color.MAGENTA)
            val output = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        } finally {
            image.recycle()
        }
    }

    fun assertNativePngAtMinusOneEv(
        bytes: ByteArray, expected: IntArray = standardMinusOneEv, tolerance: Int = 0,
        oddRowExpected: IntArray? = null,
        width: Int = 3, height: Int = 4, oddColumnExpected: IntArray? = null,
        expectedAt: ((Int, Int) -> IntArray)? = null
    ) {
        val compressed = ByteArrayOutputStream()
        val chunkNames = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { png ->
            assertEquals(0x89504E470D0A1A0AuL.toLong(), png.readLong())
            while (true) {
                val size = png.readInt()
                assertTrue(size in 0..1024)
                val type = ByteArray(4).also(png::readFully)
                val payload = ByteArray(size).also(png::readFully)
                val crc = CRC32().apply {
                    update(type)
                    update(payload)
                }
                assertEquals(crc.value.toInt(), png.readInt())
                val name = type.toString(Charsets.US_ASCII)
                chunkNames += name
                when (name) {
                    "IHDR" -> DataInputStream(payload.inputStream()).use {
                        assertEquals(width, it.readInt())
                        assertEquals(height, it.readInt())
                        assertArrayEquals(byteArrayOf(16, 2, 0, 0, 0), it.readBytes())
                    }
                    "sRGB" -> assertArrayEquals(byteArrayOf(0), payload)
                    "gAMA" -> assertEquals(45_455, DataInputStream(payload.inputStream()).readInt())
                    "IDAT" -> compressed.write(payload)
                    "IEND" -> {
                        assertEquals(0, size)
                        assertEquals(-1, png.read())
                        break
                    }
                    else -> error("Unexpected native PNG chunk " + name)
                }
            }
        }
        assertEquals(listOf("IHDR", "sRGB", "gAMA", "IDAT", "IEND"), chunkNames)
        DataInputStream(InflaterInputStream(compressed.toByteArray().inputStream())).use { rows ->
            repeat(height) { row ->
                val rowExpected = if (row % 2 != 0) oddRowExpected ?: expected else expected
                assertEquals(0, rows.readUnsignedByte())
                repeat(width) { column ->
                    val expectedChannels = expectedAt?.invoke(column, row)
                        ?: if (column % 2 != 0) oddColumnExpected ?: rowExpected else rowExpected
                    val actual = IntArray(3) { rows.readUnsignedShort() }
                    if (tolerance == 0) assertArrayEquals(expectedChannels, actual)
                    else for (channel in actual.indices) {
                        assertTrue("PNG16 channel $channel expected ${expectedChannels[channel]}, got ${actual[channel]}",
                            kotlin.math.abs(expectedChannels[channel] - actual[channel]) <= tolerance)
                    }
                }
            }
            assertEquals(-1, rows.read())
        }
    }

    // Repack the same verified 5 × 5 Bayer samples into one padded 16 × 16 tile. Its 2 × 4
    // blocks cross the active rows. Naive tile-row reading changes six of the twelve active samples.
    private const val SUB_TILE_FIXTURE =
        "SUkqAAgAAAAZAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAA" +
        "YBAwABAAAAI4AAABIBAwABAAAAAQAAABUBAwABAAAAAQAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAAAEQBBAABAAAA2AEA" +
        "AEUBBAABAAAAAAIAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQIAABTGAgAOAAAAOg" +
        "EAAB3GBAABAAAAAAQAACDGBAACAAAASAEAACHGCgAJAAAAUAEAACfGBQADAAAAmAEAACjGBQADAAAAsAEAAFrGAwABAAAA" +
        "FQAAAI3GBAAEAAAAyAEAAB7HAwACAAAAAgAEAAAAAABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAA" +
        "AAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAA" +
        "AAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAAFAAAABAAAAP////////////8AAQACAAH//wAAAA" +
        "AAAP//AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAD//wACAAMAAv//AAEAAgAB//8AAAAAAAD//wAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA//8AAgADAAIAAAAAAAAAAP//AAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    // Independently encoded classic TIFF. Stored Bayer is 5 x 5, ActiveArea is 3 x 4.
    private const val FIXTURE =
        "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
        "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
        "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
        "AQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEAAgAB/////wACAAMAAv//"

    // Classic II TIFF with 5 × 5 stored pixels, 3 × 4 ActiveArea, and
    // three packed strips of two/two/one rows. Unused low row bits are one.
    private const val PACKED_TWELVE_FIXTURE =
        "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAADAAAAAMBAwABAAAAAQAAAAYBAwAB" +
        "AAAAI4AAAAoBAwABAAAAAQAAABEBBAADAAAAIgEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAAAgAAABcBBAADAAAA" +
        "LgEAAI2CAwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAYAAAAOgEAABrGAwABAAAAQAAA" +
        "ACDGBAACAAAAUgEAACHGCgAJAAAAWgEAACjGBQADAAAAogEAAFrGAwABAAAAFQAAAI3GBAAEAAAAugEAAAAAAADKAQAA2gEAAOoB" +
        "AAAQAAAAEAAAAAgAAABQYWNrZWQgMTIgYml0IHN0cmlwIERORwADAAAABAAAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAAB" +
        "AAAAAQAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAEAAAACAAAAAQAAAAEAAAADAAAAAgAAAAEAAAABAAAA" +
        "BQAAAAQAAAD//9b634T1v/YCsVIisfy//QUieTUi8s/zErFSIrH5z/oVInk1Iu/f"

    // Classic MM TIFF of the same active size in a single full 16 × 16 tile.
    // Values outside the stored 5 × 5 sensor rectangle are arbitrary padding.
    private const val PACKED_FOURTEEN_FIXTURE =
        "TU0AKgAAAAgAGAD+AAQAAAABAAAAAAEAAAQAAAABAAAABQEBAAQAAAABAAAABQECAAMAAAABAA4AAAEDAAMAAAABAAEAAAEGAAMA" +
        "AAABgCMAAAEKAAMAAAABAAEAAAESAAMAAAABAAEAAAEVAAMAAAABAAEAAAFCAAQAAAABAAAAEAFDAAQAAAABAAAAEAFEAAQAAAAB" +
        "AAABvgFFAAQAAAABAAABwIKNAAMAAAACAAIAAoKOAAEAAAAEAAEBAsYSAAEAAAAEAQcBAMYTAAEAAAAEAQAAAMYUAAIAAAAXAAAB" +
        "LsYaAAMAAAABAIAAAMYgAAQAAAACAAABRsYhAAoAAAAJAAABTsYoAAUAAAADAAABlsZaAAMAAAABABUAAMaNAAQAAAAEAAABrgAA" +
        "AABQYWNrZWQgMTQgYml0IHRpbGUgRE5HAAAAAAADAAAABAAAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAQAAAAEA" +
        "AAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAEAAAACAAAAAQAAAAEAAAADAAAAAgAAAAEAAAABAAAABQAAAAT///1v" +
        "63+E/W/zL8J/7/8b+d/dP0v8i++f9/+2/YBlww4GXP8v+i/ef1D8n+/v+T+7/kv2n9A/F/9Aw4SFDDj8s/A/+n/A/l/279F/HPvP" +
        "/Z/sP4f8xGXDDgZc/nP3P9K/Ifvj/e/tf4z9j/OvxH/3/oTDhIUMOPv3/j/uv5H9o/P/xb/8/0/6r+B/WPwL/o/v/5b9t/RPxv7y" +
        "/2P6/+G/XfzT8L/8f8j9y/SfyD73/3f7T+L/Yvzn8Q/9v83+k/e/1L8p/4v7n+Q/Z/z78V/+/9L+p/gP1f8u/Bf+v/C/mf0P8a+8" +
        "f9f+u/hf1z8z/Cv/D/H/nv3X9M/I/vr+z/iv2H84/D//X/M/o/3r9R/KPv//l/vP5P9q/FP/r/R/qP3/9W/LfwT/q/wf5j9v/Rvx" +
        "370/2v4T9b/Mvwn/v/xv5390/S/yL75/3/7b+N/ZPzv/0/y/6L95/UPyf7+/5P7v+S/af0D8X//f9T+r/Vfyz8D/6f8D+X/bv0X8" +
        "c+8/9n+w/h/1781/DP8X+c/c/0r8h++P97+1/jP2P86/Ef/f/O/pf3z8m+/f+P+6/kf2j8//Fv/z/T/qv4H9Y/L/wb/s"

    // Independently encoded 5×5 Bayer TIFF, ActiveArea 3×4. Stored R/G/B
    // codes 1/2/4 or 255 select 200/450/800; B exercises the final-entry clamp.
    // Black 64 and WhiteLevel 1024 give native samples proportional to AsShotNeutral.
    private const val LINEARIZATION_FIXTURE =
        "SUkqAAgAAAAYAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAyAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAZAAAALgEAABjGAwAEAAAASAEAABrG" +
        "AwABAAAAQAAAAB3GBAABAAAAAAQAACDGBAACAAAAUAEAACHGCgAJAAAAWAEAACjGBQADAAAAoAEAAFrGAwABAAAAFQAAAI3G" +
        "BAAEAAAAuAEAAAAAAABMaW5lYXJpemVkIEJheWVyIGZpeHR1cmUAAAQAyADCASADAwAAAAQAAAABAAAAAQAAAAAAAAABAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAAAAAABAAAAAQAAAAEAAACIAAAA4AIAAIIBAADgAgAA" +
        "AQAAAAEAAAABAAAAAQAAAAUAAAAEAAAA////////////////AQACAAEA/////wIABAACAP////8BAAIAAQD/////AgD/AAIA" +
        "//8="

    // Independently encoded 5 × 5 Bayer TIFF, ActiveArea 3 × 4 at (1,1).
    // Base phases 64, 84, 90, 110; signed half-code offsets vary by active column and row.
    // Largest actual black is 130, and residual R/G/B counts are 136/386/736.
    private const val BLACK_DELTAS_FIXTURE =
        "SUkqAAgAAAAaAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAGgIAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAcAAAARgEAABnGAwACAAAAAgACABrG" +
        "AwAEAAAAYgEAABvGCgADAAAAagEAABzGCgAEAAAAggEAAB3GBAABAAAAAAQAACDGBAACAAAAogEAACHGCgAJAAAAqgEAACjG" +
        "BQADAAAA8gEAAFrGAwABAAAAFQAAAI3GBAAEAAAACgIAAAAAAABTaWduZWQgc2Vuc29yIGJsYWNrIGZpeHR1cmUAQABUAFoA" +
        "bgD3////AgAAAB8AAAACAAAADwAAAAIAAADv////AgAAAAkAAAACAAAAGwAAAAIAAAD7////AgAAAAMAAAAEAAAAAQAAAAEA" +
        "AAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAAAAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAiAAAAIIB" +
        "AAABAAAAAQAAAOACAACCAQAAAQAAAAEAAAAFAAAABAAAAP///////////////7sA3QHHAP/////cAWID6AH/////0QDzAd0A" +
        "/////9UBWwPhAf//"

    // Same Bayer grid with independent AB = diag(2,1,1), non-diagonal CC and
    // matching camera/profile strings in different permitted TIFF field types.
    private const val INDIVIDUAL_CALIBRATION_FIXTURE =
        "SUkqAPIBAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
        "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
        "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAgAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
        "AQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEAAgAB/////wACAAMAAv//GgD+AAQA" +
        "AQAAAAAAAAAAAQQAAQAAAAUAAAABAQQAAQAAAAUAAAACAQMAAQAAABAAAAADAQMAAQAAAAEAAAAGAQMAAQAAACOAAAARAQQA" +
        "AQAAAMABAAASAQMAAQAAAAEAAAAVAQMAAQAAAAEAAAAWAQQAAQAAAAUAAAAXAQQAAQAAADIAAACNggMAAgAAAAIAAgCOggEA" +
        "BAAAAAABAQISxgEABAAAAAEHAQATxgEABAAAAAEAAAAUxgIADgAAACIBAAAdxgQAAQAAAAAEAAAgxgQAAgAAADABAAAhxgoA" +
        "CQAAADgBAAAjxgoACQAAADADAAAnxgUAAwAAAIABAAAoxgUAAwAAAJgBAABaxgMAAQAAABUAAACNxgQABAAAALABAADzxgEA" +
        "DAAAAHgDAAD0xgIADAAAAIQDAAAAAAAAAQAAAAEAAAD/////CAAAAAAAAAABAAAAAQAAAAQAAAABAAAAAQAAAAEAAAAIAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAZmFjdG9yeS5jYWwAZmFjdG9yeS5jYWwA"

    // Same analog and individual calibration tags, with a separate ForwardMatrix1
    // that maps unit camera white into the D50 PCS.
    private const val FORWARD_MATRIX_FIXTURE =
        "SUkqAJADAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAAAQAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAMgAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
        "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
        "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAgAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
        "AQAAAAEAAAAFAAAABAAAAP///////////////wABAAIAAf////8AAgADAAL/////AAEAAgAB/////wACAAMAAv//GgD+AAQA" +
        "AQAAAAAAAAAAAQQAAQAAAAUAAAABAQQAAQAAAAUAAAACAQMAAQAAABAAAAADAQMAAQAAAAEAAAAGAQMAAQAAACOAAAARAQQA" +
        "AQAAAMABAAASAQMAAQAAAAEAAAAVAQMAAQAAAAEAAAAWAQQAAQAAAAUAAAAXAQQAAQAAADIAAACNggMAAgAAAAIAAgCOggEA" +
        "BAAAAAABAQISxgEABAAAAAEHAQATxgEABAAAAAEAAAAUxgIADgAAACIBAAAdxgQAAQAAAAAEAAAgxgQAAgAAADABAAAhxgoA" +
        "CQAAADgBAAAjxgoACQAAADADAAAnxgUAAwAAAIABAAAoxgUAAwAAAJgBAABaxgMAAQAAABUAAACNxgQABAAAALABAADzxgEA" +
        "DAAAAHgDAAD0xgIADAAAAIQDAAAAAAAAAQAAAAEAAAD/////CAAAAAAAAAABAAAAAQAAAAQAAAABAAAAAQAAAAEAAAAIAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAEAAAABAAAAZmFjdG9yeS5jYWwAZmFjdG9yeS5jYWwAGwD+AAQAAQAAAAAAAAAAAQQAAQAAAAUA" +
        "AAABAQQAAQAAAAUAAAACAQMAAQAAABAAAAADAQMAAQAAAAEAAAAGAQMAAQAAACOAAAARAQQAAQAAAMABAAASAQMAAQAAAAEA" +
        "AAAVAQMAAQAAAAEAAAAWAQQAAQAAAAUAAAAXAQQAAQAAADIAAACNggMAAgAAAAIAAgCOggEABAAAAAABAQISxgEABAAAAAEH" +
        "AQATxgEABAAAAAEAAAAUxgIADgAAACIBAAAdxgQAAQAAAAAEAAAgxgQAAgAAADABAAAhxgoACQAAADgBAAAjxgoACQAAADAD" +
        "AAAnxgUAAwAAAIABAAAoxgUAAwAAAJgBAABaxgMAAQAAABUAAACNxgQABAAAALABAADzxgEADAAAAHgDAAD0xgIADAAAAIQD" +
        "AAAUxwoACQAAANoEAAAAAAAAqyUAABAnAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAAAAAAAAEA" +
        "AAAAAAAAAQAAADsgAAAQJwAA"

    // The same Bayer samples independently encoded into a 92-byte SOF3 strip in TIFF.
    private const val LOSSLESS_JPEG_FIXTURE =
        "SUkqAAgAAAAXAP4ABAABAAAAAAAAAAABBAABAAAABQAAAAEBBAABAAAABQAAAAIBAwABAAAAEAAAAAMBAwABAAAABwAAAAYB" +
        "AwABAAAAI4AAABEBBAABAAAAwAEAABIBAwABAAAAAQAAABUBAwABAAAAAQAAABYBBAABAAAABQAAABcBBAABAAAAXAAAAI2C" +
        "AwACAAAAAgACAI6CAQAEAAAAAAEBAhLGAQAEAAAAAQcBABPGAQAEAAAAAQAAABTGAgAOAAAAIgEAAB3GBAABAAAAAAQAACDG" +
        "BAACAAAAMAEAACHGCgAJAAAAOAEAACfGBQADAAAAgAEAACjGBQADAAAAmAEAAFrGAwABAAAAFQAAAI3GBAAEAAAAsAEAAAAA" +
        "AABBZGFwdGVyIEJheWVyAAMAAAAEAAAAAQAAAAIAAAAAAAAAAQAAAAAAAAABAAAAAAAAAAEAAAABAAAAAQAAAAAAAAABAAAA" +
        "AAAAAAEAAAAAAAAAAQAAAAMAAAAEAAAAAQAAAAEAAAABAAAAAQAAAAEAAAABAAAAAQAAAAIAAAABAAAAAQAAAAMAAAAEAAAA" +
        "AQAAAAEAAAAFAAAABAAAAP/Y/8QAJAABAQAAAA8AAAAAAAAAAAAAAAECAwQFBgcICQoLDA0ODxD/wwALEAAFAAUBEREA/9oA" +
        "CAERAAQAAPf/APg3gO8A3f8Au/m8AN3+3f5vAG8AN3//AP/Z"
}

internal class RegularDngWorkspace private constructor(
    private val target: Context,
    private val root: File,
    private val beforeNativeOpenPublication: suspend () -> Unit,
    private val providerBacked: Boolean
) : Closeable {
    constructor(target: Context, beforeNativeOpenPublication: suspend () -> Unit = {}) : this(
        target, Files.createTempDirectory(target.cacheDir.toPath(), "r05-dng-route-").toFile(),
        beforeNativeOpenPublication, false
    )

    constructor(target: Context, root: File) : this(target, root, {}, false)

    companion object {
        /** The native FileProvider caches its files and cache roots by authority in this process. */
        fun providerBacked(target: Context): RegularDngWorkspace = RegularDngWorkspace(
            target, Files.createTempDirectory(target.cacheDir.toPath(), "precision-bring-route-").toFile(),
            {}, true
        )
    }

    private val files = File(root, "files").apply { check(mkdirs() || isDirectory) }
    private val cache = File(root, "cache").apply { check(mkdir() || isDirectory) }
    private var retainedForReopen = false

    fun retainForProcessReopen() {
        check(owned.isEmpty())
        retainedForReopen = true
    }
    private val prefs = Collections.synchronizedSet(mutableSetOf<String>())
    private val resolver = target.contentResolver
    private val owned = mutableListOf<Uri>()
    val storage: Context = contextFor(target)
    val store = NativeWorkStore(storage)

    fun withEditor(compose: ComposeTestRule, test: (RegularDngEditor) -> Unit) =
        withEditor(compose, verifyPhotoPackageFont = null, test = test)

    fun withEditor(
        compose: ComposeTestRule, verifyPhotoPackageFont: ((TextFont, Boolean, Boolean) -> Unit)?,
        test: (RegularDngEditor) -> Unit
    ) {
        val pickers = RegularDngPickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { mountEditor(it, pickers, verifyPhotoPackageFont) }
            test(RegularDngEditor(compose, pickers, store))
        }
    }

    /** Park the prior route while this fixture uses the real provider roots. */
    fun withProviderEditor(
        compose: ComposeTestRule, source: Uri, aliases: Set<Uri> = emptySet(),
        test: (RegularDngEditor) -> Unit
    ) {
        check(providerBacked)
        val ownedSourceUris = (aliases + source).map(Uri::toString).toSet()
        fun <T> checked(result: NativeWorkResult<T>): T = when (result) {
            is NativeWorkResult.Ok -> result.value
            is NativeWorkResult.Failed -> error("Native provider fixture could not change work: ${result.reason}")
        }
        val prior = runBlocking {
            val catalog = checked(store.recover())
            val held = catalog.active?.let { checked(store.prepare(checked(store.load(it.ref)).state)) }
            try {
                checked(store.acknowledge(catalog.revision, active = null, displaced = held,
                    route = NativeWorkMode.REGULAR))
            } finally {
                held?.let { store.release(it) }
            }
            catalog
        }
        try {
            withEditor(compose, test)
        } finally {
            runBlocking {
                val retainedIds = (listOfNotNull(prior.active) + prior.drafts).map { it.ref.id }.toSet()
                var catalog = checked(store.recover())
                val fixtureRoots = (listOfNotNull(catalog.active) + catalog.drafts)
                    .filter { it.ref.id !in retainedIds }
                for (root in fixtureRoots) {
                    val loaded = checked(store.load(root.ref))
                    val state = loaded.state
                    check(state.regular?.uri?.toString()?.let { it in ownedSourceUris } == true ||
                        state.pro?.document?.layers?.any { it.uri in ownedSourceUris } == true) {
                        "The native provider fixture cannot retire an unrelated work root"
                    }
                    if (catalog.active?.ref != root.ref) {
                        val prepared = checked(store.prepare(state))
                        try {
                            catalog = checked(store.acknowledge(catalog.revision, prepared, resume = root.ref))
                        } finally {
                            store.release(prepared)
                        }
                    }
                    catalog = checked(store.delete(catalog.revision, requireNotNull(catalog.active).ref))
                }
                val parked = prior.active?.let { previous ->
                    catalog.drafts.single { it.ref.id == previous.ref.id }
                }
                val prepared = parked?.let { checked(store.prepare(checked(store.load(it.ref)).state)) }
                try {
                    checked(store.acknowledge(catalog.revision, prepared, resume = parked?.ref, route = prior.route))
                } finally {
                    prepared?.let { store.release(it) }
                }
            }
        }
    }

    fun withRecreatedEditor(
        compose: ComposeTestRule,
        beforeRecreate: (RegularDngEditor) -> Unit,
        afterRecreate: (RegularDngEditor) -> Unit
    ) {
        val firstPickers = RegularDngPickers()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var firstActivity: WeakReference<MainActivity>
            lateinit var firstWindow: WeakReference<Window>
            var firstActivityIdentity = 0
            var firstWindowIdentity = 0
            var taskId = -1
            scenario.onActivity { activity ->
                firstActivity = WeakReference(activity)
                firstWindow = WeakReference(activity.window)
                firstActivityIdentity = System.identityHashCode(activity)
                firstWindowIdentity = System.identityHashCode(activity.window)
                taskId = activity.taskId
                mountEditor(activity, firstPickers)
            }
            assertTrue("The editor must belong to an Android task", taskId >= 0)
            beforeRecreate(RegularDngEditor(compose, firstPickers, store))

            // Recreate the editor in its existing task without taking the launcher through resume.
            scenario.recreate()
            val reopenedPickers = RegularDngPickers()
            scenario.onActivity { activity ->
                assertNotSame("Recreate must construct a fresh editor Activity", firstActivity.get(), activity)
                assertNotSame("Recreate must construct a fresh editor window", firstWindow.get(), activity.window)
                assertEquals("Recreate must retain the editor task", taskId, activity.taskId)
                Log.i("GzRegularRecreatedEditor", "task=$taskId " +
                    "activity=$firstActivityIdentity->${System.identityHashCode(activity)} " +
                    "window=$firstWindowIdentity->${System.identityHashCode(activity.window)}")
                mountEditor(activity, reopenedPickers)
            }
            afterRecreate(RegularDngEditor(compose, reopenedPickers, store))
        }
    }

    private fun mountEditor(
        activity: MainActivity, pickers: RegularDngPickers,
        verifyPhotoPackageFont: ((TextFont, Boolean, Boolean) -> Unit)? = null
    ) {
        activity.setContent {
            val fontVerifier = verifyPhotoPackageFont ?: LocalPhotoPackageFontVerifier.current
            CompositionLocalProvider(
                LocalContext provides contextFor(activity),
                LocalActivityResultRegistryOwner provides pickers,
                LocalPhotoPackageFontVerifier provides fontVerifier
            ) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    PhotoEditorScreen(
                        recoverStandaloneRegular = true,
                        beforeNativeOpenPublication = beforeNativeOpenPublication
                    )
                }
            }
        }
    }

    private fun contextFor(base: Context): Context = object : ContextWrapper(base) {
        override fun getFilesDir(): File = if (providerBacked) base.filesDir else files
        override fun getCacheDir(): File = if (providerBacked) base.cacheDir else cache
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            val scoped = root.name + "-" + name
            prefs += scoped
            return super.getSharedPreferences(scoped, mode)
        }
    }

    fun sensor(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "dng", "image/x-adobe-dng", bytes)

    fun nef(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "nef", "image/x-nikon-nef", bytes)

    fun lensCalibration(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "json", "application/json", bytes)

    fun cr2(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "cr2", "image/x-canon-cr2", bytes)

    fun cr2(role: String, original: java.io.InputStream): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "cr2", "image/x-canon-cr2") { original.copyTo(it) }

    fun png(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, role, "png", "image/png", bytes)

    fun pngInDownloads(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "png", "image/png", bytes)

    fun tiff(role: String, bytes: ByteArray): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "tif", "image/tiff", bytes)

    private fun create(collection: Uri, role: String, ext: String, mime: String, bytes: ByteArray): Uri =
        create(collection, role, ext, mime) { it.write(bytes) }

    private fun create(
        collection: Uri, role: String, ext: String, mime: String, write: (java.io.OutputStream) -> Unit
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gz-r05-$role-${UUID.randomUUID()}.$ext")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(collection, values))
        owned += uri
        requireNotNull(resolver.openOutputStream(uri, "wt")).use(write)
        return uri
    }

    fun photoPackage(role: String, bytes: ByteArray = byteArrayOf()): Uri =
        create(MediaStore.Downloads.EXTERNAL_CONTENT_URI, role, "gzphotopack",
            com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile.MIME, bytes)

    fun removeOwned(uri: Uri) {
        assertEquals(1, resolver.delete(uri, null, null))
        assertTrue(owned.remove(uri))
    }

    fun read(uri: Uri): ByteArray = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    override fun close() {
        if (retainedForReopen) return
        owned.forEach { resolver.delete(it, null, null) }
        synchronized(prefs) { prefs.forEach { target.deleteSharedPreferences(it) } }
        root.deleteRecursively()
    }
}

/** A textually distinct URI whose nontruncating writer resolves the same private file. */
internal fun escapedFileProviderAlias(resolver: ContentResolver, original: Uri): Uri {
    val path = requireNotNull(original.encodedPath)
    val dot = path.lastIndexOf('.')
    require(dot > path.lastIndexOf('/'))
    val alias = original.buildUpon().encodedPath(path.replaceRange(dot, dot + 1, "%2E")).build()
    assertNotEquals(original, alias)
    assertEquals(original.path, alias.path)

    fun fileIdentity(uri: Uri, mode: String): Pair<Long, Long> =
        requireNotNull(resolver.openFileDescriptor(uri, mode)).use { descriptor ->
            val stat = Os.fstat(descriptor.fileDescriptor)
            assertTrue(OsConstants.S_ISREG(stat.st_mode))
            stat.st_dev to stat.st_ino
        }
    assertEquals(fileIdentity(original, "r"), fileIdentity(alias, "rw"))
    return alias
}

internal enum class RegularFixtureInput {
    ORDINARY, HDR_PQ, DNG, TIFF, NEF, CR2, ARW, PHOTO_PACKAGE, PACKAGE_ORIGINAL, LENS_CALIBRATION
}

internal class RegularDngEditor(
    private val compose: ComposeTestRule,
    private val pickers: RegularDngPickers,
    private val store: NativeWorkStore
) {
    fun openDng(uri: Uri?) = openInput("Open DNG…", uri, RegularFixtureInput.DNG)

    fun openMountedDng(uri: Uri) =
        openInput("Open DNG…", uri, RegularFixtureInput.DNG, restoredPhoto = true)

    fun openNef(uri: Uri?, d2h: Boolean = false) {
        tap("Options")
        val command = if (d2h) "Open Nikon D2H NEF…" else "Open Nikon D1H NEF…"
        waitText(command)
        compose.onNodeWithText(command, substring = false).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, RegularFixtureInput.NEF) }
    }

    fun chooseLensCalibration(uri: Uri) {
        val openCalibration = compose.onNodeWithText("Open calibration…", substring = false)
        compose.waitUntil(15_000) { openCalibration.isDisplayed() }
        openCalibration.assertIsEnabled().performTouchInput { click(center) }
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, RegularFixtureInput.LENS_CALIBRATION) }
    }

    fun openCanonCr2(uri: Uri?, eos450d: Boolean = false) =
        openCanonCr2Input(if (eos450d) "Open Canon EOS 450D CR2…" else "Open Canon EOS 350D CR2…", uri)

    fun openCanon450dWithRegistryAcknowledgment(uri: Uri) =
        openCanonCr2Input("Open Canon EOS 450D CR2…", uri, requireDispatchAcceptance = true)

    fun openCanon400dCr2(uri: Uri?) = openCanonCr2Input("Open Canon EOS 400D CR2…", uri)

    fun openCanon40dCr2(uri: Uri?) = openCanonCr2Input("Open Canon EOS 40D CR2…", uri)

    fun openCanon30dCr2(uri: Uri?) = openCanonCr2Input("Open Canon EOS 30D CR2…", uri)

    fun openCanon1000dCr2(uri: Uri?) = openCanonCr2Input("Open Canon EOS 1000D CR2…", uri)

    fun openCanon20dCr2(uri: Uri?) = openCanonCr2Input("Open Canon EOS 20D CR2…", uri)

    fun openCanon500dCr2(uri: Uri?) = openCanonCr2Input("Open Canon 500D, T1i or Kiss X3 CR2…", uri)

    private fun openCanonCr2Input(command: String, uri: Uri?, requireDispatchAcceptance: Boolean = false) {
        tap("Options")
        waitText(command)
        compose.onNodeWithText(command, substring = false).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performTouchInput { click(center) }
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle {
            val accepted = pickers.deliverInput(uri, RegularFixtureInput.CR2)
            if (requireDispatchAcceptance) {
                check(accepted) { "The activity result registry did not accept the Canon 450D picker result." }
            }
        }
    }

    fun openSonyA7sIiiArw(uri: Uri?) =
        openInput("Open Sony A7S III ARW…", uri, RegularFixtureInput.ARW, scrollToCommand = true)

    fun openTiff(uri: Uri?) = openInput("Open 16-bit TIFF…", uri, RegularFixtureInput.TIFF)

    fun deliverTiffRelink(uri: Uri?) {
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, RegularFixtureInput.TIFF) }
    }

    fun openOrdinary(uri: Uri, scrollToCommand: Boolean = false) =
        openInput("New Photo", uri, RegularFixtureInput.ORDINARY, scrollToCommand)

    fun openPrecisionPng(uri: Uri, scrollToCommand: Boolean = false) =
        openInput("Open 16-bit PNG…", uri, RegularFixtureInput.ORDINARY, scrollToCommand)

    fun openMountedPrecisionPng(uri: Uri) =
        openInput("Open 16-bit PNG…", uri, RegularFixtureInput.ORDINARY, restoredPhoto = true)

    fun openHdrPq(uri: Uri) =
        openInput("Open HDR PQ PNG…", uri, RegularFixtureInput.HDR_PQ, scrollToCommand = true)

    fun chooseHdrBracket(photos: List<Uri>) {
        option("Merge HDR…")
        compose.onNodeWithText("Choose bracket photos…", substring = false)
            .performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(15_000) { pickers.bracketReady }
        compose.runOnIdle { pickers.deliverBracket(photos, includeTiff = true) }
    }

    fun chooseFocusPhotos(photos: List<Uri>) {
        option("Focus stack…")
        compose.onNodeWithText("Choose focus photos…", substring = false).performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(15_000) { pickers.bracketReady }
        compose.runOnIdle { pickers.deliverBracket(photos, includeTiff = true) }
    }

    fun choosePanoramaShots(photos: List<Uri>) {
        option("Stitch panorama…")
        compose.onNodeWithText("Choose panorama shots…", substring = false).performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(15_000) { pickers.bracketReady }
        compose.runOnIdle { pickers.deliverBracket(photos, includeTiff = true) }
    }

    private fun openInput(
        command: String,
        uri: Uri?,
        kind: RegularFixtureInput,
        scrollToCommand: Boolean = false,
        restoredPhoto: Boolean = false
    ) {
        if (restoredPhoto) openMountedPhotoOption(command) else option(command, scrollToCommand)
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, kind) }
    }

    private fun packageChoices() {
        compose.onNodeWithTag("workspace-options").assertIsDisplayed().performTouchInput { click(center) }
        compose.onNodeWithText("Photo packages…", substring = false).performScrollTo()
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
    }

    fun openPhotoPackage(uri: Uri) {
        packageChoices()
        tap("Open photo package…")
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, RegularFixtureInput.PHOTO_PACKAGE) }
    }

    fun requestPhotoPackage(withOriginal: Boolean = true) {
        packageChoices()
        tap(if (withOriginal) "Save photo package with original…" else "Save photo package without original…")
    }

    fun choosePackageOriginal(uri: Uri?) = chooseExactOriginal("Choose original…", uri)

    fun chooseNamedProjectOriginal(uri: Uri?) = chooseExactOriginal("Choose exact original", uri)

    private fun chooseExactOriginal(label: String, uri: Uri?) {
        tap(label)
        compose.waitUntil(15_000) { pickers.inputReady }
        compose.runOnIdle { pickers.deliverInput(uri, RegularFixtureInput.PACKAGE_ORIGINAL) }
    }

    fun choosePackageOriginals(uris: List<Uri>) {
        tap("Choose originals…")
        compose.waitUntil(15_000) { pickers.packageOriginalsReady }
        compose.runOnIdle { pickers.deliverPackageOriginals(uris) }
    }

    fun sendPhotoPackage(destination: Uri, retry: Boolean = false, withOriginal: Boolean = true) {
        if (retry) tap("Choose another destination") else requestPhotoPackage(withOriginal)
        compose.waitUntil(25_000) { pickers.packageDestinationReady }
        compose.runOnIdle { pickers.deliverPackageDestination(destination) }
    }

    fun sendExport(destination: Uri, beforeDelivery: () -> Unit) {
        option("Export image…")
        deliverPngExport(destination, beforeDelivery)
    }

    fun expectHdrSdrPngDestination() = compose.runOnIdle { pickers.expectHdrSdrDestination = true }

    fun expectHdrSdrJpegDestination() = compose.runOnIdle { pickers.expectHdrSdrJpegDestination = true }

    fun expectHdrSdrTiffDestination() = compose.runOnIdle {
        pickers.expectHdrSdrDestination = true
        pickers.expectTiffDestination = true
    }

    fun openSizedPrecisionExport() = option("Export resized 16-bit…", scrollToCommand = true)

    fun expectTiffDestination() = compose.runOnIdle { pickers.expectTiffDestination = true }

    fun expectOrdinaryTiffDestination() = compose.runOnIdle {
        pickers.expectTiffDestination = true
        pickers.expectOrdinaryDestination = true
    }

    fun deliverPngExport(destination: Uri, beforeDelivery: () -> Unit) =
        deliverExport(destination, beforeDelivery)

    fun deliverExport(destination: Uri, beforeDelivery: () -> Unit) {
        compose.waitUntil(15_000) { pickers.destinationReady }
        beforeDelivery()
        compose.runOnIdle { pickers.deliverDestination(destination) }
    }

    fun sendOrdinaryPng(destination: Uri, beforeDelivery: () -> Unit) =
        sendOrdinaryPng(destination, configure = {}, beforeDelivery = beforeDelivery)

    fun sendOrdinaryPng(destination: Uri, configure: () -> Unit, beforeDelivery: () -> Unit) {
        option("Export image…", scrollToCommand = true)
        val jpegFormat = compose.onNodeWithText("JPEG · JPG  ▾", substring = false)
        val pngFormat = compose.onNodeWithText("PNG · Lossless  ▾", substring = false)
        compose.waitUntil(15_000) { jpegFormat.isDisplayed() || pngFormat.isDisplayed() }
        if (jpegFormat.isDisplayed()) {
            jpegFormat.assertIsEnabled().performTouchInput { click(center) }
            val pngChoice = compose.onNodeWithText("PNG · Lossless", substring = false)
            compose.waitUntil(15_000) { pngChoice.isDisplayed() }
            pngChoice.assertIsEnabled().performTouchInput { click(center) }
        }
        configure()
        val save = compose.onNodeWithText("Save PNG", substring = false)
        compose.waitUntil(15_000) { save.isDisplayed() }
        compose.runOnIdle { pickers.expectOrdinaryDestination = true }
        save.assertIsEnabled().performTouchInput { click(center) }
        compose.waitUntil(15_000) { pickers.destinationReady }
        beforeDelivery()
        compose.runOnIdle { pickers.deliverDestination(destination) }
    }

    fun retryOrdinaryPng(destination: Uri, beforeDelivery: () -> Unit) {
        val retry = compose.onNodeWithText("Retry export", substring = false)
        compose.waitUntil(15_000) { retry.isDisplayed() }
        compose.runOnIdle { pickers.expectOrdinaryDestination = true }
        retry.assertIsEnabled().performTouchInput { click(center) }
        deliverPngExport(destination, beforeDelivery)
    }

    fun sendTiff(profile: String, destination: Uri, beforeDelivery: () -> Unit) =
        sendTiff(profile, destination, configure = {}, beforeDelivery = beforeDelivery)

    fun sendTiff(
        profile: String,
        destination: Uri,
        configure: () -> Unit,
        beforeDelivery: () -> Unit
    ) {
        expectTiffDestination()
        openMountedPhotoOption("Export 16-bit TIFF…")
        val choice = hasText(profile, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(choice).fetchSemanticsNodes().isNotEmpty() }
        configure()
        compose.onNode(choice).assertIsDisplayed().assertIsEnabled().performClick()
        deliverPngExport(destination, beforeDelivery)
    }

    fun retryTiff(destination: Uri, beforeDelivery: () -> Unit) {
        expectTiffDestination()
        tap("Retry export")
        deliverPngExport(destination, beforeDelivery)
    }

    fun setExposure(exposure: Float, label: String) {
        val control = compose.onNode(hasContentDescription("Adjust Exposure", substring = false) and isEnabled())
        // Native work can be acknowledged while the mounted Develop controls are still busy.
        compose.waitUntil(15_000) { control.isDisplayed() }
        control.assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(exposure)) }
        exposureValue(label)
    }

    fun exposureValue(label: String) {
        waitText(label)
        compose.onNodeWithContentDescription("Adjust Exposure", substring = false)
            .assertIsDisplayed().assertIsEnabled()
    }

    fun undo() = compose.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()

    fun redo() = compose.onNodeWithContentDescription("Redo").assertIsEnabled().performClick()

    fun saveProject(name: String, scrollToCommand: Boolean = false) {
        option("Save project", scrollToCommand)
        waitText("Save editable project")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(name)
        tap("Save")
        waitText("Project saved on your phone")
    }

    fun openProject(
        name: String, scrollToCommand: Boolean = false, restoredPhoto: Boolean = false,
        discardCurrentWork: Boolean = false
    ) {
        if (restoredPhoto) openMountedPhotoOption("Open project…")
        else option("Open project…", scrollToCommand)
        if (discardCurrentWork) {
            waitText("Save this photo project, discard the unsaved changes, or cancel.")
            compose.onNode(hasText("Discard", substring = false) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        }
        waitText(name)
        compose.onNodeWithText(name, substring = false).performScrollTo().performClick()
        tap("Open project")
    }

    fun awaitRegular(predicate: (NativeRegularState) -> Boolean): NativeRegularState =
        awaitWork { it.regular?.takeIf(predicate) }

    fun awaitPro(predicate: (NativeProState) -> Boolean): NativeProState =
        awaitWork { state -> state.pro?.takeIf { state.mode == NativeWorkMode.PRO && predicate(it) } }

    fun awaitRegularWithOpeningEvidence(predicate: (NativeRegularState) -> Boolean): NativeRegularState {
        val sampledStatuses = linkedSetOf<String>()
        var nextSample = 0L
        val sampleStatus: () -> Unit = {
            val now = SystemClock.elapsedRealtime()
            if (now >= nextSample) {
                nextSample = now + 500
                runCatching { mountedPhotoStatuses() }.onSuccess { sampledStatuses.addAll(it) }
            }
        }
        try {
            return awaitWork(onPoll = sampleStatus) { it.regular?.takeIf(predicate) }
        } catch (timeout: ComposeTimeoutException) {
            val finalMount = runCatching { mountedPhotoSummary() }
                .getOrElse { "unable to inspect mounted photo: ${it.message}" }
            val samples = sampledStatuses.take(12)
            Log.i("GzMountedNativeWork", "Photo acknowledgment timed out. Sampled status text=$samples. $finalMount")
            throw timeout
        }
    }

    private fun mountedPhotoStatuses(): List<String> {
        val exactLabels = setOf(
            "Opening photo…",
            "Processing…",
            "Restoring work…",
            "Choose Options → New Photo to begin.",
            "Media opened",
            "Project restored",
            "There is not enough memory to open this photo.",
            "Could not open the work",
            "The previous editing session needs its source media before it can reopen.",
            "There is not enough memory to restore the previous editing session."
        )
        fun isPhotoStatus(text: String) = text in exactLabels ||
            text.startsWith("Could not open photo:") || text.contains("unsupported or unreadable")

        val statusNode = SemanticsMatcher("photo opening and restoration status") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { isPhotoStatus(it.text) }
        }
        return compose.onAllNodes(statusNode, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }.filter(::isPhotoStatus).map { it.take(160) }.distinct()
    }

    private fun mountedPhotoSummary(): String {
        val options = compose.onNodeWithTag("workspace-options")
        val enabledOptions = compose.onNode(hasTestTag("workspace-options") and isEnabled())
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        val headers = compose.onAllNodesWithTag("workspace-header").fetchSemanticsNodes().size
        return "Headers=$headers, Options visible=${options.isDisplayed()}, " +
            "enabled Options visible=${enabledOptions.isDisplayed()}, canvas visible=${canvas.isDisplayed()}, " +
            "mounted status text=${mountedPhotoStatuses()}"
    }

    private fun <T : Any> awaitWork(onPoll: (() -> Unit)? = null, select: (NativeWorkState) -> T?): T {
        var matched: T? = null
        try {
            compose.waitUntil(15_000) {
                val state = runBlocking {
                    val catalog = when (val result = store.recover()) {
                        is NativeWorkResult.Ok -> result.value
                        is NativeWorkResult.Failed -> error("Native work catalog could not be read: " + result.reason)
                    }
                    val ref = catalog.active?.ref ?: return@runBlocking null
                    when (val result = store.load(ref)) {
                        is NativeWorkResult.Ok -> result.value.state
                        is NativeWorkResult.Failed -> {
                            check(result.reason == NativeWorkFailure.STALE)
                            null // The editor published a newer exact revision after the catalog read.
                        }
                    }
                }
                matched = state?.let(select)
                if (matched == null) onPoll?.invoke()
                matched != null
            }
        } catch (failure: ComposeTimeoutException) {
            val dialogText = runCatching {
                compose.onAllNodes(hasAnyAncestor(isDialog()), useUnmergedTree = true)
                    .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.distinct().take(12).toString()
            }.getOrElse { "unable to inspect dialogs: ${it.message}" }
            Log.i("GzMountedNativeWork", "Native work not acknowledged. Dialogs: $dialogText")
            throw failure
        }
        return requireNotNull(matched)
    }

    fun assertLaunchCounts(dng: Int, ordinary: Int, destination: Int, tiff: Int = 0) {
        compose.runOnIdle {
            assertEquals(dng, pickers.dngLaunches)
            assertEquals(tiff, pickers.tiffLaunches)
            assertEquals(ordinary, pickers.ordinaryLaunches)
            assertEquals(destination, pickers.destinationLaunches)
        }
    }

    fun awaitRecreatedPrecisionPhoto(includeMountedEvidence: Boolean = false) {
        val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        val restoring = compose.onNodeWithText("Restoring work…", substring = false)
        val failures = listOf(
            "The previous editing session needs its source media before it can reopen.",
            "There is not enough memory to restore the previous editing session."
        )
        // Full-source validation and two precision previews precede ordinary menu interactions.
        // This bounds the mounted correctness witness; it is not a photo performance target.
        try {
            compose.waitUntil(45_000) {
                val failure = failures.firstOrNull { compose.onNodeWithText(it, substring = false).isDisplayed() }
                if (failure != null) throw AssertionError("Recreated precision editor failed to restore: $failure")
                options.isDisplayed() || canvas.isDisplayed()
            }
        } catch (timeout: ComposeTimeoutException) {
            val state = runCatching {
                if (includeMountedEvidence) mountedPhotoSummary()
                else "restoring=${restoring.isDisplayed()}, options=${options.isDisplayed()}, canvas=${canvas.isDisplayed()}"
            }.getOrElse { "unable to inspect recreated controls: ${it.message}" }
            timeout.addSuppressed(AssertionError("Recreated precision editor: $state"))
            throw timeout
        }
    }

    fun openMountedPhotoOption(label: String) {
        val options = compose.onNode(hasTestTag("workspace-options") and isEnabled())
        val canvas = compose.onNodeWithContentDescription("Photo editing canvas. Tap to hide or show tools.")
        val header = compose.onAllNodesWithTag("workspace-header")
        fun canReveal() = canvas.isDisplayed() && header.fetchSemanticsNodes().isEmpty()

        try {
            compose.waitUntil(15_000) { options.isDisplayed() || canReveal() }
            if (!options.isDisplayed()) {
                if (canReveal()) canvas.assertIsDisplayed().performClick()
                compose.waitUntil(15_000) { options.isDisplayed() }
            }
        } catch (timeout: ComposeTimeoutException) {
            val state = runCatching {
                val labels = listOf(
                    "Restoring work…",
                    "Choose Options → New Photo to begin.",
                    "Opening photo…",
                    "Project restored",
                    "The previous editing session needs its source media before it can reopen.",
                    "There is not enough memory to restore the previous editing session."
                ).filter { compose.onNodeWithText(it, substring = false).isDisplayed() }
                "Headers=${header.fetchSemanticsNodes().size}, enabled Options visible=${options.isDisplayed()}, " +
                    "canvas visible=${canvas.isDisplayed()}, visible restore notices=$labels"
            }.getOrElse { "Unable to inspect restored controls: ${it.message}" }
            timeout.addSuppressed(AssertionError("Waiting for Options to open $label. $state"))
            throw timeout
        }

        option(label, scrollToCommand = true)
    }

    private fun option(label: String, scrollToCommand: Boolean = false) {
        if (scrollToCommand) {
            compose.onNodeWithTag("workspace-options").assertIsDisplayed().assertIsEnabled()
                .performTouchInput { click(center) }
            waitText(label)
            val command = compose.onNodeWithText(label, substring = false)
            command.performScrollTo()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText(label, substring = false) and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            command.assertIsDisplayed().assertIsEnabled().performTouchInput { click(center) }
        } else {
            tap("Options")
            tap(label)
        }
    }

    private fun tap(label: String) {
        waitText(label)
        compose.onNodeWithText(label, substring = false).assertIsDisplayed().performClick()
    }

    fun waitText(label: String, substring: Boolean = false) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }
}

internal class RegularDngPickers : ActivityResultRegistryOwner {
    private data class PendingInput(val code: Int, val kind: RegularFixtureInput)
    private data class PendingBracket(val code: Int, val mimeTypes: List<*>)

    @Volatile private var input: PendingInput? = null
    @Volatile private var destinationCode: Int? = null
    @Volatile private var bracket: PendingBracket? = null
    @Volatile private var packageOriginalsCode: Int? = null
    @Volatile private var packageDestinationCode: Int? = null
    val packageDestinationReady get() = packageDestinationCode != null
    val bracketReady get() = bracket != null
    val inputReady get() = input != null
    val destinationReady get() = destinationCode != null
    var expectTiffDestination = false
    var expectOrdinaryDestination = false
    var expectHdrSdrDestination = false
    var expectHdrSdrJpegDestination = false

    var dngLaunches = 0
        private set
    var tiffLaunches = 0
        private set
    var ordinaryLaunches = 0
        private set
    var destinationLaunches = 0
        private set

    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?
        ) {
            when (contract) {
                is ActivityResultContracts.OpenDocument -> {
                    check(this@RegularDngPickers.input == null)
                    val mimeTypes = input as Array<*>
                    val kind = if (com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile.MIME in mimeTypes) {
                        assertEquals(listOf(com.greenezone.gzphotoeditor.editor.RegularPortablePhotoFile.MIME), mimeTypes.toList())
                        RegularFixtureInput.PHOTO_PACKAGE
                    } else if (mimeTypes.toList() == listOf("image/png")) {
                        RegularFixtureInput.HDR_PQ
                    } else if (mimeTypes.toList() == listOf("image/*", "application/octet-stream")) {
                        RegularFixtureInput.PACKAGE_ORIGINAL
                    } else if ("application/json" in mimeTypes) {
                        assertEquals(listOf("application/json", "text/plain", "application/octet-stream"), mimeTypes.toList())
                        RegularFixtureInput.LENS_CALIBRATION
                    } else if ("image/x-adobe-dng" in mimeTypes || "image/dng" in mimeTypes) {
                        dngLaunches++
                        RegularFixtureInput.DNG
                    } else if ("image/x-canon-cr2" in mimeTypes) {
                        assertEquals(listOf("image/x-canon-cr2", "image/cr2", "application/octet-stream"), mimeTypes.toList())
                        RegularFixtureInput.CR2
                    } else if ("image/x-sony-arw" in mimeTypes) {
                        assertEquals(listOf("image/x-sony-arw", "image/arw", "application/octet-stream"), mimeTypes.toList())
                        RegularFixtureInput.ARW
                    } else if ("image/x-nikon-nef" in mimeTypes) {
                        assertEquals(listOf("image/x-nikon-nef", "image/nef", "application/octet-stream"), mimeTypes.toList())
                        RegularFixtureInput.NEF
                    } else {
                        assertTrue("image/tiff" in mimeTypes)
                        tiffLaunches++
                        RegularFixtureInput.TIFF
                    }
                    this@RegularDngPickers.input = PendingInput(requestCode, kind)
                }
                is ActivityResultContracts.OpenMultipleDocuments -> {
                    val types = (input as Array<*>).toList()
                    if (types == listOf("image/*", "application/octet-stream")) {
                        check(packageOriginalsCode == null)
                        packageOriginalsCode = requestCode
                    } else {
                        check(bracket == null)
                        bracket = PendingBracket(requestCode, types)
                    }
                }
                is ActivityResultContracts.CreateDocument -> {
                    assertEquals("GZEditorPro_Photo.gzphotopack", input)
                    check(packageDestinationCode == null)
                    packageDestinationCode = requestCode
                }
                is ActivityResultContracts.PickVisualMedia -> {
                    check(this@RegularDngPickers.input == null)
                    ordinaryLaunches++
                    this@RegularDngPickers.input = PendingInput(requestCode, RegularFixtureInput.ORDINARY)
                }
                is ActivityResultContracts.StartActivityForResult -> {
                    val intent = input as Intent
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                    assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
                    val expectedMime = when {
                        expectHdrSdrJpegDestination -> "image/jpeg"
                        expectTiffDestination -> "image/tiff"
                        else -> "image/png"
                    }
                    val extension = when {
                        expectHdrSdrJpegDestination -> "jpg"
                        expectTiffDestination && expectOrdinaryDestination -> "tiff"
                        expectTiffDestination -> "tif"
                        else -> "png"
                    }
                    assertEquals(expectedMime, intent.type)
                    val stem = when {
                        expectHdrSdrDestination || expectHdrSdrJpegDestination -> "GZEditorPro_HDR_to_SDR"
                        expectOrdinaryDestination -> "GZEditorPro_Edit"
                        else -> "GZEditorPro_16bit"
                    }
                    assertEquals("$stem.$extension", intent.getStringExtra(Intent.EXTRA_TITLE))
                    expectTiffDestination = false
                    expectOrdinaryDestination = false
                    expectHdrSdrDestination = false
                    expectHdrSdrJpegDestination = false
                    check(destinationCode == null)
                    destinationLaunches++
                    destinationCode = requestCode
                }
                else -> error("Unexpected activity result contract: " + contract.javaClass.name)
            }
        }
    }

    fun deliverInput(uri: Uri?, kind: RegularFixtureInput): Boolean {
        val launch = requireNotNull(input)
        assertEquals(kind, launch.kind)
        input = null
        val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        val data = uri?.let { Intent().setData(it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return activityResultRegistry.dispatchResult(launch.code, result, data)
    }

    val packageOriginalsReady get() = packageOriginalsCode != null

    fun deliverPackageOriginals(photos: List<Uri>) {
        val code = requireNotNull(packageOriginalsCode)
        packageOriginalsCode = null
        if (photos.isEmpty()) {
            activityResultRegistry.dispatchResult(code, Activity.RESULT_CANCELED, null)
            return
        }
        val clip = ClipData.newRawUri("Original photos", photos.first())
        photos.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().apply {
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    fun deliverBracket(photos: List<Uri>, includeTiff: Boolean = false) {
        val launch = requireNotNull(bracket)
        val expected = if (includeTiff) listOf("image/png", "image/tiff", "image/x-tiff") else listOf("image/png")
        assertEquals(expected, launch.mimeTypes)
        bracket = null
        val clip = ClipData.newRawUri("Exposure bracket", photos.first())
        photos.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        activityResultRegistry.dispatchResult(launch.code, Activity.RESULT_OK,
            Intent().apply {
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
    }

    fun deliverPackageDestination(uri: Uri) {
        val code = checkNotNull(packageDestinationCode)
        packageDestinationCode = null
        activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))
    }

    fun deliverDestination(uri: Uri) {
        val code = requireNotNull(destinationCode)
        destinationCode = null
        check(activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, Intent().setData(uri))) {
            "The fixture's export destination result was not accepted"
        }
    }
}
