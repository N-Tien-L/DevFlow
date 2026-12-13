package io.devflow.board.internal.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.internal.BoardApiException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AttachmentContentValidatorTest {

    private static final long MAX_BYTES = 10_485_760L;
    private final AttachmentContentValidator validator = new AttachmentContentValidator();

    @Test
    void acceptsValidMagicBytesForAllowlistedBinaryAndTextTypes() {
        byte[] png = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D};
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1);
        byte[] webp = {'R', 'I', 'F', 'F', 0x20, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '};
        byte[] pdf = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.US_ASCII);
        byte[] zip = {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00};
        byte[] plain = "Build log line 1\nTiếng Việt UTF-8 OK\n".getBytes(StandardCharsets.UTF_8);
        byte[] csv = "id,name\n1,DevFlow\n".getBytes(StandardCharsets.UTF_8);
        byte[] json = "  {\"status\":\"ok\",\"count\":3}\n".getBytes(StandardCharsets.UTF_8);

        validator.validateUploadedBytes("image/png", png, png.length, png.length, MAX_BYTES);
        validator.validateUploadedBytes("image/jpeg", jpeg, jpeg.length, jpeg.length, MAX_BYTES);
        validator.validateUploadedBytes("image/gif", gif, gif.length, gif.length, MAX_BYTES);
        validator.validateUploadedBytes("image/webp", webp, webp.length, webp.length, MAX_BYTES);
        validator.validateUploadedBytes("application/pdf", pdf, pdf.length, pdf.length, MAX_BYTES);
        validator.validateUploadedBytes("application/zip", zip, zip.length, zip.length, MAX_BYTES);
        validator.validateUploadedBytes(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                zip, zip.length, zip.length, MAX_BYTES);
        validator.validateUploadedBytes("text/plain", plain, plain.length, plain.length, MAX_BYTES);
        validator.validateUploadedBytes("text/csv", csv, csv.length, csv.length, MAX_BYTES);
        validator.validateUploadedBytes("application/json", json, json.length, json.length, MAX_BYTES);
    }

    @Test
    void acceptsUtf8TextWithMultiByteCharacterSlicedAtHeaderBoundary() {
        byte[] full = ("a".repeat(4095) + "ệ").getBytes(StandardCharsets.UTF_8);
        byte[] prefix4096 = java.util.Arrays.copyOf(full, 4096);
        validator.validateUploadedBytes("text/plain", prefix4096, full.length, full.length, MAX_BYTES);
    }

    @Test
    void rejectsSpoofedMimeType() {
        byte[] pdfBytes = "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII);
        assertBoardError(() -> validator.validateUploadedBytes(
                "image/png", pdfBytes, pdfBytes.length, pdfBytes.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "MIME_TYPE_MISMATCH");

        byte[] binaryNoise = {0x00, 0x01, 0x02, 0x03, 0x04};
        assertBoardError(() -> validator.validateUploadedBytes(
                "text/plain", binaryNoise, binaryNoise.length, binaryNoise.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "MIME_TYPE_MISMATCH");

        // Nit 8: reject non-JSON plain text starting with 't'/'f'/'n'/'-' when declared as application/json.
        for (String invalidJson : new String[] {"todo: fix", "foo: bar", "nope", "-abc", "trueish"}) {
            byte[] bytes = invalidJson.getBytes(StandardCharsets.UTF_8);
            assertBoardError(() -> validator.validateUploadedBytes(
                    "application/json", bytes, bytes.length, bytes.length, MAX_BYTES),
                    HttpStatus.BAD_REQUEST, "MIME_TYPE_MISMATCH");
        }
        for (String validJson : new String[] {"true", "false\n", "  null  ", "-42", "0", "\"ok\"", "[1,2]"}) {
            byte[] bytes = validJson.getBytes(StandardCharsets.UTF_8);
            validator.validateUploadedBytes("application/json", bytes, bytes.length, bytes.length, MAX_BYTES);
        }
    }

    @Test
    void rejectsExecutableBinariesAndActiveWebContentEvenWhenRenamedToPngOrTxt() {
        byte[] pe = {0x4D, 0x5A, (byte) 0x90, 0x00, 0x03, 0x00};
        byte[] elf = {0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01};
        byte[] macho = {(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE, 0x07, 0x00};
        byte[] shebang = "#!/bin/sh\nrm -rf /\n".getBytes(StandardCharsets.UTF_8);
        byte[] html = "<!DOCTYPE html><html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        byte[] svg = "<?xml version=\"1.0\"?><svg onload=\"alert(1)\"></svg>".getBytes(StandardCharsets.UTF_8);
        byte[] scriptInTxt = "hello\n<script>fetch('/steal')</script>".getBytes(StandardCharsets.UTF_8);

        assertBoardError(() -> validator.validateUploadedBytes("image/png", pe, pe.length, pe.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("image/png", elf, elf.length, elf.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("application/pdf", macho, macho.length, macho.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("text/plain", shebang, shebang.length, shebang.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("text/plain", html, html.length, html.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("text/plain", svg, svg.length, svg.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validateUploadedBytes("text/plain", scriptInTxt, scriptInTxt.length, scriptInTxt.length, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
    }

    @Test
    void rejectsOversizedAndSizeMismatchedUploads() {
        byte[] png = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

        assertBoardError(() -> validator.validatePresignMetadata("huge.png", "image/png", MAX_BYTES + 1, MAX_BYTES),
                HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE");
        assertBoardError(() -> validator.validateUploadedBytes("image/png", png, MAX_BYTES + 1, MAX_BYTES + 1, MAX_BYTES),
                HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE");
        assertBoardError(() -> validator.validateUploadedBytes("image/png", png, 1024, 2048, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "FILE_SIZE_MISMATCH");
    }

    @Test
    void rejectsBlockedExtensionsAndActiveMimesAtPresign() {
        assertBoardError(() -> validator.validatePresignMetadata("payload.exe", "image/png", 100L, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validatePresignMetadata("vector.svg", "image/svg+xml", 100L, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validatePresignMetadata("page.html", "text/html", 100L, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "EXECUTABLE_FILE_REJECTED");
        assertBoardError(() -> validator.validatePresignMetadata("video.mp4", "video/mp4", 100L, MAX_BYTES),
                HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE");
    }

    @Test
    void sanitizesPathTraversalAndUnsafeCharactersInFilenames() {
        assertThat(validator.sanitizeFilename("../../etc/passwd.png")).isEqualTo("passwd.png");
        assertThat(validator.sanitizeFilename("C:\\Users\\alice\\report;\"test\r\n.pdf"))
                .isEqualTo("report__test.pdf");
        assertThat(validator.sanitizeFilename("...screenshot..png...")).isEqualTo("screenshot.png");
        assertThat(validator.sanitizeFilename("báo cáo sprint 1.pdf")).isEqualTo("báo cáo sprint 1.pdf");

        assertBoardError(() -> validator.sanitizeFilename("../../.."),
                HttpStatus.BAD_REQUEST, "INVALID_FILENAME");
    }

    @Test
    void buildsSafeContentDispositionWithInlineOnlyForRasterImages() {
        assertThat(validator.buildContentDisposition("diagram.png", "image/png", true))
                .startsWith("inline; filename=\"diagram.png\"");
        assertThat(validator.buildContentDisposition("spec.pdf", "application/pdf", true))
                .startsWith("attachment; filename=\"spec.pdf\"");
        assertThat(validator.buildContentDisposition("notes.txt", "text/plain", true))
                .startsWith("attachment; filename=\"notes.txt\"");
    }

    private static void assertBoardError(Runnable action, HttpStatus expectedStatus, String expectedCode) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BoardApiException.class)
                .satisfies(error -> {
                    BoardApiException apiError = (BoardApiException) error;
                    assertThat(apiError.status()).isEqualTo(expectedStatus);
                    assertThat(apiError.code()).isEqualTo(expectedCode);
                });
    }
}
