package cn.locker;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LockerData {
    // Only replace the generated label of an archived account. Its stored login and records keep their original identity.
    static final String DISPLAY_NAME = """
        CASE WHEN u.demo AND REGEXP_LIKE(u.name,'^体验用户[0-9a-f]{10}$','c')
             THEN CONCAT('历史会员 ',u.id) ELSE u.name END
        """;
    final JdbcTemplate jdbc;
    final WalletMapper wallets;
    LockerData(JdbcTemplate jdbc,WalletMapper wallets) { this.jdbc=jdbc; this.wallets=wallets; }

    long userId() { return Long.parseLong(SecurityContextHolder.getContext().getAuthentication().getName()); }

    Map<String,Object> me(long id) {
        return jdbc.queryForMap("SELECT id,"+DISPLAY_NAME+" AS name,role,demo,balance_cents,openid FROM users u WHERE id=?",id);
    }
    List<Map<String,Object>> users() {
        return jdbc.queryForList("SELECT id,"+DISPLAY_NAME+" AS name,role,demo,balance_cents,(openid IS NOT NULL) wechat FROM users u WHERE role='user' ORDER BY id DESC");
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void money(long uid,long delta,String description,String source,String reference) {
        Long before=wallets.lockedBalance(uid);
        if(before==null) throw new ApiError(404,"用户不存在");
        long after=Math.addExact(before,delta);
        if(after<0) throw new ApiError(409,"可用余额不足");
        wallets.setBalance(uid,after);
        jdbc.update("INSERT INTO ledger(user_id,amount_cents,balance_before,balance_after,description,source,reference_id) VALUES(?,?,?,?,?,?,?)",
                    uid,delta,before,after,description,source,reference);
    }
    static List<Map<String,Object>> dates(List<Map<String,Object>> values) {
        for(var row:values) row.replaceAll((k,v)-> {
            if(v instanceof LocalDateTime d) return d.toInstant(ZoneOffset.UTC).toString();
            if(v instanceof Timestamp t) return t.toLocalDateTime().toInstant(ZoneOffset.UTC).toString();
            return v;
        });
        return values;
    }
    private List<Map<String,Object>> forUser(String query,Long uid,String order) {
        return dates(uid==null ? jdbc.queryForList(query+order) : jdbc.queryForList(query+" WHERE a.user_id=?"+order,uid));
    }
    List<Map<String,Object>> orders(Long uid) {
        return forUser("""
            SELECT a.id,a.user_id,%s AS user_name,COALESCE(a.out_order_no,a.id) out_order_no,
                   a.source,c.id cabinet_id,COALESCE(a.site_name,c.name,'') cabinet,
                   s.id slot_id,COALESCE(a.box_label,s.label,'') slot,COALESCE(a.note,'') note,
                   a.status,a.started_at,a.ended_at,a.rate_cents,a.amount_cents,
                   a.registered_by,a.registered_at,a.closed_by
            FROM orders a JOIN users u ON u.id=a.user_id
            LEFT JOIN slots s ON s.id=a.slot_id LEFT JOIN cabinets c ON c.id=s.cabinet_id
            """.formatted(DISPLAY_NAME),uid," ORDER BY a.started_at DESC,a.id DESC");
    }
    List<Map<String,Object>> refunds(Long uid) {
        return forUser("""
            SELECT a.id,%s AS user_name,u.demo AS account_archived,a.amount_cents,
                   CASE WHEN f.refund_id IS NULL THEN a.status ELSE 'offline_paid' END status,
                   f.reference_no settlement_reference,f.settled_at,a.channel,a.note,a.created_at,a.reviewed_at
            FROM refunds a JOIN users u ON u.id=a.user_id
            LEFT JOIN offline_refund_settlements f ON f.refund_id=a.id
            """.formatted(DISPLAY_NAME),uid," ORDER BY a.created_at DESC,a.id DESC");
    }
    List<Map<String,Object>> complaints(Long uid) {
        var list=forUser("""
            SELECT a.id,%s AS user_name,a.order_id,a.phone,a.body,a.status,a.reply,a.created_at,a.replied_at
            FROM complaints a JOIN users u ON u.id=a.user_id
            """.formatted(DISPLAY_NAME),uid," ORDER BY a.created_at DESC,a.id DESC");
        Map<Object,List<String>> byComplaint=new HashMap<>();
        for(var row:list) {
            var images=new ArrayList<String>();
            row.put("images",images); byComplaint.put(row.get("id"),images);
        }
        String sql="SELECT id,complaint_id FROM complaint_images WHERE complaint_id IS NOT NULL";
        var images=uid==null ? jdbc.queryForList(sql+" ORDER BY id") : jdbc.queryForList(sql+" AND user_id=? ORDER BY id",uid);
        for(var image:images) {
            var group=byComplaint.get(image.get("complaint_id"));
            if(group!=null) group.add("/api/images/"+image.get("id"));
        }
        return list;
    }
    Map<String,Object> content(boolean drafts) {
        var notices=new ArrayList<>(); var faqs=new ArrayList<>(); var pages=new LinkedHashMap<String,Object>();
        var settings=new LinkedHashMap<String,Object>();
        var articles=dates(jdbc.queryForList("SELECT id,kind,title,body,published,updated_at FROM articles"+
                    (drafts?"":" WHERE published=1")+" ORDER BY updated_at DESC,id DESC"));
        for(var a:articles) {
            String kind=(String)a.remove("kind");
            switch(kind) { case "notice" -> notices.add(a); case "faq" -> faqs.add(a); default -> pages.put(kind,a); }
        }
        for(var s:jdbc.queryForList("SELECT setting_key,setting_value FROM settings WHERE setting_key IN ('service_phone','service_hours')"))
            settings.put((String)s.get("setting_key"),s.get("setting_value"));
        return Map.of("notices",notices,"faqs",faqs,"pages",pages,"settings",settings);
    }
}
