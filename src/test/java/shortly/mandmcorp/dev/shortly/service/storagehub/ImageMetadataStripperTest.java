package shortly.mandmcorp.dev.shortly.service.storagehub;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class ImageMetadataStripperTest {

    private static boolean contains(byte[] hay, String needle) {
        return new String(hay, StandardCharsets.ISO_8859_1).contains(needle);
    }

    @Test
    void jpegLosesExif() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0xFF); o.write(0xD8);                                  // SOI
        byte[] exif = "Exif\0\0GPS-SECRET".getBytes(StandardCharsets.ISO_8859_1);
        o.write(0xFF); o.write(0xE1); o.write(0); o.write(exif.length + 2); o.writeBytes(exif); // APP1
        byte[] jfif = "JFIF\0".getBytes(StandardCharsets.ISO_8859_1);
        o.write(0xFF); o.write(0xE0); o.write(0); o.write(jfif.length + 2); o.writeBytes(jfif); // APP0 kept
        o.write(0xFF); o.write(0xDA); o.write(0); o.write(2);           // SOS
        o.writeBytes(new byte[] {1, 2, 3});
        o.write(0xFF); o.write(0xD9);                                  // EOI
        byte[] out = ImageMetadataStripper.strip(o.toByteArray(), "image/jpeg");
        assertFalse(contains(out, "GPS-SECRET"));
        assertTrue(contains(out, "JFIF"));
        assertTrue(out[0] == (byte) 0xFF && out[1] == (byte) 0xD8);
    }

    @Test
    void rejectsBytesThatArentTheClaimedType() {
        byte[] in = {1, 2, 3, 4};
        assertThrows(IllegalArgumentException.class, () -> ImageMetadataStripper.strip(in, "image/jpeg"));
    }
}
