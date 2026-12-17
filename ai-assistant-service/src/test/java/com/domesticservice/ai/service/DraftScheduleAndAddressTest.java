package com.domesticservice.ai.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DraftScheduleAndAddressTest {
    private static final List<Map<String, Object>> ADDRESSES = List.of(
        Map.of("id", 10L, "title", "Nhà riêng", "streetAddress", "123 Nguyễn Văn Bảo",
            "ward", "Phường 4", "district", "Gò Vấp", "fullAddress", "123 Nguyễn Văn Bảo, Phường 4, Gò Vấp, TP.HCM", "isDefault", true),
        Map.of("id", 20L, "title", "Công ty", "streetAddress", "88 Lê Lợi",
            "ward", "Bến Nghé", "district", "Quận 1", "fullAddress", "88 Lê Lợi, Bến Nghé, Quận 1, TP.HCM", "isDefault", false)
    );

    @Test
    void extractsExplicitDateTimeAndTitleAddress() {
        var result = DraftScheduleAndAddress.extract("Tôi muốn vệ sinh 2 máy lạnh lúc 9h30 ngày mai ở nhà riêng", ADDRESSES);
        LocalDate tomorrow = LocalDate.now(RebookSchedule.ZONE).plusDays(1);
        assertEquals(tomorrow + "T09:30", result.startsAt());
        assertEquals(10L, result.addressId());
    }

    @Test
    void extractsPeriodTimeAndCompanyAddress() {
        var result = DraftScheduleAndAddress.extract("Đặt dọn nhà vào chiều mai tại Công ty", ADDRESSES);
        LocalDate tomorrow = LocalDate.now(RebookSchedule.ZONE).plusDays(1);
        assertEquals(tomorrow + "T14:00", result.startsAt());
        assertEquals(20L, result.addressId());
    }

    @Test
    void extractsStreetAddressAndDefaultAddress() {
        assertEquals(20L, DraftScheduleAndAddress.extractAddressId("Đặt ở 88 Lê Lợi Quận 1", ADDRESSES));
        assertEquals(10L, DraftScheduleAndAddress.extractAddressId("Dùng địa chỉ mặc định nhé", ADDRESSES));
        assertEquals(10L, DraftScheduleAndAddress.extractAddressId("Làm ở nhà lúc 10h ngày mai", ADDRESSES));
    }

    @Test
    void ignoresPastOrOutOfHoursTime() {
        var today = LocalDateTime.now(RebookSchedule.ZONE);
        assertNull(DraftScheduleAndAddress.extractStartsAt("Đặt vệ sinh máy lạnh lúc 23h ngày mai"));
        assertNotNull(DraftScheduleAndAddress.extractStartsAt("Đặt lúc 10h " + today.plusDays(2).toLocalDate()));
    }
}
