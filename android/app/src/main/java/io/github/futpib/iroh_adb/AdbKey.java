package io.github.futpib.iroh_adb;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Base64;

public final class AdbKey {
    public static String normalize(String input) {
        if (input == null || input.indexOf('\0') >= 0) throw new IllegalArgumentException("Paste one ADB public key from adbkey.pub");
        String key = input.trim();
        if (key.length() > 1024 || key.contains("\n") || key.contains("\r") || key.contains("\0"))
            throw new IllegalArgumentException("Paste one ADB public key from adbkey.pub");
        String[] parts = key.split("\\s+", 2);
        try {
            byte[] bytes = Base64.getDecoder().decode(parts[0]);
            if (bytes.length != 524 || ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt() != 64)
                throw new IllegalArgumentException();
            if (!Base64.getEncoder().encodeToString(bytes).equals(parts[0])) throw new IllegalArgumentException();
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Invalid ADB public key; paste adbkey.pub, never the private adbkey file");
        }
        return parts[0] + (parts.length > 1 ? " " + parts[1] : "");
    }

    public static String fingerprint(String key) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(normalize(key).split(" ", 2)[0]);
        StringBuilder result = new StringBuilder();
        for (byte value : MessageDigest.getInstance("MD5").digest(bytes)) {
            if (result.length() > 0) result.append(':');
            result.append(String.format(java.util.Locale.ROOT, "%02X", value & 255));
        }
        return result.toString();
    }
}
