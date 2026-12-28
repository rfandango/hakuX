package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc

/** What the drawing says to the player, and his choice of unit. */
internal interface CompanionWords {
  val tapZoom: String
  val holdPin: String
  val holdClear: String
  val miles: Boolean
  fun toggleMiles()
}

/**
 * The games with a companion on the second screen. The addresses a reader goes by are those of one executable, so a game is
 * told by its title ID and by the date its default.xbe was built: another region's has other addresses, and no companion.
 */
internal enum class PanelGame(
  private val titleId: Int, private val built: Int, val reader: () -> GameReader, val gauges: (CompanionWords) -> GameGauges,
  /** The game's own pictures, read from its disc: slow, and nothing the page can't do without. */
  val pictures: (XboxDisc) -> Map<String, Bitmap>,
) {
  LibertyCity(
    0x5454000e, 0x3fcbd828, { CityReader(CityReader.LIBERTY_CITY) }, { gaugesOf("LibertyCity", it) },
    { CityPictures.LIBERTY_CITY.load(it) },
  ),
  ViceCity(
    0x5454000f, 0x3fccbfc7, { CityReader(CityReader.VICE_CITY) }, { gaugesOf("ViceCity", it) },
    { CityPictures.VICE_CITY.load(it) },
  ),
  SanAndreas(
    0x545400a4, 0x42f24224, { CityReader(CityReader.SAN_ANDREAS) }, { gaugesOf("SanAndreas", it) },
    { CityPictures.SAN_ANDREAS.load(it) },
  );

  companion object {
    /** The game with this identity (GuestBridge.nativeTitle), or null. */
    fun of(title: Long): PanelGame? = entries.firstOrNull {
      it.titleId == (title ushr 32).toInt() && it.built == title.toInt()
    }

    private fun gaugesOf(name: String, words: CompanionWords): GameGauges = CityGauges(valueOf(name), words)
  }
}
