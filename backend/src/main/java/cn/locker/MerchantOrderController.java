package cn.locker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/orders")
class MerchantOrderController {
    private static final Set<String> STATUSES = Set.of("active", "completed", "cancelled");
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final LockerData data;

    MerchantOrderController(JdbcTemplate jdbc, LockerData data) {
        this.jdbc = jdbc;
        this.data = data;
    }

    private static LocalDateTime time(String raw) {
        if (raw.isEmpty()) return null;
        String text = raw.replace(' ', 'T');
        try {
            Instant instant;
            try {
                instant = OffsetDateTime.parse(text).toInstant();
            } catch (DateTimeException withoutOffset) {
                instant = LocalDateTime.parse(text).atZone(BUSINESS_ZONE).toInstant();
            }
            var utc = LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
            if (utc.getYear() < 1000 || utc.getYear() > 9999) throw new DateTimeException("year");
            return utc;
        } catch (DateTimeException ex) {
            throw new ApiError(400, "请填写有效的日期和时间");
        }
    }

    // Include field lengths so embedded punctuation and line breaks retain their exact meaning.
    // The receipt stays unchanged when an operator subsequently closes an order.
    private static String fingerprint(List<String> values) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                hash.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                hash.update((byte) ':');
                hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> register(@RequestBody Map<String, Object> body) {
        long member = Inputs.integer(body, "user_id", 1, Long.MAX_VALUE);
        String reference = Inputs.text(body, "out_order_no", 100);
        String site = Inputs.optional(body, "site_name", 160);
        String box = Inputs.optional(body, "box_label", 80);
        long cents = Inputs.integer(body, "amount_cents", 0, 9_007_199_254_740_991L);
        String status = Inputs.text(body, "status", 16);
        if (!STATUSES.contains(status)) throw new ApiError(400, "订单状态无效");
        String note = Inputs.optional(body, "note", 1000);
        LocalDateTime start = time(Inputs.text(body, "started_at", 60));
        LocalDateTime end = time(Inputs.optional(body, "ended_at", 60));
        if (end != null && ("active".equals(status) || end.isBefore(start)))
            throw new ApiError(400, "进行中订单不能填写结束时间，结束时间不能早于开始时间");
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND role='user' AND demo=FALSE FOR UPDATE", member).isEmpty())
            throw new ApiError(404, "请选择正式会员");
        if (!jdbc.queryForList("SELECT id FROM orders WHERE id=? AND source='legacy'", reference).isEmpty())
            throw new ApiError(409, "该业务单号与历史订单编号重复");
        String digest = fingerprint(List.of(Long.toString(member), reference, site, box, Long.toString(cents),
            status, start.toString(), end == null ? "" : end.toString(), note));
        String id = Inputs.id("O");
        jdbc.update("""
            INSERT INTO orders(id,user_id,source,out_order_no,site_name,box_label,rate_cents,amount_cents,
                               status,started_at,ended_at,note,import_fingerprint,registered_by,registered_at)
            VALUES(?,?,'merchant',?,?,?,0,?,?,?,?,?,?,?,UTC_TIMESTAMP(3))
            ON DUPLICATE KEY UPDATE id=orders.id
            """, id, member, reference, site, box, cents, status, start, end, note, digest, data.userId());
        var stored = jdbc.queryForMap("SELECT id,status,import_fingerprint FROM orders WHERE out_order_no=? FOR UPDATE", reference);
        if (!digest.equals(stored.get("import_fingerprint")))
            throw new ApiError(409, "该业务单号已登记，导入内容与原始单据不一致");
        return Map.of("id", stored.get("id"), "status", stored.get("status"), "existing", !id.equals(stored.get("id")));
    }

    @PostMapping("/{id}/status")
    @Transactional
    public Map<String, Object> close(@PathVariable String id, @RequestBody Map<String, Object> body) {
        String next = Inputs.text(body, "status", 16);
        if (!next.equals("completed") && !next.equals("cancelled")) throw new ApiError(400, "请选择完成或取消");
        var orders = jdbc.queryForList("SELECT status,started_at FROM orders WHERE id=? FOR UPDATE", id);
        if (orders.isEmpty()) throw new ApiError(404, "订单不存在");
        String current = (String) orders.get(0).get("status");
        if (!current.equals(next)) {
            if (!current.equals("active")) throw new ApiError(409, "订单已结束，不能更改最终状态");
            if (jdbc.update("""
                UPDATE orders SET status=?,ended_at=UTC_TIMESTAMP(3),closed_by=?
                WHERE id=? AND started_at<=UTC_TIMESTAMP(3)
                """, next, data.userId(), id) != 1) throw new ApiError(409, "当前时间早于订单开始时间");
        }
        return Map.of("id", id, "status", next);
    }
}
