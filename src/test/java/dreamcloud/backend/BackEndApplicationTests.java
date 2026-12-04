package dreamcloud.backend;

import dreamcloud.backend.Auth.LoginTokenMapper;
import dreamcloud.backend.User.model.User;
import dreamcloud.backend.User.UserMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class BackEndApplicationTests {
    @Autowired
    private  UserMapper userMapper;
    @Autowired
    private  LoginTokenMapper loginTokenMapper;

    @Test
    void findByUsername(){
        User user = userMapper.findByUsername("admin");
        System.out.println(user);
        assertNotNull(user, "users 表里应该存在 admin");
    }

    @Test
    void bcrypt(){
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        String hash = encoder.encode("123456");
        assertTrue(encoder.matches("123456", hash), "正确的密码应该校验通过");
        assertFalse(encoder.matches("wrong-password", hash), "错误的密码应该校验失败");
    }

}
