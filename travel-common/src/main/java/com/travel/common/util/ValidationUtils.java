package com.travel.common.util;

import java.util.regex.Pattern;

/**
 * 校验工具类
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class ValidationUtils {

    /** 日期格式 yyyy-MM-dd */
    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    /** UUID 格式 */
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    /** 手机号格式 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    /** 邮箱格式 */
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$");

    private ValidationUtils() {
    }

    /**
     * 校验日期格式 yyyy-MM-dd
     */

    /**
     * 校验 UUID 格式
     */

    /**
     * 校验手机号
     */

    /**
     * 校验邮箱
     */

    /**
     * 要求字符串非空，否则抛出 IllegalArgumentException
     */

    /**
     * 要求对象非 null，否则抛出 IllegalArgumentException
     */
}
