package cn.locker;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

@Service
public class WechatGateway {
    private static final String HOST = "https://api.mch.weixin.qq.com";
    private static final String REFUNDS = "/v3/refund/domestic/refunds";
    private static final Set<String> REFUND_STATES = Set.of("SUCCESS","PROCESSING","CLOSED","ABNORMAL");
    private final Path configFile;
    private final ObjectMapper json;
    private final HttpClient client;

    @Autowired
    public WechatGateway(ObjectMapper json, @Value("${LOCKER_WXPAY_PROFILES:.local/wechat-pay.json}") String file) {
        this(json,Path.of(file),HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }
    WechatGateway(ObjectMapper json, Path file, HttpClient client) {
        this.json = json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.configFile = file.toAbsolutePath().normalize();
        this.client = client;
    }

    public record Payment(String appid,String openid,long total,String currency,String transactionId,
                          String outTradeNo,String mchid,String subMchid,String status) {}
    public record Refund(String refundId,String refundNo,String transactionId,String status,long total,
                         long amount,String currency) {}
    public record Notice(String eventId,String eventType,String mchid,String subMchid,Refund refund) {}

    private record Config(String key,String label,String mode,String mchid,String appid,String subMchid,
                          String subAppid,String merchantSerial,String privateKeyFile,String publicKeyId,
                          String publicKeyFile,String apiV3Key,String notifyBase) {
        boolean partner() { return "partner".equals(mode); }
    }
    private record Keys(PrivateKey merchant,PublicKey platform,byte[] apiSecret) {}

    private Map<String,Config> readProfiles() {
        if (Files.notExists(configFile)) return Map.of();
        try {
            JsonNode items = json.readTree(Files.readAllBytes(configFile)).path("profiles");
            if (!items.isArray()) throw new IllegalArgumentException();
            var profiles = new LinkedHashMap<String,Config>();
            for (JsonNode n : items) {
                Config p = new Config(value(n,"key"),value(n,"label"),value(n,"mode"),value(n,"mchid"),
                        value(n,"appid"),value(n,"subMchid"),value(n,"subAppid"),value(n,"merchantSerial"),
                        value(n,"privateKeyFile"),value(n,"publicKeyId"),value(n,"publicKeyFile"),
                        value(n,"apiV3Key"),value(n,"notifyBase"));
                if (!p.key.matches("[A-Za-z0-9_-]{1,48}") || p.label.isBlank() ||
                        !Set.of("direct","partner").contains(p.mode) || profiles.putIfAbsent(p.key,p)!=null)
                    throw new IllegalArgumentException();
            }
            return profiles;
        } catch (IOException | RuntimeException e) {
            throw new ApiError(503,"微信支付渠道配置文件格式有误或无法读取");
        }
    }
    private static String value(JsonNode node,String key) {
        return node.path(key).isTextual() ? node.path(key).textValue() : "";
    }
    private Config profile(String key) {
        Config p = readProfiles().get(key);
        if (p==null) throw new ApiError(503,"微信支付渠道尚未配置");
        return p;
    }
    public List<Map<String,Object>> profiles() {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Config p : readProfiles().values()) {
            boolean configured = true;
            try { keys(p); } catch (ApiError e) { configured=false; }
            result.add(Map.of("key",p.key,"label",p.label,"mode",p.mode,"mchid",p.mchid,
                    "sub_mchid",p.subMchid,"configured",configured));
        }
        return result;
    }
    public void assertRoute(String profile,String expectedMchid,String expectedSubMchid) {
        Config p = profile(profile);
        if (!p.mchid.equals(expectedMchid) || !p.subMchid.equals(expectedSubMchid==null?"":expectedSubMchid))
            throw new ApiError(409,"支付渠道商户归属与原交易不符");
    }
    Path configPath() { return configFile; }
    public void assertIdentity(String profile,String mchid,String subMchid,String appid) {
        Config p=profile(profile);
        if (!p.mchid.equals(mchid) || !p.subMchid.equals(subMchid==null?"":subMchid) ||
                !(p.partner() && !p.subAppid.isBlank() ? p.subAppid : p.appid).equals(appid))
            throw new ApiError(409,"原支付小程序与当前渠道不符");
    }
    private Keys keys(Config p) {
        try {
            if (!p.mchid.matches("[0-9]{1,32}") || !p.appid.matches("[A-Za-z0-9]{1,32}") ||
                    (p.partner() ? !p.subMchid.matches("[0-9]{1,32}") : !p.subMchid.isEmpty() || !p.subAppid.isEmpty()) ||
                    (!p.subAppid.isEmpty() && !p.subAppid.matches("[A-Za-z0-9]{1,32}")) ||
                    !p.merchantSerial.matches("[a-fA-F0-9]{1,64}") ||
                    !p.publicKeyId.matches("PUB_KEY_ID_[A-Za-z0-9_]{1,100}") ||
                    p.apiV3Key.getBytes(StandardCharsets.UTF_8).length!=32 || !p.apiV3Key.matches("[\\x21-\\x7e]{32}"))
                throw new IllegalArgumentException();
            URI notify = URI.create(p.notifyBase);
            if (!"https".equalsIgnoreCase(notify.getScheme()) || notify.getHost()==null ||
                    notify.getUserInfo()!=null || notify.getQuery()!=null || notify.getFragment()!=null ||
                    (!notify.getPath().isEmpty() && !"/".equals(notify.getPath())))
                throw new IllegalArgumentException();
            KeyFactory rsa = KeyFactory.getInstance("RSA");
            PrivateKey priv = rsa.generatePrivate(new PKCS8EncodedKeySpec(readPem(p.privateKeyFile,"PRIVATE KEY")));
            PublicKey pub = rsa.generatePublic(new X509EncodedKeySpec(readPem(p.publicKeyFile,"PUBLIC KEY")));
            if (((RSAKey)priv).getModulus().bitLength()<2048 || ((RSAKey)pub).getModulus().bitLength()<2048)
                throw new IllegalArgumentException();
            return new Keys(priv,pub,p.apiV3Key.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            throw new ApiError(503,"微信支付渠道缺少有效的商户号、密钥、公钥或 HTTPS 回调配置");
        }
    }
    private byte[] readPem(String file,String label) throws IOException {
        if (!allowedPem(file)) throw new IllegalArgumentException();
        Path base=configFile.getParent().toRealPath();
        Path real=base.resolve(file).toRealPath();
        if (!real.startsWith(base.resolve("certs")) || Files.size(real)>32768) throw new IllegalArgumentException();
        String raw = Files.readString(real).trim();
        String start="-----BEGIN "+label+"-----", end="-----END "+label+"-----";
        if (!raw.startsWith(start) || !raw.endsWith(end)) throw new IllegalArgumentException();
        return Base64.getDecoder().decode(raw.substring(start.length(),raw.length()-end.length()).replaceAll("\\s",""));
    }
    static boolean allowedPem(String path) {
        return path!=null && path.length()<=240 && path.matches("certs/(?:[\\p{L}\\p{N}_-]+/)*[\\p{L}\\p{N}_.-]+\\.pem") && !path.contains("..");
    }

    public Payment lookupPayment(String profile,String outTradeNo) {
        Config p = profile(profile);
        if (outTradeNo==null || !outTradeNo.matches("[A-Za-z0-9_.*@|-]{1,32}")) throw new ApiError(400,"原商户订单号格式无效");
        String id = outTradeNo;
        String encoded = java.net.URLEncoder.encode(id,StandardCharsets.UTF_8);
        String requestPath = p.partner() ? "/v3/pay/partner/transactions/out-trade-no/"+encoded+
                "?sp_mchid="+p.mchid+"&sub_mchid="+p.subMchid : "/v3/pay/transactions/out-trade-no/"+encoded+"?mchid="+p.mchid;
        JsonNode response = exchange(p,"GET",requestPath,null);
        match(response,"out_trade_no",id);
        checkMerchant(p,response);
        match(response,p.partner() ? "sp_appid" : "appid",p.appid);
        if (p.partner()) match(response,"sub_appid",p.subAppid);
        if (!"SUCCESS".equals(value(response,"trade_state"))) throw new ApiError(409,"该原支付订单不处于支付成功状态");
        JsonNode a=response.path("amount"), payer=response.path("payer");
        long total = positive(a,"total");
        match(a,"currency","CNY");
        if (!a.has("payer_total") || positive(a,"payer_total")!=total)
            throw new ApiError(409,"须核实用户全额现金实付，含优惠或缺少实付金额的订单不能直接导入钱包");
        if (a.has("payer_currency")) match(a,"payer_currency","CNY");
        boolean subIdentity = p.partner() && !p.subAppid.isEmpty();
        String openid = required(payer,p.partner() ? (subIdentity ? "sub_openid" : "sp_openid") : "openid");
        return new Payment(subIdentity?p.subAppid:p.appid,openid,total,"CNY",required(response,"transaction_id"),
                id,p.mchid,p.subMchid,"SUCCESS");
    }
    public Refund submit(String profile,String transactionId,String refundNo,long total,long amount) {
        Config p = profile(profile);
        String tx = identifier(transactionId,32), id = identifier(refundNo,64);
        if (total<1 || amount<1 || amount>total) throw new ApiError(400,"退款金额超过原交易范围");
        ObjectNode body=json.createObjectNode();
        if (p.partner()) body.put("sub_mchid",p.subMchid);
        body.put("transaction_id",tx).put("out_refund_no",id);
        body.put("notify_url",p.notifyBase.replaceFirst("/$","")+"/api/wechat-pay/notify/"+p.key);
        body.putObject("amount").put("total",total).put("refund",amount).put("currency","CNY");
        JsonNode response = exchange(p,"POST",REFUNDS,body);
        if (response.has("sub_mchid")) match(response,"sub_mchid",p.subMchid);
        Refund r = refund(response,false);
        if (!id.equals(r.refundNo) || !tx.equals(r.transactionId) || r.total!=total || r.amount!=amount)
            throw new ApiError(502,"微信退款应答与申请不一致");
        return r;
    }
    public Refund query(String profile,String refundNo) {
        Config p=profile(profile);
        String id=identifier(refundNo,64);
        JsonNode response=exchange(p,"GET",REFUNDS+"/"+id+(p.partner()?"?sub_mchid="+p.subMchid:""),null);
        if (response.has("sub_mchid")) match(response,"sub_mchid",p.subMchid);
        match(response,"out_refund_no",id);
        return refund(response,false);
    }

    private JsonNode exchange(Config p,String method,String path,JsonNode body) {
        Keys keys=keys(p);
        String payload=body==null ? "" : body.toString();
        String timestamp=Long.toString(Instant.now().getEpochSecond()), nonce=UUID.randomUUID().toString().replace("-","");
        try {
            Signature signer=Signature.getInstance("SHA256withRSA");
            signer.initSign(keys.merchant);
            signer.update(bytes(method+"\n"+path+"\n"+timestamp+"\n"+nonce+"\n"+payload+"\n"));
            String auth="WECHATPAY2-SHA256-RSA2048 mchid=\""+p.mchid+"\",nonce_str=\""+nonce+
                    "\",timestamp=\""+timestamp+"\",serial_no=\""+p.merchantSerial+"\",signature=\""+
                    Base64.getEncoder().encodeToString(signer.sign())+"\"";
            HttpRequest request=HttpRequest.newBuilder(URI.create(HOST+path)).timeout(Duration.ofSeconds(12))
                    .header("Accept","application/json").header("Content-Type","application/json")
                    .header("Authorization",auth).header("Wechatpay-Serial",p.publicKeyId)
                    .header("User-Agent","locker-service/1.0")
                    .method(method,body==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(bytes(payload))).build();
            HttpResponse<byte[]> response=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
            HttpHeaders headers=new HttpHeaders();
            response.headers().map().forEach(headers::put);
            verifySignature(p,keys,headers,response.body(),502);
            JsonNode result=json.readTree(response.body());
            if (response.statusCode()<200 || response.statusCode()>=300) {
                String code=value(result,"code");
                if (!code.matches("[A-Z0-9_]{1,56}")) code="UNKNOWN";
                if (response.statusCode()==404 && Set.of("RESOURCE_NOT_EXISTS","ORDER_NOT_EXIST","REFUND_NOT_EXIST").contains(code))
                    throw new ApiError(404,"微信未找到交易记录（"+code+"）");
                throw new ApiError(502,"微信支付返回 "+code+"，请按原单号查询确认");
            }
            return result;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ApiError(503,"微信支付请求中断，请按原单号查单"); }
        catch (IOException | GeneralSecurityException e) { throw new ApiError(502,"微信支付应答未确认，请按原单号查单"); }
    }

    public Notice verify(String profile,HttpHeaders headers,byte[] rawBody) {
        Config p=profile(profile);
        Keys keys=keys(p);
        if (rawBody==null || rawBody.length==0 || rawBody.length>131072) throw new ApiError(400,"微信通知内容无效");
        verifySignature(p,keys,headers,rawBody,401);
        try {
            JsonNode envelope=json.readTree(rawBody), resource=envelope.path("resource");
            match(envelope,"resource_type","encrypt-resource");
            match(resource,"original_type","refund");
            match(resource,"algorithm","AEAD_AES_256_GCM");
            String event=required(envelope,"event_type");
            if (!Set.of("REFUND.SUCCESS","REFUND.CLOSED","REFUND.ABNORMAL").contains(event))
                throw new ApiError(400,"微信通知事件类型不符");
            byte[] iv=bytes(required(resource,"nonce"));
            if (iv.length!=12) throw new IllegalArgumentException();
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(keys.apiSecret,"AES"),new GCMParameterSpec(128,iv));
            aes.updateAAD(bytes(value(resource,"associated_data")));
            JsonNode data=json.readTree(aes.doFinal(Base64.getDecoder().decode(required(resource,"ciphertext"))));
            checkMerchant(p,data);
            Refund r=refund(data,true);
            if (!event.equals("REFUND."+r.status)) throw new ApiError(400,"退款事件与状态不一致");
            return new Notice(required(envelope,"id"),event,p.mchid,p.subMchid,r);
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            throw new ApiError(400,"微信退款通知解密失败或报文无效");
        }
    }
    private static void verifySignature(Config p,Keys keys,HttpHeaders h,byte[] body,int status) {
        try {
            String serial=header(h,"Wechatpay-Serial"), nonce=header(h,"Wechatpay-Nonce");
            String ts=header(h,"Wechatpay-Timestamp"), signature=header(h,"Wechatpay-Signature");
            if (!serial.equals(p.publicKeyId) || !ts.matches("[0-9]{1,12}") || !nonce.matches("[\\x21-\\x7e]{1,128}"))
                throw new IllegalArgumentException();
            if (h.containsKey("Wechatpay-Signature-Type") && !"WECHATPAY2-SHA256-RSA2048".equals(header(h,"Wechatpay-Signature-Type")))
                throw new IllegalArgumentException();
            long time=Long.parseLong(ts), now=Instant.now().getEpochSecond();
            if (time<now-300 || time>now+300) throw new IllegalArgumentException();
            Signature verifier=Signature.getInstance("SHA256withRSA");
            verifier.initVerify(keys.platform);
            verifier.update(bytes(ts+"\n"+nonce+"\n")); verifier.update(body); verifier.update((byte)'\n');
            if (!verifier.verify(Base64.getDecoder().decode(signature))) throw new IllegalArgumentException();
        } catch (IllegalArgumentException | GeneralSecurityException e) { throw new ApiError(status,"微信支付签名、时间或公钥标识校验失败"); }
    }
    private static String header(HttpHeaders h,String name) {
        List<String> values=h.get(name);
        if (values==null || values.size()!=1 || values.get(0)==null || values.get(0).isBlank()) throw new IllegalArgumentException();
        return values.get(0);
    }
    private static void checkMerchant(Config p,JsonNode data) {
        match(data,p.partner()?"sp_mchid":"mchid",p.mchid);
        match(data,"sub_mchid",p.subMchid);
    }
    private static Refund refund(JsonNode data,boolean notice) {
        String status=required(data,notice?"refund_status":"status");
        if (!REFUND_STATES.contains(status)) throw new ApiError(502,"微信退款状态未知");
        JsonNode a=data.path("amount");
        if (!notice || a.has("currency")) match(a,"currency","CNY");
        long total=positive(a,"total"), amount=positive(a,"refund");
        if (amount>total) throw new ApiError(502,"微信退款金额与订单金额不符");
        return new Refund(required(data,"refund_id"),required(data,"out_refund_no"),required(data,"transaction_id"),
                status,total,amount,"CNY");
    }
    private static String identifier(String id,int max) {
        if (id==null || id.length()>max || !id.matches("[A-Za-z0-9_*-]+")) throw new ApiError(400,"微信支付单号格式无效");
        return id;
    }
    private static String required(JsonNode data,String field) {
        String s=value(data,field);
        if (s.isBlank()) throw new ApiError(502,"微信数据缺少必需字段 "+field);
        return s;
    }
    private static void match(JsonNode data,String field,String expected) {
        if (!expected.equals(value(data,field))) throw new ApiError(409,"微信交易字段与预期不符（"+field+"）");
    }
    private static long positive(JsonNode data,String name) {
        JsonNode n=data.path(name);
        if (!n.isIntegralNumber() || !n.canConvertToLong() || n.longValue()<=0) throw new ApiError(502,"微信交易金额无效");
        return n.longValue();
    }
    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
}
