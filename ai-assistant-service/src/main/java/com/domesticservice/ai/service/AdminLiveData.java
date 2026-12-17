package com.domesticservice.ai.service;

import com.domesticservice.common.web.ServiceHttpClient;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class AdminLiveData {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Pattern LOOKUP = words("bao nhieu|may (?:don|nguoi|yeu cau)|co may|dem|liet ke|danh sach|"
        + "trang thai|tinh trang|tien do|tra cuu|kiem tra|xem|cho biet|gan nhat|moi nhat|hien tai|hien co|dang co|"
        + "hom nay|hom qua|thang nay|thang truoc|nam nay|thuc te|so lieu|tong so|ty le");
    private static final Pattern GUIDE = words("huong dan|cach|the nao|nhu nao|o dau|muc nao|vao dau|quy trinh|lam sao");
    private static final Pattern NUMBER = Pattern.compile("(?iu)(?:#\\s*|\\bid[ :#]+)([1-9]\\d{0,18})\\b");
    private static final Pattern RECORD_NUMBER = words("(?:don(?: hang)?|yeu cau|ung vien|nhan vien|khach hang) (?:so )?([1-9]\\d{0,18})");
    private static final Pattern BOOKING_CODE = Pattern.compile("(?i)\\bBK-[A-Z0-9]+(?:-[A-Z0-9]+)*\\b");
    private static final Pattern YEAR = words("(?:nam |thang (?:1[0-2]|0?[1-9]) )(20[2-9][0-9]|2100)");
    private static final Pattern MONTH = words("thang (1[0-2]|0?[1-9])");
    private static final Pattern DATE = Pattern.compile("(?<![0-9])([0-3]?[0-9])/([01]?[0-9])(?:/(20[2-9][0-9]|2100))?(?![0-9/])");
    private static final Pattern UNSUPPORTED_PERIOD = words("tuan nay|tuan truoc|quy nay|quy truoc|nam truoc|khoang|tu ngay|den ngay");
    private static final List<StatusFilter> STATUSES = List.of(
        new StatusFilter(words("chua thanh toan|cho thanh toan|chua tra tien"), Set.of("AWAITING_PAYMENT", "UNPAID", "PENDING_PAYMENT")),
        new StatusFilter(words("da thanh toan|da chi tien|da tra tien"), Set.of("PAID", "SUCCESS", "PROCESSED")),
        new StatusFilter(words("chua duyet|cho duyet|doi duyet"), Set.of("PENDING", "PENDING_REVIEW")),
        new StatusFilter(words("cho xu ly|can xu ly"), Set.of("OPEN", "PENDING")),
        new StatusFilter(words("dang xu ly|dang thuc hien"), Set.of("IN_PROGRESS", "PROCESSING")),
        new StatusFilter(words("da huy|bi huy"), Set.of("CANCELLED", "CANCELED")),
        new StatusFilter(words("da hoan tien"), Set.of("REFUNDED", "PROCESSED")),
        new StatusFilter(words("that bai|loi giao dich"), Set.of("FAILED")),
        new StatusFilter(words("da tu choi|bi tu choi"), Set.of("REJECTED")),
        new StatusFilter(words("da duyet"), Set.of("APPROVED")),
        new StatusFilter(words("hoan thanh"), Set.of("COMPLETED", "DONE")),
        new StatusFilter(words("bi khoa|da khoa"), Set.of("LOCKED", "BLOCKED")),
        new StatusFilter(words("dang hoat dong|dang dien ra"), Set.of("ACTIVE")),
        new StatusFilter(words("tam ngung|ngung hoat dong"), Set.of("INACTIVE")),
        new StatusFilter(words("da giai quyet|da xu ly"), Set.of("RESOLVED", "PROCESSED")),
        new StatusFilter(words("dang cong bo|da cong bo|da xuat ban"), Set.of("PUBLISHED")));

    private final Map<String, ServiceHttpClient> services;

    AdminLiveData(@Value("${clients.identity.base-url}") String identity,
                  @Value("${clients.catalog.base-url}") String catalog,
                  @Value("${clients.booking.base-url}") String booking,
                  @Value("${clients.finance.base-url}") String finance) {
        services = Map.of("identity", new ServiceHttpClient(identity), "catalog", new ServiceHttpClient(catalog),
            "booking", new ServiceHttpClient(booking), "finance", new ServiceHttpClient(finance));
    }

    Reply read(String token, String question) {
        String query = AiCustomerKnowledge.normalize(question);
        String code = extract(BOOKING_CODE, question, 0);
        String explicitId = extract(NUMBER, question, 1);
        String id = explicitId.isEmpty() && !DATE.matcher(question).find() ? extract(RECORD_NUMBER, query, 1) : explicitId;
        List<StatusFilter> filters = STATUSES.stream().filter(item -> item.phrase().matcher(query).find()).toList();
        boolean count = words("bao nhieu|may (?:don|nguoi|yeu cau)|co may|dem|tong so|so luong").matcher(query).find();
        boolean strongLookup = count || !code.isEmpty() || !id.isEmpty() || words("trang thai|tinh trang|so lieu").matcher(query).find();
        if (GUIDE.matcher(query).find() && !strongLookup) return null;

        Dataset source = !code.isEmpty() ? (Dataset.INCIDENTS.weight(query) > 0 ? Dataset.INCIDENTS : Dataset.BOOKINGS) : Arrays.stream(Dataset.values())
            .filter(dataset -> dataset.weight(query) > 0).max(Comparator.comparingInt(dataset -> dataset.weight(query))).orElse(null);
        if (source == null) return null;
        if (!strongLookup && !LOOKUP.matcher(query).find() && filters.isEmpty() && source != Dataset.FINANCE_REPORT) return null;
        if (words("theo nhom|theo khu vuc|theo tung|tung dich vu|tung nhan vien|tung ngay|khach hang ten").matcher(query).find()) {
            return source.reply("Bạn có thể xem phần chia theo nhóm trên trang quản trị bên dưới. Trong chat, mình có thể lấy số tổng hoặc tra bản ghi theo ID.");
        }

        try {
            Period period = Period.parse(query, question);
            if (source == Dataset.FINANCE_REPORT) return financeReport(token, query, period);
            if (source == Dataset.BOOKINGS && count && id.isEmpty() && code.isEmpty() && period.day() == null
                && filters.isEmpty()) return bookingCount(token, period);
            return rows(token, source, query, id, code, filters, period, count);
        } catch (DateTimeException | IllegalArgumentException invalid) {
            return source.reply("Bạn ghi rõ kỳ cần xem, ví dụ “hôm nay”, “tháng 11 năm 2026” hoặc “năm 2026” nhé.");
        } catch (ResponseStatusException unavailable) {
            if (unavailable.getStatusCode().value() == 401 || unavailable.getStatusCode().value() == 403) throw unavailable;
            return source.reply("Chưa tải được dữ liệu từ " + source.label + ". Bạn thử lại hoặc mở màn hình bên dưới để kiểm tra.");
        } catch (ClassCastException unexpected) {
            return source.reply("Dữ liệu từ " + source.label + " có định dạng chưa hỗ trợ. Bạn có thể xem trên màn hình bên dưới.");
        }
    }

    private Reply rows(String token, Dataset source, String query, String id, String code, List<StatusFilter> filters,
                       Period period, boolean count) {
        ServiceHttpClient service = services.get(source.service);
        boolean direct = source == Dataset.BOOKINGS && !id.isEmpty() && code.isEmpty();
        List<?> records;
        if (direct) {
            try { records = List.of(service.get(source.api() + "/" + id, token)); }
            catch (ResponseStatusException missing) {
                if (missing.getStatusCode().value() != 404) throw missing;
                records = List.of();
            }
        } else if (source.group != null) {
            records = list(service.get(source.api(), token).get(source.group));
        } else {
            records = service.list(source.api(), token);
        }
        var data = records.stream().map(AdminLiveData::row).toList();
        boolean refunds = source == Dataset.TRANSACTIONS && words("hoan tien").matcher(query).find();
        var filtered = data.stream()
            .filter(item -> id.isEmpty() || id.equals(value(item, source == Dataset.TRANSACTIONS ? "recordId" : "id")))
            .filter(item -> code.isEmpty() || code.equalsIgnoreCase(value(item, "bookingCode")))
            .filter(item -> !refunds || "REFUND".equals(value(item, "type")))
            .filter(item -> filters.isEmpty() || filters.stream().anyMatch(filter -> filter.matches(item)))
            .toList();
        if (period.selected() && (source.date == null || !filtered.isEmpty()
            && filtered.stream().anyMatch(item -> date(item, source.date) == null))) {
            return source.reply("Mục này chưa hỗ trợ lọc theo thời gian trong chat. Bạn có thể mở màn hình để kiểm tra.");
        }
        if (period.selected()) filtered = filtered.stream().filter(item -> period.includes(date(item, source.date))).toList();
        if (source.date != null) {
            filtered = filtered.stream().sorted(Comparator.comparing((Map<?, ?> item) -> value(item, source.date),
                Comparator.reverseOrder())).toList();
        }
        boolean cappedBookings = source == Dataset.BOOKINGS && !direct && data.size() >= 500;
        String scope = period.selected() ? " · " + period.label() : "";
        String summary = "**" + source.label + scope + "**\n";
        if (filtered.isEmpty()) {
            summary += cappedBookings ? "Chưa thấy bản ghi phù hợp trong 500 đơn gần nhất." : "Nguồn vừa tra không có bản ghi phù hợp.";
        } else if (count) {
            summary += "Số bản ghi phù hợp: " + filtered.size() + ".";
        } else {
            var lines = new ArrayList<String>();
            for (var item : filtered.stream().limit(5).toList()) lines.add("• " + display(source, item));
            summary += String.join("\n", lines);
            if (filtered.size() > 5) summary += "\nĐang hiển thị 5 trong " + filtered.size() + " bản ghi phù hợp.";
        }
        if (cappedBookings) summary += "\nNguồn danh sách áp dụng giới hạn 500 đơn gần nhất.";
        return source.reply(summary);
    }

    private Reply financeReport(String token, String query, Period period) {
        List<?> records = services.get("finance").list("/api/v1/finance/admin/statistics/details?year=" + period.year(), token);
        var rows = records.stream().map(AdminLiveData::row).toList();
        if (rows.stream().anyMatch(record -> date(record, "effectiveAt") == null)) throw new ClassCastException();
        var items = rows.stream().filter(record -> period.includes(date(record, "effectiveAt"))).toList();
        BigDecimal revenue = total(items, "REVENUE");
        BigDecimal payouts = total(items, "PAYOUT");
        BigDecimal refunds = total(items, "REFUND");
        BigDecimal fees = total(items, "FEE");
        String text = "**Số liệu tài chính · " + period.label() + "**\n";
        if (words("dong tien|thu chi|bao cao tai chinh").matcher(query).find()) {
            text += "Thu đã xác nhận: " + money(revenue) + "\nChi rút tiền: " + money(payouts)
                + "\nHoàn tiền: " + money(refunds) + "\nThu trừ rút và hoàn tiền: " + money(revenue.subtract(payouts).subtract(refunds));
        } else if (words("phi he thong|phi nen tang|phi da quyet toan").matcher(query).find()) {
            text += "Phí đã quyết toán: " + money(fees);
        } else {
            text += "Doanh thu đã xác nhận: " + money(revenue) + "\nHoàn tiền đã xử lý: " + money(refunds);
        }
        return Dataset.FINANCE_REPORT.reply(text);
    }

    private Reply bookingCount(String token, Period period) {
        var result = services.get("booking").get("/api/v1/booking/admin/statistics?year=" + period.year() + "&period=year", token);
        var items = list(result.get("monthly")).stream().map(AdminLiveData::row)
            .filter(record -> period.month() == null || period.month().toString().equals(value(record, "month"))).toList();
        return new Reply("Thống kê & Báo cáo", "/admin/analytics",
            "**Đơn tạo trong " + period.label() + "**\nTổng số: " + sum(items, "bookings").toPlainString()
            + "\nHoàn thành: " + sum(items, "completed").toPlainString()
            + "\nHủy hoặc kết thúc không thành công: " + sum(items, "cancelled").toPlainString());
    }

    private static String display(Dataset source, Map<?, ?> item) {
        var fields = new ArrayList<String>();
        String id = value(item, "id");
        if (!id.isBlank()) fields.add("#" + id);
        String name = source.title == null ? "" : value(item, source.title);
        if (!name.isBlank()) fields.add(name.substring(0, Math.min(name.length(), 100)));
        if (!value(item, "status").isBlank()) fields.add("Trạng thái: " + value(item, "status"));
        if (!value(item, "paymentStatus").isBlank()) fields.add("Thanh toán: " + value(item, "paymentStatus"));
        for (String amount : List.of("totalAmount", "amount")) {
            if (item.get(amount) instanceof Number number) { fields.add(money(new BigDecimal(number.toString()))); break; }
        }
        return fields.isEmpty() ? "Mở trang quản trị để xem chi tiết." : String.join(" · ", fields);
    }

    private static BigDecimal total(List<? extends Map<?, ?>> rows, String kind) {
        return sum(rows.stream().filter(record -> kind.equals(value(record, "kind"))).toList(), "amount");
    }

    private static BigDecimal sum(List<? extends Map<?, ?>> rows, String field) {
        return rows.stream().map(record -> {
            if (record.get(field) instanceof Number number) return number;
            throw new ClassCastException();
        })
            .map(number -> new BigDecimal(number.toString())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String money(BigDecimal amount) {
        return NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount) + " ₫";
    }

    private static LocalDate date(Map<?, ?> row, String field) {
        String text = value(row, field);
        if (text.isBlank()) return null;
        try {
            return text.length() == 10 ? LocalDate.parse(text) : OffsetDateTime.parse(text.replace(" ", "T")).atZoneSameInstant(ZONE).toLocalDate();
        } catch (DateTimeParseException error) { return null; }
    }

    private static List<?> list(Object value) {
        if (value instanceof List<?> rows) return rows;
        throw new ClassCastException();
    }

    private static Map<?, ?> row(Object value) { return (Map<?, ?>) value; }
    private static String value(Map<?, ?> row, String field) {
        Object value = row.get(field);
        return value == null ? "" : value.toString();
    }

    private static Pattern words(String regex) { return Pattern.compile("(?:^|(?<= ))(?:" + regex + ")(?:$|(?= ))"); }
    private static String extract(Pattern pattern, String text, int group) {
        var match = pattern.matcher(text);
        return match.find() ? match.group(group) : "";
    }

    record Reply(String label, String path, String text) {}

    private record StatusFilter(Pattern phrase, Set<String> codes) {
        boolean matches(Map<?, ?> item) {
            return codes.contains(value(item, "status")) || codes.contains(value(item, "paymentStatus"))
                || codes.contains(value(item, "rawStatus"))
                || (item.get("isActive") instanceof Boolean active && codes.contains(active ? "ACTIVE" : "INACTIVE"));
        }
    }

    private record Period(int year, Integer month, LocalDate day, boolean selected) {
        static Period parse(String query, String raw) {
            LocalDate now = LocalDate.now(ZONE);
            var explicit = DATE.matcher(raw);
            if (explicit.find()) {
                int year = explicit.group(3) == null ? now.getYear() : Integer.parseInt(explicit.group(3));
                var day = LocalDate.of(year, Integer.parseInt(explicit.group(2)), Integer.parseInt(explicit.group(1)));
                if (explicit.find() || UNSUPPORTED_PERIOD.matcher(query).find()) throw new IllegalArgumentException();
                return new Period(year, day.getMonthValue(), day, true);
            }
            if (UNSUPPORTED_PERIOD.matcher(query).find()) throw new IllegalArgumentException();
            if (words("hom nay|hom qua").matcher(query).find()) {
                var day = query.contains("hom qua") ? now.minusDays(1) : now;
                return new Period(day.getYear(), day.getMonthValue(), day, true);
            }
            if (words("thang nay|thang truoc").matcher(query).find()) {
                var date = query.contains("thang truoc") ? now.minusMonths(1) : now;
                return new Period(date.getYear(), date.getMonthValue(), null, true);
            }
            String y = extract(YEAR, query, 1);
            String m = extract(MONTH, query, 1);
            return new Period(y.isEmpty() ? now.getYear() : Integer.parseInt(y),
                m.isEmpty() ? null : Integer.valueOf(m), null, !y.isEmpty() || !m.isEmpty() || query.contains("nam nay"));
        }

        boolean includes(LocalDate date) {
            return date != null && date.getYear() == year && (month == null || date.getMonthValue() == month)
                && (day == null || day.equals(date));
        }

        String label() {
            if (day != null) return day.getDayOfMonth() + "/" + day.getMonthValue() + "/" + year;
            return month == null ? "năm " + year : "tháng " + month + "/" + year;
        }
    }

    private enum Dataset {
        BOOKINGS("Đơn đặt dịch vụ", "/admin/bookings", "booking", "/bookings", "bookingCode", "createdAt", null,
            "don dat dich vu|don dat|don hang|booking|ma don|don|ty le hoan thanh"),
        INCIDENTS("Sự cố đơn", "/admin/bookings#booking-incidents", "booking", "/admin/incidents", "bookingCode", "createdAt", null, "su co don|su co"),
        REVIEWS("Đánh giá dịch vụ", "/admin/reviews#service-reviews", "booking", "/reviews", null, "createdAt", null, "danh gia dich vu|danh gia|review"),
        WITHDRAWALS("Yêu cầu rút tiền", "/admin/transactions?section=withdrawals", "finance", "/admin/withdrawals", null, "requestedAt", null, "yeu cau rut tien|rut tien|withdrawal"),
        TOPUPS("Yêu cầu nạp tiền", "/admin/transactions?section=topups", "finance", "/admin/topups", null, "createdAt", null, "yeu cau nap tien|nap tien|topup"),
        TRANSACTIONS("Sổ giao dịch", "/admin/transactions?section=transactions", "finance", "/admin/transactions", null, "createdAt", null, "so giao dich|giao dich|khoan hoan tien"),
        INVOICES("Hóa đơn", "/admin/transactions?section=reconciliation", "finance", "/invoices", null, null, null, "hoa don|invoice"),
        ADJUSTMENTS("Lệnh thưởng phạt", "/admin/discipline", "finance", "/admin/discipline", null, null, null, "lenh thuong phat|lenh thuong|lenh phat|ky luat|thuong phat"),
        CUSTOMERS("Khách hàng", "/admin/customers", "identity", "/admin/customers", "fullName", "joinDate", null, "khach hang|customer"),
        STAFF("Nhân viên", "/admin/staff", "identity", "/admin/staff", "fullName", null, null, "nhan vien|staff"),
        CANDIDATES("Ứng viên tuyển dụng", "/admin/candidates", "identity", "/admin/candidates", "fullName", "registeredAt", null, "ung vien tuyen dung|ung vien|tuyen dung"),
        SUPPORT("Yêu cầu hỗ trợ", "/admin/reviews", "identity", "/admin/support-requests", null, null, null, "yeu cau ho tro|khieu nai|ho tro"),
        POSTS("Bài đăng cộng đồng", "/admin/reviews", "identity", "/admin/community/posts", null, "createdAt", null, "bai dang cong dong|bai cong dong|cong dong"),
        BLOG("Bài viết & Studio", "/admin/blog", "identity", "/admin/blog", "title", "createdAt", null, "bai viet|blog|studio"),
        CATALOG("Dịch vụ", "/admin/services", "catalog", "/admin/snapshot", "name", null, "services", "dich vu|catalog"),
        CATEGORIES("Danh mục dịch vụ", "/admin/services", "catalog", "/admin/snapshot", "name", null, "categories", "danh muc dich vu|danh muc"),
        PACKAGES("Gói dịch vụ", "/admin/services", "catalog", "/admin/snapshot", "name", null, "packages", "goi dich vu|gia goi"),
        ADDONS("Dịch vụ bổ sung", "/admin/services", "catalog", "/admin/snapshot", "name", null, "addOns", "dich vu bo sung|addon"),
        PROMOTIONS("Khuyến mãi", "/admin/promotions", "catalog", "/admin/promotions", "code", null, null, "ma giam gia|khuyen mai|voucher"),
        FINANCE_REPORT("Thống kê & Báo cáo", "/admin/analytics", "finance", "", null, null, null, "doanh thu|dong tien|thu chi|phi he thong|phi nen tang|phi da quyet toan|bao cao tai chinh");

        final String label, path, service, route, title, date, group;
        final Pattern keywords;

        Dataset(String label, String path, String service, String route, String title, String date, String group, String keywords) {
            this.label = label;
            this.path = path;
            this.service = service;
            this.route = route;
            this.title = title;
            this.date = date;
            this.group = group;
            this.keywords = words(keywords);
        }

        String api() { return "/api/v1/" + service + route; }
        Reply reply(String text) { return new Reply(label, path, text); }
        int weight(String query) { return keywords.matcher(query).results().mapToInt(match -> match.group().length()).max().orElse(0); }
    }
}
