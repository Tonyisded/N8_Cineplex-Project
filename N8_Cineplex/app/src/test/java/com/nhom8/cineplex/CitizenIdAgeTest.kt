package com.nhom8.cineplex

import com.nhom8.cineplex.data.CitizenIdAge
import com.nhom8.cineplex.data.DetailSchedule
import com.nhom8.cineplex.data.MockMovies
import org.junit.Assert.*
import org.junit.Test

class CitizenIdAgeTest {
    @Test fun ageIsCalculatedOnReferenceDateAndHonorsBirthdayAndLeapDay() {
        assertEquals(18, CitizenIdAge.ageOnDate("2008-12-06", "2026-12-06"))
        assertEquals(17, CitizenIdAge.ageOnDate("2008-12-06", "2026-12-05"))
        assertEquals(18, CitizenIdAge.ageAt("080612", "2026-06-12"))
        assertEquals(17, CitizenIdAge.ageAt("080612", "2026-06-11"))
        assertEquals(17, CitizenIdAge.ageOnDate("2008-02-29", "2026-02-28"))
        assertEquals(18, CitizenIdAge.ageOnDate("2008-02-29", "2026-03-01"))
    }

    @Test fun vietnam12DigitIdDeterministicallyResolvesCentury() {
        assertEquals("1995-05-10", CitizenIdAge.resolveBirthDateIso("950510", "M", "095123456", "001095123456", "2026-12-06"))
        assertEquals("2008-12-06", CitizenIdAge.resolveBirthDateIso("081206", "F", "308654321", "079308654321", "2026-12-06"))
    }

    @Test fun malformedOrImpossibleChipDatesCannotPassAgeGate() {
        assertNull(CitizenIdAge.ageAt("notdob", "2026-06-12"))
        assertEquals(0, CitizenIdAge.ageAt("260612", "2026-06-12"))
        assertNull(CitizenIdAge.ageAt("991332", "2026-06-12"))
        assertEquals(26, CitizenIdAge.ageAt("000101", "2026-06-12"))
        assertNull(CitizenIdAge.ageOnDate("2027-01-01", "2026-12-06"))
    }

    @Test fun onlyPRatedMoviesDoNotRequireCccd() {
        val base = MockMovies.all.first()
        assertFalse(DetailSchedule.requiresCccd(base.copy(age = "P")))
        for (rating in listOf("K", "T13", "T16", "T18", "NO")) {
            assertTrue(rating, DetailSchedule.requiresCccd(base.copy(age = rating)))
        }
    }
}
