package com.nhom8.cineplex

import com.nhom8.cineplex.data.CitizenIdAge
import org.junit.Assert.*
import org.junit.Test

class CitizenIdAgeTest {
    @Test fun ageIsCalculatedOnScreeningDateAndHonorsBirthday() {
        assertEquals(18, CitizenIdAge.ageAt("080612", "2026-06-12"))
        assertEquals(17, CitizenIdAge.ageAt("080612", "2026-06-11"))
        assertEquals(18, CitizenIdAge.ageAt("080229", "2026-03-01"))
    }

    @Test fun malformedOrImpossibleChipDatesCannotPassAgeGate() {
        assertNull(CitizenIdAge.ageAt("notdob", "2026-06-12"))
        assertEquals(0, CitizenIdAge.ageAt("260612", "2026-06-12"))
        assertNull(CitizenIdAge.ageAt("991332", "2026-06-12"))
        assertEquals(26, CitizenIdAge.ageAt("000101", "2026-06-12"))
    }
}
