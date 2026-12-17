package com.domesticservice.ai.service;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

final class DraftScheduleAndAddress {
    private static final DateTimeFormatter LOCAL_MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    private static final Pattern PERIOD_WORD = Pattern.compile("\\b(sang|trua|chieu|toi)\\b");
    private static final Pattern DEFAULT_ADDRESS = Pattern.compile(
        "\\b(?:dia chi mac dinh|nha mac dinh|o nha mac dinh|tai dia chi mac dinh)\\b");
    private static final Pattern ADDRESS_BY_ID = Pattern.compile(
        "\\b(?:dia chi(?: so)?|chon dia chi(?: so)?)\\s*#?([1-9]\\d*)\\b");
    private static final Pattern LOCATION_HINT = Pattern.compile(
        "\\b(?:dia chi|o |tai |den |qua |nha rieng|cong ty|van phong|chung cu|can ho|quan |phuong |duong |tp |thanh pho|hcm|ha noi)\\b");
    private static final Set<String> STOP_WORDS = Set.of(
        "o", "tai", "den", "qua", "dia", "chi", "so", "duong", "phuong", "xa", "quan", "huyen",
        "tp", "tinh", "thanh", "pho", "viet", "nam", "ho", "minh", "hcm", "tphcm",
        "toi", "em", "anh", "cua", "cho", "la", "va", "co", "khong", "vao", "luc", "ngay", "gio",
        "muon", "can", "dat", "ve", "sinh", "don", "dep", "dich", "vu", "may", "lanh", "nha", "nhe", "a");

    record Extracted(String startsAt, Long addressId) {
        boolean isEmpty() { return startsAt == null && addressId == null; }
    }

    private DraftScheduleAndAddress() {}

    static Extracted extract(String message, List<Map<String, Object>> addresses) {
        return new Extracted(extractStartsAt(message), extractAddressId(message, addresses));
    }

    static String extractStartsAt(String message) {
        if (message == null || message.isBlank()) return null;
        var now = LocalDateTime.now(RebookSchedule.ZONE);
        RebookSchedule.Parts parts;
        try {
            parts = RebookSchedule.parse(message, now.toLocalDate());
        } catch (DateTimeException ignored) {
            return null;
        }
        LocalDate date = parts.date();
        LocalTime time = parts.time();
        if (date == null && time == null) return null;

        if (time == null) {
            String plain = plain(message);
            var period = PERIOD_WORD.matcher(plain);
            if (!period.find()) return null;
            time = switch (period.group(1)) {
                case "sang" -> LocalTime.of(9, 0);
                case "trua" -> LocalTime.of(12, 0);
                case "chieu" -> LocalTime.of(14, 0);
                case "toi" -> LocalTime.of(18, 0);
                default -> null;
            };
            if (time == null) return null;
        }

        // Snap to 30-minute booking slots (08:00 - 19:30) supported by booking flow.
        int totalMinutes = time.getHour() * 60 + time.getMinute();
        int snapped = ((totalMinutes + 15) / 30) * 30;
        if (snapped < 8 * 60 || snapped > 19 * 60 + 30) return null;
        time = LocalTime.of(snapped / 60, snapped % 60);

        if (date == null) {
            var candidateToday = LocalDateTime.of(now.toLocalDate(), time);
            date = candidateToday.isAfter(now.plusHours(2)) ? now.toLocalDate() : now.toLocalDate().plusDays(1);
        }

        var result = LocalDateTime.of(date, time);
        if (!result.isAfter(now)) return null;
        return LOCAL_MINUTE.format(result);
    }

    static Long extractAddressId(String message, List<Map<String, Object>> addresses) {
        if (message == null || message.isBlank() || addresses == null || addresses.isEmpty()) return null;
        String normalized = AiBusinessTools.catalogWords(message);
        if (normalized.isBlank()) return null;

        if (DEFAULT_ADDRESS.matcher(normalized).find()) {
            return addresses.stream()
                .filter(addr -> Boolean.TRUE.equals(addr.get("isDefault")))
                .findFirst()
                .or(() -> Optional.of(addresses.getFirst()))
                .map(DraftScheduleAndAddress::idOf)
                .orElse(null);
        }

        var byId = ADDRESS_BY_ID.matcher(normalized);
        if (byId.find()) {
            long requested = Long.parseLong(byId.group(1));
            var exact = addresses.stream().filter(addr -> Objects.equals(idOf(addr), requested)).findFirst();
            if (exact.isPresent()) return requested;
            if (requested >= 1 && requested <= addresses.size()) {
                return idOf(addresses.get((int) requested - 1));
            }
        }

        String padded = " " + normalized + " ";

        // 1. Exact address title match (e.g., "nhà riêng", "công ty", "văn phòng")
        var titleMatches = new ArrayList<Long>();
        for (var address : addresses) {
            Long id = idOf(address);
            if (id == null) continue;
            String title = AiBusinessTools.catalogWords(Objects.toString(address.get("title"), ""));
            if (title.length() >= 3 && padded.contains(" " + title + " ")) {
                titleMatches.add(id);
            }
        }
        if (titleMatches.size() == 1) return titleMatches.getFirst();

        // 1b. Natural home cue ("ở nhà", "tại nhà") when the user has a unique home-labeled address.
        if (padded.contains(" o nha ") || padded.contains(" tai nha ")) {
            var homeMatches = addresses.stream()
                .filter(addr -> AiBusinessTools.catalogWords(Objects.toString(addr.get("title"), "")).contains("nha"))
                .map(DraftScheduleAndAddress::idOf).filter(Objects::nonNull).toList();
            if (homeMatches.size() == 1) return homeMatches.getFirst();
        }

        // 2. Match against streetAddress / ward / district / fullAddress when message has location cues
        if (!LOCATION_HINT.matcher(padded).find()) return null;

        var queryTokens = tokens(normalized);
        if (queryTokens.isEmpty()) return null;

        long bestId = -1;
        int bestScore = 0;
        boolean tied = false;

        for (var address : addresses) {
            Long id = idOf(address);
            if (id == null) continue;
            String title = AiBusinessTools.catalogWords(Objects.toString(address.get("title"), ""));
            String street = AiBusinessTools.catalogWords(Objects.toString(address.get("streetAddress"), ""));
            String ward = AiBusinessTools.catalogWords(Objects.toString(address.get("ward"), ""));
            String district = AiBusinessTools.catalogWords(Objects.toString(address.get("district"), ""));
            String full = AiBusinessTools.catalogWords(Objects.toString(address.get("fullAddress"), ""));

            int score = 0;
            if (!street.isBlank() && street.length() >= 4 && padded.contains(" " + street + " ")) score += 10;
            if (!ward.isBlank() && ward.length() >= 3 && padded.contains(" " + ward + " ")) score += 5;
            if (!district.isBlank() && district.length() >= 3 && padded.contains(" " + district + " ")) score += 4;
            if (!title.isBlank() && (padded.contains(" o " + title + " ") || padded.contains(" tai " + title + " "))) score += 6;

            var addrTokens = tokens(title + " " + street + " " + ward + " " + district + " " + full);
            int overlap = 0;
            for (String token : queryTokens) {
                if (addrTokens.contains(token)) overlap++;
            }
            if (overlap >= 2) score += overlap * 2;

            if (score > bestScore) {
                bestScore = score;
                bestId = id;
                tied = false;
            } else if (score > 0 && score == bestScore) {
                tied = true;
            }
        }
        return bestScore >= 4 && !tied ? bestId : null;
    }

    private static Set<String> tokens(String normalized) {
        var result = new HashSet<String>();
        for (String token : normalized.split(" ")) {
            if (token.length() >= 2 && !STOP_WORDS.contains(token)) result.add(token);
        }
        return result;
    }

    private static Long idOf(Map<String, Object> address) {
        return address.get("id") instanceof Number num ? num.longValue() : null;
    }

    private static String plain(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").replace('đ', 'd');
    }
}
