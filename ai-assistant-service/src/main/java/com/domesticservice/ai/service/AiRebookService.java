package com.domesticservice.ai.service;

import com.domesticservice.common.web.ServiceHttpClient;
import java.text.NumberFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
class AiRebookService {
    private static final Pattern REQUEST = Pattern.compile(
        "\\b(?:dat lai|dat (?:cho |giup )?(?:toi|minh|em|anh|chi) lai|dat (?:dich vu|don) lai|"
            + "lap lai|dat tiep|dat nhu lan truoc|dat nhu cu|dat (?:dich vu |don )?giong (?:lan truoc|don cu))\\b");
    private static final Pattern ORDER_CODE = Pattern.compile("(?i)\\bBK-[A-Z0-9]+(?:-[A-Z0-9]+)*\\b");
    private static final Pattern ORDER_ID = Pattern.compile("(?iu)(?:#|\\bđơn\\s+|\\bdon\\s+)([1-9]\\d*)\\b(?![/:-])");
    private static final Pattern CONFIRM = Pattern.compile(
        "^(?:(?:toi|minh|em) )?(?:xac nhan(?: dat lai)?|dong y (?:dat lai|gia moi)|dat luon)(?: a| nhe| nha)?$");
    private static final Pattern CANCEL = Pattern.compile(
        "^(?:huy(?: yeu cau)? dat lai|khong dat lai(?: nua)?|thoi khong dat nua|dung dat lai)(?: a| nhe| nha)?$");
    private static final Pattern ADDRESS = Pattern.compile("^(?:doi|chon|dung) dia chi (?:so )?(\\d+)$");
    private static final Pattern OLD_ADDRESS = Pattern.compile("\\b(?:dia chi (?:cu|lan truoc|nhu cu|nhu lan truoc)|cho cu)\\b");
    private static final Pattern REJECT_OLD_ADDRESS = Pattern.compile(
        "\\b(?:khong|dung dung|khong muon) (?:su dung|dung|giu|lay) (?:lai )?dia chi (?:cu|lan truoc)\\b");
    private static final String SPOKEN_HOUR_START = "(?:(?:hai muoi|muoi|chin|tam|bay|sau|nam|bon|tu|ba|hai|mot|khong)\\b)";
    private static final Pattern SCHEDULE_REPLY = Pattern.compile(
        "^(?:(?:toi|minh|em) )?(?:muon |can )?(?:(?:dat(?: (?:lich|don)(?: moi)?)?|hen|chon|doi(?: lich| sang)?) )?"
            + "(?:vao |luc |ngay |gio |hom nay|mai|thu |chu nhat|sang |trua |chieu |toi (?=\\d|" + SPOKEN_HOUR_START + ")|\\d|" + SPOKEN_HOUR_START + ").*");
    private static final Pattern ACCOUNT_QUESTION = Pattern.compile(
        "\\b(?:bao nhieu|co may|co don|don nao|lich nao|trang thai|da dat|chi hoi)\\b");
    private static final Pattern SCHEDULE_QUESTION = Pattern.compile("\\b(?:duoc khong|co duoc|duoc chu|duoc ko)\\b");
    private static final Map<String, String> PAYMENTS = Map.of("CASH", "Tiền mặt",
        "WALLET", "Ví CleanMaster", "BANK_TRANSFER_QR", "Chuyển khoản QR");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String EXAMPLE = "Bạn có thể nhắn **ngày mai lúc 9h** hoặc **20/12 lúc 14:30** (giờ Việt Nam).";
    private static final String CONFIRM_TEXT = "Gửi **Xác nhận đặt lại** để mình tạo đơn, hoặc gửi ngày giờ khác.";

    private final AiBusinessTools tools;
    private final ServiceHttpClient booking;
    private final ServiceHttpClient identity;
    private final ObjectMapper json;

    AiRebookService(AiBusinessTools tools, ObjectMapper json,
                    @Value("${clients.booking.base-url}") String bookingUrl,
                    @Value("${clients.identity.base-url}") String identityUrl) {
        this.tools = tools;
        this.json = json;
        booking = new ServiceHttpClient(bookingUrl);
        identity = new ServiceHttpClient(identityUrl);
    }

    record Offer(long total, int duration, boolean usePromotion) {}
    record State(long sourceId, long oldTotal, long addressId, String address, Long previousAddressId,
                 String paymentMethod, boolean hadPromotion,
                 String date, String time, Offer offer, String requestKey) {
        State schedule(LocalDate date, LocalTime time, Offer offer) {
            return new State(sourceId, oldTotal, addressId, address, previousAddressId, paymentMethod, hadPromotion,
                date == null ? null : date.toString(), time == null ? null : time.toString(), offer, null);
        }

        State address(long id, String text) {
            return new State(sourceId, oldTotal, id, text, previousAddressId, paymentMethod, hadPromotion, date, time, null, null);
        }

        State payment(String method) {
            return new State(sourceId, oldTotal, addressId, address, previousAddressId, method, hadPromotion, date, time, null, null);
        }

        State submit() {
            return new State(sourceId, oldTotal, addressId, address, previousAddressId, paymentMethod, hadPromotion,
                date, time, offer, "ai-rebook-" + UUID.randomUUID());
        }
    }

    record Result(State state, AiProvider.Reply reply) {}

    State read(String stored) {
        return stored == null ? null : json.readValue(stored, State.class);
    }

    String write(State state) {
        return state == null ? null : json.writeValueAsString(state);
    }

    Result handle(String token, String text, String normalized, String stored, List<Map<String, Object>> context,
                  Consumer<State> checkpoint) {
        State state = read(stored);
        boolean request = isRequest(normalized);
        boolean oldAddress = OLD_ADDRESS.matcher(normalized).find() && !ACCOUNT_QUESTION.matcher(normalized).find()
            && (SCHEDULE_REPLY.matcher(normalized).matches() || normalized.matches(
                "^(?:(?:toi|minh|em) )?(?:(?:muon |hay )?(?:su dung|dung|giu|lay|chon) (?:lai )?)?"
                    + "dia chi (?:cu|lan truoc|nhu cu|nhu lan truoc)(?: (?:di|nhe|nha|a|thoi))*"
                    + "(?: (?:luc |vao |ngay |hom nay\\b|mai\\b|duoc khong\\b|\\d|" + SPOKEN_HOUR_START + ").*)?$"));
        if (state != null && state.requestKey() != null)
            return create(token, state);
        if (CANCEL.matcher(normalized).matches() || state != null && Set.of("huy", "huy yeu cau", "thoi").contains(normalized)) {
            return reply(null, state == null ? "Hiện chưa có yêu cầu đặt lại đang chờ." : "Mình đã dừng yêu cầu đặt lại.");
        }
        if (CONFIRM.matcher(normalized).matches() && (state != null || normalized.contains("dat lai"))) {
            if (state == null) return reply(null, "Hiện chưa có yêu cầu đặt lại đang chờ.");
            if (state.offer() != null) return submit(token, state, checkpoint);
            return reply(state, "Mình vẫn cần ngày giờ mới. " + EXAMPLE);
        }
        if (request) return start(token, text, text, checkpoint);
        if (state == null && oldAddress && !REJECT_OLD_ADDRESS.matcher(normalized).find()) {
            return resumeLegacy(token, text, context, checkpoint);
        }
        if (state == null) return null;

        var changeAddress = ADDRESS.matcher(normalized);
        if (changeAddress.matches()) return chooseAddress(token, state, changeAddress.group(1));
        if (Set.of("doi dia chi", "chon dia chi").contains(normalized) || REJECT_OLD_ADDRESS.matcher(normalized).find()) {
            return reply(state, addressesPrompt(addresses(token)));
        }
        if (state.paymentMethod() == null || normalized.startsWith("thanh toan bang ")) {
            String method = paymentMethod(normalized);
            if (method != null) return reply(state.payment(method), "Mình sẽ dùng **" + PAYMENTS.get(method) + "**. "
                + (state.addressId() > 0 ? "Bạn gửi ngày giờ muốn đặt để mình kiểm tra." : addressesPrompt(addresses(token))));
        }
        if (normalized.matches(".*\\b(?:huy|khong dat|dung dat|chua dat)\\b.*")
            || normalized.startsWith("toi da") || normalized.startsWith("minh da")
            || ACCOUNT_QUESTION.matcher(normalized).find()) return null;
        if (oldAddress) return keepOldAddress(token, state, text, checkpoint);
        if (!SCHEDULE_REPLY.matcher(normalized).matches()) return null;
        var scheduled = schedule(token, state, text, false, checkpoint);
        return scheduled == null ? reply(state, "Bạn nhắn rõ ngày và giờ bắt đầu nhé. " + EXAMPLE) : scheduled;
    }

    private static boolean isRequest(String normalized) {
        return REQUEST.matcher(normalized).find()
            && !normalized.matches("^(?:lam sao|cach nao|cach |huong dan|vi sao|tai sao).*")
            && !normalized.matches(".*\\b(?:khong muon|dung|chua can) dat lai\\b.*");
    }

    private Result resumeLegacy(String token, String text, List<Map<String, Object>> context, Consumer<State> checkpoint) {
        for (int index = context.size() - 2; index >= 0; index--) {
            var message = context.get(index);
            String previous = Objects.toString(message.get("content"), "");
            if ("ASSISTANT".equals(message.get("role")) && previous.startsWith("Đã lưu đơn **")) break;
            if (!"USER".equals(message.get("role"))) continue;
            String words = AiBusinessTools.catalogWords(previous);
            if (CANCEL.matcher(words).matches()) break;
            if (isRequest(words)) return start(token, previous, text, checkpoint);
        }
        return reply(null, "Bạn muốn dùng địa chỉ cũ của đơn nào? Hãy nhắn **Đặt lại dịch vụ gần nhất** hoặc gửi mã đơn đã hoàn thành.");
    }

    private Result start(String token, String request, String scheduleText, Consumer<State> checkpoint) {
        var source = sourceOrder(token, request, AiBusinessTools.catalogWords(request));
        if (source == null) return reply(null, "Mình chưa tìm thấy đơn đã hoàn thành phù hợp trong tài khoản của bạn.");
        long sourceId = number(source, "id");
        long oldAddress = number(source, "addressId");
        long total = number(source, "totalAmount");
        var addresses = addresses(token);
        var address = reusableAddress(source, addresses);
        String method = string(source, "paymentMethod");
        State state = new State(sourceId, total, address.isPresent() ? oldAddress : 0,
            address.map(AiRebookService::addressLabel).orElse(""), oldAddress, PAYMENTS.containsKey(method) ? method : null,
            !string(source, "promotionCode").isBlank(), null, null, null, null);
        String summary = summary(source, state);
        if (state.addressId() == 0 || state.paymentMethod() == null) {
            return reply(state, summary + "\n\n" + missing(token, state));
        }
        Result suppliedDate = schedule(token, state, scheduleText, true, checkpoint);
        return suppliedDate == null ? reply(state, summary + "\n\nBạn chỉ cần gửi **ngày giờ mới**. "
            + "Nếu giá giữ nguyên, mình sẽ đặt ngay với địa chỉ và phương thức thanh toán trên. "
            + "Nếu cần đổi địa chỉ, nhắn **Đổi địa chỉ**. " + EXAMPLE)
            : reply(suppliedDate.state(), summary + "\n\n" + suppliedDate.reply().text());
    }

    private Result keepOldAddress(String token, State state, String text, Consumer<State> checkpoint) {
        if (state.addressId() == 0 || !Objects.equals(state.previousAddressId(), state.addressId())) {
            var source = booking.get("/api/v1/booking/bookings/" + state.sourceId(), token);
            var savedAddresses = addresses(token);
            var previous = reusableAddress(source, savedAddresses);
            if (previous.isEmpty()) {
                return reply(state.address(0, ""), "Địa chỉ của đơn cũ đã thay đổi hoặc không còn trong sổ địa chỉ. "
                    + addressesPrompt(savedAddresses));
            }
            var row = previous.get();
            state = state.address(number(row, "id"), addressLabel(row));
        }
        if (state.offer() != null && !SCHEDULE_REPLY.matcher(AiBusinessTools.catalogWords(text)).matches()) {
            return reply(state, "Mình giữ địa chỉ cũ **" + state.address() + "**. " + CONFIRM_TEXT);
        }
        var scheduled = schedule(token, state, text, false, checkpoint);
        return scheduled != null ? scheduled : reply(state, "Mình sẽ dùng địa chỉ cũ **" + state.address()
            + "**. Bạn gửi ngày giờ mới muốn đặt nhé. " + EXAMPLE);
    }

    private static Optional<Map<String, Object>> reusableAddress(Map<String, Object> source, List<Map<String, Object>> addresses) {
        long id = number(source, "addressId");
        String previous = addressLabel(object(source.get("address")));
        return addresses.stream().filter(row -> id > 0 && number(row, "id") == id
            && (previous.isBlank() || previous.equals(addressLabel(row)))).findFirst();
    }

    private Map<String, Object> sourceOrder(String token, String text, String normalized) {
        try {
            return findSourceOrder(token, text, normalized);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() == 404) return null;
            throw failure;
        }
    }

    private Map<String, Object> findSourceOrder(String token, String text, String normalized) {
        var codes = ORDER_CODE.matcher(text);
        var ids = ORDER_ID.matcher(text);
        boolean byCode = codes.find();
        if (!byCode && ids.find()) {
            var detail = booking.get("/api/v1/booking/bookings/" + ids.group(1), token);
            return "COMPLETED".equals(detail.get("status")) ? detail : null;
        }
        if (!byCode && normalized.matches(".*\\b(?:dich vu|don|lan) (?:gan nhat|gan day|moi nhat)\\b.*")) {
            return booking.get("/api/v1/booking/customer/bookings/latest-completed", token);
        }
        List<Map<String, Object>> eligible = tools.completedBookings(token);
        if (byCode) {
            String code = codes.group();
            eligible = eligible.stream().filter(row -> code.equalsIgnoreCase(string(row, "bookingCode"))).toList();
        } else {
            var serviceMatches = eligible.stream().filter(row -> {
                String name = AiBusinessTools.catalogWords(AiBusinessTools.serviceName(row));
                return !name.isBlank() && (" " + normalized + " ").contains(" " + name + " ");
            }).toList();
            if (!serviceMatches.isEmpty()) eligible = serviceMatches;
        }
        return eligible.isEmpty() ? null
            : booking.get("/api/v1/booking/bookings/" + number(eligible.getFirst(), "id"), token);
    }

    private Result schedule(String token, State state, String text, boolean firstTurn, Consumer<State> checkpoint) {
        RebookSchedule.Parts parts;
        try {
            parts = RebookSchedule.parse(text, LocalDate.now(RebookSchedule.ZONE));
        } catch (DateTimeException failure) {
            return reply(state, "Bạn gửi lại một ngày và một giờ bắt đầu hợp lệ nhé. " + EXAMPLE);
        }
        if (parts.date() == null && parts.time() == null) return null;
        LocalDate date = parts.date() == null && state.date() != null ? LocalDate.parse(state.date()) : parts.date();
        LocalTime time = parts.time() == null && state.time() != null ? LocalTime.parse(state.time()) : parts.time();
        State scheduled = state.schedule(date, time, null);
        if (date == null) return reply(scheduled, "Mình đã ghi nhận **" + TIME.format(time) + "**. Bạn muốn đặt vào ngày nào?");
        if (time == null) return reply(scheduled, "Mình đã ghi nhận ngày **" + DATE.format(date) + "**. Bạn muốn bắt đầu lúc mấy giờ?");
        if (state.addressId() == 0 || state.paymentMethod() == null) return reply(scheduled, missing(token, state));
        if (startsAt(scheduled).isBefore(OffsetDateTime.now(RebookSchedule.ZONE).plusHours(1))) {
            return reply(state.schedule(null, null, null), "Bạn chọn lịch mới cách hiện tại ít nhất 1 giờ nhé. " + EXAMPLE);
        }
        State priced;
        try {
            Offer offer = quote(token, scheduled);
            priced = scheduled.schedule(date, time, offer);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().is5xxServerError()) throw failure;
            return reply(scheduled, "Chưa lấy được báo giá cho lịch này. Bạn thử giờ khác hoặc nhắn **Đổi địa chỉ**. "
                + "Nếu gói hay yêu cầu dịch vụ đã thay đổi, bạn có thể xem lại chi tiết đơn trong mục Đơn hàng.");
        }
        if (firstTurn || priced.offer().total() != state.oldTotal() || text.contains("?")
            || SCHEDULE_QUESTION.matcher(AiBusinessTools.catalogWords(text)).find()) {
            return reply(priced, quoteText(priced) + "\n" + CONFIRM_TEXT);
        }
        return submit(token, priced, checkpoint);
    }

    private Result submit(String token, State priced, Consumer<State> checkpoint) {
        State sending = priced.submit();
        checkpoint.accept(sending);
        return create(token, sending);
    }

    private Result create(String token, State state) {
        var body = new LinkedHashMap<>(selection(state, state.offer().usePromotion()));
        body.put("requestKey", state.requestKey());
        body.put("expectedTotalAmount", state.offer().total());
        body.put("expectedDurationMinutes", state.offer().duration());
        Map<String, Object> saved;
        long started = System.nanoTime();
        try {
            saved = post(path(state), token, body);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().is5xxServerError() || failure.getStatusCode().value() == 429) throw failure;
            State scheduled = state.schedule(LocalDate.parse(state.date()), LocalTime.parse(state.time()), null);
            if (failure.getStatusCode().value() == 409) {
                try {
                    var priced = scheduled.schedule(LocalDate.parse(state.date()), LocalTime.parse(state.time()), quote(token, scheduled));
                    return reply(priced, "Thông tin đặt lại vừa thay đổi. " + quoteText(priced) + "\n" + CONFIRM_TEXT);
                } catch (ResponseStatusException updateFailure) {
                    if (updateFailure.getStatusCode().is5xxServerError()) throw updateFailure;
                }
            }
            return reply(scheduled, "Mình chưa tạo được đơn với thông tin này. Bạn gửi ngày giờ mới hoặc nhắn **Đổi địa chỉ** nhé.");
        }
        long bookingId = number(saved, "id");
        String code = string(saved, "bookingCode");
        if (bookingId < 1 || code.isBlank() || !Boolean.TRUE.equals(saved.get("pricingConfirmed"))) {
            throw new IllegalStateException("Booking response has no confirmed order");
        }
        boolean payment = "AWAITING_PAYMENT".equals(saved.get("status"));
        var action = Map.<String, Object>of("type", payment ? "PAY_BOOKING" : "VIEW_BOOKING",
            "referenceId", Long.toString(bookingId), "title", payment ? "Tiếp tục thanh toán" : "Xem đơn " + code);
        String message = "Đã lưu đơn **" + code + "**, lịch **" + scheduleLabel(state) + "**. "
            + (payment ? "Mình sẽ mở màn thanh toán. Sau khi thanh toán thành công, hệ thống sẽ tìm nhân viên."
            : "MATCHING".equals(saved.get("status")) ? "Hệ thống đang tìm nhân viên phù hợp."
            : "Bạn có thể kiểm tra trạng thái hiện tại trong mục Đơn hàng.");
        return new Result(null, new AiProvider.Reply(message,
            List.of(new AiProvider.ToolReceipt("confirm_chat_rebook", "SUCCEEDED", 201,
                Duration.ofNanos(System.nanoTime() - started).toMillis())), Map.of(), List.of(action)));
    }

    private Offer quote(String token, State state) {
        boolean usePromotion = state.hadPromotion();
        Map<String, Object> result;
        try {
            result = post(path(state) + "-preview", token, selection(state, usePromotion));
        } catch (ResponseStatusException failure) {
            if (!usePromotion || failure.getStatusCode().value() != 400) throw failure;
            usePromotion = false;
            result = post(path(state) + "-preview", token, selection(state, false));
        }
        if (!(result.get("totalAmount") instanceof Number total) || total.longValue() < 0
            || !(result.get("durationMinutes") instanceof Number duration) || duration.longValue() < 30
            || duration.longValue() > 720)
            throw new IllegalStateException("Incomplete rebook quote");
        return new Offer(total.longValue(), duration.intValue(), usePromotion);
    }

    private static Map<String, Object> selection(State state, boolean usePromotion) {
        return Map.of("addressId", state.addressId(), "expectedAddress", state.address(),
            "startsAt", startsAt(state).toString(), "paymentMethod", state.paymentMethod(), "usePreviousPromotion", usePromotion);
    }

    private static OffsetDateTime startsAt(State state) {
        return LocalDateTime.of(LocalDate.parse(state.date()), LocalTime.parse(state.time()))
            .atZone(RebookSchedule.ZONE).toOffsetDateTime();
    }

    private static String path(State state) {
        return "/api/v1/booking/bookings/" + state.sourceId() + "/rebook";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> post(String path, String token, Map<String, Object> body) {
        return (Map<String, Object>) booking.call("POST", path, token, body);
    }

    private List<Map<String, Object>> addresses(String token) {
        return identity.list("/api/v1/identity/customer/addresses", token);
    }

    private Result chooseAddress(String token, State state, String reference) {
        var addresses = addresses(token);
        return addresses.stream().filter(address -> reference.equals(string(address, "id"))).findFirst()
            .map(address -> reply(state.address(number(address, "id"), addressLabel(address)),
                "Mình sẽ dùng địa chỉ **" + addressLabel(address) + "**. Bạn gửi lại ngày giờ muốn đặt để mình kiểm tra."))
            .orElseGet(() -> reply(state, addressesPrompt(addresses)));
    }

    private String missing(String token, State state) {
        if (state.addressId() == 0) return "Mình cần xác nhận địa chỉ còn sử dụng được. " + addressesPrompt(addresses(token));
        return "Phương thức thanh toán cũ hiện không còn hỗ trợ. Bạn nhắn **Tiền mặt**, **Ví CleanMaster** hoặc **Chuyển khoản QR**.";
    }

    private static String paymentMethod(String normalized) {
        return switch (normalized.replaceFirst("^thanh toan bang ", "")) {
            case "tien mat" -> "CASH";
            case "vi", "vi cleanmaster" -> "WALLET";
            case "qr", "chuyen khoan qr" -> "BANK_TRANSFER_QR";
            default -> null;
        };
    }

    private static String addressesPrompt(List<Map<String, Object>> addresses) {
        if (addresses.isEmpty()) return "Tài khoản chưa có địa chỉ đã lưu. Bạn thêm địa chỉ trong phần tài khoản rồi quay lại chat nhé.";
        return "Bạn nhắn **Chọn địa chỉ [số]** cho một trong các địa chỉ đã lưu.\n"
            + String.join("\n", addresses.stream().map(row -> "- " + row.get("id") + " · " + addressLabel(row)).toList());
    }

    private static String summary(Map<String, Object> source, State state) {
        var service = object(source.get("service"));
        var lines = new ArrayList<String>();
        lines.add("Mình tìm thấy đơn đã hoàn thành **" + source.get("bookingCode") + "** · **"
            + AiBusinessTools.serviceName(source) + "**.");
        addLine(lines, "Lịch lần trước", (string(source, "bookingDate") + " " + string(source, "startTime")).strip());
        addLine(lines, "Gói", string(service, "packageName"));
        addLine(lines, "Số lượng", string(service, "quantity"));
        addLine(lines, "Số nhân viên cần", string(source, "requiredStaffCount"));
        addLine(lines, "Bổ sung", names(source.get("addOns"), "addOnName"));
        addLine(lines, "Dịch vụ kèm theo", names(service.get("relatedServices"), "name"));
        var labels = new LinkedHashMap<>(object(service.get("configurationLabels")));
        labels.putAll(object(service.get("answerLabels")));
        var details = new LinkedHashMap<>(object(service.get("configuration")));
        details.putAll(object(service.get("answers")));
        details.forEach((key, value) -> addLine(lines, Objects.toString(labels.get(key), key), formatDetailValue(value)));
        addLine(lines, "Ghi chú", string(source, "notes"));
        addLine(lines, "Địa chỉ", state.addressId() > 0 ? state.address() : addressLabel(object(source.get("address"))));
        addLine(lines, "Thanh toán", state.paymentMethod() == null ? "" : PAYMENTS.get(state.paymentMethod()));
        addLine(lines, "Tổng lần trước", money(state.oldTotal()));
        lines.add("- Nhân viên · Hệ thống tự ghép");
        return String.join("\n", lines);
    }

    private static String names(Object raw, String field) {
        return raw instanceof List<?> list ? String.join(", ", list.stream().map(AiRebookService::object)
            .map(row -> string(row, field)).filter(value -> !value.isBlank()).toList()) : "";
    }

    static String formatDetailValue(Object value) {
        if (value == null) return "";
        if (value instanceof Boolean flag) return flag ? "Có" : "Không";
        if (value instanceof Collection<?> items) {
            return String.join(", ", items.stream().map(AiRebookService::formatDetailValue)
                .filter(item -> !item.isBlank()).toList());
        }
        String text = Objects.toString(value, "").trim();
        if ("true".equalsIgnoreCase(text)) return "Có";
        if ("false".equalsIgnoreCase(text)) return "Không";
        return text;
    }

    private static void addLine(List<String> lines, String label, String value) {
        if (!value.isBlank()) lines.add("- " + label + " · " + value);
    }

    private static String addressLabel(Map<String, Object> row) {
        String address = string(row, "fullAddress");
        if (!address.isBlank()) return address;
        return String.join(", ", List.of(string(row, "streetAddress"), string(row, "ward"), string(row, "city"))
            .stream().filter(value -> !value.isBlank()).toList());
    }

    private static String scheduleLabel(State state) {
        return TIME.format(LocalTime.parse(state.time())) + " ngày " + DATE.format(LocalDate.parse(state.date()));
    }

    private static String quoteText(State state) {
        return "Lịch mới **" + scheduleLabel(state) + "** · " + state.address() + ". Giá hiện tại **"
            + money(state.offer().total()) + "** cho " + state.offer().duration() + " phút"
            + (state.offer().total() == state.oldTotal() ? "." : " (lần trước " + money(state.oldTotal()) + ").");
    }

    private static String money(long amount) {
        return NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(amount) + " đ";
    }

    private static long number(Map<String, Object> row, String key) {
        return row.get(key) instanceof Number value ? value.longValue() : 0;
    }

    private static String string(Map<String, Object> row, String key) {
        return Objects.toString(row.get(key), "");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static Result reply(State state, String message) {
        return new Result(state, new AiProvider.Reply(message, List.of()));
    }
}
