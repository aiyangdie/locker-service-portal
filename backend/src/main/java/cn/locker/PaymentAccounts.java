package cn.locker;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentAccounts {
    private final JdbcTemplate jdbc;
    private final LockerData data;
    private final WalletMapper wallets;
    private final WechatGateway gateway;
    private final TransactionTemplate tx;
    private final String appId;
    PaymentAccounts(JdbcTemplate jdbc,LockerData data,WalletMapper wallets,WechatGateway gateway,
                    TransactionTemplate tx,@Value("${WECHAT_APP_ID:}") String appId) {
        this.jdbc=jdbc; this.data=data; this.wallets=wallets; this.gateway=gateway; this.tx=tx; this.appId=appId;
    }

    List<Map<String,Object>> receipts(Long uid) {
        String sql="""
            SELECT r.id,%s AS user_name,r.profile_key,r.out_trade_no,r.total_cents,r.available_cents,r.created_at
            FROM payment_receipts r JOIN users u ON u.id=r.user_id
            """.formatted(LockerData.DISPLAY_NAME);
        return LockerData.dates(uid==null?jdbc.queryForList(sql+" ORDER BY r.id DESC"):jdbc.queryForList(sql+" WHERE r.user_id=? ORDER BY r.id DESC",uid));
    }
    List<Map<String,Object>> profiles() { return gateway.profiles(); }
    Map<String,Object> profile(String key) {
        return profiles().stream().filter(m->Objects.equals(key,m.get("key"))).findFirst()
                .orElseThrow(()->new ApiError(409,"原支付商户配置不存在，请恢复对应的服务端配置"));
    }
    void requireRoute(Map<String,Object> r) {
        var profile=profile((String)r.get("profile_key"));
        if(!Boolean.TRUE.equals(profile.get("configured")) || !Objects.equals(r.get("mchid"),profile.get("mchid"))
                || !Objects.equals(clean(r.get("sub_mchid")),clean(profile.get("sub_mchid"))))
            throw new ApiError(409,"商户路由与原支付记录不符，请核对配置");
    }
    String active() {
        var items=jdbc.queryForList("SELECT setting_value FROM settings WHERE setting_key='payment_active_profile'",String.class);
        return items.isEmpty()?"":items.get(0);
    }
    void select(String key) {
        if(!Boolean.TRUE.equals(profile(key).get("configured"))) throw new ApiError(409,"商户配置尚未就绪");
        jdbc.update("INSERT INTO settings VALUES('payment_active_profile',?) ON DUPLICATE KEY UPDATE setting_value=?",key,key);
    }
    private static String clean(Object s) { return s==null?"":s.toString(); }

    Map<String,Object> importPaid(long uid,String key,String order) {
        if(!order.matches("[A-Za-z0-9_.|*@-]{1,32}")) throw new ApiError(400,"原商户订单号格式错误");
        var user=data.me(uid);
        if(user.get("openid")==null || appId.isBlank()) throw new ApiError(409,"请关联使用当前小程序真实登录的微信用户");
        var p=gateway.lookupPayment(key,order);
        if(!"SUCCESS".equals(p.status()) || !"CNY".equals(p.currency()) || p.total()<=0 || p.total()>100_000_000
                || !order.equals(p.outTradeNo()) || !Objects.equals(p.openid(),user.get("openid")) || !appId.equals(p.appid())
                || p.transactionId()==null || p.transactionId().isBlank())
            throw new ApiError(409,"原单未支付、金额无效或付款人小程序身份不匹配");
        return tx.execute(status->{
            WechatProfileEditor.lockRoute(jdbc,key);
            gateway.assertIdentity(key,p.mchid(),p.subMchid(),p.appid());
            wallets.lockedBalance(uid);
            var prior=jdbc.queryForList("SELECT id,user_id,profile_key FROM payment_receipts WHERE transaction_id=?",p.transactionId());
            if(!prior.isEmpty()) {
                var row=prior.get(0);
                if(((Number)row.get("user_id")).longValue()!=uid || !key.equals(row.get("profile_key"))) throw new ApiError(409,"原单已归属于其他资料");
                return Map.of("id",row.get("id"),"existing",true);
            }
            jdbc.update("""
                INSERT INTO payment_receipts(user_id,profile_key,mchid,sub_mchid,appid,out_trade_no,transaction_id,total_cents,available_cents)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,uid,key,p.mchid(),clean(p.subMchid()),p.appid(),order,p.transactionId(),p.total(),p.total());
            long id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            data.money(uid,p.total(),"微信原充值单入账","wx_receipt",p.transactionId());
            return Map.of("id",id,"existing",false);
        });
    }

    // Called with the wallet row locked. Every debit consumes verifiable original funds.
    void allocate(long uid,long amount,Long selected,String refundId) {
        if(amount==0) return;
        String sql="SELECT id,available_cents FROM payment_receipts WHERE user_id=? AND available_cents>0";
        var receipts=selected==null?jdbc.queryForList(sql+" ORDER BY id FOR UPDATE",uid):
                                    jdbc.queryForList(sql+" AND id=? FOR UPDATE",uid,selected);
        long remaining=amount;
        for(var r:receipts) {
            long available=((Number)r.get("available_cents")).longValue(), take=Math.min(available,remaining);
            long id=((Number)r.get("id")).longValue();
            jdbc.update("UPDATE payment_receipts SET available_cents=available_cents-? WHERE id=?",take,id);
            if(refundId!=null) jdbc.update("INSERT INTO refund_parts(id,refund_id,receipt_id,amount_cents) VALUES(?,?,?,?)",Inputs.id("W"),refundId,id,take);
            remaining-=take;
            if(remaining==0) return;
        }
        throw new ApiError(409,"所选微信原单的可用金额不足");
    }
}
