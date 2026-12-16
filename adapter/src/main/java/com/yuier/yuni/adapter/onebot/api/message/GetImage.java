package com.yuier.yuni.adapter.onebot.api.message;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * OneBot {@code get_image} 接口的响应数据。
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class GetImage {

    /** 图片的本地路径或标识 */
    private String file;

    /** 最新的图片下载 URL */
    private String url;
}
