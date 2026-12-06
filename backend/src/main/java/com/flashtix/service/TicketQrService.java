package com.flashtix.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Service
public class TicketQrService {

    private static final String TOKEN_PREFIX = "FTX1";
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_RANDOM_LENGTH = 10;

    private final SecretKey signingKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public record ParsedQrToken(
            UUID ticketId,
            String ticketCode,
            String signature) {
    }

    public TicketQrService(
            @Value("${flashtix.tickets.qr-secret-base64}") String base64Secret) {

        byte[] rawKey = Base64.getDecoder().decode(base64Secret);
        if (rawKey.length < 32) {
            throw new IllegalStateException(
                    "Ticket QR secret must contain at least 32 bytes");
        }

        // Derive a domain-separated key for QR token signing.
        byte[] derived;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(rawKey);
            sha.update("flashtix-ticket-qr-v1".getBytes(StandardCharsets.UTF_8));
            derived = sha.digest();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }

        this.signingKey = new SecretKeySpec(derived, "HmacSHA256");
    }

    public String generateNonce() {
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public String generateTicketCode() {
        StringBuilder sb = new StringBuilder("FTX-");
        for (int i = 0; i < CODE_RANDOM_LENGTH; i++) {
            int idx = secureRandom.nextInt(CODE_ALPHABET.length());
            sb.append(CODE_ALPHABET.charAt(idx));
        }
        return sb.toString();
    }

    /**
     * Builds an opaque signed QR payload containing no personal details.
     * Format: FTX1.<ticketId>.<ticketCode>.<base64UrlHmac>
     */
    public String buildSignedPayload(
            UUID ticketId,
            String ticketCode,
            String qrNonce) {

        String message = ticketId + ":" + ticketCode + ":" + qrNonce;
        String sig = hmacBase64Url(message);
        return TOKEN_PREFIX + "." + ticketId + "." + ticketCode + "." + sig;
    }

    public String sha256Hex(String payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    public ParsedQrToken parseToken(String qrPayload) {
        if (qrPayload == null || qrPayload.isBlank()) {
            return null;
        }
        String[] parts = qrPayload.trim().split("\\.");
        if (parts.length != 4 || !TOKEN_PREFIX.equals(parts[0])) {
            return null;
        }
        UUID ticketId;
        try {
            ticketId = UUID.fromString(parts[1]);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        String ticketCode = parts[2];
        String signature = parts[3];
        if (ticketCode.isBlank() || signature.isBlank()) {
            return null;
        }
        return new ParsedQrToken(ticketId, ticketCode, signature);
    }

    public boolean verifyPayload(
            String qrPayload,
            UUID expectedTicketId,
            String expectedTicketCode,
            String expectedNonce,
            String expectedTokenHash) {

        ParsedQrToken parsed = parseToken(qrPayload);
        if (parsed == null
                || !parsed.ticketId().equals(expectedTicketId)
                || !parsed.ticketCode().equals(expectedTicketCode)) {
            return false;
        }

        String expectedPayload = buildSignedPayload(
                expectedTicketId,
                expectedTicketCode,
                expectedNonce);

        boolean sigMatches = MessageDigest.isEqual(
                qrPayload.trim().getBytes(StandardCharsets.UTF_8),
                expectedPayload.getBytes(StandardCharsets.UTF_8));

        if (!sigMatches) {
            return false;
        }

        String actualHash = sha256Hex(qrPayload.trim());
        return MessageDigest.isEqual(
                actualHash.getBytes(StandardCharsets.UTF_8),
                expectedTokenHash.getBytes(StandardCharsets.UTF_8));
    }

    public String renderQrSvg(String payload, int sizePx) {
        int clampedSize = Math.max(120, Math.min(sizePx, 512));
        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix;
        try {
            // Request native module dimensions (0x0) for a compact crisp vector SVG.
            matrix = writer.encode(
                    payload,
                    BarcodeFormat.QR_CODE,
                    0,
                    0,
                    Map.of(
                            EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                            EncodeHintType.MARGIN, 2));
        } catch (WriterException ex) {
            throw new IllegalStateException("Failed to generate QR matrix", ex);
        }

        int width = matrix.getWidth();
        int height = matrix.getHeight();
        StringBuilder path = new StringBuilder();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (matrix.get(x, y)) {
                    path.append('M').append(x).append(',').append(y)
                            .append("h1v1h-1z");
                }
            }
        }

        return "<svg xmlns=\"http://www.w3.org/2000/svg\" "
                + "viewBox=\"0 0 " + width + " " + height + "\" "
                + "width=\"" + clampedSize + "\" height=\"" + clampedSize + "\" "
                + "shape-rendering=\"crispEdges\" role=\"img\" aria-label=\"Ticket QR code\">"
                + "<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>"
                + "<path d=\"" + path + "\" fill=\"#0f172a\"/>"
                + "</svg>";
    }

    private String hmacBase64Url(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(signingKey);
            byte[] signature = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC-SHA256 signing failed", ex);
        }
    }
}
