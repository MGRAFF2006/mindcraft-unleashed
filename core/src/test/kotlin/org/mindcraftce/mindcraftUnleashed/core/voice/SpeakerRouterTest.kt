package org.mindcraftce.mindcraftUnleashed.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.SegmenterConfig
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import java.util.UUID

class SpeakerRouterTest {
    private var now = 0L
    private var config = VoiceConfig(enabled = true)
    private val names = HashMap<UUID, String>()
    private val utterances = mutableListOf<Utterance>()
    private val starts = mutableListOf<String>()
    private val ends = mutableListOf<String>()

    private val router = SpeakerRouter({ config }, { names[it] }, { null }, object : SpeakerRouter.Listener {
        override fun onStart(speaker: Speaker, line: String?, distance: Double?) { starts += speaker.name }
        override fun onEnd(speaker: Speaker, durationMs: Long) { ends += speaker.name }
        override fun onUtterance(utterance: Utterance) { utterances += utterance }
    }, { now })

    private fun named(name: String) = UUID.nameUUIDFromBytes(name.toByteArray()).also { names[it] = name }

    private fun play(vararg streams: Triple<VoiceStream, LongRange, Int>) {
        val end = streams.maxOf { it.second.last }
        while (now <= end) {
            for ((s, window, hz) in streams) if (now in window) router.frame("t", s, loudFrame(hz))
            router.poll()
            now += Pcm.FRAME_MS
        }
    }

    private fun idle(ms: Long) {
        val until = now + ms
        while (now < until) {
            router.poll()
            now += Pcm.FRAME_MS
        }
    }

    @Test
    fun overlappingSpeakersProduceSeparateUtterances() {
        val ids = listOf("Alice", "Bob", "Cara", "Dan", "Eve").map(::named)
        play(*ids.mapIndexed { i, id -> Triple(player(id), (i * 200L)..(i * 200L + 1500), 300 + i * 100) }.toTypedArray())
        idle(1000)

        assertEquals(listOf("Alice", "Bob", "Cara", "Dan", "Eve"), utterances.sortedBy { it.startedAt }.map { it.speaker.name })
        assertEquals(5, starts.size)
        assertEquals(5, ends.size)
        val alice = utterances.first { it.speaker.name == "Alice" }
        assertTrue(alice.durationMs in 1400..1600, "expected ~1.5s, got ${alice.durationMs}")
        assertTrue(alice.overlapsWith.containsAll(listOf("Bob", "Cara", "Dan", "Eve")), alice.overlapsWith.toString())
        val eve = utterances.first { it.speaker.name == "Eve" }
        assertTrue("Alice" in eve.overlapsWith, eve.overlapsWith.toString())
    }

    @Test
    fun testSamePlayerOnTwoLinesMerges() {
        val id = named("Alice")
        val group = player(id, line = "group", stream = UUID.randomUUID())
        play(Triple(player(id), 0L..1000L, 400), Triple(group, 0L..1000L, 400))
        idle(1000)

        assertEquals(1, utterances.size)
        assertEquals(1, starts.size)
        assertTrue(utterances[0].durationMs in 900..1100, "unexpected duration ${utterances[0].durationMs}")
    }

    @Test
    fun closingOneStreamKeepsSpeakerActiveUntil() {
        val id = named("Alice")
        val prox = player(id)
        val group = player(id, line = "group", stream = UUID.randomUUID())
        play(Triple(prox, 0L..400L, 400))
        router.frame("t", group, loudFrame())
        router.closed("t", prox)
        assertEquals(0, ends.size)
        router.closed("t", group)
        assertEquals(listOf("Alice"), ends)
        assertEquals(1, utterances.size)
    }

    @Test
    fun segmentsLongSpeech() {
        config = config.copy(segmenter = SegmenterConfig(endSilenceMs = 700, minUtteranceMs = 300, maxUtteranceMs = 2000))
        val alice = named("Alice")
        play(Triple(player(alice), 0L..5000L, 400))
        idle(1000)
        assertEquals(3, utterances.size, "expected 5s split at 2s: ${utterances.map { it.durationMs }}")
        assertEquals(1, ends.size)

        utterances.clear()
        val bob = named("Bob")
        play(Triple(player(bob), now..now + 100, 400))
        idle(1000)
        assertEquals(0, utterances.size, "100ms clip should be dropped")
    }

    @Test
    fun trimsLeading() {
        val id = named("Alice")
        val s = player(id)
        repeat(10) {
            router.frame("t", s, quietFrame())
            now += 20
        }
        repeat(25) {
            router.frame("t", s, loudFrame())
            now += 20
        }
        repeat(10) {
            router.frame("t", s, quietFrame())
            now += 20
        }
        idle(1000)
        assertEquals(1, utterances.size)
        assertEquals(500, utterances[0].durationMs)
        assertEquals(200, utterances[0].startedAt)
    }

    @Test
    fun filtersIgnored() {
        val alice = named("Alice")
        val bob = named("Bob")
        val far = named("Far")
        config = config.copy(ignore = listOf("bob"))
        val music = VoiceStream(UUID.randomUUID(), null, VoiceStream.Kind.OTHER, null, null)
        play(Triple(player(alice), 0L..500L, 400), Triple(player(bob), 0L..500L, 500),
            Triple(player(far, distance = 80.0), 0L..500L, 600), Triple(music, 0L..500L, 700))
        idle(1000)
        assertEquals(listOf("Alice"), utterances.map { it.speaker.name })

        utterances.clear()
        config = config.copy(ignore = emptyList(), listen = "allow", allow = listOf("Bob"))
        play(Triple(player(alice), now..now + 500, 400), Triple(player(bob), now..now + 500, 500))
        idle(1000)
        assertEquals(listOf("Bob"), utterances.map { it.speaker.name })

        utterances.clear()
        config = config.copy(listen = "all")
        router.ignore("alice", true)
        play(Triple(player(alice), now..now + 500, 400))
        idle(1000)
        assertEquals(0, utterances.size)
    }

    @Test
    fun talkingNowListsOnlyCurrentSpeakers() {
        val alice = named("Alice")
        val bob = named("Bob")
        play(Triple(player(alice), 0L..400L, 400), Triple(player(bob), 0L..400L, 500))
        assertEquals(setOf("Alice", "Bob"), router.speakingNow().toSet())
        idle(1000)
        assertEquals(emptyList<String>(), router.speakingNow())
        assertEquals(2, router.speakers().size)
    }
}
