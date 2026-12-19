package shortly.mandmcorp.dev.shortly.service.cc.telephony;

import java.io.IOException;
import java.io.InputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/** Call recordings and voicemail in our own private R2 bucket (never the provider's links). */
@Component
public class CcRecordingStore {

    static final long MAX_BYTES = 50L * 1024 * 1024;

    private final S3Client r2;
    private final String bucket;

    public CcRecordingStore(S3Client r2Client, @Value("${r2.cc-bucket:${r2.bucket:mnm-parcel-images}}") String bucket) {
        this.r2 = r2Client;
        this.bucket = bucket;
    }

    public String key(String companyId, String callId, String kind) {
        return "contact-centre/" + (companyId == null ? "_legacy" : companyId) + "/" + kind + "/" + callId + ".mp3";
    }

    public void put(String key, InputStream in) throws IOException {
        byte[] bytes;
        try (InputStream s = in) {
            bytes = s.readNBytes((int) MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException("Recording is larger than 50 MB");
        r2.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("audio/mpeg").build(), RequestBody.fromBytes(bytes));
    }

    /** The audio, or null when there's none. */
    public ResponseInputStream<GetObjectResponse> get(String key) {
        try {
            return r2.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (NoSuchKeyException e) {
            return null;
        }
    }

    public void delete(String key) {
        if (key != null) r2.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }
}
