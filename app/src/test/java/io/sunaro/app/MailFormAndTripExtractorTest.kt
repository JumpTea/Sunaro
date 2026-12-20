// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.extract.FormFieldKind
import io.sunaro.app.core.connectors.extract.FormPreviewState
import io.sunaro.app.core.connectors.extract.MailFormExtractor
import io.sunaro.app.core.connectors.extract.TripItineraryExtractor
import io.sunaro.app.core.connectors.extract.TripSegmentKind
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MailFormAndTripExtractorTest {
    private val now = LocalDateTime.of(2026, 5, 10, 12, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun chinesePermissionSlipPreservesValuesAndOptionalFields() {
        val preview = requireNotNull(
            MailFormExtractor.extract(
                "春游活动报名回执",
                """
                    截止时间：2026年5月12日 18:00
                    集合地点：学校南门
                    学生姓名：小明
                    联系电话：____
                    过敏信息（选填）：花生
                    是否参加：是
                    家长签字：
                    费用：50元
                """.trimIndent(),
                now,
            ),
        )
        assertTrue(preview.readOnlyPreview)
        assertFalse(preview.truncated)
        assertEquals("春游活动报名回执", preview.title)
        assertEquals("学校南门", preview.location)
        assertEquals("2026年5月12日 18:00", preview.deadline)
        assertEquals(FormPreviewState.ACTIVE, preview.state)
        val fields = preview.fields.associateBy { it.label }
        assertEquals("小明", fields.getValue("学生姓名").value)
        assertEquals("", fields.getValue("联系电话").value)
        assertEquals(FormFieldKind.CONTACT, fields.getValue("联系电话").kind)
        assertFalse(fields.getValue("过敏信息").required)
        assertEquals("花生", fields.getValue("过敏信息").value)
        assertEquals(FormFieldKind.CHOICE, fields.getValue("是否参加").kind)
        assertEquals(FormFieldKind.SIGNATURE, fields.getValue("家长签字").kind)
        assertEquals(FormFieldKind.PAYMENT, fields.getValue("费用").kind)
    }

    @Test
    fun englishFieldTripFormIsReadOnly() {
        val preview = requireNotNull(
            MailFormExtractor.extract(
                "Field Trip Permission Slip",
                """
                    Return by May 11, 2026
                    Location: Science Museum
                    Student name: Alex
                    Date of birth:
                    Emergency contact:
                    Allergies (optional):
                    Parent signature:
                    Payment: $15
                """.trimIndent(),
                now,
            ),
        )
        assertTrue(preview.readOnlyPreview)
        assertEquals("Science Museum", preview.location)
        assertEquals("May 11, 2026", preview.deadline)
        assertEquals("Alex", preview.fields.first { it.label == "Student name" }.value)
        assertTrue(preview.fields.any { it.kind == FormFieldKind.DATE })
        assertTrue(preview.fields.any { it.kind == FormFieldKind.CONTACT })
        assertTrue(preview.fields.any { it.kind == FormFieldKind.SIGNATURE })
        assertTrue(preview.fields.any { it.kind == FormFieldKind.PAYMENT })
        assertFalse(preview.fields.first { it.label == "Allergies" }.required)
    }

    @Test
    fun cancellationTakesPriorityOverExpiry() {
        for (subject in listOf("活动已取消", "取消报名", "Field Trip Cancelled", "Registration canceled")) {
            val preview = requireNotNull(MailFormExtractor.extract(subject, "Deadline: 2020-01-01", now))
            assertEquals(FormPreviewState.CANCELLED, preview.state)
            assertTrue(preview.readOnlyPreview)
            assertTrue(preview.statusNote.isNotBlank())
        }
    }

    @Test
    fun dateOnlyDeadlineIncludesWholeLocalDay() {
        fun state(date: String) = MailFormExtractor.extract("问卷", "截止日期: $date", now)?.state
        assertEquals(FormPreviewState.EXPIRED, state("2026/05/09"))
        assertEquals(FormPreviewState.EXPIRED, state("2026-05-10 11:59"))
        assertEquals(FormPreviewState.ACTIVE, state("2026-05-10"))
        assertEquals(FormPreviewState.ACTIVE, state("May 10, 2026 1:00 PM"))
        assertEquals(FormPreviewState.ACTIVE, state("2026-02-30"))
    }

    @Test
    fun ordinaryMailHasNoPreview() {
        assertNull(MailFormExtractor.extract("周末见", "最近怎么样? What is your name?"))
        assertNull(TripItineraryExtractor.extract("Hello", "周末一起吃饭吧, see you at 12:30"))
        assertNull(TripItineraryExtractor.extract("", ""))
        assertNull(MailFormExtractor.extract("", ""))
    }

    @Test
    fun japanTripSortedWithHotelAndMeetingDetails() {
        val trip = requireNotNull(
            TripItineraryExtractor.extract(
                "Japan itinerary",
                """
                    JL874 Osaka -> Tokyo 2026-06-04 11:00-12:30
                    2026-06-02 10:00-11:30 Meeting at Tokyo Office
                    Hotel Sakura
                    Check-in: 2026-06-01 16:00
                    Check-out: 2026-06-02 09:00
                    2026-06-01 08:00-12:00 Flight CA925 PEK → NRT
                    高铁 G101 北京南至上海虹桥 2026-05-31 06:00-10:30
                """.trimIndent(),
            ),
        )
        assertEquals("Japan itinerary", trip.title)
        assertEquals(listOf("G101", "CA925", "", "", "JL874"), trip.segments.map { it.code })
        val (train, plane, hotel, meeting) = trip.segments
        assertEquals(TripSegmentKind.TRAIN, train.kind)
        assertEquals("北京南", train.origin)
        assertEquals("上海虹桥", train.destination)
        assertEquals(TripSegmentKind.FLIGHT, plane.kind)
        assertEquals("PEK", plane.origin)
        assertEquals("NRT", plane.destination)
        assertEquals(TripSegmentKind.HOTEL, hotel.kind)
        assertEquals("2026-06-01T16:00:00", hotel.startTimeIso)
        assertEquals("2026-06-02T09:00:00", hotel.endTimeIso)
        assertEquals(TripSegmentKind.MEETING, meeting.kind)
        assertEquals("Tokyo Office", meeting.location)
        assertTrue(trip.missingInfo.toString(), trip.missingInfo.isEmpty())
        assertTrue(trip.conflicts.isEmpty())
    }

    @Test
    fun overlapsUseSortedIndicesAndExcludeTouchingEndpoints() {
        val trip = requireNotNull(
            TripItineraryExtractor.extract(
                "行程",
                """
                    2026年6月3日
                    会议 地点:大厅 11:00-12:00
                    NH962 HND -> SHA 09:00-11:00
                    接机 10:30-11:30
                    D302
                """.trimIndent(),
            ),
        )
        assertEquals(TripSegmentKind.TRANSFER, trip.segments[1].kind)
        assertEquals(listOf(0 to 1, 1 to 2), trip.conflicts.map { it.firstIndex to it.secondIndex })
        assertEquals("D302", trip.segments.last().code)
        assertEquals(3, trip.missingInfo.count { "D302" in it })
    }

    @Test
    fun formatControlsAndFullwidthTextCannotHideStatusOrCodes() {
        val preview = MailFormExtractor.extract("报\u200B名", "已\u202E取\u0000消\n姓\u200D名:")
        assertEquals(FormPreviewState.CANCELLED, preview?.state)
        assertEquals("姓名", preview?.fields?.single()?.label)
        val trip = TripItineraryExtractor.extract("行程", "Ｍ\u200BＵ５７５\nＣ\u20662001")
        assertEquals(listOf("MU575", "C2001"), trip?.segments?.map { it.code })
    }

    @Test
    fun oversizedMailCannotChangePreviewBeyondSharedBudget() {
        val padding = "x".repeat(1_000_000)
        val form = requireNotNull(MailFormExtractor.extract("活动报名", "姓名:\n$padding\n已取消", now))
        assertTrue(form.truncated)
        assertEquals(FormPreviewState.ACTIVE, form.state)
        val trip = requireNotNull(TripItineraryExtractor.extract("行程", "G101\n$padding\nJL874"))
        assertTrue(trip.truncated)
        assertEquals("G101", trip.segments.single().code)
        assertFalse(requireNotNull(MailFormExtractor.extract("报名", "x".repeat(23_998))).truncated)
        assertTrue(requireNotNull(MailFormExtractor.extract("报名", "ﬃ".repeat(10_000))).truncated)
    }
}
