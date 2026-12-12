package com.hectrvictorious.rehearse.landing

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** A made-up day of The Landing, Saturday 12 December 2026, for tests. Nothing in it is anyone's real list. */
object LandingFixture {
    /** 10:00 in the morning, Eastern, that Saturday. */
    const val NOW = 1_797_087_600_000L

    /** A key made for tests only. */
    const val KEY = "Q0xBVURFLVRFU1QtS0VZLTMyLUJZVEVTLUxPTkchISE"

    val key: LandingKey get() = requireNotNull(LandingKey.from(KEY))

    fun docs(): Map<String, JsonObject> = Json.parseToJsonElement(DOCS).jsonObject.mapValues { it.value.jsonObject }

    /** The edition the morning pass would publish: the documents, gzipped, sealed as group [g]. */
    fun edition(key: LandingKey = this.key, asOf: String = "2026-12-12T13:05:00.000Z", g: String = "edition0001", docs: Map<String, JsonObject> = docs(), folded: List<String> = emptyList()): JsonObject {
        val base = JsonObject(
            mapOf(
                "sid" to JsonPrimitive("s-test"),
                "asOf" to JsonPrimitive(asOf),
                "folded" to JsonArray(folded.map(::JsonPrimitive)),
                "docs" to JsonObject(docs),
            ),
        )
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(base.toString().encodeToByteArray()) } }.toByteArray()
        return JsonObject(mapOf("events" to JsonArray(Seal.group(key, "s", zipped, g, NOW - 3_000_000).map { it.json() })))
    }

    private const val DOCS = """
    {
      "days/2026-12-12": {
        "date": "2026-12-12",
        "nameTheDay": "A Saturday for sermon work",
        "today": [
          {"id": "t1", "title": "Coffee and the morning landing", "time": "8:30 AM", "kind": "rhythm"},
          {"id": "t2", "title": "Walk the dog", "time": "3:00 PM", "kind": "rhythm"},
          {"id": "t3", "title": "Draft Sunday's sermon outline", "time": "1:00 PM", "kind": "task", "loopId": "L1"},
          {"id": "t4", "title": "Staff call", "time": "11:00 AM", "kind": "event"},
          {"id": "t5", "title": "Keyboard practice", "time": "Evening", "kind": "rhythm"}
        ],
        "ticks": {"t1": "2026-12-12T13:40:00.000Z"},
        "oneThing": {"title": "Draft Sunday's sermon outline", "loopId": "L1", "firstStep": "Open last week's notes", "minutes": "45"}
      },
      "days/2026-12-11": {
        "date": "2026-12-11",
        "today": [{"id": "y1", "title": "Yesterday's line", "kind": "rhythm"}]
      },
      "loops/L1": {"title": "Draft Sunday's sermon outline", "status": "open", "kind": "task", "area": "church"},
      "loops/L2": {"title": "Fix the shower faucet", "status": "open", "kind": "task", "area": "home"},
      "loops/R1": {"title": "Call the plumbing supply about the faucet", "kind": "reminder", "due": "2026-12-12", "time": "10:30", "status": "open"},
      "loops/R2": {"title": "Take out the recycling", "kind": "reminder", "due": "2026-12-05", "repeat": "weekly", "time": "evening", "status": "open"},
      "loops/R3": {"title": "Return the library books", "kind": "reminder", "due": "2026-12-10", "status": "open"},
      "loops/R4": {"title": "Order ferry tickets", "kind": "reminder", "due": "2026-12-20", "status": "open"},
      "loops/R5": {"title": "Water the plants", "kind": "reminder", "due": "2026-12-01", "repeat": "daily", "status": "done", "doneAt": "2026-12-11T22:00:00.000Z"},
      "inbox/P1": {"kind": "capture", "ref": "add/reminder", "text": "New reminder: Email the deacons", "value": "{\"t\":\"Email the deacons\",\"due\":\"2026-12-12\",\"time\":\"afternoon\",\"repeat\":\"\"}", "at": "2026-12-12T12:00:00.000Z", "day": "2026-12-12", "handled": false},
      "habits/H1": {"title": "Keyboard every evening", "tiny": "play one scale", "status": "building", "startedOn": "2026-12-08", "rhythmId": "t5", "days": {"2026-12-11": "no"}, "miss": {"2026-12-12": "time"}},
      "habits/H0": {"title": "An older habit", "status": "kept", "startedOn": "2026-11-01", "rhythmId": "t2"},
      "meta/config": {"owner": "test"}
    }
    """
}
