// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.vault

import io.sunaro.app.core.letters.OfficeText
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.VisualMaterial
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException

/** Bytes are a private snapshot, never a path or a persisted content grant. Images are re-encoded. */
internal class LocalAttachment(
    val title: String,
    val mime: String,
    val bytes: ByteArray,
    val excerpt: String = "",
    val pages: Int = 0,
    val truncated: Boolean = false,
    val partial: Boolean = false,
    val dimensions: String = ""
) {
    val image get() = mime == "image/jpeg"
    val scanned get() = pages > 0 && excerpt.isBlank()
    val size get() = bytes.size
    val sendable get() = if (image) size in 1..LocalDocumentParser.JPEG_BYTES
        else size in 1..LocalDocumentParser.limit(mime) && excerpt.isNotBlank() &&
            excerpt.length <= LocalDocumentParser.EXCERPT_CHARS
    val digest = ProjectDocument.SourceStamp.of(bytes).digest
    val summary get() = if (image) dimensions else excerpt.take(160).dropLastWhile(Char::isHighSurrogate)
        .replace(Regex("\\s+"), " ").trim()
}

internal class ExtractedText(val text: String, val pages: Int = 0, val partial: Boolean = false)

internal object LocalDocumentParser {
    const val DOCUMENT_BYTES = 4 * 1024 * 1024
    const val TEXT_BYTES = 512 * 1024
    const val EXCERPT_CHARS = 12_000
    const val IMAGE_BYTES = 16 * 1024 * 1024
    const val JPEG_BYTES = 512 * 1024
    private val types = mapOf(
        "txt" to "text/plain", "md" to "text/markdown", "json" to "application/json",
        "csv" to "text/csv", "log" to "text/plain", "xml" to "application/xml",
        "yaml" to "application/yaml", "yml" to "application/yaml", "kt" to "text/x-kotlin",
        "java" to "text/x-java-source", "py" to "text/x-python", "js" to "text/javascript",
        "ts" to "text/typescript", "html" to "text/html", "css" to "text/css",
        "docx" to OfficeText.WORD, "pdf" to VisualMaterial.PDF,
        "xlsx" to OfficeText.SHEET, "pptx" to OfficeText.SLIDES
    )

    fun validTitle(name: String) = name.length in 1..160 && name.isNotBlank() &&
        name.none { it == '/' || it == '\\' || it.isISOControl() || it.category == CharCategory.FORMAT } &&
        name.encodeToByteArray(throwOnInvalidSequence = true).isNotEmpty()

    fun mime(name: String): String = types[name.substringAfterLast('.', "").lowercase()]
        ?: throw ProjectDocument.Unsupported()

    fun limit(type: String) = if (type == VisualMaterial.PDF || type in OfficeText.types)
        DOCUMENT_BYTES else TEXT_BYTES

    fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size() + 1))
            if (n < 0) break
            require(n > 0)
            if (n > limit - out.size()) throw ProjectDocument.InputTooLarge(limit)
            out.write(buffer, 0, n)
        }
        if (out.size() == 0) throw ProjectDocument.Empty()
        return out.toByteArray()
    }

    fun read(name: String, input: InputStream): LocalAttachment = input.use {
        parse(name, readBounded(it, limit(mime(name))))
    }

    fun parse(name: String, source: ByteArray, pdf: (ByteArray) -> ExtractedText = PortablePdf::read): LocalAttachment {
        require(validTitle(name))
        val type = mime(name)
        if (source.size > limit(type)) throw ProjectDocument.InputTooLarge(limit(type))
        val document = when (type) {
            VisualMaterial.PDF -> pdf(source)
            in OfficeText.types -> ExtractedText(OfficeText.extract(source.inputStream(), type, mainDocumentOnly = true))
            else -> ExtractedText(source.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
        }
        if (document.pages == 0 && document.text.isBlank()) throw ProjectDocument.Empty()
        if ('\u0000' in document.text) throw ProjectDocument.Unsupported()
        // Inspect before shortening so a cap cannot split a credential or a card number in two.
        val safe = OutboundPrivacyGateway.redactText(document.text)
        val excerpt = safe.take(EXCERPT_CHARS).dropLastWhile(Char::isHighSurrogate)
        if (excerpt.isBlank() && (document.pages == 0 || safe.isNotBlank())) throw ProjectDocument.Empty()
        return LocalAttachment(name, type, source, excerpt, document.pages, safe.length > excerpt.length, document.partial)
    }
}
