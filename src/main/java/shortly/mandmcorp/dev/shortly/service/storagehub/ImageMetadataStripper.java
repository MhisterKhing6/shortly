package shortly.mandmcorp.dev.shortly.service.storagehub;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Removes EXIF/XMP metadata (which carries GPS location) from JPEG, PNG and WebP files without re-encoding
 * the picture (SRS 6.2: "Strip location (GPS) EXIF data"). Anything it can't parse is refused, not stored as is.
 */
public final class ImageMetadataStripper {

    private ImageMetadataStripper() {}

    public static byte[] strip(byte[] data, String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> jpeg(data);
            case "image/png" -> png(data);
            case "image/webp" -> webp(data);
            default -> throw new IllegalArgumentException("Unsupported image type");
        };
    }

    /** Drops APP1 (EXIF, XMP) and APP13 (IPTC) segments. */
    static byte[] jpeg(byte[] d) {
        if (d.length < 4 || (d[0] & 0xFF) != 0xFF || (d[1] & 0xFF) != 0xD8) throw new IllegalArgumentException("Not a JPEG file");
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(0xFF);
        out.write(0xD8);
        int i = 2;
        while (i + 4 <= d.length) {
            if ((d[i] & 0xFF) != 0xFF) throw new IllegalArgumentException("Damaged JPEG file");
            int marker = d[i + 1] & 0xFF;
            if (marker == 0xDA || marker == 0xD9) { // start of scan / end: copy the rest as is
                out.write(d, i, d.length - i);
                return out.toByteArray();
            }
            if (marker == 0xFF) { i++; continue; } // fill byte
            int len = ((d[i + 2] & 0xFF) << 8) | (d[i + 3] & 0xFF);
            if (len < 2 || i + 2 + len > d.length) throw new IllegalArgumentException("Damaged JPEG file");
            if (marker != 0xE1 && marker != 0xED) out.write(d, i, 2 + len);
            i += 2 + len;
        }
        throw new IllegalArgumentException("Damaged JPEG file");
    }

    /** Drops eXIf and text chunks. */
    static byte[] png(byte[] d) {
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
        if (d.length < 8) throw new IllegalArgumentException("Not a PNG file");
        for (int k = 0; k < 8; k++) if (d[k] != sig[k]) throw new IllegalArgumentException("Not a PNG file");
        ByteArrayOutputStream out = new ByteArrayOutputStream(d.length);
        out.write(d, 0, 8);
        int i = 8;
        while (i + 12 <= d.length) {
            int len = ByteBuffer.wrap(d, i, 4).getInt();
            if (len < 0 || i + 12 + len > d.length) throw new IllegalArgumentException("Damaged PNG file");
            String type = new String(d, i + 4, 4, StandardCharsets.US_ASCII);
            boolean drop = type.equals("eXIf") || type.equals("tEXt") || type.equals("zTXt") || type.equals("iTXt");
            if (!drop) out.write(d, i, 12 + len);
            i += 12 + len;
            if (type.equals("IEND")) return out.toByteArray();
        }
        throw new IllegalArgumentException("Damaged PNG file");
    }

    /** Drops EXIF and XMP chunks and clears their flags in VP8X. */
    static byte[] webp(byte[] d) {
        if (d.length < 12 || !new String(d, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                || !new String(d, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) throw new IllegalArgumentException("Not a WebP file");
        ByteArrayOutputStream body = new ByteArrayOutputStream(d.length);
        body.write(d, 8, 4); // "WEBP"
        int i = 12;
        while (i + 8 <= d.length) {
            String type = new String(d, i, 4, StandardCharsets.US_ASCII);
            int len = ByteBuffer.wrap(d, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            int padded = len + (len & 1);
            if (len < 0 || i + 8 + padded > d.length) throw new IllegalArgumentException("Damaged WebP file");
            if (type.equals("EXIF") || type.equals("XMP ")) { i += 8 + padded; continue; }
            byte[] chunk = java.util.Arrays.copyOfRange(d, i, i + 8 + padded);
            if (type.equals("VP8X") && len >= 1) chunk[8] = (byte) (chunk[8] & ~0x0C); // clear EXIF (0x08) and XMP (0x04)
            body.write(chunk, 0, chunk.length);
            i += 8 + padded;
        }
        byte[] b = body.toByteArray();
        ByteBuffer out = ByteBuffer.allocate(8 + b.length).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(b.length).put(b);
        return out.array();
    }
}
