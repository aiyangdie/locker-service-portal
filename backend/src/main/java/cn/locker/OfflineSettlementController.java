package cn.locker;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/refunds")
public class OfflineSettlementController {
    private final JdbcTemplate jdbc;
    private final LockerData data;

    OfflineSettlementController(JdbcTemplate jdbc, LockerData data) {
        this.jdbc = jdbc;
        this.data = data;
    }

    @Transactional
    @PostMapping("/{id}/settle")
    public Map<String,Object> settle(@PathVariable String id, @RequestBody Map<String,Object> body) {
        String reference = Inputs.text(body, "reference", 120);
        var matches = jdbc.queryForList("""
            SELECT r.status,r.channel,IF(u.demo,1,0) archived FROM refunds r JOIN users u ON u.id=r.user_id
            WHERE r.id=? FOR UPDATE
            """, id);
        if (matches.isEmpty()) throw new ApiError(404, "退款单不存在");
        var refund = matches.get(0);
        if (((Number)refund.get("archived")).intValue()!=0 || !"local".equals(refund.get("channel"))
                || !"approved".equals(refund.get("status"))) {
            throw new ApiError(409, "仅可为已批准的线下退款登记付款凭据");
        }
        var previous = jdbc.queryForList("SELECT reference_no FROM offline_refund_settlements WHERE refund_id=?", String.class, id);
        if (previous.isEmpty()) {
            jdbc.update("INSERT INTO offline_refund_settlements(refund_id,reference_no,operator_id) VALUES(?,?,?)", id,reference,data.userId());
        } else if (!previous.get(0).equals(reference)) {
            throw new ApiError(409, "此退款已有其他付款凭据");
        }
        return Map.of("id", id, "status", "offline_paid", "settlement_reference", reference);
    }
}
