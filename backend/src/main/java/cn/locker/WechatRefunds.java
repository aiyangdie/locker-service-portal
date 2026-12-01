package cn.locker;

import java.util.*;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class WechatRefunds {
    private final JdbcTemplate jdbc;
    private final PaymentAccounts accounts;
    private final WechatGateway gateway;
    private final LockerData data;
    private final TransactionTemplate tx;
    WechatRefunds(JdbcTemplate jdbc,PaymentAccounts accounts,WechatGateway gateway,LockerData data,TransactionTemplate tx) {
        this.jdbc=jdbc; this.accounts=accounts; this.gateway=gateway; this.data=data; this.tx=tx;
    }
    private static long n(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }

    List<Map<String,Object>> list() {
        return jdbc.queryForList("""
            SELECT r.id,%s AS user_name,GROUP_CONCAT(DISTINCT p.profile_key ORDER BY p.profile_key) profile_key,
                   r.amount_cents,r.status,r.note,MAX(w.last_error) last_error
            FROM refunds r JOIN users u ON r.user_id=u.id JOIN refund_parts w ON r.id=w.refund_id
            JOIN payment_receipts p ON w.receipt_id=p.id GROUP BY r.id,u.id ORDER BY r.created_at DESC
            """.formatted(LockerData.DISPLAY_NAME));
    }
    Map<String,Object> review(String id,String decision,String note,long operator) {
        String state=tx.execute(t->{
            var records=jdbc.queryForList("SELECT * FROM refunds WHERE id=? FOR UPDATE",id);
            if(records.isEmpty()) throw new ApiError(404,"退款记录不存在");
            var r=records.get(0);
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT demo FROM users WHERE id=?",Boolean.class,r.get("user_id"))))
                throw new ApiError(409,"此账户的历史退款仅供查阅");
            if(!"pending".equals(r.get("status"))) throw new ApiError(409,"这笔退款已经审核");
            boolean live="wechat".equals(r.get("channel"));
            String next=decision.equals("rejected")?"rejected":live?"processing":"approved";
            if(next.equals("rejected")) {
                data.money(n(r,"user_id"),n(r,"amount_cents"),"退款驳回，余额返还","refund_reversal",id);
                if(live) {
                    var parts=jdbc.queryForList("SELECT receipt_id,amount_cents FROM refund_parts WHERE refund_id=?",id);
                    for(var part:parts) jdbc.update("UPDATE payment_receipts SET available_cents=available_cents+? WHERE id=?",part.get("amount_cents"),part.get("receipt_id"));
                    jdbc.update("UPDATE refund_parts SET status='released' WHERE refund_id=?",id);
                }
            } else if(live) {
                jdbc.update("UPDATE refund_parts SET status='processing',next_check_at=UTC_TIMESTAMP(3) WHERE refund_id=?",id);
            }
            jdbc.update("UPDATE refunds SET status=?,note=?,reviewer_id=?,reviewed_at=UTC_TIMESTAMP(3) WHERE id=?",next,note,operator,id);
            return next;
        });
        if("processing".equals(state)) return sync(id);
        return Map.of("status",state);
    }

    private static final String ROUTE="""
            SELECT w.id,w.refund_id,w.amount_cents,w.wx_refund_id,w.attempted,w.status,
                   p.id receipt_id,p.profile_key,p.transaction_id,p.total_cents,p.mchid,p.sub_mchid,p.user_id
            FROM refund_parts w JOIN payment_receipts p ON w.receipt_id=p.id WHERE w.id=?
            """;

    Map<String,Object> sync(String id) {
        var records=jdbc.queryForList("SELECT status FROM refunds WHERE id=? AND channel='wechat'",id);
        if(records.isEmpty()) throw new ApiError(404,"微信退款不存在");
        if("pending".equals(records.get(0).get("status"))) throw new ApiError(409,"请先审核此退款");
        for(String part:jdbc.queryForList("SELECT id FROM refund_parts WHERE refund_id=? AND status IN ('processing','abnormal')",String.class,id))
            reconcile(part);
        return Map.of("status",jdbc.queryForObject("SELECT status FROM refunds WHERE id=?",String.class,id));
    }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void recover() {
        for(String id:jdbc.queryForList("""
                SELECT id FROM refund_parts WHERE next_check_at<=UTC_TIMESTAMP(3) AND status IN ('processing','abnormal')
                ORDER BY next_check_at LIMIT 12
                """,String.class)) reconcile(id);
    }
    private void reconcile(String id) {
        var part=jdbc.queryForMap(ROUTE,id);
        if(!Set.of("processing","abnormal").contains(part.get("status"))) return;
        String profile=(String)part.get("profile_key");
        try {
            accounts.requireRoute(part);
            boolean first=jdbc.update("UPDATE refund_parts SET attempted=1 WHERE id=? AND attempted=0 AND status='processing'",id)==1;
            WechatGateway.Refund reply;
            if(first) reply=submit(profile,part,id);
            else {
                try { reply=gateway.query(profile,id); }
                catch(ApiError e) {
                    if(e.status!=404 || part.get("wx_refund_id")!=null || !"processing".equals(part.get("status"))) throw e;
                    reply=submit(profile,part,id);
                }
            }
            apply(profile,reply,id);
        } catch(ApiError e) {
            jdbc.update("UPDATE refund_parts SET last_error=?,next_check_at=UTC_TIMESTAMP(3)+INTERVAL 10 MINUTE WHERE id=? AND status IN ('processing','abnormal')",
                    e.getMessage().substring(0,Math.min(440,e.getMessage().length())),id);
        }
    }
    private WechatGateway.Refund submit(String key,Map<String,Object> p,String id) {
        return gateway.submit(key,(String)p.get("transaction_id"),id,n(p,"total_cents"),n(p,"amount_cents"));
    }
    void notified(String key,HttpHeaders headers,byte[] raw) {
        var notice=gateway.verify(key,headers,raw);
        if(notice.refund()==null || notice.refund().refundNo()==null) throw new ApiError(400,"通知未包含原退款单");
        var route=jdbc.queryForList(ROUTE,notice.refund().refundNo());
        if(route.isEmpty() || !Objects.equals(route.get(0).get("mchid"),notice.mchid())
                || !Objects.equals(route.get(0).get("sub_mchid"),notice.subMchid()==null?"":notice.subMchid()))
            throw new ApiError(400,"通知的商户归属不匹配");
        apply(key,notice.refund(),notice.refund().refundNo());
    }
    private void apply(String key,WechatGateway.Refund response,String id) {
        tx.executeWithoutResult(t->{
            var ids=jdbc.queryForList("SELECT refund_id FROM refund_parts WHERE id=?",String.class,id);
            if(ids.isEmpty()) throw new ApiError(404,"原退款分单不存在");
            String parent=ids.get(0);
            jdbc.queryForObject("SELECT id FROM refunds WHERE id=? FOR UPDATE",String.class,parent);
            var p=jdbc.queryForMap(ROUTE+" FOR UPDATE",id);
            accounts.requireRoute(p);
            if(!Objects.equals(key,p.get("profile_key")) || !Objects.equals(response.refundNo(),id)
                || !Objects.equals(response.transactionId(),p.get("transaction_id")) || response.total()!=n(p,"total_cents")
                || response.amount()!=n(p,"amount_cents") || !"CNY".equals(response.currency())
                || response.refundId()==null || response.refundId().isBlank()
                || (p.get("wx_refund_id")!=null && !response.refundId().equals(p.get("wx_refund_id"))))
                throw new ApiError(409,"微信退款标识或金额与原单不匹配");
            String state=switch(response.status()) {
                case "SUCCESS" -> "success"; case "CLOSED" -> "closed";
                case "ABNORMAL" -> "abnormal"; case "PROCESSING" -> "processing";
                default -> throw new ApiError(409,"微信返回了未识别的退款状态");
            };
            if(Set.of("success","closed").contains(p.get("status"))) return;
            if(!Set.of("processing","abnormal").contains(p.get("status"))) throw new ApiError(409,"本地退款尚未批准");
            if("abnormal".equals(p.get("status")) && "processing".equals(state)) return;
            if(state.equals("closed")) {
                data.money(n(p,"user_id"),n(p,"amount_cents"),"微信退款已关闭，余额返还","wx_refund_closed",id);
                jdbc.update("UPDATE payment_receipts SET available_cents=available_cents+? WHERE id=?",p.get("amount_cents"),p.get("receipt_id"));
            }
            jdbc.update("""
                UPDATE refund_parts SET wx_refund_id=?,status=?,last_error='',updated_at=UTC_TIMESTAMP(3),
                next_check_at=CASE WHEN ? IN ('processing','abnormal') THEN UTC_TIMESTAMP(3)+INTERVAL 10 MINUTE ELSE NULL END WHERE id=?
                """,response.refundId(),state,state,id);
            var states=jdbc.queryForList("SELECT status FROM refund_parts WHERE refund_id=? FOR UPDATE",String.class,parent);
            String aggregate=states.contains("abnormal")?"abnormal":states.contains("processing")?"processing":
                    states.stream().allMatch(s->s.equals("success"))?"success":states.stream().allMatch(s->s.equals("closed"))?"closed":"partial";
            jdbc.update("UPDATE refunds SET status=? WHERE id=?",aggregate,parent);
        });
    }
}
