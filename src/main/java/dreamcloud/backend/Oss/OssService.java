package dreamcloud.backend.Oss;

import com.aliyun.oss.OSS;
import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OssService {

    // 白名单而不是黑名单：只允许明确认可的类型，其它一律拒绝
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp"
    );
    private static final long AVATAR_MAX_FILE_SIZE = 2L * 1024 * 1024; // 头像限 2MB

    // bucket 是多个项目共用的，所有 key 都带这个项目前缀，避免不同项目的文件混在一起
    private static final String PROJECT_PREFIX = "full-stack";

    private final OSS ossClient;
    private final OssProperties ossProperties;

    /**
     * 上传头像到 OSS，返回可公开访问的 URL。
     * objectKey 不使用用户上传的原始文件名，而是用 UUID 重新生成：
     *   1) 避免不同用户/同一用户两次上传的文件名互相覆盖；
     *   2) 避免原始文件名里混入路径穿越字符（比如 "../../a.jpg"）。
     */
    public String uploadAvatar(Long userId, MultipartFile file) {
        validate(file, AVATAR_MAX_FILE_SIZE, "头像");

        String ext = extractExtension(file.getContentType());
        String objectKey = PROJECT_PREFIX + "/avatar/" + userId + "/" + UUID.randomUUID() + ext;

        try {
            ossClient.putObject(ossProperties.bucketName(), objectKey, file.getInputStream());
        } catch (IOException e) {
            // 读取 MultipartFile 流失败：和文件是否合规无关，是读取动作本身出问题（临时文件丢失等）
            log.error("读取上传文件失败, userId={}", userId, e);
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        } catch (Exception e) {
            // OSS 是一次远程调用，网络抖动、凭证失效、服务侧异常都会走到这里，和文件本身无关
            log.error("OSS 上传失败, userId={}, key={}", userId, objectKey, e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }

        return buildPublicUrl(objectKey);
    }

    /**
     * 错误码固定（前端只认码），message 按场景拼出详细提示，带上这个场景实际的限制数字。
     */
    private void validate(MultipartFile file, long maxFileSize, String sceneLabel) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        if (file.getSize() > maxFileSize) {
            long maxMb = maxFileSize / (1024 * 1024);
            throw new BusinessException(
                    ErrorCode.FILE_TOO_LARGE,
                    sceneLabel + "大小不能超过 " + maxMb + "MB"
            );
        }
        String contentType = file.getContentType();
        if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType)) {
            throw new BusinessException(ErrorCode.INVALID_FILE_TYPE);
        }
    }

    private String extractExtension(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> throw new BusinessException(ErrorCode.INVALID_FILE_TYPE);
        };
    }

    private String buildPublicUrl(String objectKey) {
        // 公开读 bucket 下，对象地址固定是 https://{bucket}.{endpoint host}/{objectKey}
        // 前提：bucket 的读权限必须是"公开读"，否则这个 URL 直接访问会 403
        String host = URI.create(ossProperties.endpoint()).getHost();
        return "https://" + ossProperties.bucketName() + "." + host + "/" + objectKey;
    }
}
