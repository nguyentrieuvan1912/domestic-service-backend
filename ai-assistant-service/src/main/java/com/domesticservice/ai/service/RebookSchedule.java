package com.domesticservice.ai.service;

import java.text.Normalizer;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class RebookSchedule {
    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Pattern NUMERIC_DATE = Pattern.compile(
        "(?<!\\d)(?:(\\d{4})-(\\d{1,2})-(\\d{1,2})|(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{4}))?)(?!\\d)");
    private static final Pattern RELATIVE_DATE = Pattern.compile("\\b(ngay kia|ngay mot|hom nay|ngay mai|mai|chu nhat|thu (?:hai|ba|tu|nam|sau|bay|[2-7]))\\b");
    private static final Pattern NAMED_DATE = Pattern.compile("\\b(?:ngay )?(\\d{1,2}) thang (\\d{1,2})(?: nam (\\d{4}))?\\b");
    private static final String HOUR_WORD_PATTERN =
        "hai muoi (?:ba|hai|mot)|hai muoi|muoi (?:chin|tam|bay|sau|lam|nam|bon|tu|ba|hai|mot)|muoi|chin|tam|bay|sau|nam|bon|tu|ba|hai|mot|khong";
    private static final String MINUTE_WORD_PATTERN =
        "(?:nam|bon|ba|hai) muoi (?:chin|tam|bay|sau|lam|nam|bon|tu|ba|hai|mot)|(?:nam|bon|ba|hai) muoi"
            + "|muoi (?:chin|tam|bay|sau|lam|nam|bon|tu|ba|hai|mot)|muoi|chin|tam|bay|sau|nam|bon|tu|ba|hai|mot|khong";
    private static final Pattern SPOKEN_KEM = Pattern.compile(
        "\\b((?:[0-2]?\\d)|" + HOUR_WORD_PATTERN + ")\\s*(?:gio|h)\\s+kem\\s+((?:[0-5]?\\d)|" + MINUTE_WORD_PATTERN + ")(?:\\s*phut)?\\b");
    private static final Pattern SPOKEN_HOUR_MINUTE = Pattern.compile(
        "\\b((?:[0-2]?\\d)|" + HOUR_WORD_PATTERN + ")\\s*gio(?:\\s+(" + MINUTE_WORD_PATTERN + ")(?:\\s*phut)?)?\\b");
    private static final Pattern SPOKEN_HALF_HOUR = Pattern.compile(
        "\\b(" + HOUR_WORD_PATTERN + ")\\s+ruoi\\b");
    private static final Pattern SPOKEN_HOUR_PERIOD = Pattern.compile(
        "\\b(" + HOUR_WORD_PATTERN + ")\\s+(sang|trua|chieu|toi)\\b");
    private static final Pattern TIME = Pattern.compile(
        "(?<![\\d/+-])(?:luc\\s+)?([0-2]?\\d)\\s*(?:([:h]|gio)\\s*([0-5]\\d)?(?:\\s*phut)?|(sang|trua|chieu|toi)\\b)(?!\\d)");

    record Parts(LocalDate date, LocalTime time) {}

    private RebookSchedule() {}

    static Parts parse(String text, LocalDate today) {
        String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").replace('đ', 'd');
        var numeric = NUMERIC_DATE.matcher(plain);
        LocalDate date = null;
        if (numeric.find()) {
            int start = numeric.start();
            int end = numeric.end();
            if (numeric.group(1) != null) {
                date = LocalDate.of(Integer.parseInt(numeric.group(1)), Integer.parseInt(numeric.group(2)),
                    Integer.parseInt(numeric.group(3)));
            } else {
                int year = numeric.group(6) == null ? today.getYear() : Integer.parseInt(numeric.group(6));
                date = LocalDate.of(year, Integer.parseInt(numeric.group(5)), Integer.parseInt(numeric.group(4)));
                if (numeric.group(6) == null && date.isBefore(today)) date = date.plusYears(1);
            }
            if (numeric.find()) throw new DateTimeException("Multiple dates");
            plain = plain.substring(0, start) + " " + plain.substring(end).replaceFirst("^t(?=\\d)", "");
        } else {
            var named = NAMED_DATE.matcher(plain);
            var relative = RELATIVE_DATE.matcher(plain);
            if (named.find()) {
                int year = named.group(3) == null ? today.getYear() : Integer.parseInt(named.group(3));
                date = LocalDate.of(year, Integer.parseInt(named.group(2)), Integer.parseInt(named.group(1)));
                if (named.group(3) == null && date.isBefore(today)) date = date.plusYears(1);
                int end = named.end();
                int start = named.start();
                if (named.find()) throw new DateTimeException("Multiple dates");
                plain = plain.substring(0, start) + " " + plain.substring(end);
            } else if (relative.find()) {
                String word = relative.group(1);
                int end = relative.end();
                int start = relative.start();
                date = switch (word) {
                    case "hom nay" -> today;
                    case "ngay mai", "mai" -> today.plusDays(1);
                    case "ngay kia", "ngay mot" -> today.plusDays(2);
                    case "chu nhat" -> today.with(TemporalAdjusters.next(DayOfWeek.SUNDAY));
                    default -> {
                        String weekday = word.substring(4);
                        int day = weekday.matches("[2-7]") ? Integer.parseInt(weekday) - 1
                            : List.of("hai", "ba", "tu", "nam", "sau", "bay").indexOf(weekday) + 1;
                        yield today.with(TemporalAdjusters.next(DayOfWeek.of(day)));
                    }
                };
                if (relative.find()) throw new DateTimeException("Multiple dates");
                plain = plain.substring(0, start) + " " + plain.substring(end);
            }
        }
        plain = normalizeSpokenTimes(plain);
        if (plain.matches(".*\\d\\s*(?:h|gio)?\\s*(?:den|hoac|[-–])\\s*\\d.*"))
            throw new DateTimeException("Time range");
        var hour = TIME.matcher(plain);
        if (!hour.find()) return new Parts(date, null);
        if (":".equals(hour.group(2)) && hour.group(3) == null) throw new DateTimeException("Missing minutes");
        int hours = Integer.parseInt(hour.group(1));
        int minutes = hour.group(3) == null ? 0 : Integer.parseInt(hour.group(3));
        String period = hour.group(4) == null ? plain.substring(hour.end()).stripLeading() : hour.group(4);
        if (period.startsWith("ruoi")) {
            minutes = 30;
            period = period.substring(4).stripLeading();
        }
        String before = plain.substring(0, hour.start()).stripTrailing();
        if (hours < 12 && (hasAfternoon(period) || before.matches(".*\\b(?:chieu|toi)$"))) hours += 12;
        if (hour.find()) throw new DateTimeException("Multiple times");
        return new Parts(date, LocalTime.of(hours, minutes));
    }

    private static String normalizeSpokenTimes(String plain) {
        String normalized = SPOKEN_KEM.matcher(plain).replaceAll(match -> {
            int h = parseVietnameseNumber(match.group(1));
            int m = parseVietnameseNumber(match.group(2));
            if (h < 0 || h > 23 || m <= 0 || m >= 60) return match.group(0);
            int adjustedHour = h == 0 ? 23 : h - 1;
            return adjustedHour + " gio " + String.format(Locale.ROOT, "%02d", 60 - m);
        });
        normalized = SPOKEN_HOUR_MINUTE.matcher(normalized).replaceAll(match -> {
            int h = parseVietnameseNumber(match.group(1));
            if (h < 0 || h > 23) return match.group(0);
            if (match.group(2) == null) return h + " gio";
            int m = parseVietnameseNumber(match.group(2));
            if (m < 0 || m > 59) return match.group(0);
            return h + " gio " + String.format(Locale.ROOT, "%02d", m);
        });
        normalized = SPOKEN_HALF_HOUR.matcher(normalized).replaceAll(match -> {
            int h = parseVietnameseNumber(match.group(1));
            return h < 0 || h > 23 ? match.group(0) : h + " gio 30";
        });
        normalized = SPOKEN_HOUR_PERIOD.matcher(normalized).replaceAll(match -> {
            int h = parseVietnameseNumber(match.group(1));
            return h < 0 || h > 23 ? match.group(0) : h + " " + match.group(2);
        });
        return normalized;
    }

    private static int parseVietnameseNumber(String raw) {
        String text = raw.trim();
        if (text.matches("\\d+")) return Integer.parseInt(text);
        if (text.startsWith("muoi")) {
            String rest = text.substring(4).trim();
            if (rest.isEmpty()) return 10;
            int unit = singleDigit(rest);
            return unit < 0 ? -1 : 10 + unit;
        }
        int muoiIndex = text.indexOf(" muoi");
        if (muoiIndex > 0) {
            int tens = singleDigit(text.substring(0, muoiIndex).trim());
            if (tens < 2 || tens > 5) return -1;
            String rest = text.substring(muoiIndex + 5).trim();
            if (rest.isEmpty()) return tens * 10;
            int unit = singleDigit(rest);
            return unit < 0 ? -1 : tens * 10 + unit;
        }
        return singleDigit(text);
    }

    private static int singleDigit(String word) {
        return switch (word) {
            case "khong" -> 0;
            case "mot" -> 1;
            case "hai" -> 2;
            case "ba" -> 3;
            case "bon", "tu" -> 4;
            case "nam", "lam" -> 5;
            case "sau" -> 6;
            case "bay" -> 7;
            case "tam" -> 8;
            case "chin" -> 9;
            default -> -1;
        };
    }

    private static boolean hasAfternoon(String period) {
        return period.matches("(?s)^(?:buoi\\s+)?(?:chieu|toi)(?:\\b.*)?");
    }
}
