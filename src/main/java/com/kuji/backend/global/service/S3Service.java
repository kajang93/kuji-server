package com.kuji.backend.global.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import net.coobird.thumbnailator.Thumbnails;

@Service
@RequiredArgsConstructor
public class S3Service {

    private final S3Client s3Client;

    @Value("${spring.cloud.aws.s3.bucket}")
    private String bucket;

    @Value("${spring.cloud.aws.region.static}")
    private String region;

    /**
     * S3에 파일 업로드
     */
    public String uploadFile(String category, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return null;
        }

        try {
            // 이미지 압축 및 리사이징 (최대 1024x1024, 화질 80%). 이미지가 아니면 여기서 읽지 못해 실패한다.
            ByteArrayOutputStream os = new ByteArrayOutputStream();
            Thumbnails.of(file.getInputStream())
                    .size(1024, 1024)
                    .outputQuality(0.8)
                    .toOutputStream(os);
            return put(category, os.toByteArray());
        } catch (IOException e) {
            throw new IllegalArgumentException("이미지 파일만 올릴 수 있어요. JPG·PNG 파일을 선택해 주세요.");
        }
    }

    /**
     * S3에 파일 직접 업로드 (byte[]). 이미지가 아닌 내용은 거절한다.
     */
    public String uploadFile(String category, String originalFilename, byte[] bytes, String contentType) {
        return put(category, bytes);
    }

    /**
     * 업로드 보안 규칙
     * - 파일 종류(Content-Type)는 업로더가 보낸 값이 아니라 실제 파일 내용(시그니처)으로 정한다.
     *   이미지로 위장한 HTML·SVG 가 우리 도메인(/media/kuji)에서 문서로 열려 스크립트가 실행되는 것을 막는다.
     * - 저장 이름에 사용자가 보낸 파일명을 쓰지 않는다 (경로 조작·특수문자·확장자 위장 방지).
     */
    private String put(String category, byte[] bytes) {
        ImageKind kind = ImageKind.detect(bytes);
        if (kind == null) throw new IllegalArgumentException("이미지 파일만 올릴 수 있어요. JPG·PNG 파일을 선택해 주세요.");
        String fileName = category + "/" + UUID.randomUUID() + "." + kind.extension;
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(fileName)
                .contentType(kind.contentType)
                .contentDisposition("inline")
                .cacheControl("public, max-age=31536000, immutable")
                .build();
        s3Client.putObject(putObjectRequest, RequestBody.fromBytes(bytes));
        return String.format("https://%s.s3.%s.amazonaws.com/%s", bucket, region, fileName);
    }

    enum ImageKind {
        JPEG("jpg", "image/jpeg"), PNG("png", "image/png"), GIF("gif", "image/gif"), WEBP("webp", "image/webp");

        final String extension;
        final String contentType;

        ImageKind(String extension, String contentType) { this.extension = extension; this.contentType = contentType; }

        static ImageKind detect(byte[] b) {
            if (b == null || b.length < 12) return null;
            if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return JPEG;
            if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return PNG;
            if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return GIF;
            if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return WEBP;
            return null;
        }
    }

    /**
     * S3에서 파일 삭제
     */
    public void deleteFile(String fileUrl) {
        if (fileUrl == null || fileUrl.isEmpty()) {
            return;
        }

        // URL에서 키 추출 (예: https://bucket.s3.region.amazonaws.com/posts/uuid_file.jpg -> posts/uuid_file.jpg)
        // 버킷명과 리전에 따라 형식이 다를 수 있으므로 마지막 슬래시(/) 이후가 아닌 버킷 주소 이후를 추출해야 함
        try {
            String baseUrl = String.format("https://%s.s3.%s.amazonaws.com/", bucket, region);
            String key = fileUrl.replace(baseUrl, "");

            DeleteObjectRequest deleteObjectRequest = DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build();

            s3Client.deleteObject(deleteObjectRequest);
        } catch (Exception e) {
            // 삭제 실패 시 로그만 남기고 예외를 던지지 않음 (DB 삭제가 더 중요하므로)
            System.err.println("S3 파일 삭제 실패: " + fileUrl + ", 에러: " + e.getMessage());
        }
    }
}
