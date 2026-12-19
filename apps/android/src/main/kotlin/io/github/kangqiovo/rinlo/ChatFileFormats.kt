package io.github.kangqiovo.rinlo

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.graphics.drawable.Drawable
import android.os.ParcelFileDescriptor
import android.util.Xml
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.TreeMap
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

internal data class ChatFileFormat(
    val kind: Kind,
    val pageCount: Int = 0,
    val text: String? = null,
    val shortened: Boolean = false,
) {
    enum class Kind { Image, AnimatedImage, Pdf, Text, Markdown, Archive, Media, External }
}

private const val PreviewTextLimit = 96 * 1024
private const val PreviewImageLimit = 1600
private const val OfficePartLimit = 768 * 1024
private const val OfficePageLimit = 24
private const val ArchiveEntryLimit = 500
private val previewWorkers = Dispatchers.IO.limitedParallelism(2)
private val MarkdownExtensions = setOf("md", "markdown", "mdown", "mkd", "mkdn", "mdwn", "mdtxt", "mdtext")
private val ImageExtensions = setOf("avif", "bmp", "heic", "heif", "jpeg", "jpg", "png", "webp")
private val MediaExtensions = setOf("3gp", "aac", "flac", "m4a", "mkv", "mov", "mp3", "mp4", "ogg", "wav", "webm")

internal suspend fun inspectFileFormat(file: File, name: String, mimeType: String): ChatFileFormat =
    withContext(previewWorkers) {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val markdown = extension in MarkdownExtensions || mimeType.substringBefore(';').trim().lowercase(Locale.ROOT) in
            setOf("text/markdown", "text/x-markdown", "application/markdown", "application/x-markdown")
        readPreview {
            when {
                mimeType == "application/pdf" || extension == "pdf" ->
                    withPdf(file) {
                        require(it.pageCount > 0)
                        ChatFileFormat(ChatFileFormat.Kind.Pdf, pageCount = it.pageCount)
                    }
                mimeType == "image/gif" || extension == "gif" -> ChatFileFormat(ChatFileFormat.Kind.AnimatedImage)
                extension in ImageExtensions || mimeType.startsWith("image/") && extension !in setOf("svg", "svgz") ->
                    ChatFileFormat(ChatFileFormat.Kind.Image, pageCount = 1)
                extension in MediaExtensions || mimeType.startsWith("video/") || mimeType.startsWith("audio/") ->
                    ChatFileFormat(ChatFileFormat.Kind.Media)
                extension in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "epub") ->
                    previewOffice(file, extension)
                extension in setOf("zip", "jar", "cbz") || mimeType == "application/zip" ->
                    previewArchive(file)
                markdown || mimeType.startsWith("text/") || mimeType in setOf("application/json", "application/xml", "application/yaml") ||
                    extension in setOf("txt", "csv", "tsv", "json", "xml", "log", "yaml", "yml",
                        "html", "rtf", "svg", "ini", "conf", "toml") ->
                    previewText(file, markdown)
                else -> ChatFileFormat(ChatFileFormat.Kind.External)
            }
        } ?: ChatFileFormat(ChatFileFormat.Kind.External)
    }

// A preview can lose access while a different page opens or the user signs out.
// Propagate cancellation and let the viewer offer its normal fallback on invalid input.
private inline fun <T> readPreview(read: () -> T): T? = try {
    read()
} catch (error: Exception) {
    when (error) {
        is CancellationException -> throw error
        is IOException, is SecurityException, is XmlPullParserException, is IllegalArgumentException,
        is IllegalStateException, is IndexOutOfBoundsException -> null
        else -> throw error
    }
}

private fun previewText(file: File, markdown: Boolean): ChatFileFormat {
    val bytes = file.inputStream().use { it.readNBytes(PreviewTextLimit + 1) }
    val shortened = bytes.size > PreviewTextLimit
    val charset = if (bytes.size >= 2 &&
        (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() ||
            bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())
    ) Charsets.UTF_16 else Charsets.UTF_8
    // A partial code point at the excerpt boundary is not corrupt source text.
    val text = if (shortened) {
        val output = CharBuffer.allocate(PreviewTextLimit)
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .decode(ByteBuffer.wrap(bytes, 0, PreviewTextLimit), output, false)
        output.flip()
        output.toString()
    } else String(bytes, charset)
    return ChatFileFormat(if (markdown) ChatFileFormat.Kind.Markdown else ChatFileFormat.Kind.Text,
        text = text.removePrefix("\uFEFF"), shortened = shortened)
}

internal suspend fun decodeChatAnimation(file: File): Drawable? = withContext(previewWorkers) {
    readPreview {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, image, _ ->
            val width = image.size.width
            val height = image.size.height
            require(width > 0 && height > 0 && width.toLong() * height <= 50_000_000L)
            val scale = minOf(1f, 1000f / maxOf(width, height))
            decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        }
    }
}

internal suspend fun renderFilePage(file: File, format: ChatFileFormat, position: Int): ImageBitmap? =
    withContext(previewWorkers) {
        if (position !in 0 until format.pageCount) return@withContext null
        readPreview {
            when (format.kind) {
                ChatFileFormat.Kind.Image -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, image, _ ->
                    val width = image.size.width
                    val height = image.size.height
                    require(width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
                    val scale = minOf(1f, PreviewImageLimit.toFloat() / maxOf(width, height))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                }.asImageBitmap()
                ChatFileFormat.Kind.Pdf -> withPdf(file) { renderer ->
                    if (position !in 0 until renderer.pageCount) return@withPdf null
                    renderer.openPage(position).use { page ->
                        ensureActive()
                        require(page.width > 0 && page.height > 0)
                        val scale = minOf(2f, PreviewImageLimit.toFloat() / maxOf(page.width, page.height))
                        val bitmap = Bitmap.createBitmap(
                            (page.width * scale).toInt().coerceAtLeast(1),
                            (page.height * scale).toInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        try {
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            ensureActive()
                            bitmap.asImageBitmap()
                        } catch (failure: Throwable) {
                            bitmap.recycle()
                            throw failure
                        }
                    }
                }
                else -> null
            }
        }
    }

private inline fun <T> withPdf(file: File, use: (PdfRenderer) -> T): T {
    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = try {
        PdfRenderer(fd)
    } catch (failure: Exception) {
        fd.close()
        throw failure
    }
    return renderer.use(use)
}

private fun String.excerpt(limit: Int): String {
    if (length <= limit) return this
    return take(if (limit > 0 && this[limit - 1].isHighSurrogate()) limit - 1 else limit)
}

private val archiveControls = Regex("[\\p{Cntrl}\u2028\u2029]")

private suspend fun previewArchive(file: File): ChatFileFormat = ZipFile(file).use { archive ->
    val names = StringBuilder()
    var shortened = archive.size() > ArchiveEntryLimit
    for (entry in archive.entries().asSequence().take(ArchiveEntryLimit)) {
        currentCoroutineContext().ensureActive()
        val label = entry.name.excerpt(300).replace(archiveControls, " ")
        if (label.length < entry.name.length) shortened = true
        if (names.length + label.length + 1 > PreviewTextLimit) {
            shortened = true
            break
        }
        if (names.isNotEmpty()) names.append('\n')
        names.append(label)
    }
    ChatFileFormat(ChatFileFormat.Kind.Archive, text = names.toString(), shortened = shortened)
}

private val pptSlide = Regex("ppt/slides/slide(\\d+)\\.xml")
private val excelSheet = Regex("xl/worksheets/sheet(\\d+)\\.xml")
private val officeRowBreaks = setOf("p", "row", "tr", "br", "paragraph", "table-row")
private val officeCellBreaks = setOf("cell", "td", "table-cell", "c")

private suspend fun previewOffice(file: File, extension: String): ChatFileFormat = ZipFile(file).use { archive ->
    val context = currentCoroutineContext()
    var shortened = false
    // Do not retain ZipEntry metadata for thousands of unrelated thumbnails
    // and embedded media. Numbered sheets/slides can occur out of ZIP order.
    val sources = TreeMap<Int, String>()
    when (extension) {
        "docx" -> sources[0] = "word/document.xml"
        "pptx", "xlsx", "epub" -> {
            require(archive.size() <= 10_000)
            for (entry in archive.entries().asSequence()) {
                context.ensureActive()
                val name = entry.name
                val number = when (extension) {
                    "pptx" -> pptSlide.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
                    "xlsx" -> excelSheet.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
                    else -> if (name.endsWith(".html", true) || name.endsWith(".xhtml", true)) sources.size else null
                } ?: continue
                if (sources.put(number, name) != null) shortened = true
                if (sources.size > OfficePageLimit) {
                    sources.pollLastEntry()
                    shortened = true
                    if (extension == "epub") break
                }
            }
        }
        else -> sources[0] = "content.xml"
    }
    val content = StringBuilder()
    val excelStrings = if (extension == "xlsx" && archive.getEntry("xl/sharedStrings.xml") != null) {
        readPreview { excelSharedStrings(archive.officeBytes("xl/sharedStrings.xml"), context) }
            ?: emptyList<String>().also { shortened = true }
    } else emptyList()
    for (name in sources.values) {
        context.ensureActive()
        if (content.length + 2 >= PreviewTextLimit) {
            shortened = true
            break
        }
        val outputStart = content.length
        val partial = readPreview {
            val bytes = archive.officeBytes(name)
            if (content.isNotEmpty()) content.append("\n\n")
            if (extension == "xlsx") appendExcelSheet(bytes, excelStrings, content, context)
            else appendOfficeText(bytes.inputStream(), content, context)
        }
        // Roll back just the damaged part, including its separator.
        if (partial == null) content.setLength(outputStart)
        if (partial != false) shortened = true
    }
    val value = content.toString().trim()
    if (value.isEmpty()) ChatFileFormat(ChatFileFormat.Kind.External)
    else ChatFileFormat(ChatFileFormat.Kind.Text, text = value, shortened = shortened)
}

private fun ZipFile.officeBytes(name: String): ByteArray {
    val entry = requireNotNull(getEntry(name))
    require(entry.size in 1L..OfficePartLimit.toLong())
    val bytes = getInputStream(entry).use { it.readNBytes(entry.size.toInt() + 1) }
    require(bytes.size.toLong() == entry.size && CRC32().apply { update(bytes) }.value == entry.crc)
    return bytes
}

private fun officeParser(input: InputStream): XmlPullParser = Xml.newPullParser().apply {
    setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    setInput(input, null)
}

private fun XmlPullParser.checkToken(context: CoroutineContext) {
    context.ensureActive()
    require(depth <= 128)
}

private fun excelSharedStrings(bytes: ByteArray, context: CoroutineContext): List<String> = buildList {
    val xml = officeParser(bytes.inputStream())
    val entry = StringBuilder()
    while (xml.eventType != XmlPullParser.END_DOCUMENT) {
        xml.checkToken(context)
        if (xml.eventType == XmlPullParser.START_TAG && xml.name == "t") entry.append(xml.nextText())
        if (xml.eventType == XmlPullParser.END_TAG && xml.name == "si") {
            add(entry.toString())
            entry.clear()
        }
        xml.next()
    }
}

private fun appendExcelSheet(bytes: ByteArray, strings: List<String>, content: StringBuilder, context: CoroutineContext): Boolean {
    val xml = officeParser(bytes.inputStream())
    var cellType: String? = null
    var hasPreviousCell = false
    var missingString = false
    while (xml.eventType != XmlPullParser.END_DOCUMENT && content.length < PreviewTextLimit) {
        xml.checkToken(context)
        when (xml.eventType) {
            XmlPullParser.START_TAG -> when (xml.name) {
                "c" -> {
                    if (hasPreviousCell) content.append('\t')
                    hasPreviousCell = true
                    cellType = xml.getAttributeValue(null, "t")
                }
                "v", "t" -> {
                    val raw = xml.nextText()
                    val value = if (cellType == "s") raw.toIntOrNull()?.let(strings::getOrNull) else raw
                    if (value == null) missingString = true
                    else {
                        val excerpt = value.excerpt(PreviewTextLimit - content.length)
                        content.append(excerpt)
                        if (excerpt.length < value.length) return true
                    }
                }
            }
            XmlPullParser.END_TAG -> if (xml.name == "row") {
                content.append('\n')
                hasPreviousCell = false
            }
        }
        xml.next()
    }
    return missingString || xml.eventType != XmlPullParser.END_DOCUMENT
}

private fun appendOfficeText(input: InputStream, content: StringBuilder, context: CoroutineContext): Boolean {
    val xml = officeParser(input)
    while (xml.eventType != XmlPullParser.END_DOCUMENT && content.length < PreviewTextLimit) {
        xml.checkToken(context)
        when (xml.eventType) {
            XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                val text = xml.text.orEmpty()
                if (text.isNotBlank()) {
                    val excerpt = text.excerpt(PreviewTextLimit - content.length)
                    content.append(excerpt)
                    if (excerpt.length < text.length) return true
                }
            }
            XmlPullParser.END_TAG -> when (xml.name) {
                in officeRowBreaks -> content.append('\n')
                in officeCellBreaks -> content.append('\t')
            }
        }
        xml.nextToken()
    }
    return xml.eventType != XmlPullParser.END_DOCUMENT
}
