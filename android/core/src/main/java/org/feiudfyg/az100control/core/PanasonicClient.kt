// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.zip.CRC32
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

data class UpdatePackage(
    val kind: UpdateKind,
    val fileName: String,
    val url: String,
    val userAgent: String,
    val size: Long,
    val crc32: String,
    val headerSha256: String,
    val fileSha256: String,
)

enum class UpdateKind(val displayName: String) {
    FIRMWARE_103("Firmware 1.030"),
    FIRMWARE_104("Firmware 1.040"),
    VOICE_JA("Japanese voice guidance"),
}

object PanasonicClient {
    private const val DOWNLOAD = "https://appsdmfdl.svrpf.jp"
    private val allowedHosts = setOf("appsdmfdl.svrpf.jp", "appsdmvchk.svrpf.jp")

    val firmware103 = UpdatePackage(
        kind = UpdateKind.FIRMWARE_103,
        fileName = "EAH-AZ100_SW1.030_market_release.bin",
        url = "$DOWNLOAD/dl/EAH-AZ100/BT_00103000/EAH-AZ100_SW1.030_market_release.bin",
        userAgent = "EAH-AZ100 BT_00103000",
        size = 2_194_640,
        crc32 = "245b7819",
        headerSha256 = "5b9108fdcbe345a11df4fb46d74a41ed2a935f7a03a6caf0fa127c296c2c44cf",
        fileSha256 = "794901209e56f9ec55504ba6da0518f26a7b663608d32d36f0b79d2bd0baaa39",
    )

    val firmware104 = UpdatePackage(
        kind = UpdateKind.FIRMWARE_104,
        fileName = "EAH-AZ100_SW1.040_market_release.bin",
        url = "$DOWNLOAD/dl/EAH-AZ100/BT_00104000/EAH-AZ100_SW1.040_market_release.bin",
        userAgent = "EAH-AZ100 BT_00104000",
        size = 2_195_232,
        crc32 = "2be1eadc",
        headerSha256 = "59590aba8975a42fcfe4dfa071ee53c4b1b5091d833184a1059e37c414f2c655",
        fileSha256 = "e89e4880849d2d93d028642c7d364567ae64f4603e2b31c831be5cd81157f583",
    )

    val voiceJa = UpdatePackage(
        kind = UpdateKind.VOICE_JA,
        fileName = "VoiceGuidance_AZ100_JA_01.00.bin",
        url = "$DOWNLOAD/dl/VG-AZ100/VG_00010000/VoiceGuidance_AZ100_JA_01.00.bin",
        userAgent = "VG-AZ100 VG_0000000000",
        size = 467_056,
        crc32 = "d3755a22",
        headerSha256 = "444605db7eb6ac0ac9bd065618367d2c68c581d7da312c10d8c2573d4ad75ab6",
        fileSha256 = "124aec11fc292d780ac772a855e9e3dfb0202d6ad612c2359274cc57f60b4fee",
    )

    fun localFile(context: Context, packageInfo: UpdatePackage): File =
        File(File(context.filesDir, "updates"), packageInfo.fileName)

    fun download(
        context: Context,
        packageInfo: UpdatePackage,
        progress: (Long, Long) -> Unit,
    ): File {
        val user = BuildConfig.FOTA_USER
        val password = BuildConfig.FOTA_PASSWORD
        check(user.isNotBlank() && password.isNotBlank()) {
            "FOTA credentials are missing from local.properties"
        }

        val first = open(context, packageInfo.url, packageInfo.userAgent, null)
        var response = first.responseCode
        if (response == HttpURLConnection.HTTP_UNAUTHORIZED) {
            val challenge = first.getHeaderField("WWW-Authenticate")
            runCatching { first.errorStream?.close() }
            first.disconnect()
            val authorization = digest(challenge, user, password, packageInfo.url)
                ?: error("Server did not provide a Digest challenge")
            val second = open(context, packageInfo.url, packageInfo.userAgent, authorization)
            response = second.responseCode
            check(response == HttpURLConnection.HTTP_OK) {
                "Download failed: HTTP $response"
            }
            return readAndVerify(context, second, packageInfo, progress).also {
                second.disconnect()
            }
        }

        check(response == HttpURLConnection.HTTP_OK) { "Download failed: HTTP $response" }
        return readAndVerify(context, first, packageInfo, progress).also {
            first.disconnect()
        }
    }

    fun verify(file: File, packageInfo: UpdatePackage) {
        val data = file.readBytes()
        check(data.size.toLong() == packageInfo.size) { "Unexpected file size" }
        check(sha256(data.copyOfRange(0x100, data.size)).contentEquals(data.copyOfRange(0, 32))) {
            "Firmware header SHA-256 mismatch"
        }
        check(hex(sha256(data.copyOfRange(0x100, data.size))) == packageInfo.headerSha256) {
            "Firmware payload SHA-256 mismatch"
        }
        val crc = CRC32().apply { update(data) }.value
        check("%08x".format(crc) == packageInfo.crc32) { "Firmware CRC32 mismatch" }
        check(hex(sha256(data)) == packageInfo.fileSha256) { "Firmware file SHA-256 mismatch" }
    }

    private fun readAndVerify(
        context: Context,
        connection: HttpsURLConnection,
        packageInfo: UpdatePackage,
        progress: (Long, Long) -> Unit,
    ): File {
        val total = connection.contentLengthLong.takeIf { it > 0 } ?: packageInfo.size
        val out = ByteArrayOutputStream(total.toInt())
        val buffer = ByteArray(64 * 1024)
        var readTotal = 0L
        connection.inputStream.use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
                readTotal += count
                progress(readTotal, total)
            }
        }
        val data = out.toByteArray()
        check(data.size.toLong() == packageInfo.size) { "Unexpected file size" }
        check(sha256(data.copyOfRange(0x100, data.size)).contentEquals(data.copyOfRange(0, 32))) {
            "Firmware header SHA-256 mismatch"
        }
        check(hex(sha256(data.copyOfRange(0x100, data.size))) == packageInfo.headerSha256) {
            "Firmware payload SHA-256 mismatch"
        }
        val crc = CRC32().apply { update(data) }.value
        check("%08x".format(crc) == packageInfo.crc32) { "Firmware CRC32 mismatch" }
        check(hex(sha256(data)) == packageInfo.fileSha256) { "Firmware file SHA-256 mismatch" }
        val file = localFile(context, packageInfo)
        file.parentFile?.mkdirs()
        file.writeBytes(data)
        return file
    }

    private fun open(
        context: Context,
        url: String,
        userAgent: String,
        authorization: String?,
    ): HttpsURLConnection {
        val connection = URL(url).openConnection() as HttpsURLConnection
        connection.sslSocketFactory = sslContext(context).socketFactory
        connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> host in allowedHosts }
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("x-ID", "FFFFFFFFFFFF")
        if (authorization != null) {
            connection.setRequestProperty("Authorization", authorization)
        }
        return connection
    }

    private fun sslContext(context: Context): SSLContext {
        val certificateFactory = CertificateFactory.getInstance("X.509")
        val certificate = certificateFactory.generateCertificate(
            context.assets.open("sdmcacert.pem")
        )
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("panasonic", certificate)
        }
        val trustManagerFactory = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        ).apply { init(keyStore) }
        return SSLContext.getInstance("TLS").apply {
            init(null, trustManagerFactory.trustManagers, SecureRandom())
        }
    }

    private fun digest(
        challenge: String?,
        user: String,
        password: String,
        url: String,
    ): String? {
        if (challenge == null || !challenge.startsWith("Digest", true)) return null
        val values = Regex("(\\w+)=\"([^\"]*)\"|(\\w+)=([^,]+)")
            .findAll(challenge)
            .mapNotNull { match ->
                val key = match.groups[1]?.value ?: match.groups[3]?.value ?: return@mapNotNull null
                val value = match.groups[2]?.value ?: match.groups[4]?.value ?: return@mapNotNull null
                key.lowercase() to value.trim()
            }
            .toMap()
        val realm = values["realm"] ?: return null
        val nonce = values["nonce"] ?: return null
        val qop = values["qop"]?.split(',')?.firstOrNull()?.trim()
        val uri = URL(url).let { it.path + (it.query?.let { query -> "?$query" } ?: "") }
        val ha1 = md5("$user:$realm:$password")
        val ha2 = md5("GET:$uri")
        val cnonce = "az100control"
        val nc = "00000001"
        val response = if (qop.isNullOrBlank()) {
            md5("$ha1:$nonce:$ha2")
        } else {
            md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        }
        val fields = mutableListOf(
            "username=\"$user\"",
            "realm=\"$realm\"",
            "nonce=\"$nonce\"",
            "uri=\"$uri\"",
            "response=\"$response\"",
            "algorithm=MD5",
        )
        values["opaque"]?.let { fields.add("opaque=\"$it\"") }
        if (!qop.isNullOrBlank()) {
            fields.add("qop=$qop")
            fields.add("nc=$nc")
            fields.add("cnonce=\"$cnonce\"")
        }
        return "Digest " + fields.joinToString(", ")
    }

    private fun md5(value: String): String =
        MessageDigest.getInstance("MD5").digest(value.toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    private fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    private fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(it) }
}
