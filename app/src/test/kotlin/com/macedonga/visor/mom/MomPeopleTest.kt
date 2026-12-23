package com.macedonga.visor.mom

import com.macedonga.visor.phone.ContactNumber
import org.junit.Assert.assertEquals
import org.junit.Test

class MomPeopleTest {
    private val josh = ContactNumber(1, "Josh", "207-555-0101", "mobile", false)
    private val ruthHome = ContactNumber(2, "Ruth", "207-555-0102", "home", false)
    private val ruthCell = ContactNumber(2, "Ruth", "207-555-0103", "mobile", false)
    private val al = ContactNumber(3, "Al", "207-555-0104", "home", false)

    @Test
    fun joshFirstThenTheStarredEachOnce() {
        val people = familyOf(josh, listOf(al, josh, ruthHome, ruthCell), listOf(ContactNumber(0, "Dentist", "207-555-0199", "", false)))
        assertEquals(listOf("Josh", "Al", "Ruth"), people.map { it.name })
        assertEquals("207-555-0103", people[2].call)
    }

    @Test
    fun aLandlineIsCalledButNotTexted() {
        val person = familyOf(null, listOf(al), emptyList()).single()
        assertEquals("207-555-0104", person.call)
        assertEquals(null, person.text)
    }

    @Test
    fun aMainLandlineIsCalledAndTheMobileTexted() {
        val person = familyOf(null, listOf(ruthHome.copy(primary = true), ruthCell), emptyList()).single()
        assertEquals("207-555-0102", person.call)
        assertEquals("207-555-0103", person.text)
    }

    @Test
    fun withNoOneStarredThoseSheTalksWithMost() {
        val called = (1..6).map { ContactNumber(0, "P$it", "207-555-020$it", "", false) }
        // Josh's number under another name in the call history is still Josh.
        val people = familyOf(josh, emptyList(), listOf(ContactNumber(0, "Joshua", "+1 (207) 555-0101", "", false)) + called)
        assertEquals(listOf("Josh", "P1", "P2", "P3"), people.map { it.name })
    }
}
