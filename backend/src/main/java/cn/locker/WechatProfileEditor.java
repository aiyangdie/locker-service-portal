package cn.locker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.net.URI;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/payments/config")
public class WechatProfileEditor {
    private static final List<String> FIELDS=List.of("key","label","mode","mchid","appid","subMchid","subAppid",
            "merchantSerial","privateKeyFile","publicKeyId","publicKeyFile","notifyBase");
    private static final List<String> IDENTITY=List.of("mode","mchid","subMchid","appid","subAppid");
    private static final Object FILE_LOCK=new Object();
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Path file;
    public WechatProfileEditor(JdbcTemplate jdbc,ObjectMapper json,WechatGateway gateway) {
        this.jdbc=jdbc; this.json=json; this.file=gateway.configPath();
    }
    // Admin bootstrap creates this stable row. Both receipt import and route editing hold it until commit.
    static void lockRoute(JdbcTemplate jdbc,String key) {
        jdbc.queryForObject("SELECT id FROM users WHERE role='admin' ORDER BY id LIMIT 1 FOR UPDATE",Long.class);
    }
    private ArrayNode read() throws IOException {
        if (Files.notExists(file)) return json.createArrayNode();
        JsonNode doc=json.readTree(Files.readAllBytes(file));
        if (doc==null || !(doc.path("profiles") instanceof ArrayNode items)) throw new IOException();
        Set<String> seen = new java.util.HashSet<>();
        for (JsonNode row : items) {
            if (!row.isObject() || !row.path("key").isTextual() || !seen.add(row.path("key").asText()))
                throw new IOException();
        }
        return items;
    }
    private static ObjectNode redact(ObjectMapper json,JsonNode entry) {
        ObjectNode view=json.createObjectNode();
        for (String field:FIELDS) view.put(field,entry.path(field).asText(""));
        view.put("hasApiV3Key",!entry.path("apiV3Key").asText("").isBlank());
        return view;
    }
    @GetMapping
    public Map<String,Object> list() {
        try {
            List<ObjectNode> visible=new ArrayList<>();
            for (JsonNode row : read()) visible.add(redact(json,row));
            return Map.of("profiles",visible);
        } catch (IOException e) { throw new ApiError(503,"无法读取现有支付配置，请检查服务端文件"); }
    }
    @PostMapping
    @Transactional
    public Map<String,Object> save(@RequestBody Map<String,Object> body) {
        ObjectNode row=json.createObjectNode();
        for (String field:FIELDS) row.put(field,Inputs.optional(body,field,field.equals("notifyBase")?512:240));
        String key=row.path("key").asText();
        if (!key.matches("[A-Za-z0-9_-]{1,48}") || row.path("label").asText().isBlank() ||
                !Set.of("direct","partner").contains(row.path("mode").asText()))
            throw new ApiError(400,"请填写有效的渠道标识、名称和商户类型");
        if ("direct".equals(row.path("mode").asText()) && (!row.path("subMchid").asText().isEmpty() || !row.path("subAppid").asText().isEmpty()))
            throw new ApiError(400,"普通商户无需填写特约商户信息");
        for (String k:List.of("privateKeyFile","publicKeyFile")) {
            String pem=row.path(k).asText();
            if (!pem.isEmpty() && !WechatGateway.allowedPem(pem)) throw new ApiError(400,"证书路径须位于 certs/ 下并以 .pem 结尾");
        }
        String base=row.path("notifyBase").asText();
        if (!base.isEmpty()) {
            try {
                URI u=URI.create(base);
                if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost()==null || u.getUserInfo()!=null ||
                        u.getQuery()!=null || u.getFragment()!=null || !Set.of("","/").contains(u.getPath())) throw new IllegalArgumentException();
            } catch(IllegalArgumentException e) { throw new ApiError(400,"回调域名须为 HTTPS 站点根地址"); }
        }
        String secret=body.get("apiV3Key")==null ? "" : Objects.toString(body.get("apiV3Key"));
        if (!secret.isEmpty() && !secret.matches("[\\x21-\\x7e]{32}")) throw new ApiError(400,"API v3 密钥须为 32 个可打印 ASCII 字符");
        lockRoute(jdbc,key);
        synchronized(FILE_LOCK) {
            try {
                Files.createDirectories(file.getParent());
                Path lock=file.resolveSibling(file.getFileName()+".lock");
                try (FileChannel channel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                     FileLock ignored=channel.lock()) {
                    ArrayNode items=read();
                    int at=-1;
                    for(int i=0;i<items.size();i++) if(key.equals(items.get(i).path("key").asText())) { at=i; break; }
                    if (at>=0 && Boolean.TRUE.equals(body.get("create_only"))) throw new ApiError(409,"该渠道标识已经存在，请使用其他标识");
                    JsonNode previous=at<0 ? json.createObjectNode() : items.get(at);
                    boolean changed=IDENTITY.stream().anyMatch(f->!previous.path(f).asText("").equals(row.path(f).asText()));
                    if(changed && jdbc.queryForObject("SELECT COUNT(*) FROM payment_receipts WHERE profile_key=?",Long.class,key)>0)
                        throw new ApiError(409,"该渠道已有关联支付订单，商户及小程序归属不能修改，可新建独立渠道");
                    row.put("apiV3Key",secret.isEmpty()?previous.path("apiV3Key").asText(""):secret);
                    if(at<0) items.add(row); else items.set(at,row);
                    ObjectNode output=json.createObjectNode(); output.set("profiles",items);
                    write(output);
                }
            } catch(IOException e) { throw new ApiError(503,"无法原子保存支付配置，请检查服务端目录及文件权限"); }
        }
        return Map.of("key",key,"saved",true);
    }
    private void write(ObjectNode document) throws IOException {
        Path temp;
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
            temp=Files.createTempFile(file.getParent(),"wxpay-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else temp=Files.createTempFile(file.getParent(),"wxpay-",".tmp");
        try {
            byte[] payload=json.writerWithDefaultPrettyPrinter().writeValueAsBytes(document);
            try (FileChannel channel=FileChannel.open(temp,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)) {
                var b=java.nio.ByteBuffer.wrap(payload); while(b.hasRemaining()) channel.write(b); channel.force(true);
            }
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
}
