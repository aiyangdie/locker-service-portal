package cn.locker;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder passwords;
    private final LockerData data;
    private final Sessions sessions;
    private final String appId,appSecret;
    private final ObjectMapper json;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    public AuthController(JdbcTemplate jdbc, BCryptPasswordEncoder passwords, LockerData data, Sessions sessions,ObjectMapper json,
                          @Value("${WECHAT_APP_ID:}") String appId,@Value("${WECHAT_APP_SECRET:}") String appSecret) {
        this.jdbc=jdbc; this.passwords=passwords; this.data=data; this.sessions=sessions; this.json=json;
        this.appId=appId; this.appSecret=appSecret;
    }
    private Map<String,Object> signIn(long uid,HttpServletRequest req,HttpServletResponse res) {
        var result=new LinkedHashMap<>(data.me(uid));
        result.put("token",sessions.issue(uid,res,req.isSecure()));
        return result;
    }
    private String password(Map<String,Object> b) {
        if(!(b.get("password") instanceof String s) || s.isBlank() || s.getBytes(StandardCharsets.UTF_8).length>72)
            throw new ApiError(400,"请填写有效密码（最多72字节）");
        return s;
    }

    @PostMapping("/register")
    @Transactional
    public Map<String,Object> register(@RequestBody Map<String,Object> b,HttpServletRequest req,HttpServletResponse res) {
        String name=Inputs.text(b,"name",40), secret=password(b);
        if(name.length()<2 || secret.length()<8) throw new ApiError(400,"账号至少2个字符，密码至少8个字符");
        jdbc.update("INSERT INTO users(name,password_hash) VALUES(?,?)",name,passwords.encode(secret));
        return signIn(jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class),req,res);
    }
    @PostMapping("/login")
    @Transactional
    public Map<String,Object> login(@RequestBody Map<String,Object> b,HttpServletRequest req,HttpServletResponse res) {
        var found=jdbc.queryForList("SELECT id,password_hash FROM users WHERE name=?",Inputs.text(b,"name",64));
        String pass=password(b);
        if(found.isEmpty() || !(found.get(0).get("password_hash") instanceof String encoded) || !passwords.matches(pass,encoded))
            throw new ApiError(401,"账号或密码有误");
        return signIn(((Number)found.get(0).get("id")).longValue(),req,res);
    }
    @PostMapping("/auth/wechat")
    @Transactional
    public Map<String,Object> wechat(@RequestBody Map<String,Object> b,HttpServletRequest req,HttpServletResponse res) {
        String code=Inputs.text(b,"code",256);
        if(appId.isBlank() || appSecret.isBlank()) throw new ApiError(503,"微信登录暂未开放，请使用账号登录");
        String query="appid="+escape(appId)+"&secret="+escape(appSecret)+"&js_code="+escape(code)+"&grant_type=authorization_code";
        JsonNode reply;
        try {
            var call=HttpRequest.newBuilder(URI.create("https://api.weixin.qq.com/sns/jscode2session?"+query)).timeout(Duration.ofSeconds(10)).GET().build();
            var result=client.send(call,HttpResponse.BodyHandlers.ofString());
            if(result.statusCode()!=200) throw new ApiError(502,"微信登录服务暂不可用");
            reply=json.readTree(result.body());
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new ApiError(503,"微信登录已中断"); }
          catch(java.io.IOException e) { throw new ApiError(502,"暂时无法连接微信登录服务"); }
        String openid=reply==null?"":reply.path("openid").asText("");
        if(openid.isBlank() || openid.length()>64) throw new ApiError(401,"微信未确认登录，请重新获取登录凭据");
        jdbc.update("INSERT INTO users(name,openid) VALUES(?,?) ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(id)",Inputs.id("微信用户"),openid);
        long uid=jdbc.queryForObject("SELECT id FROM users WHERE openid=?", Long.class,openid);
        return signIn(uid,req,res);
    }
    static String escape(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
    @GetMapping("/me")
    public Map<String,Object> me() { return data.me(data.userId()); }
    @PostMapping("/logout")
    public Map<String,Object> logout(HttpServletRequest request,HttpServletResponse response) {
        sessions.logout(request,response); return Map.of("ok",true);
    }
}
