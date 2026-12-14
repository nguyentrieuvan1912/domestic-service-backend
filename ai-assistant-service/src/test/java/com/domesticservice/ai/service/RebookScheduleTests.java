package com.domesticservice.ai.service;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RebookScheduleTests {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Test
    void readsTerritorialDateAndTimeInVietnamese() {
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(1), LocalTime.of(9, 0)),
            RebookSchedule.parse("Ngày mai lúc 9h", TODAY));
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(2), LocalTime.of(15, 30)),
            RebookSchedule.parse("Chiều thứ bảy lúc 3 giờ rưỡi", TODAY));
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(10), LocalTime.of(14, 30)),
            RebookSchedule.parse("Ngày 20 tháng 12 lúc 14:30", TODAY));
    }

    @Test
    void readsSpokenVietnameseHourAndMinuteWords() {
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(1), LocalTime.of(8, 0)),
            RebookSchedule.parse("Đặt lại cho tôi đơn gần nhất vào tám giờ ngày mai ở địa chỉ cũ", TODAY));
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(1), LocalTime.of(9, 30)),
            RebookSchedule.parse("Chín giờ rưỡi ngày mai", TODAY));
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(1), LocalTime.of(8, 30)),
            RebookSchedule.parse("Tám rưỡi sáng mai", TODAY));
        assertEquals(new RebookSchedule.Parts(TODAY.plusDays(1), LocalTime.of(14, 0)),
            RebookSchedule.parse("Hai giờ chiều ngày mai", TODAY));
        assertEquals(new RebookSchedule.Parts(null, LocalTime.of(15, 0)),
            RebookSchedule.parse("Mười lăm giờ", TODAY));
        assertEquals(new RebookSchedule.Parts(null, LocalTime.of(9, 45)),
            RebookSchedule.parse("Mười giờ kém mười lăm", TODAY));
        assertEquals(new RebookSchedule.Parts(null, LocalTime.of(8, 5)),
            RebookSchedule.parse("Tám giờ năm phút", TODAY));
        assertEquals(new RebookSchedule.Parts(null, LocalTime.of(20, 0)),
            RebookSchedule.parse("Tối tám giờ", TODAY));
    }

    @Test
    void rejectsAmbiguousAndImpossibleSchedules() {
        assertThrows(DateTimeException.class, () -> RebookSchedule.parse("Ngày mai 9h-11h", TODAY));
        assertThrows(DateTimeException.class, () -> RebookSchedule.parse("Ngày mai tám giờ đến mười giờ", TODAY));
        assertThrows(DateTimeException.class, () -> RebookSchedule.parse("31/02 lúc 9h", TODAY));
    }

    @Test
    void formatsBooleanAndCollectionDetailValuesInVietnamese() {
        assertEquals("Có", AiRebookService.formatDetailValue(Boolean.TRUE));
        assertEquals("Không", AiRebookService.formatDetailValue(Boolean.FALSE));
        assertEquals("Có", AiRebookService.formatDetailValue("true"));
        assertEquals("Không", AiRebookService.formatDetailValue("false"));
        assertEquals("Nhà vệ sinh, Phòng bếp", AiRebookService.formatDetailValue(List.of("Nhà vệ sinh", "Phòng bếp")));
    }
}
