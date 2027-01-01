/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.patches.tiktok.misc.branding

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.diagnostics.BUILD_DETAILS_ASSET
import app.morphe.patches.tiktok.misc.diagnostics.BuildDetails
import app.morphe.patches.tiktok.misc.diagnostics.buildDetailsPatch
import app.morphe.patches.tiktok.misc.theme.decodedPackageRoots
import app.morphe.patches.tiktok.misc.theme.decodedResourceDirectories
import app.morphe.patches.tiktok.misc.theme.renamedPathCollisions
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element

private const val DRAWABLE = "android:drawable"
private const val FILL_COLOR = "android:fillColor"
private const val ADAPTIVE_ICON = "adaptive-icon"
private const val MONOCHROME = "monochrome"

/** The fill of the note itself in TikTok's foreground; the cyan and red slivers are its echo. */
internal const val GLYPH_FILL = "#ffffffff"

/** The drawable a supplied picture is added as. */
internal const val PICTURE_NAME = "hushfeed_launcher_picture"

/** An adaptive icon's layer is 108dp, which is 432 pixels on the densest (xxxhdpi) screens. */
internal const val MIN_PICTURE_SIDE = 432

/** The launcher decodes the file whole, so this keeps the picture to 4 MB of memory. */
internal const val MAX_PICTURE_SIDE = 1024

private const val MAX_PICTURE_MEGABYTES = 8

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

/**
 * The looks this patch offers. Each one only rewrites the adaptive icon, so it shows on Android 8
 * and up; older launchers keep TikTok's own PNGs.
 */
internal enum class IconStyle(val key: String, val label: String, val background: String?, val glyph: String?) {
    TIKTOK("tiktok", "TikTok colors", null, null),
    BLACK("black", "Black background", "#ff000000", null),
    WHITE_ON_BLACK("white-on-black", "White on black", "#ff000000", "#ffffffff"),
    BLACK_ON_WHITE("black-on-white", "Black on white", "#ffffffff", "#ff000000"),
}

@Suppress("unused")
val customLauncherIconPatch = resourcePatch(
    name = "Custom launcher icon",
    description = "Gives TikTok's home screen icon a themed version that takes your " +
        "wallpaper's color on Android 13 and up. The options can also make it black, plain or " +
        "your own picture. Only patching again without it puts the old icon back.",
    default = false,
) {
    category("Interface")
    compatibleWith(*AppCompatibilities.tiktok())
    dependsOn(buildDetailsPatch)
    val style by stringOption(
        key = "iconStyle",
        default = IconStyle.TIKTOK.key,
        values = IconStyle.entries.associate { it.label to it.key },
        title = "Icon style",
        description = "TikTok colors keeps the icon as it is. Black background puts TikTok's note " +
            "on pure black, and the two plain styles draw only the note in one color. Every " +
            "style gets the themed icon.",
        required = true,
    )
    val pictureFile by stringOption(
        key = "iconPicture",
        default = null,
        title = "Icon picture",
        description = "Where to find a square PNG picture of your own, $MIN_PICTURE_SIDE to " +
            "$MAX_PICTURE_SIDE pixels on each side, to use instead of TikTok's note. Home screens " +
            "trim icons to their own shape, so keep what matters in the middle two thirds. With " +
            "a picture, the style only sets the color behind it and there's no themed icon. " +
            "Leave it empty to keep the note.",
        required = false,
    )

    execute {
        // Checked before anything is read, so a refused style or picture changes nothing.
        val chosen = iconStyle(style)
        val picture = launcherPicture(pictureFile)
        val packageRoot = get("res").parentFile
        val decodedRoots = decodedPackageRoots(packageRoot)
        val decodable by lazy { listDecodableFiles("res/**").toSet() }
        val collisions = renamedPathCollisions(
            entries = listApkEntries("res/"),
            decodedDirectories = decodedResourceDirectories(decodedRoots),
            aliasOf = { name -> get(name, false).relativeTo(packageRoot).invariantSeparatorsPath },
            isDecoded = { name -> name in decodable || decodedRoots.any { it.resolve(name).isFile } },
        )
        if (collisions.isNotEmpty()) throw PatchException(renamedIconPathsRefusal(collisions.size))

        val res = get("res")
        val icons = launcherIconReferences(readXml(get("AndroidManifest.xml")))
        icons.mapNotNull(::appResource).forEach { (type, name) -> decode("res/$type*/$name.xml") }
        val adaptiveIcons = icons.flatMap { adaptiveIconFiles(res, it) }.distinct()
        if (adaptiveIcons.isEmpty()) {
            throw PatchException("Custom launcher icon: TikTok's icon ${icons.joinToString()} has no adaptive version to restyle.")
        }
        for (file in adaptiveIcons) {
            val root = readXml(file).documentElement
            listOfNotNull(root.layer("background"), root.layer("foreground"))
                .mapNotNull { appResource(it.getAttribute(DRAWABLE)) }
                .forEach { (type, name) -> decode("res/$type*/$name.xml") }
        }
        val pictureReference = picture?.let { "@drawable/$PICTURE_NAME" }
        // A dry run on a throwaway copy of each icon first: a refusal leaves every file as it was.
        val layers = adaptiveIcons.associateWith { file ->
            IconLayers.of(res, readXml(file)).also { restyleAdaptiveIcon(readXml(file), it, chosen, pictureReference) }
        }
        // One unscaled file: the launcher scales the layer to its icon size on every screen, and
        // Morphe Manager patches on the phone, where there's no image library to resize it with.
        picture?.let { res.resolve("drawable-nodpi/$PICTURE_NAME.png").apply { parentFile.mkdirs() }.writeBytes(it.bytes) }
        for ((file, layer) in layers) {
            document(file.relativeTo(get(".")).invariantSeparatorsPath).use { icon ->
                restyleAdaptiveIcon(icon, layer, chosen, pictureReference)
            }
        }
        // Also convert all legacy/round/alternate mipmap-*dpi/*.png launcher icons to matching
        // layered monochrome depth so App Info, Task Switcher, older launchers and dialogs never
        // show the old colored TikTok logo.
        if (picture == null && (chosen == IconStyle.WHITE_ON_BLACK || chosen == IconStyle.BLACK_ON_WHITE)) {
            decode("res/mipmap*/*.png")
            val darkBackground = chosen == IconStyle.WHITE_ON_BLACK
            val mipmapDirs = res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("mipmap") }
            var convertedPngs = 0
            for (dir in mipmapDirs) {
                for (pngFile in dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("png", ignoreCase = true) }) {
                    val converted = recolorLauncherPngToMonochrome(pngFile.readBytes(), darkBackground) ?: continue
                    pngFile.writeBytes(converted)
                    convertedPngs++
                }
            }
            println("[Custom launcher icon] Converted $convertedPngs legacy mipmap PNG icons to layered monochrome.")
        }
        BuildDetails.applied(get(BUILD_DETAILS_ASSET), "customLauncherIcon")
    }
}

internal fun renamedIconPathsRefusal(collisions: Int) =
    "Custom launcher icon: this TikTok APK was merged from a split bundle in a way that moved " +
        "its resource files into new folders, and $collisions of their paths clash with the " +
        "names the resource rebuild gives other files. Nothing was changed. Patch the .apkm in " +
        "Morphe Manager, which keeps TikTok's own paths, or patch the full APK from APKMirror."

/** The chosen style, or a refusal that names the ones there are. */
internal fun iconStyle(raw: String?): IconStyle {
    val key = raw?.trim().orEmpty()
    return IconStyle.entries.firstOrNull { it.key.equals(key, ignoreCase = true) || it.label.equals(key, ignoreCase = true) }
        ?: throw PatchException(
            "Custom launcher icon: \"$key\" isn't a style. Pick one of " +
                IconStyle.entries.joinToString { it.key } + ".",
        )
}

/** A supplied picture, read and checked before the patch reads or writes anything else. */
internal class LauncherPicture(val bytes: ByteArray, val side: Int)

/**
 * The picture at [raw], or null when the option is empty. A file Android's PNG decoder would
 * refuse is refused here instead, and so is one that isn't square or is too small or too large
 * for an icon. The size comes off the PNG header, so no image library is needed: Morphe Manager
 * patches on the phone, where there is none.
 */
internal fun launcherPicture(raw: String?): LauncherPicture? {
    val path = raw?.trim().orEmpty()
    if (path.isEmpty()) return null
    fun refuse(why: String): Nothing = throw PatchException("Custom launcher icon: $why Nothing was changed.")
    val file = File(path)
    if (!file.isFile) refuse("there's no file at \"$path\".")
    if (file.length() > MAX_PICTURE_MEGABYTES * 1024L * 1024L) {
        refuse("\"${file.name}\" is larger than $MAX_PICTURE_MEGABYTES MB, which is too big for an icon.")
    }
    val bytes = file.readBytes()
    val (width, height) = pngSize(bytes) ?: refuse("\"${file.name}\" isn't a PNG, or it's damaged or cut short.")
    if (width != height) refuse("the picture has to be square, and \"${file.name}\" is $width by $height pixels.")
    if (width !in MIN_PICTURE_SIDE..MAX_PICTURE_SIDE) {
        refuse(
            "the picture has to be from $MIN_PICTURE_SIDE to $MAX_PICTURE_SIDE pixels a side, " +
                "and \"${file.name}\" is $width.",
        )
    }
    return LauncherPicture(bytes, width)
}

/**
 * The width and height in a whole, well-formed PNG, or null. Every chunk has to fit the file and
 * match its checksum, the header has to come first with a bit depth, color type and method the
 * PNG spec allows, a palette has to be one the spec allows and come before the image data, which
 * a palette image needs, and the file needs image data in one run and an end chunk. The image data
 * also has to inflate to exactly the scanlines the header calls for ([scanlinesValid]). A file
 * the resource packager would copy as it is but Android couldn't draw is caught here, not on the
 * home screen.
 */
internal fun pngSize(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.size < PNG_SIGNATURE.size || !bytes.copyOfRange(0, PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE)) return null
    var offset = PNG_SIGNATURE.size
    var size: Pair<Int, Int>? = null
    var depth = 0
    var color = 0
    var interlaced = false
    var palette = false
    val data = ByteArrayOutputStream()
    var images = 0
    var dataEnded = false
    while (offset + 12 <= bytes.size) {
        val length = bytes.bigEndianInt(offset)
        if (length < 0 || length > bytes.size - offset - 12) return null
        val type = String(bytes, offset + 4, 4, Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(bytes, offset + 4, 4 + length) }.value
        if (crc != (bytes.bigEndianInt(offset + 8 + length).toLong() and 0xffffffffL)) return null
        if (size == null) {
            if (type != "IHDR" || length != 13 || !pngHeaderValid(bytes, offset + 8)) return null
            size = bytes.bigEndianInt(offset + 8) to bytes.bigEndianInt(offset + 12)
            depth = bytes[offset + 16].toInt()
            color = bytes[offset + 17].toInt()
            interlaced = bytes[offset + 20].toInt() == 1
        } else {
            if (images > 0 && type != "IDAT") dataEnded = true
            when (type) {
                "IHDR" -> return null
                "PLTE" -> {
                    // Grayscale has no palette; one is a multiple of three bytes, at most 256
                    // colors, and no more than a palette image's bit depth can index.
                    val colors = length / 3
                    if (palette || images > 0 || color == 0 || color == 4 || length == 0 || length % 3 != 0 ||
                        colors > 256 || (color == 3 && colors > 1 shl depth)
                    ) return null
                    palette = true
                }
                "IDAT" -> {
                    if ((color == 3 && !palette) || dataEnded) return null
                    data.write(bytes, offset + 8, length)
                    images++
                }
                "IEND" -> return size.takeIf {
                    images > 0 && it.first > 0 && it.second > 0 &&
                        scanlinesValid(data.toByteArray(), it.first, it.second, depth, color, interlaced)
                }
            }
        }
        offset += 12 + length
    }
    return null
}

/** Adam7's passes: the first column and row each one reads, and its steps across and down. */
private val ADAM7 = listOf(
    intArrayOf(0, 0, 8, 8), intArrayOf(4, 0, 8, 8), intArrayOf(0, 4, 4, 8), intArrayOf(2, 0, 4, 4),
    intArrayOf(0, 2, 2, 4), intArrayOf(1, 0, 2, 2), intArrayOf(0, 1, 1, 2),
)

/**
 * Whether [compressed] inflates to exactly the scanlines a [width] by [height] image of this bit
 * depth and color type has, pass by pass when [interlaced], each row starting with a filter type
 * the spec has (0 to 4). It inflates in pieces and stops at the first byte past the last row, so
 * a header that claims a huge image costs no more than the data that's there. A zlib stream that
 * is damaged, cut short, needs a preset dictionary or has bytes after its end fails too.
 */
private fun scanlinesValid(compressed: ByteArray, width: Int, height: Int, depth: Int, color: Int, interlaced: Boolean): Boolean {
    val channels = when (color) {
        0, 3 -> 1
        4 -> 2
        2 -> 3
        else -> 4
    }
    val bitsPerPixel = channels.toLong() * depth
    val passes = if (interlaced) ADAM7 else listOf(intArrayOf(0, 0, 1, 1))
    var pass = -1
    var rowsLeft = 0L
    var rowLength = 0L
    var left = 0L
    // Moves to the next row of the image, false when there is none. A pass with no columns has
    // no rows in the data at all, not even their filter bytes.
    fun nextRow(): Boolean {
        while (rowsLeft == 0L) {
            if (++pass >= passes.size) return false
            val (x0, y0, dx, dy) = passes[pass]
            val columns = if (width > x0) (width - x0 + dx - 1L) / dx else 0L
            val rows = if (height > y0) (height - y0 + dy - 1L) / dy else 0L
            if (columns == 0L) continue
            rowsLeft = rows
            rowLength = 1 + (columns * bitsPerPixel + 7) / 8
        }
        rowsLeft--
        return true
    }

    val inflater = Inflater()
    try {
        inflater.setInput(compressed)
        val buffer = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val count = inflater.inflate(buffer)
            var at = 0
            while (at < count) {
                if (left == 0L) {
                    if (!nextRow() || buffer[at] !in 0..4) return false
                    left = rowLength - 1
                    at++
                } else {
                    val skip = minOf(left, (count - at).toLong()).toInt()
                    left -= skip
                    at += skip
                }
            }
            if (count == 0 && !inflater.finished()) return false
        }
        return inflater.remaining == 0 && left == 0L && !nextRow()
    } catch (damaged: DataFormatException) {
        return false
    } finally {
        inflater.end()
    }
}

/** Whether the IHDR body at [at] names a bit depth and color type pair, compression, filter and interlace method the PNG spec allows. */
private fun pngHeaderValid(bytes: ByteArray, at: Int): Boolean {
    val depth = bytes[at + 8].toInt()
    val depths = when (bytes[at + 9].toInt()) {
        0 -> setOf(1, 2, 4, 8, 16)
        3 -> setOf(1, 2, 4, 8)
        2, 4, 6 -> setOf(8, 16)
        else -> return false
    }
    return depth in depths && bytes[at + 10].toInt() == 0 && bytes[at + 11].toInt() == 0 && bytes[at + 12].toInt() in 0..1
}

private fun ByteArray.bigEndianInt(at: Int): Int =
    ((this[at].toInt() and 0xff) shl 24) or ((this[at + 1].toInt() and 0xff) shl 16) or
        ((this[at + 2].toInt() and 0xff) shl 8) or (this[at + 3].toInt() and 0xff)

/**
 * The icon references the launcher can show: the application's icon and round icon, and the
 * icon of any launcher entry that names its own. On 47.x all of them are `@mipmap/c`.
 */
internal fun launcherIconReferences(manifest: Document): Set<String> {
    val application = manifest.getElementsByTagName("application").item(0) as? Element
        ?: throw PatchException("Custom launcher icon: TikTok's manifest has no application element.")
    val entries = (manifest.getElementsByTagName("activity").elements() +
        manifest.getElementsByTagName("activity-alias").elements()).filter { it.isLauncherEntry() }
    return (listOf(application) + entries)
        .flatMap { listOf(it.getAttribute("android:icon"), it.getAttribute("android:roundIcon")) }
        .filterTo(linkedSetOf()) { it.isNotEmpty() }
}

/** `@drawable/c27` or `@com.zhiliaoapp.musically:mipmap/c` as type and name, or null for anything else. */
internal fun appResource(reference: String): Pair<String, String>? {
    val match = Regex("""@(?:([\w.]+):)?(\w+)/([\w.]+)""").matchEntire(reference.trim()) ?: return null
    if (match.groupValues[1] == "android") return null
    return match.groupValues[2] to match.groupValues[3]
}

/** The decoded XML files of [reference] in every configuration, `res/<type>[-qualifiers]/<name>.xml`. */
internal fun decodedXmlFiles(res: File, reference: String): List<File> {
    val (type, name) = appResource(reference) ?: return emptyList()
    return res.listFiles().orEmpty()
        .filter { it.isDirectory && (it.name == type || it.name.startsWith("$type-")) }
        .sortedBy { it.name }
        .map { it.resolve("$name.xml") }
        .filter { it.isFile }
}

/** The configurations of an icon that are adaptive icons (TikTok's mipmap-anydpi-v26). */
internal fun adaptiveIconFiles(res: File, reference: String): List<File> =
    decodedXmlFiles(res, reference).filter { readXml(it).documentElement?.tagName == ADAPTIVE_ICON }

/** The one vector a layer draws, or null when it is a PNG, a color or more than one file. */
internal fun layerVector(res: File, reference: String): Element? {
    val files = decodedXmlFiles(res, reference)
    val file = files.singleOrNull() ?: files.firstOrNull { it.parentFile.name == appResource(reference)?.first } ?: return null
    return readXml(file).documentElement?.takeIf { it.tagName == "vector" }
}

/** What an adaptive icon draws: the vectors behind its background and foreground layers. */
internal class IconLayers(val background: Element?, val foreground: Element) {
    companion object {
        fun of(res: File, icon: Document): IconLayers {
            val root = icon.documentElement
            val foreground = root.layer("foreground")
            val vector = foreground?.let { drawnVector(res, it) } ?: throw PatchException(
                "Custom launcher icon: the icon's foreground \"${foreground?.getAttribute(DRAWABLE).orEmpty()}\" " +
                    "isn't a single vector, so the note can't be read from it. Nothing was changed.",
            )
            return IconLayers(root.layer("background")?.let { drawnVector(res, it) }, vector)
        }

        /** The vector a layer element draws inline, or the one its drawable names. */
        private fun drawnVector(res: File, layer: Element): Element? =
            layer.layer("vector") ?: layerVector(res, layer.getAttribute(DRAWABLE))
    }
}

/**
 * Restyles one adaptive icon in place and gives it a themed layer.
 *
 * <p>Each new layer is an inline vector inside the layer's element, which AdaptiveIconDrawable
 * reads when the element names no drawable. TikTok's own drawables stay untouched, so nothing
 * else that draws them changes. The themed layer is the foreground's white note alone: Android
 * 13 launchers draw that shape in the wallpaper color, and the cyan and red slivers would only
 * thicken it. An icon that already has a themed layer keeps it. Returns whether one was added.
 *
 * <p>With a [picture], the foreground draws that drawable instead, the style's note color goes
 * unused and the icon loses any themed layer, which would show TikTok's note in its place.
 */
internal fun restyleAdaptiveIcon(icon: Document, layers: IconLayers, style: IconStyle, picture: String? = null): Boolean {
    val root = icon.documentElement
    if (root?.tagName != ADAPTIVE_ICON) throw PatchException("Custom launcher icon: the icon isn't an adaptive icon.")
    val note = if (picture == null) glyphVector(icon, layers.foreground, GLYPH_FILL) else null
    style.background?.let { color ->
        val background = layers.background ?: throw PatchException(
            "Custom launcher icon: the icon's background isn't a single vector, so the " +
                "\"${style.label}\" style can't recolor it. Nothing was changed.",
        )
        val layer = root.layer("background") ?: throw PatchException("Custom launcher icon: the icon has no background layer.")
        layer.drawInline(recolored(icon, background, color))
    }
    if (picture != null) {
        val layer = root.layer("foreground") ?: throw PatchException("Custom launcher icon: the icon has no foreground layer.")
        while (layer.firstChild != null) layer.removeChild(layer.firstChild)
        layer.setAttribute(DRAWABLE, picture)
        root.layer(MONOCHROME)?.let { root.removeChild(it) }
        return false
    }
    style.glyph?.let { color ->
        val layer = root.layer("foreground") ?: throw PatchException("Custom launcher icon: the icon has no foreground layer.")
        val darkBackground = style == IconStyle.WHITE_ON_BLACK
        layer.drawInline(
            if (style == IconStyle.WHITE_ON_BLACK || style == IconStyle.BLACK_ON_WHITE) {
                layeredMonochromeVector(icon, layers.foreground, darkBackground)
            } else {
                glyphVector(icon, layers.foreground, color)
            },
        )
    }
    if (root.layer(MONOCHROME) != null) return false
    val monochrome = icon.createElement(MONOCHROME)
    monochrome.appendChild(note!!)
    root.appendChild(monochrome)
    return true
}

/** A copy of [vector] in [target] with every path filled with [color]. */
internal fun recolored(target: Document, vector: Element, color: String): Element {
    val copy = copyInto(target, vector) { true }
    val paths = copy.getElementsByTagName("path").elements()
    if (paths.isEmpty()) throw PatchException("Custom launcher icon: the icon's background has no shape to recolor.")
    paths.forEach { it.setAttribute(FILL_COLOR, color) }
    return copy
}

/** A copy of [vector] in [target] that keeps only the note's white paths, filled with [color]. */
internal fun glyphVector(target: Document, vector: Element, color: String): Element {
    val copy = copyInto(target, vector) { element ->
        element.tagName != "path" || isGlyphFill(element.getAttribute(FILL_COLOR))
    }
    val paths = copy.getElementsByTagName("path").elements()
    if (paths.isEmpty()) {
        throw PatchException("Custom launcher icon: the icon's foreground has no white note to draw. Nothing was changed.")
    }
    paths.forEach { it.setAttribute(FILL_COLOR, color) }
    return copy
}

/**
 * Keeps all layers of TikTok's note (center glyph + offset cyan/red slivers) mapped to distinct
 * monochrome grays so the icon retains subtle 3D depth and shimmer instead of looking flat.
 */
internal fun layeredMonochromeVector(target: Document, vector: Element, darkBackground: Boolean): Element {
    val copy = copyInto(target, vector) { true }
    val paths = copy.getElementsByTagName("path").elements()
    if (paths.isEmpty()) {
        throw PatchException("Custom launcher icon: the icon's foreground has no note to draw. Nothing was changed.")
    }
    if (paths.none { isGlyphFill(it.getAttribute(FILL_COLOR)) }) {
        throw PatchException("Custom launcher icon: the icon's foreground has no white note to draw. Nothing was changed.")
    }
    paths.forEach { path ->
        val raw = path.getAttribute(FILL_COLOR).trim()
        path.setAttribute(FILL_COLOR, monochromeShade(raw, darkBackground))
    }
    return copy
}

private fun monochromeShade(color: String, darkBackground: Boolean): String {
    if (isGlyphFill(color)) return if (darkBackground) "#ffffffff" else "#ff000000"
    val hex = color.removePrefix("#")
    if (hex.length != 6 && hex.length != 8) return if (darkBackground) "#ffc8c8c8" else "#ff5c5c5c"
    val alpha = if (hex.length == 8) hex.substring(0, 2).lowercase() else "ff"
    val rgb = hex.takeLast(6).toIntOrNull(16) ?: return if (darkBackground) "#ffc8c8c8" else "#ff5c5c5c"
    val r = (rgb shr 16) and 0xff
    val g = (rgb shr 8) and 0xff
    val b = rgb and 0xff
    val gray = monochromeRgbGray(r, g, b, darkBackground)
    val hh = gray.toString(16).padStart(2, '0')
    return "#$alpha$hh$hh$hh"
}

private fun monochromeRgbGray(r: Int, g: Int, b: Int, darkBackground: Boolean): Int {
    // Pure / near-white note glyph
    if (r >= 242 && g >= 242 && b >= 242) return if (darkBackground) 0xff else 0x00
    // Very dark background (black / #161823 navy)
    if (r <= 40 && g <= 40 && b <= 55) return if (darkBackground) 0x00 else 0xff
    // Cyan/teal offset sliver: brighter silver, slightly darker than pure white.
    if (g >= r + 30 && b >= r + 30) return if (darkBackground) 0xc8 else 0x4d
    // Red/pink offset sliver: slightly deeper gray for subtle 3D layered depth.
    if (r >= g + 30 && r >= b + 30) return if (darkBackground) 0x92 else 0x7d
    val luma = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
    return if (darkBackground) luma.coerceIn(0x20, 0xe8) else (255 - luma).coerceIn(0x20, 0xe0)
}

/**
 * Converts a legacy mipmap launcher PNG (colorType 3 indexed palette OR colorType 6 8-bit RGBA)
 * into layered monochrome grayscale matching [IconStyle.WHITE_ON_BLACK] / [IconStyle.BLACK_ON_WHITE],
 * preserving full transparency without needing AWT/ImageIO (so Morphe Manager works on Android too).
 */
internal fun recolorLauncherPngToMonochrome(png: ByteArray, darkBackground: Boolean): ByteArray? {
    if (png.size < 33 || !png.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) return null
    val chunks = mutableListOf<Pair<String, ByteArray>>()
    var offset = 8
    while (offset + 12 <= png.size) {
        val length = png.bigEndianInt(offset)
        if (length < 0 || offset + 12 + length > png.size) return null
        val type = String(png, offset + 4, 4, Charsets.ISO_8859_1)
        chunks += type to png.copyOfRange(offset + 8, offset + 8 + length)
        offset += 12 + length
    }
    val ihdr = chunks.firstOrNull { it.first == "IHDR" }?.second ?: return null
    if (ihdr.size != 13) return null
    val depth = ihdr[8].toInt() and 0xff
    val colorType = ihdr[9].toInt() and 0xff
    val interlace = ihdr[12].toInt() and 0xff
    if (depth != 8 || interlace != 0) return null

    val width = ihdr.bigEndianInt(0)
    val height = ihdr.bigEndianInt(4)

    fun encodePng(updatedChunks: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(PNG_SIGNATURE)
        for ((type, data) in updatedChunks) {
            val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
            for (s in listOf(24, 16, 8, 0)) out.write((data.size shr s) and 0xff)
            out.write(typeBytes)
            out.write(data)
            val crc = CRC32().apply { update(typeBytes); update(data) }.value
            for (s in listOf(24, 16, 8, 0)) out.write(((crc shr s) and 0xff).toInt())
        }
        return out.toByteArray()
    }

    if (colorType == 3) {
        val updated = chunks.map { (type, data) ->
            if (type != "PLTE") type to data
            else {
                val out = data.copyOf()
                for (i in 0 until out.size - 2 step 3) {
                    val r = out[i].toInt() and 0xff
                    val g = out[i + 1].toInt() and 0xff
                    val b = out[i + 2].toInt() and 0xff
                    val gray = monochromeRgbGray(r, g, b, darkBackground).toByte()
                    out[i] = gray; out[i + 1] = gray; out[i + 2] = gray
                }
                type to out
            }
        }
        return encodePng(updated)
    }

    if (colorType == 6) {
        val bpp = 4
        val rowBytes = width * bpp
        val compressed = ByteArrayOutputStream()
        for ((type, data) in chunks) if (type == "IDAT") compressed.write(data)
        val raw = try {
            val inf = Inflater()
            inf.setInput(compressed.toByteArray())
            val expected = height * (1 + rowBytes)
            val buf = ByteArray(expected)
            val n = inf.inflate(buf)
            inf.end()
            if (n != expected) return null
            buf
        } catch (_: DataFormatException) {
            return null
        }
        val recon = ByteArray(height * rowBytes)
        fun paeth(a: Int, b: Int, c: Int): Int {
            val p = a + b - c
            val pa = kotlin.math.abs(p - a)
            val pb = kotlin.math.abs(p - b)
            val pc = kotlin.math.abs(p - c)
            return when {
                pa <= pb && pa <= pc -> a
                pb <= pc -> b
                else -> c
            }
        }
        for (y in 0 until height) {
            val filter = raw[y * (1 + rowBytes)].toInt() and 0xff
            val srcRow = y * (1 + rowBytes) + 1
            val dstRow = y * rowBytes
            val prevRow = (y - 1) * rowBytes
            for (x in 0 until rowBytes) {
                val cur = raw[srcRow + x].toInt() and 0xff
                val a = if (x >= bpp) recon[dstRow + x - bpp].toInt() and 0xff else 0
                val b = if (y > 0) recon[prevRow + x].toInt() and 0xff else 0
                val c = if (x >= bpp && y > 0) recon[prevRow + x - bpp].toInt() and 0xff else 0
                val v = when (filter) {
                    0 -> cur
                    1 -> cur + a
                    2 -> cur + b
                    3 -> cur + ((a + b) ushr 1)
                    4 -> cur + paeth(a, b, c)
                    else -> return null
                }
                recon[dstRow + x] = (v and 0xff).toByte()
            }
        }
        val outRaw = ByteArray(height * (1 + rowBytes))
        for (y in 0 until height) {
            outRaw[y * (1 + rowBytes)] = 0 // filter type 0
            val dstRow = y * rowBytes
            val outRow = y * (1 + rowBytes) + 1
            for (x in 0 until width) {
                val i = dstRow + x * 4
                val r = recon[i].toInt() and 0xff
                val g = recon[i + 1].toInt() and 0xff
                val b = recon[i + 2].toInt() and 0xff
                val a = recon[i + 3]
                val gray = monochromeRgbGray(r, g, b, darkBackground).toByte()
                val o = outRow + x * 4
                outRaw[o] = gray; outRaw[o + 1] = gray; outRaw[o + 2] = gray; outRaw[o + 3] = a
            }
        }
        val deflater = java.util.zip.Deflater()
        deflater.setInput(outRaw)
        deflater.finish()
        val idatOut = ByteArrayOutputStream()
        val tmp = ByteArray(16384)
        while (!deflater.finished()) {
            val n = deflater.deflate(tmp)
            idatOut.write(tmp, 0, n)
        }
        deflater.end()
        val newChunks = mutableListOf<Pair<String, ByteArray>>()
        var wroteIdat = false
        for ((type, data) in chunks) {
            if (type == "IDAT") {
                if (!wroteIdat) {
                    newChunks += "IDAT" to idatOut.toByteArray()
                    wroteIdat = true
                }
            } else {
                newChunks += type to data
            }
        }
        return encodePng(newChunks)
    }
    return null
}

private fun isGlyphFill(color: String): Boolean = color.lowercase() in setOf(GLYPH_FILL, "#ffffff", "#fff")

/**
 * Copies [source] and the child elements [keep] accepts into [target], attribute by attribute,
 * so the copy belongs to [target] whatever DOM implementation read [source]. Namespace
 * declarations stay behind: the adaptive icon's root declares `android`, and any other prefix the
 * source declares moves to that root so the copy still resolves.
 */
internal fun copyInto(target: Document, source: Element, keep: (Element) -> Boolean): Element {
    val root = target.documentElement
    val copy = target.createElement(source.tagName)
    val attributes = source.attributes
    for (index in 0 until attributes.length) {
        val attribute = attributes.item(index)
        val name = attribute.nodeName
        if (name == "xmlns" || name.startsWith("xmlns:")) {
            if (name != "xmlns" && !root.hasAttribute(name)) root.setAttribute(name, attribute.nodeValue)
            continue
        }
        copy.setAttribute(name, attribute.nodeValue)
    }
    for (child in source.childNodes.elements()) {
        if (keep(child)) copy.appendChild(copyInto(target, child, keep))
    }
    return copy
}

/** Draws [vector] inside this layer element instead of the drawable it named. */
private fun Element.drawInline(vector: Element) {
    removeAttribute(DRAWABLE)
    while (firstChild != null) removeChild(firstChild)
    appendChild(vector)
}

private fun Element.layer(tag: String): Element? = childNodes.elements().firstOrNull { it.tagName == tag }

/** A read-only parse: the files read here are never written back. */
internal fun readXml(file: File): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
