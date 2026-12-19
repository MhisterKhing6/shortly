package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.io.IOException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.exceptions.FieldValidationException;
import shortly.mandmcorp.dev.shortly.model.storage.StorageEnums.PhotoKind;
import shortly.mandmcorp.dev.shortly.model.storage.StorageItem.PhotoRef;
import shortly.mandmcorp.dev.shortly.model.storage.StoragePhoto;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageAccess.Caller;
import shortly.mandmcorp.dev.shortly.service.storagehub.StorageRules.Action;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * Storage Hub photos (section 3.5, SRS 6.2): kept in a private R2 bucket, GPS metadata removed, served only
 * through signed links that expire in 5 minutes. A photo belongs to one organisation and one item.
 */
@Service
@Slf4j
public class StoragePhotoService {

    public static final long MAX_BYTES = 5L * 1024 * 1024;
    public static final Duration LINK_TTL = Duration.ofMinutes(5);

    private final S3Client r2;
    private final S3Presigner presigner;
    private final MongoTemplate mongo;
    private final StorageAccess access;

    @Value("${r2.storage-bucket:${r2.bucket:mnm-parcel-images}}")
    private String bucket;

    public StoragePhotoService(S3Client r2Client, S3Presigner r2Presigner, MongoTemplate mongo, StorageAccess access) {
        this.r2 = r2Client;
        this.presigner = r2Presigner;
        this.mongo = mongo;
        this.access = access;
    }

    public record PhotoView(String id, PhotoKind kind, Long takenAt, String takenById, String takenByName, String url) {}

    public record Link(String url, long expiresAt) {}

    /**
     * The photo kind; OVERALL when none is sent. The app may send kind both in the address and as a form field,
     * which Spring joins as "OVERALL,OVERALL", so every value given must name the same kind.
     */
    static PhotoKind parseKind(String kindName) {
        if (kindName == null || kindName.isBlank()) return PhotoKind.OVERALL;
        PhotoKind kind = null;
        try {
            for (String part : kindName.split(",")) {
                if (part.isBlank()) continue;
                PhotoKind k = PhotoKind.valueOf(part.trim().toUpperCase(java.util.Locale.ROOT));
                if (kind != null && kind != k) throw new IllegalArgumentException("two kinds");
                kind = k;
            }
        } catch (IllegalArgumentException e) {
            throw new FieldValidationException("kind", "Choose what the photo shows.");
        }
        return kind == null ? PhotoKind.OVERALL : kind;
    }

    public PhotoView upload(MultipartFile file, String kindName) {
        Caller c = access.require(Action.PHOTO);
        if (file == null || file.isEmpty()) throw new FieldValidationException("file", "Choose a photo.");
        if (file.getSize() > MAX_BYTES) throw new FieldValidationException("file", "The photo is larger than 5 MB.");
        PhotoKind kind = parseKind(kindName);
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new FieldValidationException("file", "The photo couldn't be read. Try again.");
        }
        String type = sniff(bytes);
        if (type == null) throw new FieldValidationException("file", "Use a JPEG, PNG or WebP photo.");
        try {
            bytes = ImageMetadataStripper.strip(bytes, type);
        } catch (IllegalArgumentException e) {
            throw new FieldValidationException("file", "The photo file is damaged. Take it again.");
        }
        String id = UUID.randomUUID().toString();
        String key = "storage/" + c.companyId() + "/" + id + "." + switch (type) { case "image/png" -> "png"; case "image/webp" -> "webp"; default -> "jpg"; };
        r2.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(type).build(), RequestBody.fromBytes(bytes));
        StoragePhoto p = mongo.insert(StoragePhoto.builder()
                .id(id).companyId(c.companyId()).objectKey(key).contentType(type).size(bytes.length).sha256(sha256(bytes))
                .kind(kind).takenAt(System.currentTimeMillis()).takenById(c.id()).takenByName(c.name())
                .build());
        return new PhotoView(p.getId(), p.getKind(), p.getTakenAt(), p.getTakenById(), p.getTakenByName(), url(p.getObjectKey()));
    }

    /** A fresh signed link for a photo of the caller's organisation. */
    public Link link(String id) {
        Caller c = access.require(Action.VIEW);
        StoragePhoto p = mongo.findOne(new Query(Criteria.where("_id").is(id).and("companyId").is(c.companyId())), StoragePhoto.class);
        if (p == null) throw StorageCore.notFound("Photo");
        return new Link(url(p.getObjectKey()), System.currentTimeMillis() + LINK_TTL.toMillis());
    }

    /** Photos of the caller's organisation, by id, that aren't on another item yet. */
    public List<StoragePhoto> usable(String companyId, List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        return mongo.find(new Query(Criteria.where("_id").in(ids).and("companyId").is(companyId)), StoragePhoto.class);
    }

    public static PhotoRef ref(StoragePhoto p) {
        return PhotoRef.builder().id(p.getId()).kind(p.getKind()).takenAt(p.getTakenAt())
                .takenById(p.getTakenById()).takenByName(p.getTakenByName()).build();
    }

    /** Fills short-lived links on photo refs (responses only). */
    public void sign(List<PhotoRef> refs) {
        if (refs == null || refs.isEmpty()) return;
        List<String> ids = refs.stream().map(PhotoRef::getId).toList();
        java.util.Map<String, String> keys = new java.util.HashMap<>();
        mongo.find(new Query(Criteria.where("_id").in(ids)), StoragePhoto.class).forEach(p -> keys.put(p.getId(), p.getObjectKey()));
        for (PhotoRef r : refs) {
            String key = keys.get(r.getId());
            r.setUrl(key == null ? null : url(key));
        }
    }

    public String url(String key) {
        try {
            return presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(LINK_TTL)
                    .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(key).build())
                    .build()).url().toString();
        } catch (RuntimeException e) {
            log.warn("Couldn't sign a storage photo link: {}", e.getMessage());
            return null;
        }
    }

    /** The real type from the file's first bytes (the browser's content type isn't trusted). */
    static String sniff(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            return null;
        }
    }
}
