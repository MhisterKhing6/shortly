package shortly.mandmcorp.dev.shortly.service.fleet;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.service.storage.R2Service;

/**
 * Part B uploads (photos, receipts, quotes, invoices, scans). Stored in R2 under an unguessable key and
 * served from r2.public-base-url, like parcel images.
 */
@Service
@RequiredArgsConstructor
public class FleetUploadService {

    public static final long MAX_BYTES = 8L * 1024 * 1024;

    private static final Map<String, String> EXT_BY_TYPE = Map.of(
            "image/jpeg", "jpg", "image/jpg", "jpg", "image/png", "png", "image/webp", "webp",
            "image/heic", "heic", "image/heif", "heic", "application/pdf", "pdf");
    private static final Map<String, String> TYPE_BY_EXT = Map.of(
            "jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png", "webp", "image/webp",
            "heic", "image/heic", "heif", "image/heic", "pdf", "application/pdf");

    private final FleetAccess access;
    private final R2Service r2;

    public Map<String, String> upload(MultipartFile file) {
        FleetAccess.Caller c = access.caller();
        if (file == null || file.isEmpty()) throw FleetAccess.bad("file", "Choose a file to upload.");
        if (file.getSize() > MAX_BYTES) throw FleetAccess.bad("file", "The file is larger than 8 MB.");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        String ext = EXT_BY_TYPE.get(type);
        if (ext == null) {
            // Some phones send application/octet-stream; fall back to the file name.
            String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
            String fromName = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
            type = TYPE_BY_EXT.get(fromName);
            ext = type == null ? null : EXT_BY_TYPE.get(type);
        }
        if (ext == null) throw FleetAccess.bad("file", "Upload a photo (JPEG, PNG, WebP, HEIC) or a PDF.");
        String key = "fleet/" + (c.companyId() == null ? "default" : c.companyId()) + "/" + UUID.randomUUID() + "." + ext;
        try {
            return Map.of("url", r2.upload(file.getBytes(), key, type));
        } catch (IOException e) {
            throw FleetAccess.bad("file", "The file couldn't be read; try again.");
        }
    }
}
