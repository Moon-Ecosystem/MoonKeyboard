package com.moonkeyboard.engine.suggest

import com.moonkeyboard.engine.decode.KeyMap
import com.moonkeyboard.engine.decode.Touch
import com.moonkeyboard.engine.decode.resample
import com.moonkeyboard.engine.dict.Lexicon
import com.moonkeyboard.engine.eval.TypingSimulator
import com.moonkeyboard.engine.history.UserHistory
import com.moonkeyboard.engine.layout.KeyboardGeometry
import com.moonkeyboard.engine.layout.Layouts
import com.moonkeyboard.engine.trace.TracePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Runs against the real English + Hinglish pack built by :tools (skipped if it hasn't been built). */
class EnglishTest {
  private val engine: SuggestionEngine by lazy { SuggestionEngine(lexicon, UserHistory()) }

  private fun touches(word: String) = word.map(keys::touchFor)

  private fun suggest(typed: String, prev: String? = "the", engine: SuggestionEngine = this.engine) = engine.suggest(typed, touches(typed), keys, WordContext(prev, prev == null), allowAutocorrect = true)

  @Test
  fun correctsCommonTypos() {
    assertEquals("the", suggest("teh", prev = "at").autocorrect)
    assertEquals("don't", suggest("dont", prev = "I").autocorrect)
    assertEquals("I'm", suggest("im", prev = null).autocorrect)
    assertEquals("I", suggest("i", prev = null).autocorrect)
    assertEquals("hello", suggest("hrllo", prev = null).autocorrect)
  }

  @Test
  fun leavesRealWordsAlone() {
    for (word in listOf("form", "cafe", "from", "lead")) assertNull(word, suggest(word).autocorrect)
  }

  @Test
  fun followsCapitals() {
    assertEquals("The", suggest("Teh", prev = null).autocorrect)
  }

  @Test
  fun completesWords() {
    assertTrue(suggest("tomorr").items.contains("tomorrow"))
  }

  @Test
  fun predictsNextWord() {
    assertTrue(engine.predict(WordContext("thank", false), capitalize = false).items.contains("you"))
  }

  @Test
  fun predictsFromTwoWordsOfContext() {
    val ctx = WordContext.START.then("I").then("want")
    assertTrue(engine.predict(ctx, capitalize = false).items.contains("to"))
  }

  @Test
  fun learnsTheUsersPhrases() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    val afterThe = WordContext.START.then("See").then("you").then("at").then("the")
    assertTrue("not predicted before learning", "gym" !in e.predict(afterThe, capitalize = false).items)
    repeat(3) {
      var c = WordContext.START
      for (w in "see you at the gym".split(' ')) {
        history.record(c.userKey, w, prev2 = c.userKey2)
        c = c.then(w)
      }
    }
    assertEquals("best prediction after three uses", "gym", e.predict(afterThe, capitalize = false).items[1])
    // And once its first letter is typed
    val g = "g"
    assertTrue(e.suggest(g, g.map(keys::touchFor), keys, afterThe, allowAutocorrect = false).items.contains("gym"))
  }

  @Test
  fun learnedWordsAreSuggestedAndNotCorrected() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    // A spelling with one clear fix ("thanks"): a near tie between fixes isn't autocorrected at all
    assertTrue("before learning it gets corrected", suggest("thnaks", engine = e).autocorrect != null)
    history.record(null, "thnaks", weight = 2)
    assertNull(suggest("thnaks", engine = e).autocorrect)
    history.record(null, "moonlite", weight = 2)
    assertTrue(suggest("moonlit", engine = e).items.contains("moonlite"))
  }

  @Test
  fun aWordFarFromAnyOtherIsKept() {
    // Names and slang a few keys from a common word ("shri" from "she") are meant, not slips. A name one key
    // from a dictionary word ("rishabh" → "risabh", "moonlite" → "moonlit") is corrected without the neural model,
    // which these tests don't load.
    assertNull(suggest("shri", prev = null).autocorrect)
    assertEquals("hello", suggest("hrllo", prev = null).autocorrect)
  }

  @Test
  fun anAddedWordIsLearnedAtOnce() {
    val e = SuggestionEngine(lexicon, UserHistory())
    e.addWord("moonlite")
    assertNull(suggest("moonlite", engine = e).autocorrect)
    assertTrue(suggest("moonlit", engine = e).items.contains("moonlite"))
  }

  @Test
  fun aShortcutIsOfferedInTheMiddleAndNeverForced() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    history.setShortcut("omw", "on my way")
    val s = suggest("omw", engine = e)
    assertEquals("on my way", s.items[1])
    assertEquals("omw", s.items[0])
    assertNull("space keeps what was typed", s.autocorrect)
    assertEquals("On my way", suggest("Omw", prev = null, engine = e).items[1])
  }

  @Test
  fun aSavedEmailIsOfferedFromTheFourthLetterOnTheSide() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    history.recordEmail("rishabh@gmail.com")
    assertTrue("three letters match too much", "rishabh@gmail.com" !in suggest("ris", engine = e).items)
    val s = suggest("rish", engine = e)
    assertEquals("rishabh@gmail.com", s.items[2])
    assertTrue("the middle stays a word", s.items[1] != "rishabh@gmail.com")
  }

  @Test
  fun fromTheSeventhLetterEveryMatchingEmailTakesTheStrip() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    history.recordEmail("rishabh@gmail.com")
    repeat(2) { history.recordEmail("rishabh@work.example") }
    history.recordEmail("rishabhj@x.org")
    val s = suggest("rishabh", engine = e)
    assertEquals("most used in the middle", "rishabh@work.example", s.items[1])
    assertEquals(setOf("rishabh@gmail.com", "rishabhj@x.org", "rishabh@work.example"), s.items.toSet())
    assertNull("space keeps what was typed", s.autocorrect)
  }

  @Test
  fun aDigitSlippedIntoAWordIsCorrectedButMeantDigitsAreKept() {
    // The 4 hit low on its key, toward the r below it, with the number row on
    val four = numberRowKeys.single { it.key.label == "4" }
    val slip = Touch(four.centerX, four.top + (four.bottom - four.top) * 0.8f, '4')
    val typed = "c4ossover"
    val touches = typed.map { if (it == '4') slip else numberRowMap.touchFor(it) }
    assertEquals("crossover", engine.suggest(typed, touches, numberRowMap, WordContext("a", false), allowAutocorrect = true).autocorrect)
    // Digits at either end, or a short word around one, are meant: space keeps them
    for (word in listOf("mp3", "covid19", "b4u", "abc123")) {
      val s = engine.suggest(word, word.map(numberRowMap::touchFor), numberRowMap, WordContext("the", false), allowAutocorrect = true)
      assertNull(word, s.autocorrect)
      assertTrue(word, word in s.items)
    }
  }

  @Test
  fun aMissedSpaceIsFixed() {
    assertEquals("of the", suggest("ofthe", prev = "one").autocorrect)
    assertEquals("The best", suggest("Thebest", prev = null).autocorrect)
    val quick = suggest("thequick", prev = null)
    assertTrue(quick.items.toString() + quick.debug, quick.items.contains("the quick"))
    // Real words and words the user typed stay whole
    for (word in listOf("therapist", "together", "season")) assertNull(word, suggest(word).autocorrect)
  }

  @Test
  fun aDigitWordTypedTwiceIsLearned() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    history.record(null, "jharishabh2", weight = 2)
    assertTrue(suggest("jharishab", engine = e).items.contains("jharishabh2"))
  }

  @Test
  fun oneUndoneCorrectionStopsItForGood() {
    val history = UserHistory()
    val e = SuggestionEngine(lexicon, history)
    // A fixed spelling, and a word undone at a sentence start (learned in lower case)
    assertTrue(suggest("im", engine = e).autocorrect != null)
    assertTrue(suggest("Thnaks", engine = e).autocorrect != null)
    history.record(null, "im", weight = 2)
    history.record(null, "thnaks", weight = 2)
    assertNull(suggest("im", engine = e).autocorrect)
    assertNull(suggest("Thnaks", engine = e).autocorrect)
  }

  /**
   * Accuracy floors on held-out sentences (never seen by the pair model) typed by a simulated
   * typist. The full report and tuning live in tools/Evaluate.kt; this guards against regressions.
   */
  @Test
  fun tapAccuracyOnHeldOutSentences() = tapAccuracy(EVAL, TAP_FLOOR)

  @Test
  fun glideAccuracyOnHeldOutSentences() = glideAccuracy(EVAL, GLIDE_FLOOR)

  @Test
  fun hinglishTapAccuracy() = tapAccuracy(EVAL_HI, HINGLISH_TAP_FLOOR, HINGLISH_BROKE_CEILING)

  @Test
  fun hinglishGlideAccuracy() = glideAccuracy(EVAL_HI, HINGLISH_GLIDE_FLOOR)

  @Test
  fun hinglishWordsAreKnown() {
    for (word in listOf("nahi", "kya", "hai", "bhai")) assertNull(word, suggest(word, prev = null).autocorrect)
    assertTrue(suggest("kuc", prev = "aur").items.contains("kuch"))
  }

  @Test
  fun predictsHinglish() {
    val ctx = WordContext.START.then("kya").then("kar")
    assertTrue(engine.predict(ctx, capitalize = false).items.toString(), engine.predict(ctx, capitalize = false).items.contains("rahe"))
  }

  @Test
  fun hinglishCanBeTurnedOff() {
    val english = Lexicon.read(file.readBytes()).also { it.hinglish = false }
    val e = SuggestionEngine(english, UserHistory())
    assertTrue("nahi isn't a word with Hinglish off", !e.isValid("nahi"))
    assertTrue(e.predict(WordContext.START.then("kya"), capitalize = false).items.none { english.findLenient(it).let { id -> id >= 0 && !english.isSuggestable(id) } })
    // English words that are also Hindi stay
    assertNull(suggest("main", prev = "the", engine = e).autocorrect)
  }

  private fun tapAccuracy(sentences: List<String>, floor: Double, brokeCeiling: Double = 0.005) {
    val sim = TypingSimulator(geometry, seed = 1)
    var words = 0
    var committed = 0
    var broke = 0
    for (sentence in sentences) {
      var context = WordContext.START
      for (target in sentence.split(' ')) {
        val (typed, touches) = sim.tap(target, 0.35f)
        if (typed.isEmpty()) continue
        val result = engine.suggest(typed, touches, sim.keys, context, allowAutocorrect = true).let { it.autocorrect ?: typed }
        words++
        if (result.equals(target, ignoreCase = true)) committed++
        else if (typed.equals(target, ignoreCase = true)) broke++
        context = context.then(target)
      }
    }
    println("tap: committed %.1f%%, broke %.1f%% of %d words".format(100.0 * committed / words, 100.0 * broke / words, words))
    assertTrue("committed accuracy", committed >= words * floor)
    assertTrue("autocorrect must almost never break a right word", broke <= words * brokeCeiling)
  }

  @Test
  fun glideFindsCleanPaths() {
    val sim = TypingSimulator(geometry)
    for (word in listOf("moon", "hello", "keyboard", "the", "don't")) {
      val s = engine.glide(sim.glide(word, 0f, 0f), keys, WordContext("the", false), false, false)
      assertEquals(word, s.typed)
      assertEquals("no case-only duplicates in ${s.items}", s.items.size, s.items.distinctBy { it.lowercase() }.size)
    }
  }

  /**
   * A finger that drifts down off the letters (towards the space bar) before lifting still types
   * the word. Words ending on the bottom row: drifting down from a higher row crosses other letters.
   */
  @Test
  fun glideKeepsTheWordWhenTheFingerDriftsOffTheLetters() {
    val sim = TypingSimulator(geometry)
    for (word in listOf("moon", "from", "public", "seven")) {
      val path = sim.glide(word, 0f, 0f)
      val end = path.last()
      for (rows in listOf(1.5f, 3f)) {
        val drift = (1..10).map { i -> TracePoint(end.x, end.y + rows * keys.keyWidth * i / 10, end.t + i * 8L) }
        assertEquals("$word drifting $rows key widths down", word, engine.glide(path + drift, keys, WordContext("the", false), false, false).typed)
      }
    }
  }

  /** Turning back before reaching "a" (n → almost a → m → e) used to type "be". */
  @Test
  fun glideForgivesTurningBeforeTheKey() {
    fun c(ch: Char) = keys.center(ch)!!
    val (ax, ay) = c('a')
    val turn = (ax + 1.5f * keys.keyWidth) to ay
    val path = resample(listOf(c('n'), turn, c('m'), c('e')), 60).mapIndexed { i, (x, y) -> TracePoint(x, y, i * 8L) }
    assertEquals("name", engine.glide(path, keys, WordContext("my", false), false, false).typed)
  }

  /** Wobbly, corner-cutting swipes of held-out sentences. */
  private fun glideAccuracy(sentences: List<String>, floor: Double) {
    val sim = TypingSimulator(geometry, seed = 2)
    var words = 0
    var right = 0
    for (sentence in sentences) {
      var context = WordContext.START
      for (target in sentence.split(' ')) {
        if (target.count { it.isLetter() } >= 2) {
          words++
          if (engine.glide(sim.glide(target, 0.3f, 0.6f, 0.35f), sim.keys, context, false, false).typed.equals(target, ignoreCase = true)) right++
        }
        context = context.then(target)
      }
    }
    println("glide: right %.1f%% of %d words".format(100.0 * right / words, words))
    assertTrue("glide accuracy", right >= words * floor)
  }

  private companion object {
    val file = File("../app/src/main/assets/dict/en.dict")
    val lexicon: Lexicon by lazy {
      assumeTrue("English pack not built", file.exists())
      Lexicon.read(file.readBytes())
    }
    val geometry = KeyboardGeometry.compute(Layouts.load("qwerty"), 390f, 46f, 6f, 10f, 4f)
    val keys = KeyMap.from(geometry)
    private val numberRow = KeyboardGeometry.compute(Layouts.withNumberRow(Layouts.load("qwerty")), 390f, 46f, 6f, 10f, 4f)
    val numberRowKeys = numberRow.keys
    val numberRowMap = KeyMap.from(numberRow)

    /** Held-out sentences written by :tools; the first 150 keep the test quick. */
    val EVAL: List<String> by lazy { eval("en") }
    val EVAL_HI: List<String> by lazy { eval("hi") }

    private fun eval(name: String): List<String> {
      val stream = EnglishTest::class.java.getResourceAsStream("/eval/$name.txt")
      assumeTrue("held-out sentences not built", stream != null)
      return stream!!.bufferedReader().readLines().filter { it.isNotBlank() }.take(150)
    }

    // A few points under what tools/Evaluate.kt measures, so noise in a change doesn't flake the build
    const val TAP_FLOOR = 0.95
    const val GLIDE_FLOOR = 0.72
    const val HINGLISH_TAP_FLOOR = 0.92
    const val HINGLISH_GLIDE_FLOOR = 0.65

    /** Tweets' looser spelling: variants correct into each other more often than English words do. */
    const val HINGLISH_BROKE_CEILING = 0.012
  }
}
