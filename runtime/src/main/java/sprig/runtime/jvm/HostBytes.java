package sprig.runtime.jvm;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import sprig.runtime.NonNull;
import sprig.runtime.SprigBytes;
import sprig.runtime.SprigError;

/**
 * Explicit helpers for opaque {@code byte[]} JVM values. A byte array stays a
 * foreign JVM value: there is no Sprig array syntax, no indexing and no
 * implicit String conversion. UTF-8 decoding is strict and never replaces
 * malformed input.
 */
public final class HostBytes {
    private HostBytes() {}

    @NonNull
    public static SprigBytes encode(String value) {
        return SprigBytes.fromJava(utf8(value));
    }

    /** Count as getBytes(UTF_8) does, without allocating the encoded file. */
    public static long utf8Length(String value) {
        requireString(value);
        long bytes = 0;
        for (int i = 0; i < value.length();) {
            int point = value.codePointAt(i);
            i += Character.charCount(point);
            // The JDK replaces a lone UTF-16 surrogate from a JVM caller with '?'.
            if (point < 0x80 || (point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) {
                bytes++;
            } else if (point < 0x800) {
                bytes += 2;
            } else {
                bytes += point < 0x10000 ? 3 : 4;
            }
        }
        return bytes;
    }

    public static String decode(SprigBytes value) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value.toJava())).toString();
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    @NonNull
    public static String formatHex(SprigBytes value) {
        return hex(value.toJava());
    }

    public static SprigBytes parseHex(String value) {
        try {
            return SprigBytes.fromJava(HexFormat.of().parseHex(value));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @NonNull
    public static String base64(SprigBytes value, boolean url) {
        var encoder = url ? Base64.getUrlEncoder().withoutPadding() : Base64.getEncoder();
        return encoder.encodeToString(value.toJava());
    }

    public static SprigBytes parseBase64(String value, boolean url) {
        try {
            return SprigBytes.fromJava((url ? Base64.getUrlDecoder() : Base64.getDecoder()).decode(value));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @NonNull
    public static SprigBytes sha256(SprigBytes value) {
        try {
            return SprigBytes.fromJava(MessageDigest.getInstance("SHA-256").digest(value.toJava()));
        } catch (GeneralSecurityException missing) {
            throw new SprigError("SHA-256 unavailable", missing);
        }
    }

    @NonNull
    public static SprigBytes hmacSha256(SprigBytes key, SprigBytes message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.toJava(), "HmacSHA256"));
            return SprigBytes.fromJava(mac.doFinal(message.toJava()));
        } catch (GeneralSecurityException | IllegalArgumentException problem) {
            throw new SprigError("cannot compute HMAC-SHA256", problem);
        }
    }

    public static byte[] utf8(String value) {
        requireString(value);
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public static String utf8String(byte[] value) {
        requireBytes(value);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(value))
                    .toString();
        } catch (CharacterCodingException error) {
            throw new SprigError("byte array is not valid UTF-8", error);
        }
    }

    public static long length(byte[] value) {
        requireBytes(value);
        return value.length;
    }

    /** Deterministic lowercase hex, two characters per byte. */
    public static String hex(byte[] value) {
        requireBytes(value);
        return HexFormat.of().formatHex(value);
    }

    private static void requireBytes(byte[] value) {
        if (value == null) throw new SprigError("byte array is null");
    }

    private static void requireString(String value) {
        if (value == null) throw new SprigError("string is null");
    }
}
