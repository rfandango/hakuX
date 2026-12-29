package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc

/** What the drawing says to the player, and his choice of unit. */
internal interface CompanionWords {
  val tapZoom: String
  val holdPin: String
  val holdClear: String
  val tapUnits: String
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
  /** The same for the part of the world with the number that [Field.Scene] has, in a game with too many of them to have all. */
  val scenes: ((XboxDisc, Int) -> Map<String, Bitmap>)? = null,
) {
  LibertyCity(
    0x5454000e, 0x3fcbd828, { CityReader(CityReader.LIBERTY_CITY) }, { CityGauges(CityName.LibertyCity, it) },
    { CityPictures.LIBERTY_CITY.load(it) },
  ),
  ViceCity(
    0x5454000f, 0x3fccbfc7, { CityReader(CityReader.VICE_CITY) }, { CityGauges(CityName.ViceCity, it) },
    { CityPictures.VICE_CITY.load(it) },
  ),
  SanAndreas(
    0x545400a4, 0x42f24224, { CityReader(CityReader.SAN_ANDREAS) }, { CityGauges(CityName.SanAndreas, it) },
    { CityPictures.SAN_ANDREAS.load(it) },
  ),
  OutRun2006(0x53450088, 0x43fe6493, { OutRunReader() }, { OutRunGauges(it) }, { OutRunPictures.load(it) }),
  BeyondGoodAndEvil(
    0x55530018, 0x3fb4f570, { BeyondGoodAndEvilReader() }, { BeyondGoodAndEvilGauges(it) }, { BeyondGoodAndEvilPictures.load(it) },
  ),
  // Its pictures are out of its memory.
  SonsOfLiberty(0x4b4e0007, 0x3df6a137, { SonsOfLibertyReader() }, { SonsOfLibertyGauges() }, { emptyMap() }),
  Burnout3(0x4541005b, 0x4110bbd1, { BurnoutReader() }, { BurnoutGauges(it) }, { BurnoutPictures.load(it) }),
  BatmanBegins(0x45410389, 0x4282157d, { BatmanBeginsReader() }, { BatmanBeginsGauges() }, { emptyMap() }),
  SonicHeroes(0x5345002b, 0x3fc28e0d, { SonicHeroesReader() }, { SonicHeroesGauges() }, { SonicHeroesPictures.load(it) }),
  SinTzu(0x5553001c, 0x3f6163ea, { SinTzuReader() }, { SinTzuGauges() }, { emptyMap() }),
  Underground(0x45410047, 0x3f89fab4, { UndergroundReader() }, { UndergroundGauges(it) }, { emptyMap() }),
  Underground2(0x4541006f, 0x41724a79, { Underground2Reader() }, { NeedForSpeedGauges(wanted = false, it) }, { emptyMap() }),
  MostWanted(
    0x4541007b, 0x43583723, { MostWantedReader(MostWantedReader.EUROPE) }, { NeedForSpeedGauges(wanted = true, it) }, { emptyMap() },
  ),
  MostWantedBlackEdition(
    0x4541007b, 0x435846cc, { MostWantedReader(MostWantedReader.BLACK_EDITION) }, { NeedForSpeedGauges(wanted = true, it) }, { emptyMap() },
  ),
  Carbon(0x4541009e, 0x4528e930, { CarbonReader() }, { CarbonGauges(it) }, { emptyMap() }, CarbonMap::load),
  SpiderMan2002(0x41560006, 0x3cbba69a, { SpiderMan2002Reader() }, { SpiderMan2002Gauges() }, { emptyMap() }),
  SpiderMan2(0x4156002b, 0x40acfc60, { SpiderMan2Reader() }, { SpiderMan2Gauges(it) }, { SpiderMan2Map.load(it) }),
  UltimateSpiderMan(
    0x41560035, 0x4304d22b, { UltimateSpiderManReader() }, { UltimateSpiderManGauges(it) }, { UltimateSpiderManCity.load(it) },
  ),
  TrueCrime(0x41560045, 0x43560b6b, { TrueCrimeReader() }, { TrueCrimeGauges(it) }, { TrueCrimePictures.load(it) }),
  FlatOut2(0x454d0020, 0x446dd191, { FlatOutReader() }, { FlatOutGauges(it) }, { emptyMap() }),
  DarkAlliance(
    0x564e0006, 0x3dd07136, { DarkAllianceReader(DarkAllianceReader.FIRST) }, { DarkAllianceGauges(second = false) }, { emptyMap() },
  ),
  DarkAlliance2(
    0x4950000a, 0x3fafface, { DarkAllianceReader(DarkAllianceReader.SECOND) }, { DarkAllianceGauges(second = true) }, { emptyMap() },
  ),
  Godfather(0x4541007d, 0x43e862e2, { GodfatherReader() }, { GodfatherGauges(it) }, { GodfatherPictures.load(it) }),
  Driver3(0x49470038, 0x40b1d04f, { DriverReader() }, { DriverGauges(it) }, { DriverMap.load(it) }, DriverMap::load),
  MidnightClub3(0x54540079, 0x4243929f, { MidnightClubReader(MidnightClubReader.DUB_EDITION) }, { MidnightClubGauges(it) }, { emptyMap() }),
  MidnightClub3Remix(0x54540079, 0x43695fc7, { MidnightClubReader(MidnightClubReader.REMIX) }, { MidnightClubGauges(it) }, { emptyMap() }),
  UltimateAlliance(0x4156005c, 0x44dd1926, { AllianceReader() }, { AllianceGauges(it) }, { emptyMap() }),
  CrashTwinsanity(
    0x56550036, 0x412fb696, { CrashTwinsanityReader() }, { CrashTwinsanityGauges() }, { CrashTwinsanityPictures.load(it) },
    CrashTwinsanityPictures::load,
  ),
  ReturnOfTheKing(0x4541003e, 0x3f7374a7, { ReturnOfTheKingReader() }, { ReturnOfTheKingGauges() }, { emptyMap() }),
  ShaolinMonks(0x4d570029, 0x430b9cde, { ShaolinMonksReader() }, { ShaolinMonksGauges() }, { emptyMap() }),
  Black(0x45410083, 0x43c2a843, { BlackReader() }, { BlackGauges() }, { emptyMap() }),
  CallOfDuty3(0x4156005d, 0x452e51c2, { CallOfDuty3Reader() }, { DutyGauges() }, { emptyMap() }),
  ModernCombat(0x45410062, 0x4341613c, { ModernCombatReader() }, { CombatGauges(it) }, { emptyMap() }),
  Scarface(0x5655003f, 0x44d2b126, { ScarfaceReader() }, { ScarfaceGauges(it) }, { ScarfacePictures.load(it) }, ScarfacePictures::load);

  companion object {
    /** The game with this identity (GuestBridge.nativeTitle), or null. */
    fun of(title: Long): PanelGame? = entries.firstOrNull {
      it.titleId == (title ushr 32).toInt() && it.built == title.toInt()
    }
  }
}
