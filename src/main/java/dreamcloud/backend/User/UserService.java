package dreamcloud.backend.User;

import dreamcloud.backend.Oss.OssService;
import dreamcloud.backend.User.model.UpdateAutoRenewDTO;
import dreamcloud.backend.User.model.User;
import dreamcloud.backend.User.model.UserInfoVO;
import dreamcloud.backend.common.context.UserContext;
import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import dreamcloud.backend.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final OssService ossService;

    public Result<UserInfoVO> profile(){
        User user = userMapper.findById(UserContext.getUserId());
        if(user == null){
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return Result.success(UserInfoVO.from(user));
    }

    public Result<UserInfoVO> updateAvatar(MultipartFile file){
        Long userId = UserContext.getUserId();
        String avatarUrl = ossService.uploadAvatar(userId, file);

        int rows = userMapper.updateAvatar(userId, avatarUrl);
        if (rows != 1) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        User user = userMapper.findById(userId);
        return Result.success(UserInfoVO.from(user));
    }

    public Result<UserInfoVO> updateAutoRenew(UpdateAutoRenewDTO dto){
        Long userId = UserContext.getUserId();
        int rows = userMapper.updateAutoRenew(userId, dto.autoRenew());
        if (rows != 1) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return Result.success(UserInfoVO.from(userMapper.findById(userId)));
    }
}
