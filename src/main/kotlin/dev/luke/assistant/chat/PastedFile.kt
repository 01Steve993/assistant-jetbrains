package dev.luke.assistant

import com.intellij.openapi.vfs.LocalFileSystem
import java.awt.Image
import java.awt.RenderingHints
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import javax.swing.ImageIcon

// A one-turn snapshot. Unlike a project Attachment it never grants a tool a file ID.
class PastedFile internal constructor(internal val name: String, internal val path: Path?,
                                      internal val text: String? = null, internal val png: ByteArray? = null,
                                      internal val preview: ImageIcon? = null) {
    internal fun previewImage() = ImageIcon(ImageIcon(checkNotNull(png)).image.scaled(660))
}

internal fun Path.permittedUpload(root: Path, privacy: Privacy, policy: Policy): Boolean {
    if (startsWith(root)) return privacy.allows(this)
    // Only explicit, confirmed external files. Never follow an alias into an excluded project file.
    val folder = parent ?: return false
    return folder.toRealPath() == folder &&
        generateSequence(folder) { it.parent }.none { Files.exists(it.resolve(".noai"), NOFOLLOW_LINKS) } &&
        Privacy(folder, policy.exclusions).allows(this)
}

internal const val MAX_IMAGES = 4
internal const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
private const val MAX_SOURCE_BYTES = 16 * 1024 * 1024
private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff", "webp")

private fun Path.isPicture() = fileName.toString().substringAfterLast('.', "").lowercase() in imageExtensions

internal fun pictureFlavor(flavors: Array<out DataFlavor>): DataFlavor? =
    flavors.firstOrNull { it == DataFlavor.imageFlavor }
        ?: flavors.firstOrNull { it.primaryType == "image" && it.isRepresentationClassInputStream }

internal fun clipboardImage(data: Transferable, name: String): PastedFile {
    val flavor = pictureFlavor(data.transferDataFlavors) ?: throw ServiceProblem("剪贴板里没有可用的图片。")
    return when (val source = data.getTransferData(flavor)) {
        is Image -> pastedImage(name, source, null)
        is InputStream -> readPicture(name, null, source.use { it.readBounded(MAX_SOURCE_BYTES) })
        else -> throw ServiceProblem("无法读取剪贴板图片，请重新复制。")
    }
}

private fun InputStream.readBounded(limit: Int): ByteArray = readNBytes(limit + 1).also {
    if (it.size > limit) throw ServiceProblem("附件过大，请缩小图片或只复制所需文字。")
}

private fun checkSize(w: Int, h: Int) {
    if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || w.toLong() * h > 32_000_000)
        throw ServiceProblem("图片尺寸无效或过大，请先裁剪。")
}

private fun Image.scaled(edge: Int): BufferedImage {
    val w = getWidth(null)
    val h = getHeight(null)
    checkSize(w, h)
    val scale = minOf(1.0, edge.toDouble() / maxOf(w, h))
    val resized = BufferedImage(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()), BufferedImage.TYPE_INT_ARGB)
    val g = resized.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        if (!g.drawImage(this, 0, 0, resized.width, resized.height, null)) throw ServiceProblem("图片未能完整读取，请重新复制。")
    } finally { g.dispose() }
    return resized
}

private fun pastedImage(name: String, image: Image, source: Path?): PastedFile {
    // Re-encode pixels only. Keep screenshots and metadata out of ImageIO's disk cache.
    val pixels = image.scaled(2048)
    val output = ByteArrayOutputStream()
    MemoryCacheImageOutputStream(output).use {
        if (!ImageIO.write(pixels, "png", it)) throw ServiceProblem("无法编码图片。")
    }
    if (output.size() > MAX_IMAGE_BYTES) throw ServiceProblem("图片过大，请先裁剪。")
    return PastedFile(name, source, png = output.toByteArray(), preview = ImageIcon(pixels.scaled(24)))
}

private fun readPicture(name: String, path: Path?, bytes: ByteArray): PastedFile =
    MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
        val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull()
            ?: throw ServiceProblem("图片损坏或格式不支持，请改用 PNG 或 JPEG。")
        try {
            reader.setInput(input, true, true)
            checkSize(reader.getWidth(0), reader.getHeight(0))
            pastedImage(name, reader.read(0), path)
        } finally { reader.dispose() }
    }

internal suspend fun readPastedFiles(files: ProjectFiles, paths: List<Path>): Pair<List<Attachment>, List<PastedFile>> {
    val projectFiles = mutableListOf<Attachment>()
    val uploads = mutableListOf<PastedFile>()
    val privacy = Privacy(files.root, files.policy.exclusions)
    if (!files.policy.enabled || Files.exists(files.root.resolve(".noai"), NOFOLLOW_LINKS))
        throw ServiceProblem("项目已禁止向模型提供附件。")
    if (paths.count { it.isPicture() } > MAX_IMAGES) throw ServiceProblem("一次最多添加 $MAX_IMAGES 张图片。")
    for (path in paths) {
        val name = path.fileName.toString()
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) throw ServiceProblem("请复制单个或多个文件，暂不支持文件夹。")
        if (path.startsWith(files.root)) {
            val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
                ?: throw ServiceProblem("找不到粘贴的文件。")
            if (!files.inProject(file)) throw ServiceProblem("文件已被排除或不属于项目内容。")
            if (!path.isPicture()) {
                if (file.fileType.isBinary || file.length > 800000) throw ServiceProblem("请添加较小的文本文件或图片。")
                projectFiles += Attachment(file)
                continue
            }
        } else if (!path.permittedUpload(files.root, privacy, files.policy)) {
            throw ServiceProblem("外部文件已被排除或不可读取。")
        }
        val limit = if (path.isPicture()) MAX_SOURCE_BYTES else 200000
        val data = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBounded(limit) }
        if (path.isPicture()) {
            uploads += readPicture(name, path, data)
            if (uploads.sumOf { it.png?.size ?: 0 } > MAX_IMAGE_BYTES) throw ServiceProblem("图片合计超过 12 MiB，请减少图片。")
        } else {
            val text = try { data.decodeToString(throwOnInvalidSequence = true) }
                catch (_: java.nio.charset.CharacterCodingException) { throw ServiceProblem("仅支持 UTF-8 文本文件和图片。") }
            if (text.isBlank() || '\u0000' in text) throw ServiceProblem("附件为空或不是文本文件。")
            uploads += PastedFile(name, path, text = text)
        }
    }
    return projectFiles to uploads
}
