package dreamcloud.backend.User;

import dreamcloud.backend.User.model.UpdateAutoRenewDTO;
import dreamcloud.backend.User.model.UserInfoVO;
import dreamcloud.backend.common.result.Result;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping("/profile")
    public Result<UserInfoVO> user(){
        return userService.profile();
    }

    @PostMapping("/avatar")
    public Result<UserInfoVO> updateAvatar(@RequestParam("file") MultipartFile file){
        return userService.updateAvatar(file);
    }

    @PutMapping("/auto-renew")
    public Result<UserInfoVO> updateAutoRenew(@Valid @RequestBody UpdateAutoRenewDTO dto){
        return userService.updateAutoRenew(dto);
    }
}
