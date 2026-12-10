package com.noop.personal

import com.noop.analytics.StageSegment
import com.noop.data.DismissedSleep
import com.noop.data.JournalEntry
import com.noop.data.WorkoutRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Load, the sleep-start check, journal overlap, heat cuts, the route trend and the journal answers the app gives. */
class Build20Test {

    private val zone: ZoneId = ZoneId.of("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toEpochSecond()

    // ---- Load ----

    @Test
    fun loadUndoesEffortsLogarithmAndNothingElse() {
        val d = 7201.0
        // Several injected loads, each recovered through Effort and back, not one matching case.
        for (load in listOf(0.5, 20.0, 132.0, 264.0, 600.0, 3000.0, 7200.0)) {
            assertEquals(load, LoadMath.fromEffort(LoadMath.toEffort(load, d), d), load * 1e-9)
        }
        assertEquals(100.0, LoadMath.toEffort(7200.0, d), 1e-9)
        assertEquals(0.0, LoadMath.fromEffort(0.0, d), 0.0)
        assertEquals(0.0, LoadMath.fromEffort(50.0, 1.0), 0.0)
        // Twice the work is twice the load, while Effort moves only a few points.
        val one = LoadMath.toEffort(132.0, d)
        val two = LoadMath.toEffort(264.0, d)
        assertTrue(two - one < 8.0)
        assertEquals(2.0, LoadMath.fromEffort(two, d) / LoadMath.fromEffort(one, d), 0.02)
    }

    @Test
    fun todaysLoadIsSetAgainstTheMiddleOfEarlierDays() {
        val d = 7201.0
        val loads = listOf(100.0, 120.0, 140.0, 160.0, 180.0, 200.0, 220.0)
        val days = loads.mapIndexed { i, l -> "2026-11-%02d".format(i + 1) to LoadMath.toEffort(l, d) as Double? }
        val view = LoadMath.view(days + ("2026-11-08" to LoadMath.toEffort(320.0, d)), "2026-11-08", d)!!
        assertEquals(320.0, view.today, 1e-6)
        assertEquals(160.0, view.usual!!, 1e-6)
        assertEquals(2.0, view.ratio!!, 1e-6)
        assertEquals("2.0× your usual day", LoadMath.headline(view))
        assertTrue(LoadMath.detail(view).contains("Load 320 so far today. Your usual full day is 160."))
        assertEquals("About your usual day", LoadMath.headline(view.copy(ratio = 1.05)))
        // Too few earlier days: the number alone, with no comparison invented.
        val thin = LoadMath.view(days.take(3) + ("2026-11-08" to LoadMath.toEffort(320.0, d)), "2026-11-08", d)!!
        assertNull(thin.usual)
        assertEquals("320", LoadMath.headline(thin))
        assertNull("no Effort today, no Load", LoadMath.view(days, "2026-11-20", d))
        assertNull(LoadMath.view(days + ("2026-11-08" to null), "2026-11-08", d))
    }

    // ---- Sleep start ----

    private fun usualNights(): List<Pair<Long, Long>> =
        (1..8).map { at(it, 21, 20 + it) to at(it + 1, 6, 0) }

    @Test
    fun theUsualBedtimeIsTheMiddleStartEvenAcrossMidnight() {
        assertEquals(21 * 60 + 25, SleepStartCheck.usualBedtimeMinute(usualNights(), zone))
        val late = listOf(at(1, 23, 40), at(3, 0, 10), at(4, 23, 50), at(6, 0, 30), at(7, 0, 0)).map { it to it + 7 * 3600L }
        assertEquals(0, SleepStartCheck.usualBedtimeMinute(late, zone))
        assertNull("too few nights", SleepStartCheck.usualBedtimeMinute(usualNights().take(4), zone))
        // Naps and other early starts do not pull the usual bedtime earlier.
        val withEarly = usualNights() + (at(10, 17, 18) to at(11, 5, 45)) + (at(12, 13, 0) to at(12, 13, 40))
        assertEquals(21 * 60 + 25, SleepStartCheck.usualBedtimeMinute(withEarly, zone))
    }

    @Test
    fun anEarlyNightIsOfferedTheEndOfTheLastSpellAwakeBeforeBed() {
        val start = at(16, 17, 18)
        val end = at(17, 5, 45)
        val stages = listOf(
            StageSegment(start, at(16, 19, 0), "light"),
            StageSegment(at(16, 19, 0), at(16, 19, 4), "wake"), // too short to be going to bed
            StageSegment(at(16, 19, 4), at(16, 21, 2), "light"),
            StageSegment(at(16, 21, 2), at(16, 21, 14), "wake"),
            StageSegment(at(16, 21, 14), end, "deep"),
        )
        val early = SleepStartCheck.check(start, end, stages, 21 * 60 + 25, zone)!!
        assertEquals(at(16, 21, 14), early.suggestedStart)
        assertTrue(early.fromStages)
        // A different night, a different spell: the suggestion follows the stages, not a fixed time.
        val other = stages.map { if (it.stage == "wake" && it.end == at(16, 21, 14)) StageSegment(at(16, 20, 40), at(16, 20, 55), "wake") else it }
        assertEquals(at(16, 20, 55), SleepStartCheck.check(start, end, other, 21 * 60 + 25, zone)!!.suggestedStart)
        // No stage timeline: the usual bedtime, and the card says so.
        val plain = SleepStartCheck.check(start, end, emptyList(), 21 * 60 + 25, zone)!!
        assertEquals(at(16, 21, 25), plain.suggestedStart)
        assertFalse(plain.fromStages)
    }

    @Test
    fun ordinaryNightsAndNapsAreNotAskedAbout() {
        val usual = 21 * 60 + 25
        assertNull("a normal night", SleepStartCheck.check(at(16, 21, 30), at(17, 6, 0), emptyList(), usual, zone))
        assertNull("an early night, but not far ahead of usual", SleepStartCheck.check(at(16, 19, 50), at(17, 5, 0), emptyList(), 20 * 60 + 30, zone))
        assertNull("an afternoon nap", SleepStartCheck.check(at(16, 15, 0), at(16, 16, 30), emptyList(), usual, zone))
        assertNull("no usual bedtime known yet", SleepStartCheck.check(at(16, 17, 18), at(17, 5, 45), emptyList(), null, zone))
        assertNotNull(SleepStartCheck.check(at(16, 19, 37), at(17, 5, 22), emptyList(), usual, zone))
    }

    @Test
    fun aDeletedSleepWindowDropsOffTheListAfterAFewDays() {
        val now = at(20, 12)
        val old = DismissedSleep("d", at(1, 12, 24), at(1, 14, 22))
        val fresh = DismissedSleep("d", at(19, 13), at(19, 14))
        assertEquals(listOf(fresh), SleepStartCheck.listedDeleted(listOf(old, fresh), now))
        assertTrue(SleepStartCheck.listedDeleted(listOf(old), now).isEmpty())
    }

    // ---- Journal overlap ----

    @Test
    fun answersThatFallOnTheSameDaysAreNamed() {
        val all = (1..40).map { "d%02d".format(it) }.toSet()
        val alcohol = setOf("d01", "d02", "d03", "d04", "d05", "d06", "d07", "d08")
        val shared = setOf("d01", "d02", "d03", "d04", "d05", "d06", "d07", "d20", "d21", "d22")
        val herbalTea = all - "d09" // yes nearly every day: overlaps everything, explains nothing
        val yes = mapOf("Alcohol?" to alcohol, "Shared bed?" to shared, "Herbal tea?" to herbalTea, "Rare?" to setOf("d30", "d31"))
        val no = mapOf("Alcohol?" to all - alcohol, "Shared bed?" to all - shared, "Herbal tea?" to setOf("d09"), "Rare?" to all - setOf("d30", "d31"))
        val notes = JournalOverlap.notes(yes, no)
        assertEquals(listOf(OverlapNote("Shared bed?", 7, 8)), notes.getValue("Alcohol?"))
        assertEquals(listOf(OverlapNote("Alcohol?", 7, 10)), notes.getValue("Shared bed?"))
        assertNull("too few yes days to say anything", notes["Rare?"])
        assertNull(notes["Herbal tea?"])
        assertEquals(
            "Same days as another answer: 7 of 8 were also “Shared bed?” days. This comparison cannot tell them apart.",
            JournalOverlap.text(notes.getValue("Alcohol?")),
        )
        // Days the other question was never answered count neither way.
        val unanswered = JournalOverlap.notes(mapOf("A?" to alcohol, "B?" to setOf("d01", "d02", "d03")), mapOf("A?" to all - alcohol, "B?" to (setOf("d04") + (10..19).map { "d$it" })))
        assertEquals(listOf(OverlapNote("B?", 3, 4)), unanswered.getValue("A?"))
        // A supplement ticked every day for a week lines up with anything; it gets no note.
        val daily = JournalOverlap.notes(mapOf("Zinc?" to setOf("d01", "d02", "d03", "d04"), "Read?" to setOf("d01", "d02", "d03", "d04", "d30")), mapOf("Read?" to all - setOf("d01", "d02", "d03", "d04", "d30")))
        assertNull(daily["Zinc?"])
    }

    // ---- Heat cut ----

    private val now = at(25, 12)
    private fun workout(startH: Int, startM: Int, endH: Int, endM: Int, source: String = "manual") = WorkoutRow(
        deviceId = "my-whoop", startTs = at(24, startH, startM), endTs = at(24, endH, endM), sport = "Workout", source = source,
        avgHr = 106, maxHr = 158, strain = 41.8, energyKcal = 517.0, notes = "gym",
    )

    @Test
    fun aSaunaAtTheEndIsCutOffAndTheRestStaysAWorkout() {
        val row = workout(14, 28, 15, 41)
        val (from, to) = HeatCut.defaultWindow(row)
        assertEquals(at(24, 15, 21) to at(24, 15, 41), from to to)
        val plan = HeatCut.plan(row, RecoveryKind.SAUNA, from, to, now)!!
        assertEquals("Workout", plan.replacement.sport)
        assertEquals(row.startTs to at(24, 15, 21), plan.replacement.startTs to plan.replacement.endTs)
        assertNull("figures for the whole stretch are worked out again", plan.replacement.avgHr)
        assertNull(plan.replacement.strain)
        assertEquals("gym", plan.replacement.notes)
        assertEquals(1, plan.added.size)
        assertEquals("Sauna", plan.added[0].sport)
        assertEquals(at(24, 15, 21) to at(24, 15, 41), plan.added[0].startTs to plan.added[0].endTs)
        assertTrue(RecoveryActivities.isRecovery(plan.added[0].sport))
        assertEquals("Workout 14:28 to 15:21. Sauna 15:21 to 15:41.", HeatCut.summary(plan) { ts -> "%02d:%02d".format((ts - at(24, 0)) / 3600, (ts - at(24, 0)) % 3600 / 60) })
    }

    @Test
    fun aSaunaInTheMiddleLeavesAWorkoutEitherSide() {
        val row = workout(14, 0, 16, 0)
        val plan = HeatCut.plan(row, RecoveryKind.STEAM, at(24, 14, 40), at(24, 15, 0), now)!!
        assertEquals(row.startTs to at(24, 14, 40), plan.replacement.startTs to plan.replacement.endTs)
        assertEquals(listOf("Steam room", "Workout"), plan.added.map { it.sport })
        assertEquals(at(24, 15, 0) to row.endTs, plan.added[1].startTs to plan.added[1].endTs)
    }

    @Test
    fun aWholeWorkoutBecomesTheHeatSessionItself() {
        val row = workout(16, 53, 17, 13)
        assertEquals(row.startTs to row.endTs, HeatCut.defaultWindow(row))
        val plan = HeatCut.plan(row, RecoveryKind.BATH, row.startTs, row.endTs, now)!!
        assertEquals("Hot bath", plan.replacement.sport)
        assertEquals(row.startTs to row.endTs, plan.replacement.startTs to plan.replacement.endTs)
        assertTrue(plan.added.isEmpty())
        // A sliver either side is folded into the heat rather than kept as a two-minute workout.
        val nearly = HeatCut.plan(row, RecoveryKind.SAUNA, row.startTs + 120, row.endTs - 120, now)!!
        assertTrue(nearly.added.isEmpty())
        assertEquals("Sauna", nearly.replacement.sport)
    }

    @Test
    fun theWindowStaysInsideTheWorkoutAndOnlyEditableRowsAreOffered() {
        val row = workout(14, 0, 15, 0)
        assertEquals(row.startTs to row.startTs + 60, HeatCut.clamp(row, row.startTs - 900, row.startTs - 600))
        assertEquals(row.endTs - 60 to row.endTs, HeatCut.clamp(row, row.endTs + 600, row.endTs + 900))
        assertTrue(HeatCut.canCut(row))
        assertFalse("already a heat session", HeatCut.canCut(row.copy(sport = "Sauna")))
        assertFalse("imported history is read-only", HeatCut.canCut(row.copy(source = "whoop")))
    }

    // ---- Route trend ----

    private fun run(daysAgo: Int, hr: Int, minutes: Double = 42.0) = RouteRun(now - daysAgo * 86_400L, "Running", 6550.0, minutes, hr)

    @Test
    fun fourRunsInARowAtAHigherHeartRateAreCalledOut() {
        val before = listOf(143, 142, 149, 144, 145, 143, 151, 142).mapIndexed { i, hr -> run(10 + i * 3, hr) }
        val recent = listOf(156, 154, 149, 153).mapIndexed { i, hr -> run(1 + i * 2, hr) }
        val text = RouteBenchmark.trend(RouteGroup("Running", 6550.0, recent + before))!!
        assertTrue(text, text.startsWith("Your last 4 runs here averaged 154 bpm, 10 higher than the 8 before them (144 bpm), at the same pace."))
        // A different size of change gives a different figure, and a fall reads as a fall.
        val fitter = listOf(137, 138, 136, 139).mapIndexed { i, hr -> run(1 + i * 2, hr) }
        assertTrue(RouteBenchmark.trend(RouteGroup("Running", 6550.0, fitter + before))!!.contains("6 lower"))
        assertNull("level heart rate", RouteBenchmark.trend(RouteGroup("Running", 6550.0, before.take(4) + before)))
        val faster = listOf(156, 154, 149, 153).mapIndexed { i, hr -> run(1 + i * 2, hr, minutes = 38.0) }
        assertNull("a faster pace explains a higher heart rate", RouteBenchmark.trend(RouteGroup("Running", 6550.0, faster + before)))
        assertNull("too few earlier runs", RouteBenchmark.trend(RouteGroup("Running", 6550.0, recent + before.take(3))))
    }

    // ---- Journal answers the app gives ----

    @Test
    fun theChecklistAnswersTheOldMagnesiumQuestionToo() {
        val glycinate = Supplement("mg", "Magnesium glycinate", "", DaySlot.EVENING)
        val zinc = Supplement("zn", "Zinc", "22mg", DaySlot.MORNING)
        val config = MyDayConfig(supplements = listOf(zinc, glycinate))
        val rows = MyDayActions.journalRows(config, setOf("mg"), "2026-11-20")
        assertEquals(
            mapOf("Did you take Zinc?" to false, "Did you take Magnesium glycinate?" to true, "Did you take magnesium?" to true),
            rows.associate { it.question to it.answeredYes },
        )
        assertEquals(false, MyDayActions.journalRows(config, setOf("zn"), "2026-11-20").first { it.question == "Did you take magnesium?" }.answeredYes)
        // No magnesium in the stack, or one already using that very question: no extra row.
        assertNull(PersonalJournalAuto.magnesiumAlias(MyDayConfig(supplements = listOf(zinc)), emptySet(), "2026-11-20"))
        assertNull(PersonalJournalAuto.magnesiumAlias(MyDayConfig(supplements = listOf(Supplement("m", "Magnesium", "", DaySlot.EVENING))), emptySet(), "2026-11-20"))
        assertEquals(setOf("Did you eat close to bedtime?", "Did you take magnesium?"), PersonalJournalAuto.questions(config))
        assertEquals(setOf("Did you eat close to bedtime?"), PersonalJournalAuto.questions(MyDayConfig(supplements = listOf(zinc))))
    }

    @Test
    fun lateEatingIsOnlyAnsweredWhenBothTimesAreKnown() {
        assertEquals(false, PersonalJournalAuto.ateCloseToBedtime(at(16, 15, 10), at(16, 21, 30)))
        assertEquals(true, PersonalJournalAuto.ateCloseToBedtime(at(16, 21, 0), at(16, 23, 40)))
        assertEquals("exactly three hours is not close", false, PersonalJournalAuto.ateCloseToBedtime(at(16, 18, 30), at(16, 21, 30)))
        assertNull(PersonalJournalAuto.ateCloseToBedtime(null, at(16, 21, 30)))
        assertNull(PersonalJournalAuto.ateCloseToBedtime(at(16, 15, 10), null))
        assertNull("a meal after the night began belongs to another night", PersonalJournalAuto.ateCloseToBedtime(at(16, 22, 0), at(16, 21, 30)))
        @Suppress("UNUSED_VARIABLE") val unused: JournalEntry? = null
    }

    // ---- Morning pre-fill ----

    @Test
    fun yesterdaysOwnAnswersAreCopiedForwardButNotTheAppsOrRetiredOnes() {
        val notCopied = setOf("did you take zinc?", "did you move after meals?", "did you have caffeine late in the day?")
        // Only the app has written today: the day still needs its pre-fill.
        assertTrue(PersonalJournal.needsPrefill(setOf("Did you take Zinc?", "Did you move after meals?"), notCopied))
        assertTrue(PersonalJournal.needsPrefill(emptySet(), notCopied))
        // One answer given by hand: the day is started and nothing is copied over it.
        assertFalse(PersonalJournal.needsPrefill(setOf("Did you take Zinc?", "Did you drink any alcohol?"), notCopied))
        val yesterday = mapOf(
            "Did you drink any alcohol?" to false, "Did you read before bed?" to true,
            "Did you take Zinc?" to true, "Did you have caffeine late in the day? " to false,
        )
        assertEquals(
            mapOf("Did you drink any alcohol?" to false, "Did you read before bed?" to true),
            PersonalJournal.copiedForward(yesterday, notCopied),
        )
    }
}
