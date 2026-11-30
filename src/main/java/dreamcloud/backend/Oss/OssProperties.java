package dreamcloud.backend.Oss;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对应 application-dev.yaml 里的 aliyun.oss 配置段。
 * 用 record 做配置绑定：字段只读、天然不可变，避免被其它地方误改。
 */
@ConfigurationProperties(prefix = "aliyun.oss")
public record OssProperties(
        String endpoint,
        String accessKeyId,
        String accessKeySecret,
        String bucketName
) {
}
