package com.domesticservice.booking.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class ComplaintMediaService {
    private static final long MB = 1024L * 1024;
    private static final String FOLDER = "cleanmaster/complaints/";
    private static final String MEDIA_HOST = "res.cloudinary.com";
    private static final Pattern ASSET_PATH = Pattern.compile("(v[0-9]+/)(" + FOLDER + "[0-9a-f]{64}-[0-9a-f]{32})\\.([a-z0-9]+)");
    private static final List<String> IMAGES = List.of("jpg", "jpeg", "png", "webp", "heic", "heif", "avif");
    private static final List<String> VIDEOS = List.of("mp4", "mov", "webm");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final String cloud;
    private final String key;
    private final String secret;
    private final ObjectMapper json;

    public ComplaintMediaService(
        @Value("${CLOUDINARY_CLOUD_NAME:}") String cloud,
        @Value("${CLOUDINARY_API_KEY:}") String key,
        @Value("${CLOUDINARY_API_SECRET:}") String secret,
        ObjectMapper json
    ) {
        this.cloud = cloud;
        this.key = key;
        this.secret = secret;
        this.json = json;
    }

    public record Upload(MultipartFile file, String type, String fingerprint, String publicId) {}
    private record Asset(String type, String version, String publicId, String format) {}
    public record Attachment(String type, String url) {}

    public List<Upload> prepare(List<MultipartFile> files, long booking, long user, String requestKey) {
        if (files.isEmpty()) return List.of();
        if (!cloud.matches("[a-zA-Z0-9_-]+") || key.isBlank() || secret.isBlank())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Tải tệp khiếu nại chưa được cấu hình.");
        if (files.size() > 3 || files.stream().mapToLong(MultipartFile::getSize).sum() > 30 * MB)
            throw invalid("Tối đa 3 tệp và tổng dung lượng không quá 30 MB.");
        var uploads = new ArrayList<Upload>();
        for (var file : files) {
            var contentType = Objects.toString(file.getContentType(), "");
            String type;
            if (contentType.startsWith("image/")) type = "image";
            else if (contentType.startsWith("video/")) type = "video";
            else throw invalid("Chỉ chấp nhận ảnh và video.");
            if (file.isEmpty() || file.getSize() > maxBytes(type))
                throw invalid("Ảnh tối đa 10 MB và video tối đa 20 MB.");
            var digest = digest("SHA-256");
            digest.update((booking + ":" + user + ":" + requestKey + ":" + uploads.size() + ":" + type + ":")
                .getBytes(StandardCharsets.UTF_8));
            try (var input = file.getInputStream()) {
                byte[] buffer = new byte[16384];
                for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read);
            } catch (IOException e) {
                throw invalid("Chưa đọc được tệp đính kèm.");
            }
            String fingerprint = FOLDER + HexFormat.of().formatHex(digest.digest()) + "-";
            uploads.add(new Upload(file, type, fingerprint, fingerprint + UUID.randomUUID().toString().replace("-", "")));
        }
        return uploads;
    }

    public List<String> upload(List<Upload> files) {
        if (files.isEmpty()) return List.of();
        var attempted = new ArrayList<Upload>();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) attempted.forEach(ComplaintMediaService.this::destroy);
            }
        });
        var urls = new ArrayList<String>();
        for (var file : files) {
            attempted.add(file);
            urls.add(uploadOne(file));
        }
        return urls;
    }

    private String uploadOne(Upload file) {
        var params = new TreeMap<String, String>();
        params.put("public_id", file.publicId());
        params.put("type", "authenticated");
        params.put("timestamp", Long.toString(Instant.now().getEpochSecond()));
        params.put("overwrite", "false");
        params.put("allowed_formats", String.join(",", formats(file.type())));
        authenticate(params);
        String boundary = UUID.randomUUID().toString();
        var fields = new StringBuilder();
        params.forEach((name, value) -> fields.append("--").append(boundary)
            .append("\r\nContent-Disposition: form-data; name=\"").append(name)
            .append("\"\r\n\r\n").append(value).append("\r\n"));
        fields.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"attachment\"")
            .append("\r\nContent-Type: application/octet-stream\r\n\r\n");
        var body = HttpRequest.BodyPublishers.concat(
            HttpRequest.BodyPublishers.ofString(fields.toString()),
            HttpRequest.BodyPublishers.ofInputStream(() -> {
                try { return file.file().getInputStream(); }
                catch (IOException e) { throw new UncheckedIOException(e); }
            }),
            HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = request(file, "upload").timeout(Duration.ofSeconds(24))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary).POST(body).build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 400 || response.statusCode() == 413)
                throw invalid("Cloudinary không hỗ trợ định dạng hoặc dung lượng tệp này.");
            if (response.statusCode() != 200) throw unavailable();
            var metadata = json.readTree(response.body());
            String url = metadata.path("secure_url").asText()
                .replaceFirst("(/authenticated/)s--[A-Za-z0-9_-]+--/", "$1");
            var asset = asset(url);
            long bytes = metadata.path("bytes").asLong();
            double duration = metadata.path("duration").asDouble();
            if (asset == null || !asset.publicId().equals(file.publicId()) || !asset.type().equals(file.type())
                || !file.type().equals(metadata.path("resource_type").asText())
                || !"authenticated".equals(metadata.path("type").asText())
                || !formats(file.type()).contains(asset.format()) || bytes <= 0 || bytes > maxBytes(file.type())
                || metadata.path("width").asInt() <= 0 || metadata.path("height").asInt() <= 0
                || file.type().equals("video") && (!Double.isFinite(duration) || duration <= 0 || duration > 120))
                throw invalid("Tệp không hợp lệ. Video cần có hình và dài tối đa 2 phút.");
            return url;
        } catch (IOException | UncheckedIOException | tools.jackson.core.JacksonException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private void destroy(Upload file) {
        var params = new TreeMap<String, String>();
        params.put("public_id", file.publicId());
        params.put("type", "authenticated");
        params.put("timestamp", Long.toString(Instant.now().getEpochSecond()));
        authenticate(params);
        String body = params.entrySet().stream().map(entry -> entry.getKey() + "="
            + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
        try {
            var response = http.send(request(file, "destroy").timeout(Duration.ofSeconds(4))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() != 200) warnCleanup();
        } catch (IOException e) {
            warnCleanup();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            warnCleanup();
        }
    }

    private void warnCleanup() {
        LoggerFactory.getLogger(ComplaintMediaService.class).warn("Cloudinary complaint attachment cleanup failed");
    }

    private HttpRequest.Builder request(Upload file, String action) {
        return HttpRequest.newBuilder(URI.create("https://api.cloudinary.com/v1_1/" + cloud + "/" + file.type() + "/" + action));
    }

    private void authenticate(TreeMap<String, String> params) {
        String material = params.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining("&"));
        params.put("signature", HexFormat.of().formatHex(digest("SHA-256").digest((material + secret).getBytes(StandardCharsets.UTF_8))));
        params.put("api_key", key);
    }

    public List<String> storedUrls(Object raw) {
        return json.readValue(Objects.toString(raw, "[]"), new TypeReference<List<String>>() {});
    }

    public boolean matches(List<Upload> files, List<String> urls) {
        if (files.size() != urls.size()) return false;
        for (int index = 0; index < files.size(); index++) {
            var asset = asset(urls.get(index));
            var file = files.get(index);
            if (asset == null || !asset.publicId().startsWith(file.fingerprint()) || !file.type().equals(asset.type())) return false;
        }
        return true;
    }

    public Map<String, Object> present(Map<String, Object> row) {
        var result = new LinkedHashMap<>(row);
        var links = storedUrls(result.remove("attachmentJson")).stream().map(this::asset).filter(Objects::nonNull)
            .map(this::signedAttachment).toList();
        result.put("attachments", links);
        return result;
    }

    private Attachment signedAttachment(Asset asset) {
        boolean video = asset.type().equals("video");
        String transformation = video ? "vc_h264/" : "";
        String extension = video ? "mp4" : List.of("heic", "heif").contains(asset.format()) ? "jpg" : asset.format();
        String path = transformation + asset.version() + asset.publicId() + "." + extension;
        String signature = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(digest("SHA-256").digest((path + secret).getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        return new Attachment(asset.type(), deliveryPrefix(asset.type()) + "s--" + signature + "--/" + path);
    }

    private Asset asset(String url) {
        for (String type : List.of("image", "video")) {
            String prefix = deliveryPrefix(type);
            if (url.startsWith(prefix)) {
                var match = ASSET_PATH.matcher(url.substring(prefix.length()));
                if (match.matches()) return new Asset(type, match.group(1), match.group(2), match.group(3));
            }
        }
        return null;
    }

    private String deliveryPrefix(String type) {
        return "https://" + MEDIA_HOST + "/" + cloud + "/" + type + "/authenticated/";
    }

    private static long maxBytes(String type) { return type.equals("video") ? 20 * MB : 10 * MB; }
    private static List<String> formats(String type) { return type.equals("video") ? VIDEOS : IMAGES; }
    private static MessageDigest digest(String algorithm) {
        try { return MessageDigest.getInstance(algorithm); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa tải được tệp lên Cloudinary. Bản nháp có thể gửi lại.");
    }
}
