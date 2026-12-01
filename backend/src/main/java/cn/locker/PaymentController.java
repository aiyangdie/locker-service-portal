package cn.locker;

import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class PaymentController {
    private final PaymentAccounts accounts;
    private final WechatRefunds refunds;
    PaymentController(PaymentAccounts accounts,WechatRefunds refunds) { this.accounts=accounts; this.refunds=refunds; }

    @GetMapping("/api/admin/payments")
    public Map<String,Object> state() {
        return Map.of("profiles",accounts.profiles(),"active_profile",accounts.active(),"receipts",accounts.receipts(null),"refunds",refunds.list());
    }
    @PostMapping("/api/admin/payments/profile")
    public Map<String,Object> select(@RequestBody Map<String,Object> body) {
        accounts.select(Inputs.text(body,"profile_key",64)); return Map.of("ok",true);
    }
    @PostMapping("/api/admin/payments/receipts")
    public Map<String,Object> receipt(@RequestBody Map<String,Object> body) {
        String key=Inputs.optional(body,"profile_key",64);
        if(key.isEmpty()) key=accounts.active();
        if(key.isEmpty()) throw new ApiError(409,"请先配置并选择微信支付商户");
        return accounts.importPaid(Inputs.integer(body,"user_id",1,Long.MAX_VALUE),key,Inputs.text(body,"out_trade_no",32));
    }
    @PostMapping("/api/admin/payments/refunds/{id}/sync")
    public Map<String,Object> sync(@PathVariable String id) { return refunds.sync(id); }

    @PostMapping("/api/wechat-pay/notify/{profile}")
    public ResponseEntity<Void> notify(@PathVariable String profile,@RequestHeader HttpHeaders headers,@RequestBody byte[] body) {
        if(body.length>262144) throw new ApiError(400,"回调包过大");
        refunds.notified(profile,headers,body); return ResponseEntity.noContent().build();
    }
}
