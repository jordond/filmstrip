package dev.jordond.filmstrip.sample.stories

internal enum class StoryStickerKind(
  val label: String,
  val styles: Int = 1,
  val keywords: String = "",
) {
  Heart("Heart", keywords = "love like"),
  Star("Star", keywords = "favourite rating"),
  Sparkle("Sparkle", keywords = "shine glitter"),
  Rec("Rec", keywords = "record camera badge"),
  Arrow("Arrow", keywords = "point pointer"),
  Clock("Clock", styles = 3, keywords = "time hour badge"),
  Day("Day", styles = 3, keywords = "date calendar weekend badge"),
  Bubble("Bubble", styles = 3, keywords = "speech talk say comment"),
  Tag("Tag", styles = 3, keywords = "label price new"),
}

internal fun stickersMatching(query: String): List<StoryStickerKind> {
  val wanted = query.trim().lowercase()
  if (wanted.isEmpty()) return StoryStickerKind.entries
  return StoryStickerKind.entries.filter { wanted in it.label.lowercase() || wanted in it.keywords }
}

internal fun StoryContent.Sticker.stepped(): StoryContent.Sticker = copy(style = (style + 1) % kind.styles)
