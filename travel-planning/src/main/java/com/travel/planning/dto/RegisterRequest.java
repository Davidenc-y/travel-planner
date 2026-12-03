package com.travel.planning.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** CW-B4（S-03）：注册入参 DTO（原裸 Map 零校验：空密码/超长用户名/非法邮箱可入库）。 */
@Data
public class RegisterRequest {

    @NotBlank(message = "用户名不能为空")
    @Size(min = 3, max = 32, message = "用户名长度须为 3~32 个字符")
    @Pattern(regexp = "^[A-Za-z0-9_\\-\\u4e00-\\u9fa5]+$", message = "用户名只能包含字母、数字、下划线、中划线或汉字")
    private String username;

    @NotBlank(message = "密码不能为空")
    @Size(min = 8, max = 64, message = "密码长度须为 8~64 个字符")
    private String password;

    @Size(max = 128, message = "邮箱过长")
    @Email(message = "邮箱格式不正确")
    private String email;
}
