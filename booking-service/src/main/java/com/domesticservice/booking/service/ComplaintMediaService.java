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
    private static final String EVIDENCE_FOLDER = "cleanmaster/job-evidence/";
    private static final String REVIEW_FOLDER = "cleanmaster/reviews/";
    private static final String IMAGE_THUMBNAIL = "c_limit,w_480";
    private static final String VIDEO_THUMBNAIL = "c_limit,so_0,w_480";
    private static final String MEDIA_HOST = "res.cloudinary.com";
    private static final Pattern ASSET_PATH = Pattern.compile("(v[0-9]+/)(cleanmaster/(?:complaints|job-evidence|reviews)/[0-9a-f]{64}-[0-9a-f]{32})\\.([a-z0-9]+)");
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
    record StoredUpload(String url, int width, int height) {}

    Upload prepareEvidence(MultipartFile file) {
        String mime = Objects.toString(file.getContentType(), "");
        String type = mime.startsWith("image/") ? "image" : mime.startsWith("video/") ? "video" : "";
        if (type.isEmpty() || file.isEmpty() || file.getSize() >= 10_000_000)
            throw invalid("Mỗi tệp minh chứng phải là ảnh hoặc video dưới 10 MB.");
        var hash = digest("SHA-256");
        try (var stream = new java.security.DigestInputStream(file.getInputStream(), hash)) {
            stream.transferTo(java.io.OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw invalid("Chưa đọc được tệp minh chứng.");
        }
        String fingerprint = HexFormat.of().formatHex(hash.digest());
        return new Upload(file, type, fingerprint, EVIDENCE_FOLDER + fingerprint + "-" + UUID.randomUUID().toString().replace("-", ""));
    }

    StoredUpload uploadEvidence(Upload file) {
        if (!cloud.matches("[a-zA-Z0-9_-]+") || key.isBlank() || secret.isBlank())
            throw unavailable();
        cleanupOnRollback(new ArrayList<>(List.of(file)));
        return uploadOne(file);
    }

    Attachment evidenceAttachment(String url, boolean thumbnail) {
        var asset = asset(url);
        if (asset == null || !asset.publicId().startsWith(EVIDENCE_FOLDER)) throw unavailable();
        return signedAttachment(asset, thumbnail);
    }

    boolean destroyEvidence(String url) {
        var asset = asset(url);
        return asset != null && asset.publicId().startsWith(EVIDENCE_FOLDER) && destroy(asset.type(), asset.publicId());
    }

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
        cleanupOnRollback(attempted);
        var urls = new ArrayList<String>();
        for (var file : files) {
            attempted.add(file);
            urls.add(uploadOne(file).url());
        }
        return urls;
    }

    private void cleanupOnRollback(List<Upload> attempted) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) attempted.forEach(file -> destroy(file.type(), file.publicId()));
            }
        });
    }

    private StoredUpload uploadOne(Upload file) {
        var params = new TreeMap<String, String>();
        boolean evidence = file.publicId().startsWith(EVIDENCE_FOLDER);
        params.put("public_id", file.publicId());
        params.put("type", "authenticated");
        params.put("timestamp", Long.toString(Instant.now().getEpochSecond()));
        params.put("overwrite", "false");
        params.put("allowed_formats", String.join(",", formats(file.type())));
        if (evidence) params.put("eager", file.type().equals("video")
            ? VIDEO_THUMBNAIL + "/jpg|vc_h264/mp4" : IMAGE_THUMBNAIL + "/jpg|f_jpg/jpg");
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
        var request = request(file.type(), "upload").timeout(Duration.ofSeconds(24))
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
            int width = metadata.path("width").asInt(), height = metadata.path("height").asInt();
            if (asset == null || !asset.publicId().equals(file.publicId()) || !asset.type().equals(file.type())
                || !file.type().equals(metadata.path("resource_type").asText())
                || !"authenticated".equals(metadata.path("type").asText())
                || !formats(file.type()).contains(asset.format()) || bytes <= 0 || bytes > maxBytes(file.type())
                || width <= 0 || height <= 0 || evidence && bytes >= 10_000_000
                || file.type().equals("video") && (!Double.isFinite(duration) || duration <= 0 || !evidence && duration > 120))
                throw invalid(evidence ? "Không đọc được ảnh hoặc video minh chứng." : "Tệp không hợp lệ. Video cần có hình và dài tối đa 2 phút.");
            return new StoredUpload(url, width, height);
        } catch (IOException | UncheckedIOException | tools.jackson.core.JacksonException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
    }

    private boolean destroy(String type, String publicId) {
        var params = new TreeMap<String, String>();
        params.put("public_id", publicId);
        params.put("type", "authenticated");
        if (publicId.startsWith(EVIDENCE_FOLDER)) params.put("invalidate", "true");
        params.put("timestamp", Long.toString(Instant.now().getEpochSecond()));
        authenticate(params);
        String body = params.entrySet().stream().map(entry -> entry.getKey() + "="
            + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
        try {
            var response = http.send(request(type, "destroy").timeout(Duration.ofSeconds(4))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200 && List.of("ok", "not found").contains(json.readTree(response.body()).path("result").asText())) return true;
            warnCleanup();
        } catch (IOException | tools.jackson.core.JacksonException e) {
            warnCleanup();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            warnCleanup();
        }
        return false;
    }

    private void warnCleanup() {
        LoggerFactory.getLogger(ComplaintMediaService.class).warn("Cloudinary attachment cleanup failed");
    }

    private HttpRequest.Builder request(String type, String action) {
        return HttpRequest.newBuilder(URI.create("https://api.cloudinary.com/v1_1/" + cloud + "/" + type + "/" + action));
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

    public List<Upload> prepareReviewImages(List<MultipartFile> files, long booking, long staff) {
        if (files.isEmpty()) return List.of();
        if (!cloud.matches("[a-zA-Z0-9_-]+") || key.isBlank() || secret.isBlank())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Tải ảnh đánh giá chưa được cấu hình.");
        if (files.size() > 4 || files.stream().mapToLong(MultipartFile::getSize).sum() > 30 * MB)
            throw invalid("Tối đa 4 ảnh và tổng dung lượng không quá 30 MB.");
        var uploads = new ArrayList<Upload>();
        for (var file : files) {
            var contentType = Objects.toString(file.getContentType(), "");
            if (!contentType.startsWith("image/")) throw invalid("Đánh giá chỉ hỗ trợ tệp ảnh.");
            if (file.isEmpty() || file.getSize() > maxBytes("image"))
                throw invalid("Mỗi ảnh đánh giá tối đa 10 MB.");
            var digest = digest("SHA-256");
            digest.update(("review:" + booking + ":" + staff + ":" + uploads.size() + ":").getBytes(StandardCharsets.UTF_8));
            try (var input = file.getInputStream()) {
                byte[] buffer = new byte[16384];
                for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read);
            } catch (IOException e) {
                throw invalid("Chưa đọc được ảnh đánh giá.");
            }
            String fingerprint = REVIEW_FOLDER + HexFormat.of().formatHex(digest.digest()) + "-";
            uploads.add(new Upload(file, "image", fingerprint, fingerprint + UUID.randomUUID().toString().replace("-", "")));
        }
        return uploads;
    }

    public List<String> presentImages(Object raw) {
        return storedUrls(raw).stream().map(url -> {
            var asset = asset(url);
            if (asset != null) return signedAttachment(asset, false).url();
            return url != null && (url.startsWith("https://") || url.startsWith("http://")) ? url : null;
        }).filter(Objects::nonNull).toList();
    }

    public Map<String, Object> present(Map<String, Object> row) {
        var result = new LinkedHashMap<>(row);
        var links = storedUrls(result.remove("attachmentJson")).stream().map(this::asset).filter(Objects::nonNull)
            .map(asset -> signedAttachment(asset, false)).toList();
        result.put("attachments", links);
        return result;
    }

    private Attachment signedAttachment(Asset asset, boolean thumbnail) {
        boolean video = asset.type().equals("video");
        boolean heif = List.of("heic", "heif").contains(asset.format());
        String transformation = thumbnail ? (video ? VIDEO_THUMBNAIL : IMAGE_THUMBNAIL) + "/"
            : video ? "vc_h264/" : heif && asset.publicId().startsWith(EVIDENCE_FOLDER) ? "f_jpg/" : "";
        String extension = thumbnail || heif ? "jpg" : video ? "mp4" : asset.format();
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
