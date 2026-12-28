package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A Grand Theft Auto game's street map, radar icons and lettering, from its disc. */
internal class CityPictures(
  /** The map's squares in a row, and the icons in a row of the picture made of them. */
  private val columns: Int,
  /** The icons' names on the disc by their numbers, from 1 on; null where the game draws a number without a picture. */
  private val icons: List<String?>,
  /** gta3.img has its directory in gta3.dir beside it, or at its own start. */
  private val directoryApart: Boolean,
) {
  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val made = HashMap<String, Bitmap>()
    map(disc)?.let { made["map"] = it }
    val hud = dictionary(disc, "models/hud.txd") { it == "radar_north" || it == "radardisc" || it in names }
    for (name in arrayOf("radar_north", "radardisc")) hud[name]?.let { made[name] = it.bitmap() }
    made["marks"] = marks(hud)
    val gauges = dictionary(disc, "models/fonts.txd") { it == "font1" || it == "font2" }
    for ((name, image) in gauges) made[name] = image.bitmap()
    return made
  }

  private val names = icons.filterNotNull().toSet()

  private fun dictionary(disc: XboxDisc, path: String, wanted: (String) -> Boolean): Map<String, RwImage> {
    val file = disc.file(path) ?: return emptyMap()
    val data = disc.read(file.start, file.size.toInt()) ?: return emptyMap()
    return RenderWare.pictures(data, wanted).associateBy { it.name }
  }

  private fun marks(hud: Map<String, RwImage>): Bitmap {
    val sheet = Bitmap.createBitmap(columns * ICON, (icons.size / columns + 1) * ICON, Bitmap.Config.ARGB_8888)
    icons.forEachIndexed { i, name ->
      val image = hud[name] ?: return@forEachIndexed
      if (image.width != ICON || image.height != ICON) return@forEachIndexed
      sheet.setPixels(image.pixels, 0, ICON, (i + 1) % columns * ICON, (i + 1) / columns * ICON, ICON, ICON)
    }
    return sheet
  }

  /** The squares of the map are one small dictionary each in the game's archive, radar00.txd in its north-west corner. */
  private fun map(disc: XboxDisc): Bitmap? {
    val archive = disc.file("models/gta3.img") ?: return null
    val directory = if (directoryApart) {
      disc.file("models/gta3.dir")?.let { disc.read(it.start, it.size.toInt()) }
    } else {
      val head = disc.read(archive.start, 8)?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
      if (head == null || head.getInt(0) != VERSION_2 || head.getInt(4) !in 1..65536) null
      else disc.read(archive.start + 8, head.getInt(4) * ENTRY)
    } ?: return null
    val b = ByteBuffer.wrap(directory).order(ByteOrder.LITTLE_ENDIAN)
    val map = Bitmap.createBitmap(columns * SQUARE, columns * SQUARE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(map)
    var found = 0
    for (at in 0..directory.size - ENTRY step ENTRY) {
      val name = String(directory, at + 8, 24, Charsets.ISO_8859_1).substringBefore('\u0000').lowercase(java.util.Locale.ROOT)
      val number = SQUARE_NAME.matchEntire(name)?.groupValues?.get(1)?.toInt() ?: continue
      if (number >= columns * columns) continue
      val sectors = b.getInt(at + 4) and 0xffff
      val data = disc.read(archive.start + b.getInt(at).toLong() * SECTOR, sectors * SECTOR) ?: continue
      val image = RenderWare.pictures(data) { it.startsWith("radar") }.firstOrNull() ?: continue
      if (image.width != SQUARE || image.height != SQUARE) continue
      val square = image.bitmap()
      canvas.drawBitmap(square, (number % columns * SQUARE).toFloat(), (number / columns * SQUARE).toFloat(), null)
      square.recycle()
      found++
    }
    return if (found > 0) map else null
  }

  companion object {
    private const val SQUARE = 128
    private const val ICON = 16
    private const val SECTOR = 2048
    private const val ENTRY = 32
    private const val VERSION_2 = 0x32524556 // "VER2"
    private val SQUARE_NAME = Regex("radar(\\d{2,3})\\.txd")

    private fun radar(names: String) = names.split(' ').map { if (it == "-") null else if (it[0] == '=') it.drop(1) else "radar_$it" }

    // In the order the games load them (their sprite tables).
    val LIBERTY_CITY = CityPictures(
      8, radar("asuka bomb cat centre copcar don eight el ice joey kenji liz luigi north ray sal save spray tony weapon"), true,
    )
    val VICE_CITY = CityPictures(
      8,
      radar(
        "centre =arrow north avery biker cortez diaz kent lawyer phil =bikers =boatyard =club =cubans =filmstudio =gun =haitians " +
          "=hardware save strip =icecream =kcabs =lovefist =printworks =property =sunyard =spray =tshirt =tommy =phone =rwildstyle " +
          "=rflash =rkchat =rfever =rvrock =rvcpr =respantoso =remotion =rwave",
      ),
      true,
    )
    val SAN_ANDREAS = CityPictures(
      12,
      radar(
        "- centre =arrow north airyard ammugun barbers bigsmoke boatyard burgershot bulldozer catalinapink cesarviapando chicken " +
          "cj crash1 diner emmetgun enemyattack fire girlfriend hostpital locosyndicate maddog mafiacasino mcstrap modgarage ogloc " +
          "pizza police propertyg propertyr race ryder savegame school qmark sweet tattoo thetruth waypoint torenoranch triads " +
          "triadscasino tshirt woozie zero datedisco datedrink datefood truck cash flag gym impound light runway gangb gangp gangy " +
          "gangn gangg spray",
      ),
      false,
    )
  }
}
