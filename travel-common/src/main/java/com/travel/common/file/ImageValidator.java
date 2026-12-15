package com.travel.common.file;

import java.util.Locale;
import java.util.Set;

/** 图片校验（F104 P1；CY-B4 起 +gif/webp）：.jpg/.jpeg/.png/.gif/.webp（名称 + Content-Type 双校验） */
public final class ImageValidator {

    private static final Set<String> ALLOWED_EXT = Set.of("jpg", "jpeg", "png", "gif", "webp");
    private static final Set<String> ALLOWED_MIME = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp");

    private ImageValidator() {
    }

    public static void validate(String fileName, String contentType) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        String name = fileName.toLowerCase(Locale.ROOT);
        if (name.contains("..") || name.contains("/") || name.contains("\\")) {
            throw new IllegalArgumentException("文件名非法（禁止路径穿越）");
        }
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1) : "";
        if (!ALLOWED_EXT.contains(ext)) {
            throw new IllegalArgumentException("仅支持 jpg/jpeg/png/gif/webp 图片");
        }
        if (contentType != null && !ALLOWED_MIME.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("仅支持 image/jpeg、image/png、image/gif 或 image/webp");
        }
    }

    /** M3-1+CY-B4：图片魔数校验（jpg: FF D8 FF；png: 89 50 4E 47 0D 0A 1A 0A；
     *  gif: 47 49 46 38（GIF87a/GIF89a）；webp: 52 49 46 46 + 偏移 8 的 57 45 42 50） */
    public static void validate(byte[] content) {
        if (content == null || content.length < 4) {
            throw new IllegalArgumentException("图片内容为空或过短");
        }
        boolean jpeg = (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8
                && (content[2] & 0xFF) == 0xFF;
        boolean png = (content[0] & 0xFF) == 0x89 && (content[1] & 0xFF) == 0x50
                && (content[2] & 0xFF) == 0x4E && (content[3] & 0xFF) == 0x47;
        boolean gif = (content[0] & 0xFF) == 0x47 && (content[1] & 0xFF) == 0x49
                && (content[2] & 0xFF) == 0x46 && (content[3] & 0xFF) == 0x38;
        boolean webp = content.length >= 12
                && (content[0] & 0xFF) == 0x52 && (content[1] & 0xFF) == 0x49
                && (content[2] & 0xFF) == 0x46 && (content[3] & 0xFF) == 0x46
                && (content[8] & 0xFF) == 0x57 && (content[9] & 0xFF) == 0x45
                && (content[10] & 0xFF) == 0x42 && (content[11] & 0xFF) == 0x50;
        if (!jpeg && !png && !gif && !webp) {
            throw new IllegalArgumentException("图片内容校验失败（非 jpg/png/gif/webp）");
        }
    }
}
