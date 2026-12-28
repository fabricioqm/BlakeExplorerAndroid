package dev.androidstorage.explorer.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.Os
import androidx.annotation.StringRes
import dev.androidstorage.explorer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One thing known about a file, ready to show. [mono]: a path, code or number meant to be copied. */
data class Fact(val label: String, val value: String, val mono: Boolean = false, val warning: Boolean = false)

data class FactGroup(val title: String, val facts: List<Fact>)

/** Fingerprints of a file's contents, to check that it hasn't changed or compare it with a published one. */
data class Checksums(val md5: String, val sha1: String, val sha256: String)

/**
 * Everything the phone itself can tell about a file: type and real contents, dates, where it came
 * from, and what is inside (photo, video, song, app, archive, document or text). Read on the phone
 * only: nothing is looked up anywhere else.
 */
object FileInspector {

    /** [folder]: a folder's size and contents once walked; null while that is still going on. */
    suspend fun inspect(ctx: Context, item: FileItem, folder: FileDetails?): List<FactGroup> = withContext(Dispatchers.IO) {
        val file = File(item.path)
        val stat = runCatching { Os.lstat(item.path) }.getOrNull()
        val readable = !item.isDir && item.canRead
        val head = if (readable) readHead(file) else null
        val sniffed = head?.let { sniff(it, item.size) }
        val zip = if (sniffed?.zip == true) readZip(file) else null
        val store = if (item.path.startsWith("/storage/")) mediaStore(ctx, item.path) else null
        val isImage = item.kind == FileKind.IMAGE || sniffed?.kind == FileKind.IMAGE
        val isMedia = item.kind == FileKind.VIDEO || item.kind == FileKind.AUDIO ||
            sniffed?.kind == FileKind.VIDEO || sniffed?.kind == FileKind.AUDIO
        val exif = if (readable && isImage) readExif(item.path) else null
        val media = if (readable && isMedia) readMedia(item.path) else null
        ensureActive()

        val groups = mutableListOf<FactGroup?>()

        groups += Group(ctx, R.string.section_general).apply {
            add(R.string.name, item.name)
            add(R.string.info_parent, item.parent, mono = true)
            add(R.string.section_storage, storageName(ctx, file))
            add(R.string.type, typeText(ctx, item))
            if (!item.isDir) add(R.string.info_mime, item.mime ?: store?.mime, mono = true)
            sniffed?.let { s ->
                val name = zip?.format?.let { ctx.getString(it) } ?: s.name ?: ctx.getString(s.res)
                val mismatch = s.mismatch(item)
                add(
                    R.string.info_real_type,
                    if (mismatch) ctx.getString(R.string.info_real_mismatch, name, item.extension) else name,
                    warning = mismatch,
                )
            }
            if (item.isDir) {
                add(
                    R.string.size,
                    when {
                        folder == null -> ctx.getString(R.string.calculating)
                        folder.partial -> ctx.getString(R.string.size_partial, sizeWithBytes(ctx, folder.bytes))
                        else -> sizeWithBytes(ctx, folder.bytes)
                    },
                )
                add(
                    R.string.contents,
                    folder?.let { ctx.getString(R.string.contents_value, it.files, it.dirs) } ?: ctx.getString(R.string.calculating),
                )
            } else {
                add(R.string.size, sizeWithBytes(ctx, item.size))
                stat?.let { add(R.string.info_on_disk, Fmt.size(it.st_blocks * 512)) }
            }
            if (item.isHidden) add(R.string.info_hidden, ctx.getString(R.string.info_hidden_value))
        }.build()

        groups += Group(ctx, R.string.info_dates).apply {
            if (item.modified > 0) add(R.string.modified, Fmt.date(item.modified))
            add(R.string.info_captured, (exif?.taken ?: media?.recorded ?: store?.taken)?.let(Fmt::date))
            add(R.string.info_added, store?.added?.let(Fmt::date))
        }.build()

        groups += Group(ctx, R.string.info_origin).apply {
            add(R.string.info_saved_by, store?.owner?.let { appName(ctx, it) })
            add(R.string.info_download_url, store?.downloadUri, mono = true)
            add(R.string.info_referer, store?.referer, mono = true)
            add(R.string.info_camera, exif?.camera)
            add(R.string.info_lens, exif?.lens)
            add(R.string.info_software, exif?.software)
            add(R.string.info_author, exif?.artist ?: media?.author)
            add(R.string.info_copyright, exif?.copyright)
            add(R.string.info_gps, exif?.location ?: media?.location, mono = true)
            if (isEmpty && !item.isDir) add(R.string.info_origin, ctx.getString(R.string.info_origin_unknown))
        }.build()

        if (isImage && readable) groups += imageGroup(ctx, item.path, exif)
        if (media != null) groups += mediaGroups(ctx, media)
        if (readable && item.kind == FileKind.APK && item.extension == "apk") groups += apkGroup(ctx, item.path)
        if (zip != null) groups += archiveGroup(ctx, zip)
        if (readable && sniffed?.kind == FileKind.PDF) groups += pdfGroup(ctx, file, head)
        val textual = sniffed?.kind == FileKind.TEXT || sniffed?.kind == FileKind.CODE
        if (readable && head != null && textual && item.size <= MAX_TEXT_SCAN) groups += textGroup(ctx, file, head)

        groups += Group(ctx, R.string.info_system).apply {
            add(R.string.path, item.path, mono = true)
            stat?.let {
                add(R.string.permissions, Fmt.mode(it.st_mode), mono = true)
                add(R.string.owner, "${it.st_uid}:${it.st_gid}", mono = true)
                add(R.string.info_inode, it.st_ino.toString(), mono = true)
            }
            if (item.isSymlink) add(R.string.link_target, runCatching { Os.readlink(item.path) }.getOrNull(), mono = true)
            val yes = ctx.getString(R.string.yes)
            val no = ctx.getString(R.string.no)
            add(R.string.app_access, ctx.getString(R.string.app_access_value, if (item.canRead) yes else no, if (item.canWrite) yes else no))
            if (item.path.startsWith("/storage/")) {
                add(R.string.info_media_library, store?.let { ctx.getString(R.string.info_indexed, it.id) } ?: no)
            }
        }.build()

        groups.filterNotNull()
    }

    /** MD5, SHA-1 and SHA-256 in a single read. [onProgress]: 0..1, now and then. */
    suspend fun checksums(path: String, onProgress: (Float) -> Unit): Checksums = withContext(Dispatchers.IO) {
        val digests = listOf("MD5", "SHA-1", "SHA-256").map { MessageDigest.getInstance(it) }
        val file = File(path)
        val total = file.length().coerceAtLeast(1)
        var done = 0L
        var shown = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digests.forEach { it.update(buffer, 0, n) }
                done += n
                if (done - shown >= 4 * 1024 * 1024) {
                    shown = done
                    onProgress(done.toFloat() / total)
                }
            }
        }
        val (md5, sha1, sha2) = digests.map { it.digest().hex() }
        Checksums(md5, sha1, sha2)
    }

    // ---------- Groups by contents ----------

    private fun imageGroup(ctx: Context, path: String, exif: Exif?): FactGroup? = Group(ctx, R.string.info_image).apply {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val mp = bounds.outWidth.toLong() * bounds.outHeight / 1_000_000.0
            add(R.string.info_dimensions, ctx.getString(R.string.info_dimensions_value, bounds.outWidth, bounds.outHeight, number(mp, 1)))
        }
        if (exif != null) {
            val turned = listOfNotNull(
                exif.rotation.takeIf { it != 0 }?.let { ctx.getString(R.string.info_rotated, it) },
                if (exif.mirrored) ctx.getString(R.string.info_mirrored) else null,
            )
            add(R.string.info_orientation, turned.joinToString(" · "))
            add(R.string.info_aperture, exif.aperture?.let { "f/" + number(it, 1) })
            add(R.string.info_exposure, exif.exposure?.let { if (it < 1) "1/${(1 / it).roundToInt()} s" else number(it, 1) + " s" })
            add(R.string.info_iso, exif.iso?.let { "ISO $it" })
            add(
                R.string.info_focal,
                exif.focal?.let { mm ->
                    val shown = number(mm, 1) + " mm"
                    exif.focal35?.let { ctx.getString(R.string.info_focal_35, shown, it) } ?: shown
                },
            )
            add(R.string.info_flash, exif.flash?.let { ctx.getString(if (it) R.string.info_flash_fired else R.string.info_flash_off) })
        }
    }.build()

    private fun mediaGroups(ctx: Context, m: Media): List<FactGroup?> {
        val video = if (m.videoTracks == 0) null else Group(ctx, R.string.info_video).apply {
            add(R.string.duration, m.durationMs?.let(Fmt::duration))
            if (m.width != null && m.height != null) {
                // As it is seen: a phone video filmed upright is stored on its side and turned when played.
                val upright = m.rotation == 90 || m.rotation == 270
                val w = if (upright) m.height else m.width
                val h = if (upright) m.width else m.height
                val name = when (minOf(w, h)) {
                    in 2160..Int.MAX_VALUE -> "4K"
                    in 1440..2159 -> "1440p"
                    in 1080..1439 -> "1080p"
                    in 720..1079 -> "720p"
                    in 480..719 -> "480p"
                    else -> null
                }
                add(R.string.info_resolution, "$w × $h" + (name?.let { " · $it" } ?: ""))
            }
            add(R.string.info_fps, m.fps?.let { ctx.getString(R.string.info_fps_value, number(it, 2)) })
            add(R.string.info_bitrate, m.bitrate?.let(::bitrate))
            add(R.string.info_codec, m.videoCodec)
            add(R.string.info_hdr, m.hdr)
            add(R.string.info_rotation, m.rotation?.takeIf { it != 0 }?.let { "$it°" })
            if (m.audioTracks > 1 || m.subtitleTracks > 0) {
                add(R.string.info_tracks, ctx.getString(R.string.info_tracks_value, m.videoTracks, m.audioTracks, m.subtitleTracks))
            }
        }.build()
        val audio = if (m.audioTracks == 0) null else Group(ctx, R.string.info_audio).apply {
            if (m.videoTracks == 0) {
                add(R.string.duration, m.durationMs?.let(Fmt::duration))
                add(R.string.info_bitrate, (m.bitrate ?: m.audioBitrate)?.let(::bitrate))
            }
            add(R.string.info_codec, m.audioCodec)
            add(R.string.info_sample_rate, m.sampleRate?.let { number(it / 1000.0, 1) + " kHz" })
            add(
                R.string.info_channels,
                m.channels?.let {
                    when (it) {
                        1 -> ctx.getString(R.string.info_mono)
                        2 -> ctx.getString(R.string.info_stereo)
                        6 -> "5.1"
                        8 -> "7.1"
                        else -> ctx.getString(R.string.info_channels_n, it)
                    }
                },
            )
            add(R.string.info_bit_depth, m.bitsPerSample?.let { ctx.getString(R.string.info_bits_value, it) })
        }.build()
        val tags = Group(ctx, R.string.info_tags).apply {
            add(R.string.tag_title, m.title)
            add(R.string.tag_artist, m.artist)
            add(R.string.tag_album, m.album)
            add(R.string.tag_album_artist, m.albumArtist)
            add(R.string.tag_year, m.year)
            add(R.string.tag_genre, m.genre)
            add(R.string.tag_track, m.track)
            add(R.string.tag_composer, m.composer)
        }.build()
        return listOf(video, audio, tags)
    }

    private fun apkGroup(ctx: Context, path: String): FactGroup? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(path, flags)
            }
        }.getOrNull() ?: return null
        val app = info.applicationInfo?.apply {
            // Needed to read the name and icon from a file that is not installed.
            sourceDir = path
            publicSourceDir = path
        }
        val permissions = info.requestedPermissions.orEmpty().toList()
        val signer = runCatching {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }?.firstOrNull()
        }.getOrNull()
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        return Group(ctx, R.string.info_app).apply {
            add(R.string.info_app_name, runCatching { app?.loadLabel(pm)?.toString() }.getOrNull())
            add(R.string.info_package, info.packageName, mono = true)
            add(R.string.version, listOfNotNull(info.versionName, "(${info.longVersionCode})").joinToString(" "))
            add(R.string.info_min_android, app?.minSdkVersion?.let { androidName(ctx, it) })
            add(R.string.info_target_android, app?.targetSdkVersion?.let { androidName(ctx, it) })
            add(
                R.string.info_uses_internet,
                ctx.getString(if ("android.permission.INTERNET" in permissions) R.string.yes else R.string.no),
            )
            if (permissions.isNotEmpty()) {
                add(
                    ctx.getString(R.string.info_permissions_n, permissions.size),
                    permissions.sorted().joinToString("\n") { it.removePrefix("android.permission.") },
                    mono = true,
                )
            }
            add(R.string.info_signature, signer?.toByteArray()?.let { sha256(it).chunked(2).joinToString(":").uppercase() }, mono = true)
            add(R.string.info_installed, installed?.let { listOfNotNull(it.versionName, "(${it.longVersionCode})").joinToString(" ") })
        }.build()
    }

    private fun archiveGroup(ctx: Context, zip: ZipStats): FactGroup? = Group(ctx, R.string.info_archive).apply {
        add(R.string.contents, ctx.getString(R.string.contents_value, zip.files, zip.dirs))
        add(R.string.info_unpacked, sizeWithBytes(ctx, zip.unpacked))
        if (zip.unpacked > 0 && zip.packed in 1 until zip.unpacked) {
            add(R.string.info_saving, "${((1 - zip.packed.toDouble() / zip.unpacked) * 100).roundToInt()} %")
        }
    }.build()

    private fun pdfGroup(ctx: Context, file: File, head: ByteArray?): FactGroup? = Group(ctx, R.string.info_document).apply {
        val pages = runCatching {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(fd)
            } catch (e: Exception) {
                fd.close()
                throw e
            }
            renderer.use { it.pageCount }
        }
        add(
            R.string.info_pages,
            pages.getOrNull()?.toString()
                ?: if (pages.exceptionOrNull() is SecurityException) ctx.getString(R.string.info_pdf_locked) else null,
        )
        // "%PDF-1.7" at the very start.
        add(R.string.info_pdf_version, head?.let { String(it, 0, minOf(it.size, 16), Charsets.ISO_8859_1) }
            ?.let { Regex("^%PDF-(\\d\\.\\d)").find(it)?.groupValues?.get(1) })
    }.build()

    private fun textGroup(ctx: Context, file: File, head: ByteArray): FactGroup? {
        var lf = 0L
        var crlf = 0L
        var cr = 0L
        var ascii = true
        var utf8 = true
        var pending = 0
        var previous = -1
        runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val b = buffer[i].toInt() and 0xFF
                        when (b) {
                            0x0A -> if (previous == 0x0D) crlf++ else lf++
                            else -> if (previous == 0x0D) cr++
                        }
                        if (b >= 0x80) ascii = false
                        // UTF-8 check: lead bytes say how many continuation bytes (10xxxxxx) follow.
                        if (pending > 0) {
                            if (b and 0xC0 != 0x80) utf8 = false
                            pending--
                        } else when {
                            b < 0x80 -> Unit
                            b shr 5 == 0x6 -> pending = 1
                            b shr 4 == 0xE -> pending = 2
                            b shr 3 == 0x1E -> pending = 3
                            else -> utf8 = false
                        }
                        previous = b
                    }
                }
            }
        }.onFailure { return null }
        // A last line without a line break still counts; a file ending in CR closes its line there.
        if (previous == 0x0D) cr++
        val lines = lf + crlf + cr + if (previous != -1 && previous != 0x0A && previous != 0x0D) 1 else 0
        val utf16 = head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() ||
            head.size >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()
        val encoding = when {
            head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() -> "UTF-16 LE"
            head.size >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte() -> "UTF-16 BE"
            head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte() ->
                ctx.getString(R.string.info_utf8_bom)
            ascii -> "ASCII"
            utf8 -> "UTF-8"
            else -> ctx.getString(R.string.info_encoding_other)
        }
        val endings = listOf(lf to "LF (Unix, Android)", crlf to "CRLF (Windows)", cr to "CR").filter { it.first > 0 }
        return Group(ctx, R.string.info_text).apply {
            add(R.string.info_lines, NumberFormat.getIntegerInstance().format(lines))
            add(R.string.info_encoding, encoding)
            // In UTF-16 every character takes two bytes: counting bytes would not tell the line breaks.
            if (!utf16) {
                add(R.string.info_newlines, endings.singleOrNull()?.second ?: if (endings.size > 1) ctx.getString(R.string.info_newlines_mixed) else null)
            }
        }.build()
    }

    // ---------- Reading ----------

    private const val MAX_TEXT_SCAN = 64L * 1024 * 1024

    private fun readHead(file: File): ByteArray? = runCatching {
        file.inputStream().use { input ->
            val buffer = ByteArray(512)
            var n = 0
            while (n < buffer.size) {
                val r = input.read(buffer, n, buffer.size - n)
                if (r < 0) break
                n += r
            }
            buffer.copyOf(n)
        }
    }.getOrNull()

    /** What the file really holds, told by its first bytes. [zip]: a ZIP container, whose entries tell more. */
    private class Sniffed(
        val name: String? = null,
        @StringRes val res: Int = 0,
        val kind: FileKind? = null,
        val zip: Boolean = false,
        val program: Boolean = false,
    )

    /** True when these bytes are found at [offset]. */
    private fun ByteArray.at(offset: Int, vararg bytes: Int): Boolean =
        size >= offset + bytes.size && bytes.indices.all { (this[offset + it].toInt() and 0xFF) == bytes[it] }

    private fun ByteArray.at(offset: Int, text: String): Boolean = at(offset, *IntArray(text.length) { text[it].code })

    private fun sniff(b: ByteArray, size: Long): Sniffed? = with(b) {
        if (size == 0L) return Sniffed(res = R.string.info_empty)
        val b0 = if (b.isNotEmpty()) b[0].toInt() and 0xFF else -1
        val b1 = if (b.size > 1) b[1].toInt() and 0xFF else -1
        when {
            at(0, 0xFF, 0xD8, 0xFF) -> Sniffed("JPEG", kind = FileKind.IMAGE)
            at(0, 0x89, 0x50, 0x4E, 0x47) -> Sniffed("PNG", kind = FileKind.IMAGE)
            at(0, "GIF8") -> Sniffed("GIF", kind = FileKind.IMAGE)
            at(0, "RIFF") && at(8, "WEBP") -> Sniffed("WebP", kind = FileKind.IMAGE)
            at(0, "RIFF") && at(8, "WAVE") -> Sniffed("WAV", kind = FileKind.AUDIO)
            at(0, "RIFF") && at(8, "AVI ") -> Sniffed("AVI", kind = FileKind.VIDEO)
            at(0, "II*") || at(0, 0x4D, 0x4D, 0x00, 0x2A) -> Sniffed("TIFF / RAW", kind = FileKind.IMAGE)
            at(0, "8BPS") -> Sniffed("Photoshop (PSD)", kind = FileKind.IMAGE)
            at(4, "ftyp") -> ftyp(String(b, 8, minOf(4, b.size - 8).coerceAtLeast(0), Charsets.ISO_8859_1))
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> Sniffed("Matroska / WebM", kind = FileKind.VIDEO)
            at(0, "FLV") -> Sniffed("FLV", kind = FileKind.VIDEO)
            at(0, 0x30, 0x26, 0xB2, 0x75) -> Sniffed("Windows Media (ASF)", kind = FileKind.VIDEO)
            b0 == 0x47 && b.size > 188 && (b[188].toInt() and 0xFF) == 0x47 -> Sniffed("MPEG-TS", kind = FileKind.VIDEO)
            at(0, "OggS") -> Sniffed("Ogg", kind = FileKind.AUDIO)
            at(0, "fLaC") -> Sniffed("FLAC", kind = FileKind.AUDIO)
            at(0, "ID3") -> Sniffed("MP3", kind = FileKind.AUDIO)
            at(0, "#!AMR") -> Sniffed("AMR", kind = FileKind.AUDIO)
            at(0, "MThd") -> Sniffed("MIDI", kind = FileKind.AUDIO)
            b0 == 0xFF && b1 and 0xF6 == 0xF0 -> Sniffed("AAC (ADTS)", kind = FileKind.AUDIO)
            b0 == 0xFF && b1 and 0xE0 == 0xE0 && b1 and 0x06 != 0 -> Sniffed("MP3", kind = FileKind.AUDIO)
            at(0, "%PDF") -> Sniffed("PDF", kind = FileKind.PDF)
            at(0, "PK") && (at(2, 3, 4) || at(2, 5, 6) || at(2, 7, 8)) -> Sniffed("ZIP", kind = FileKind.ARCHIVE, zip = true)
            at(0, "Rar!") -> Sniffed("RAR", kind = FileKind.ARCHIVE)
            at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> Sniffed("7z", kind = FileKind.ARCHIVE)
            at(0, 0x1F, 0x8B) -> Sniffed("GZIP", kind = FileKind.ARCHIVE)
            at(0, "BZh") -> Sniffed("BZIP2", kind = FileKind.ARCHIVE)
            at(0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> Sniffed("XZ", kind = FileKind.ARCHIVE)
            at(0, 0x28, 0xB5, 0x2F, 0xFD) -> Sniffed("Zstandard", kind = FileKind.ARCHIVE)
            at(257, "ustar") -> Sniffed("TAR", kind = FileKind.ARCHIVE)
            at(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> Sniffed("Microsoft Office 97–2003", kind = FileKind.DOCUMENT)
            at(0, "{\\rtf") -> Sniffed("RTF", kind = FileKind.DOCUMENT)
            at(0, "SQLite format 3") -> Sniffed(res = R.string.info_sqlite)
            at(0, 0x7F, 0x45, 0x4C, 0x46) -> Sniffed(res = R.string.info_elf, program = true)
            at(0, "MZ") -> Sniffed(res = R.string.info_windows_exe, program = true)
            at(0, "dex\n") -> Sniffed("DEX (Android)", program = true)
            else -> sniffText(b)
        }
    }

    private fun ftyp(brand: String): Sniffed = when {
        brand in setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1") -> Sniffed("HEIF / HEIC", kind = FileKind.IMAGE)
        brand == "avif" || brand == "avis" -> Sniffed("AVIF", kind = FileKind.IMAGE)
        brand == "crx " -> Sniffed("Canon RAW (CR3)", kind = FileKind.IMAGE)
        brand == "qt  " -> Sniffed("QuickTime (MOV)", kind = FileKind.VIDEO)
        brand.startsWith("M4A") || brand == "M4B " -> Sniffed("MPEG-4 Audio (M4A)", kind = FileKind.AUDIO)
        brand.startsWith("3g") -> Sniffed("3GP", kind = FileKind.VIDEO)
        else -> Sniffed("MPEG-4 (MP4)", kind = FileKind.VIDEO)
    }

    private fun sniffText(b: ByteArray): Sniffed? {
        val utf16 = b.size >= 2 && (b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() || b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())
        if (utf16) return Sniffed(res = R.string.info_plain_text, kind = FileKind.TEXT)
        if (b.any { it == 0.toByte() }) return null
        // Control characters other than tab, line breaks, form feed and escape: not text.
        val odd = b.count { val c = it.toInt() and 0xFF; c < 0x20 && c !in setOf(0x09, 0x0A, 0x0C, 0x0D, 0x1B) }
        if (odd > b.size / 50) return null
        val start = String(b, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase(Locale.ROOT)
        return when {
            start.startsWith("<!doctype html") || start.startsWith("<html") -> Sniffed(res = R.string.info_html, kind = FileKind.CODE)
            start.startsWith("<svg") || start.startsWith("<?xml") && "<svg" in start -> Sniffed("SVG", kind = FileKind.IMAGE)
            start.startsWith("<?xml") -> Sniffed("XML", kind = FileKind.CODE)
            else -> Sniffed(res = R.string.info_plain_text, kind = FileKind.TEXT)
        }
    }

    /** Extensions that mean more than one thing (.ts: video or TypeScript; .svg: a picture written as text). */
    private val AMBIGUOUS = setOf("ts", "svg")

    /** True when the contents are not what the extension says, e.g. a "photo" that is really a program. */
    private fun Sniffed.mismatch(item: FileItem): Boolean {
        val k = item.kind
        if (item.extension.isEmpty() || item.extension in AMBIGUOUS || k == FileKind.OTHER) return false
        if (program) return true
        return when (kind) {
            null, k -> false
            FileKind.IMAGE -> k != FileKind.IMAGE
            FileKind.VIDEO, FileKind.AUDIO -> k != FileKind.VIDEO && k != FileKind.AUDIO
            FileKind.ARCHIVE -> if (zip) k !in ZIP_KINDS else k != FileKind.ARCHIVE
            FileKind.DOCUMENT -> k !in OFFICE_KINDS
            FileKind.PDF -> true
            // Text where something binary was expected: often a failed download saved as a web page.
            FileKind.TEXT, FileKind.CODE -> k in BINARY_KINDS
            else -> false
        }
    }

    private val ZIP_KINDS = setOf(FileKind.APK, FileKind.ARCHIVE, FileKind.DOCUMENT, FileKind.SHEET, FileKind.SLIDES)
    private val OFFICE_KINDS = setOf(FileKind.DOCUMENT, FileKind.SHEET, FileKind.SLIDES)
    private val BINARY_KINDS = setOf(
        FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.APK, FileKind.ARCHIVE,
        FileKind.PDF, FileKind.SHEET, FileKind.SLIDES,
    )

    private class ZipStats(val files: Int, val dirs: Int, val packed: Long, val unpacked: Long, @StringRes val format: Int?)

    private fun readZip(file: File): ZipStats? = runCatching {
        ZipFile(file).use { zip ->
            var files = 0
            var dirs = 0
            var packed = 0L
            var unpacked = 0L
            var apks = false
            for (entry in zip.entries()) {
                if (entry.isDirectory) {
                    dirs++
                } else {
                    files++
                    if (entry.compressedSize > 0) packed += entry.compressedSize
                    if (entry.size > 0) unpacked += entry.size
                    if (entry.name.endsWith(".apk", ignoreCase = true)) apks = true
                }
            }
            fun has(name: String) = zip.getEntry(name) != null
            val format = when {
                has("AndroidManifest.xml") -> R.string.zip_apk
                apks -> R.string.zip_split_apks
                has("word/document.xml") -> R.string.zip_docx
                has("xl/workbook.xml") -> R.string.zip_xlsx
                has("ppt/presentation.xml") -> R.string.zip_pptx
                has("META-INF/container.xml") -> R.string.zip_epub
                has("content.xml") && has("mimetype") -> R.string.zip_odf
                has("META-INF/MANIFEST.MF") -> R.string.zip_jar
                else -> null
            }
            ZipStats(files, dirs, packed, unpacked, format)
        }
    }.getOrNull()

    private class StoreRow(
        val id: Long,
        val added: Long?,
        val taken: Long?,
        val owner: String?,
        val mime: String?,
        val downloadUri: String?,
        val referer: String?,
    )

    /** What Android's media library knows about the file: when it arrived, which app saved it, where it was downloaded from. */
    private fun mediaStore(ctx: Context, path: String): StoreRow? = runCatching {
        val resolver = ctx.contentResolver
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.IS_DOWNLOAD,
        )
        @Suppress("DEPRECATION")
        val byPath = "${MediaStore.MediaColumns.DATA} = ?"
        resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, byPath, arrayOf(path), null)?.use { c ->
            if (!c.moveToFirst()) return null
            val id = c.getLong(0)
            var download: String? = null
            var referer: String? = null
            if (c.getInt(5) == 1) runCatching {
                resolver.query(
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    arrayOf(MediaStore.DownloadColumns.DOWNLOAD_URI, MediaStore.DownloadColumns.REFERER_URI),
                    "${MediaStore.MediaColumns._ID} = ?",
                    arrayOf(id.toString()),
                    null,
                )?.use { d ->
                    if (d.moveToFirst()) {
                        download = d.getString(0)
                        referer = d.getString(1)
                    }
                }
            }
            StoreRow(
                id = id,
                added = c.getLong(1).takeIf { it > 0 }?.times(1000),
                taken = c.getLong(2).takeIf { it > 0 },
                owner = c.getString(3),
                mime = c.getString(4),
                downloadUri = download,
                referer = referer,
            )
        }
    }.getOrNull()

    private class Exif(
        val taken: Long?,
        val camera: String?,
        val lens: String?,
        val software: String?,
        val artist: String?,
        val copyright: String?,
        val location: String?,
        val aperture: Double?,
        val exposure: Double?,
        val iso: Int?,
        val focal: Double?,
        val focal35: Int?,
        val flash: Boolean?,
        val rotation: Int,
        val mirrored: Boolean,
    )

    private fun readExif(path: String): Exif? = runCatching {
        val e = ExifInterface(path)
        fun text(tag: String) = e.getAttribute(tag)?.trim()?.takeIf { it.isNotEmpty() }
        fun positive(tag: String) = e.getAttributeDouble(tag, 0.0).takeIf { it > 0 }
        val make = text(ExifInterface.TAG_MAKE)
        val model = text(ExifInterface.TAG_MODEL)
        val camera = when {
            model == null -> make
            make == null || model.startsWith(make, ignoreCase = true) -> model
            else -> "$make $model"
        }
        val taken = text(ExifInterface.TAG_DATETIME_ORIGINAL) ?: text(ExifInterface.TAG_DATETIME)
        val latLong = FloatArray(2).takeIf { e.getLatLong(it) }
        val orientation = e.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        Exif(
            taken = taken?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(it)?.time }.getOrNull() },
            camera = camera,
            lens = text("LensModel"),
            software = text(ExifInterface.TAG_SOFTWARE),
            artist = text(ExifInterface.TAG_ARTIST),
            copyright = text(ExifInterface.TAG_COPYRIGHT),
            location = latLong?.let { String.format(Locale.ROOT, "%.5f, %.5f", it[0], it[1]) },
            aperture = positive(ExifInterface.TAG_F_NUMBER),
            exposure = positive(ExifInterface.TAG_EXPOSURE_TIME),
            iso = e.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS, 0).takeIf { it > 0 },
            focal = positive(ExifInterface.TAG_FOCAL_LENGTH),
            focal35 = e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it > 0 },
            flash = if (e.hasAttribute(ExifInterface.TAG_FLASH)) e.getAttributeInt(ExifInterface.TAG_FLASH, 0) and 1 == 1 else null,
            rotation = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
                else -> 0
            },
            mirrored = orientation in setOf(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_TRANSVERSE,
            ),
        )
    }.getOrNull()

    private class Media(
        val durationMs: Long?,
        val bitrate: Long?,
        val width: Int?,
        val height: Int?,
        val rotation: Int?,
        val fps: Double?,
        val hdr: String?,
        val videoCodec: String?,
        val audioCodec: String?,
        val audioBitrate: Long?,
        val sampleRate: Int?,
        val channels: Int?,
        val bitsPerSample: Int?,
        val videoTracks: Int,
        val audioTracks: Int,
        val subtitleTracks: Int,
        val recorded: Long?,
        val location: String?,
        val author: String?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val albumArtist: String?,
        val year: String?,
        val genre: String?,
        val track: String?,
        val composer: String?,
    )

    private fun readMedia(path: String): Media? {
        var videoTracks = 0
        var audioTracks = 0
        var subtitleTracks = 0
        var videoCodec: String? = null
        var audioCodec: String? = null
        var trackFps: Double? = null
        var sampleRate: Int? = null
        var channels: Int? = null
        var audioBitrate: Long? = null
        runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(path)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    fun num(key: String) = runCatching { format.getNumber(key) }.getOrNull()
                    when {
                        mime.startsWith("video/") -> {
                            if (videoTracks++ == 0) {
                                videoCodec = codecName(mime)
                                trackFps = num(MediaFormat.KEY_FRAME_RATE)?.toDouble()?.takeIf { it > 0 }
                            }
                        }
                        mime.startsWith("audio/") -> {
                            if (audioTracks++ == 0) {
                                audioCodec = codecName(mime)
                                sampleRate = num(MediaFormat.KEY_SAMPLE_RATE)?.toInt()?.takeIf { it > 0 }
                                channels = num(MediaFormat.KEY_CHANNEL_COUNT)?.toInt()?.takeIf { it > 0 }
                                audioBitrate = num(MediaFormat.KEY_BIT_RATE)?.toLong()?.takeIf { it > 0 }
                            }
                        }
                        mime.startsWith("text/") || "subrip" in mime || "subtitle" in mime -> subtitleTracks++
                    }
                }
            } finally {
                extractor.release()
            }
        }
        return runCatching {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(path)
                fun key(k: Int) = r.extractMetadata(k)?.trim()?.takeIf { it.isNotEmpty() }
                val duration = key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
                val frames = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()?.takeIf { it > 0 }
                val hdr = when (key(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()) {
                    MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
                    MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
                    else -> null
                }
                Media(
                    durationMs = duration,
                    bitrate = key(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 },
                    width = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.takeIf { it > 0 },
                    height = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.takeIf { it > 0 },
                    rotation = key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull(),
                    fps = trackFps ?: if (frames != null && duration != null) frames * 1000.0 / duration else null,
                    hdr = hdr,
                    videoCodec = videoCodec,
                    audioCodec = audioCodec,
                    audioBitrate = audioBitrate,
                    sampleRate = sampleRate ?: if (Build.VERSION.SDK_INT >= 31) {
                        key(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                    } else null,
                    channels = channels,
                    bitsPerSample = if (Build.VERSION.SDK_INT >= 31) {
                        key(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 }
                    } else null,
                    // Tracks not listed (rare formats): go by what the retriever says.
                    videoTracks = if (videoTracks > 0 || key(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") videoTracks else 1,
                    audioTracks = if (audioTracks > 0 || key(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") audioTracks else 1,
                    subtitleTracks = subtitleTracks,
                    recorded = key(MediaMetadataRetriever.METADATA_KEY_DATE)?.let(::mediaDate),
                    location = key(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.let(::isoLocation),
                    author = key(MediaMetadataRetriever.METADATA_KEY_AUTHOR) ?: key(MediaMetadataRetriever.METADATA_KEY_WRITER),
                    title = key(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    artist = key(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    album = key(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    albumArtist = key(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    year = key(MediaMetadataRetriever.METADATA_KEY_YEAR)?.takeIf { it != "0" },
                    genre = key(MediaMetadataRetriever.METADATA_KEY_GENRE),
                    track = key(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                    composer = key(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                )
            }
        }.getOrNull()
    }

    // ---------- Formatting ----------

    private class Group(private val ctx: Context, @StringRes private val title: Int) {
        private val facts = mutableListOf<Fact>()
        val isEmpty: Boolean get() = facts.isEmpty()

        fun add(@StringRes label: Int, value: String?, mono: Boolean = false, warning: Boolean = false) =
            add(ctx.getString(label), value, mono, warning)

        fun add(label: String, value: String?, mono: Boolean = false, warning: Boolean = false) {
            val v = value?.trim()
            if (!v.isNullOrEmpty()) facts += Fact(label, v, mono, warning)
        }

        fun build(): FactGroup? = if (facts.isEmpty()) null else FactGroup(ctx.getString(title), facts.toList())
    }

    private fun typeText(ctx: Context, item: FileItem): String {
        val kind = ctx.getString(
            when (item.kind) {
                FileKind.FOLDER -> R.string.folder
                FileKind.IMAGE -> R.string.info_image
                FileKind.VIDEO -> R.string.info_video
                FileKind.AUDIO -> R.string.info_audio
                FileKind.APK -> R.string.zip_apk
                FileKind.ARCHIVE -> R.string.kind_archive
                FileKind.PDF -> R.string.kind_pdf
                FileKind.DOCUMENT -> R.string.info_document
                FileKind.SHEET -> R.string.kind_sheet
                FileKind.SLIDES -> R.string.kind_slides
                FileKind.TEXT -> R.string.info_text
                FileKind.CODE -> R.string.kind_code
                FileKind.OTHER -> R.string.kind_other
            },
        )
        return if (item.isDir || item.extension.isEmpty()) kind else "$kind · ${item.extension.uppercase(Locale.ROOT)}"
    }

    private fun sizeWithBytes(ctx: Context, bytes: Long): String =
        if (bytes < 1000) Fmt.size(bytes)
        else ctx.getString(R.string.info_size_bytes, Fmt.size(bytes), NumberFormat.getIntegerInstance().format(bytes))

    private fun storageName(ctx: Context, file: File): String? = runCatching {
        ctx.getSystemService(StorageManager::class.java)?.getStorageVolume(file)?.getDescription(ctx)
    }.getOrNull()

    /** "WhatsApp · com.whatsapp", or just the package when Android doesn't let this app see the other one. */
    private fun appName(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        "${pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))} · $pkg"
    }.getOrDefault(pkg)

    private fun androidName(ctx: Context, api: Int): String {
        val name = when (api) {
            21 -> "5.0"; 22 -> "5.1"; 23 -> "6"; 24 -> "7.0"; 25 -> "7.1"; 26 -> "8.0"; 27 -> "8.1"
            28 -> "9"; 29 -> "10"; 30 -> "11"; 31 -> "12"; 32 -> "12L"; 33 -> "13"; 34 -> "14"
            35 -> "15"; 36 -> "16"; 37 -> "17"
            else -> null
        }
        return if (name == null) "API $api" else ctx.getString(R.string.info_android_version, name, api)
    }

    private fun codecName(mime: String): String {
        val name = when (mime) {
            "video/avc" -> "H.264 (AVC)"
            "video/hevc" -> "H.265 (HEVC)"
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/mp4v-es" -> "MPEG-4"
            "video/3gpp" -> "H.263"
            "video/mpeg2" -> "MPEG-2"
            "video/dolby-vision" -> "Dolby Vision"
            "audio/mp4a-latm" -> "AAC"
            "audio/mpeg" -> "MP3"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/flac" -> "FLAC"
            "audio/raw" -> "PCM"
            "audio/3gpp" -> "AMR-NB"
            "audio/amr-wb" -> "AMR-WB"
            "audio/ac3" -> "AC-3 (Dolby Digital)"
            "audio/eac3" -> "E-AC-3 (Dolby Digital Plus)"
            "audio/ac4" -> "AC-4"
            "audio/alac" -> "ALAC"
            "audio/g711-alaw", "audio/g711-mlaw" -> "G.711"
            else -> null
        }
        return if (name == null) mime else "$name · $mime"
    }

    private fun bitrate(bps: Long): String =
        if (bps >= 1_000_000) number(bps / 1_000_000.0, 1) + " Mbit/s" else "${(bps / 1000.0).roundToLong()} kbit/s"

    private fun number(value: Double, decimals: Int): String =
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = decimals }.format(value)

    /** "20231105T143012.000Z"; phones without a clock in the file write 1904 or 1970. */
    private fun mediaDate(text: String): Long? = listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss'Z'", "yyyyMMdd'T'HHmmss").firstNotNullOfOrNull { pattern ->
        runCatching {
            SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(text)?.time
        }.getOrNull()
    }?.takeIf { it > 31_536_000_000L }

    /** "+40.7128-074.0060/" (ISO 6709) to "40.71280, -74.00600". */
    private fun isoLocation(text: String): String? {
        val m = Regex("^([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(text) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        return String.format(Locale.ROOT, "%.5f, %.5f", lat, lon)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
}
