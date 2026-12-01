package cn.locker;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class CustomerController {
    private final JdbcTemplate jdbc;
    private final LockerData data;
    private final WalletMapper wallets;
    private final PaymentAccounts payments;
    CustomerController(JdbcTemplate jdbc,LockerData data,WalletMapper wallets,PaymentAccounts payments) {
        this.jdbc=jdbc; this.data=data; this.wallets=wallets; this.payments=payments;
    }

    @GetMapping("/content")
    public Map<String,Object> content() { return data.content(false); }

    @GetMapping("/orders")
    public List<Map<String,Object>> orders() { return data.orders(data.userId()); }
    @GetMapping("/cabinets")
    public void cabinets() { throw new ApiError(410,"柜机体验已下线，请在我的订单查看商户登记的记录"); }

    @PostMapping("/orders")
    public void order() { throw new ApiError(410,"订单由商户登记，用户端可查询自己的订单"); }
    @PostMapping("/orders/{id}/finish")
    public void finish() { throw new ApiError(410,"订单状态由商户更新，如需协助请联系客服"); }
    @GetMapping("/wallet")
    @Transactional(readOnly=true)
    public Map<String,Object> wallet() {
        long uid=data.userId();
        var transactions=LockerData.dates(jdbc.queryForList("""
            SELECT id,amount_cents,balance_before,balance_after,description,source,reference_id,created_at
            FROM ledger WHERE user_id=? ORDER BY id DESC
            """,uid));
        var member=data.me(uid);
        boolean live=member.get("openid")!=null;
        return Map.of("balance_cents",member.get("balance_cents"),"local_available_cents",live?0:member.get("balance_cents"),
            "channel",live?"wechat":"local","receipts",payments.receipts(uid),"transactions",transactions,"refunds",data.refunds(uid));
    }
    @PostMapping("/refunds")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> refund(@RequestBody Map<String,Object> body) {
        long uid=data.userId(),amount=Inputs.integer(body,"amount_cents",1,100_000_000L);
        String key=Inputs.requestId(body);
        Long receipt=body.get("receipt_id")==null?null:Inputs.integer(body,"receipt_id",1,Long.MAX_VALUE);
        wallets.lockedBalance(uid);
        if(Boolean.TRUE.equals(data.me(uid).get("demo"))) throw new ApiError(409,"历史体验账户不能提交正式退款");
        var previous=jdbc.queryForList("SELECT id,amount_cents,selected_receipt FROM refunds WHERE user_id=? AND request_id=?",uid,key);
        if(!previous.isEmpty()) {
            if(((Number)previous.get(0).get("amount_cents")).longValue()!=amount || !Objects.equals(previous.get(0).get("selected_receipt"),receipt))
                throw new ApiError(409,"请求编号已用于不同退款金额或原单");
            return Map.of("id",previous.get(0).get("id"));
        }
        String id=Inputs.id("R");
        boolean live=data.me(uid).get("openid")!=null;
        if(!live && receipt!=null) throw new ApiError(400,"本机账户没有微信原支付订单");
        data.money(uid,-amount,"申请退款，冻结余额","refund_hold",id);
        jdbc.update("INSERT INTO refunds(id,user_id,amount_cents,request_id,channel,selected_receipt,status) VALUES(?,?,?,?,?,?,'pending')",
                id,uid,amount,key,live?"wechat":"local",receipt);
        if(live) payments.allocate(uid,amount,receipt,id);
        return Map.of("id",id,"status","pending");
    }
}
