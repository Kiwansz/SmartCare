package com.example.smartcare.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpFilterTest {

    private fun item(id: Int, status: String, staffId: Int?) = FollowUpItem(
        followUpId = id,
        appointmentId = id,
        patientId = id,
        patientName = "Patient $id",
        type = "CALL",
        status = status,
        dueDate = "2026-12-01",
        assignedStaffId = staffId
    )

    private val openMine = item(1, "PENDING", staffId = 7)
    private val openOther = item(2, "PENDING", staffId = 8)
    private val doneMine = item(3, "COMPLETED", staffId = 7)
    private val failedOther = item(4, "UNSUCCESSFUL", staffId = 8)
    private val openUnassigned = item(5, "PENDING", staffId = null)
    private val all = listOf(openMine, openOther, doneMine, failedOther, openUnassigned)

    private fun ids(filter: FollowUpFilter, me: Int?) =
        FollowUpRepository.filter(all, filter, me).map { it.followUpId }

    @Test
    fun openShowsOnlyFollowUpsWithoutAResult() {
        assertEquals(listOf(1, 2, 5), ids(FollowUpFilter.OPEN, me = 7))
    }

    @Test
    fun doneShowsCompletedAndUnsuccessful() {
        assertEquals(listOf(3, 4), ids(FollowUpFilter.DONE, me = 7))
    }

    @Test
    fun mineShowsEverythingAssignedToMeOpenOrDone() {
        assertEquals(listOf(1, 3), ids(FollowUpFilter.MINE, me = 7))
        assertEquals(listOf(2, 4), ids(FollowUpFilter.MINE, me = 8))
    }

    @Test
    fun mineIsEmptyWhenIAmNotOnTheStaffList() {
        assertTrue(ids(FollowUpFilter.MINE, me = null).isEmpty())
    }

    @Test
    fun allShowsEverythingInTheGivenOrder() {
        assertEquals(listOf(1, 2, 3, 4, 5), ids(FollowUpFilter.ALL, me = null))
    }

    @Test
    fun filterChipsAreInScreenOrder() {
        assertEquals(
            listOf(FollowUpFilter.OPEN, FollowUpFilter.MINE, FollowUpFilter.DONE, FollowUpFilter.ALL),
            FollowUpFilter.entries
        )
    }

    @Test
    fun missingSqlFunctionIsRecognised() {
        assertTrue(FollowUpRepository.isMissingFunction(Exception("PGRST202: Could not find the function public.delete_follow_up")))
        assertTrue(FollowUpRepository.isMissingFunction(Exception("Could not find the function update_follow_up in the schema cache")))
        assertFalse(FollowUpRepository.isMissingFunction(Exception("[SC] This follow-up no longer exists.")))
        assertFalse(FollowUpRepository.isMissingFunction(Exception()))
    }
}
