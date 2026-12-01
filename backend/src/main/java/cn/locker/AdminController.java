package cn.locker;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private static final Set<String> LIST_KINDS = Set.of("notice", "faq");
    private static final Set<String> PAGE_KINDS = Set.of("terms", "privacy", "refund");
    private final JdbcTemplate jdbc;
    private final LockerData data;
    private final WechatRefunds payments;

    public AdminController(JdbcTemplate jdbc, LockerData data,WechatRefunds payments) {
        this.jdbc = jdbc;
        this.data = data;
        this.payments=payments;
    }

    @GetMapping("/state")
    @Transactional(readOnly = true)
    public Map<String, Object> state() {
        Map<String, Object> result = new LinkedHashMap<>(data.content(true));
        result.put("stats", jdbc.queryForMap("""
            SELECT (SELECT COUNT(*) FROM users WHERE role='user') AS users,
                   (SELECT COUNT(*) FROM orders WHERE status='active') AS active_orders,
                   (SELECT COUNT(*) FROM refunds WHERE status='pending') AS pending_refunds,
                   (SELECT COUNT(*) FROM complaints WHERE status='open') AS open_complaints
            """));
        result.put("users", data.users());
        result.put("orders", data.orders(null));
        result.put("refunds", data.refunds(null));
        result.put("complaints", data.complaints(null));
        return result;
    }

    @PostMapping("/credits")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> credit(@RequestBody Map<String, Object> body) {
        long userId = Inputs.integer(body, "user_id", 1, Long.MAX_VALUE);
        long amount = Inputs.integer(body, "amount_cents", 1, 100_000_000L);
        String reason = Inputs.text(body, "note", 200);
        String reference = Inputs.text(body, "request_id", 64);
        if (!reference.matches("[A-Za-z0-9_-]+")) {
            throw new ApiError(400, "入账请求编号格式错误");
        }
        var member=lock("SELECT id,openid FROM users WHERE id=? AND role='user' AND demo=FALSE FOR UPDATE", userId, "请选择正式会员");
        if(member.get("openid")!=null) throw new ApiError(409,"微信账户仅能从核验通过的原充值单入账");
        List<Map<String, Object>> previous = jdbc.queryForList("""
            SELECT user_id, amount_cents, description FROM ledger
            WHERE source='admin_credit' AND reference_id=? FOR UPDATE
            """, reference);
        if (!previous.isEmpty()) {
            Map<String, Object> row = previous.get(0);
            if (number(row, "user_id") != userId || number(row, "amount_cents") != amount
                || !reason.equals(row.get("description"))) {
                throw new ApiError(409, "该请求编号已用于其他入账登记");
            }
            return Map.of("ok", true);
        }
        try {
            data.money(userId, amount, reason, "admin_credit", reference);
        } catch (DuplicateKeyException duplicate) {
            throw new ApiError(409, "该请求编号已用于其他入账登记");
        }
        return Map.of("ok", true);
    }

    @PostMapping("/cabinets")
    public void createCabinet() { throw new ApiError(410, "柜机管理已下线，请登记业务订单"); }

    @PostMapping("/slots/{id}")
    public void setSlot() { throw new ApiError(410, "格口管理已下线"); }

    @PostMapping("/refunds/{id}")
    public Map<String, Object> refund(@PathVariable("id") String id, @RequestBody Map<String, Object> body) {
        String decision = Inputs.text(body, "decision", 12);
        String note = Inputs.optional(body, "note", 500);
        if (!decision.equals("approved") && !decision.equals("rejected")) {
            throw new ApiError(400, "请选择批准或驳回");
        }
        return payments.review(id,decision,note,data.userId());
    }

    @PostMapping("/complaints/{id}")
    @Transactional
    public Map<String, Object> reply(@PathVariable("id") String id, @RequestBody Map<String, Object> body) {
        String reply = Inputs.text(body, "reply", 1000);
        Map<String, Object> complaint = lock(
            "SELECT status FROM complaints WHERE id=? FOR UPDATE", id, "投诉工单不存在");
        if (!"open".equals(complaint.get("status"))) {
            throw new ApiError(409, "工单已回复，请刷新查看处理结果");
        }
        jdbc.update("""
            UPDATE complaints SET reply=?,status='resolved',reviewer_id=?,replied_at=UTC_TIMESTAMP(3) WHERE id=?
            """, reply, data.userId(), id);
        return Map.of("ok", true);
    }

    @PostMapping("/content")
    @Transactional
    public Map<String, Object> content(@RequestBody Map<String, Object> body) {
        String kind = Inputs.text(body, "kind", 12);
        if (!LIST_KINDS.contains(kind) && !PAGE_KINDS.contains(kind)) {
            throw new ApiError(400, "内容类型无效");
        }
        String title = Inputs.text(body, "title", 200);
        String text = Inputs.text(body, "body", 20000);
        boolean published = Inputs.bool(body, "published");
        long id;
        if (PAGE_KINDS.contains(kind)) {
            Map<String, Object> page = lock(
                "SELECT id FROM articles WHERE kind=? FOR UPDATE", kind, "尚未初始化该协议或规则");
            id = number(page, "id");
            published = true;
        } else if (body.get("id") != null) {
            id = Inputs.integer(body, "id", 1, Long.MAX_VALUE);
            Map<String, Object> article = lock("SELECT kind FROM articles WHERE id=? FOR UPDATE", id, "该内容不存在");
            if (!kind.equals(article.get("kind"))) throw new ApiError(409, "内容类型与现有记录不符");
        } else {
            jdbc.update("INSERT INTO articles(kind,title,body,published,updated_at) VALUES(?,?,?,?,UTC_TIMESTAMP(3))",
                kind, title, text, published);
            return Map.of("id", jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
        }
        jdbc.update("UPDATE articles SET title=?,body=?,published=?,updated_at=UTC_TIMESTAMP(3) WHERE id=?",
            title, text, published, id);
        return Map.of("id", id);
    }

    @PostMapping("/settings")
    @Transactional
    public Map<String, Object> settings(@RequestBody Map<String, Object> body) {
        String phone = Inputs.optional(body, "service_phone", 40);
        String hours = Inputs.optional(body, "service_hours", 80);
        if (!phone.isEmpty() && (!phone.matches("[+0-9()（）\\s\\-]{3,40}") || !phone.matches(".*\\d.*"))) {
            throw new ApiError(400, "请填写有效的客服电话");
        }
        for (String[] setting : List.of(new String[]{"service_phone", phone}, new String[]{"service_hours", hours})) {
            jdbc.update("""
                INSERT INTO settings(setting_key,setting_value) VALUES(?,?)
                ON DUPLICATE KEY UPDATE setting_value=?
                """, setting[0], setting[1], setting[1]);
        }
        return Map.of("ok", true);
    }

    private Map<String, Object> lock(String sql, Object key, String missing) {
        List<Map<String, Object>> found = jdbc.queryForList(sql, key);
        if (found.isEmpty()) throw new ApiError(404, missing);
        return found.get(0);
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }
}
