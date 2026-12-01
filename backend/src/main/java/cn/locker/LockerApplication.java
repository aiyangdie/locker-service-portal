package cn.locker;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
@Controller
public class LockerApplication {
    private final JdbcTemplate healthDb;
    LockerApplication(JdbcTemplate healthDb) { this.healthDb=healthDb; }
    public static void main(String[] args) { SpringApplication.run(LockerApplication.class, args); }

    @GetMapping({"/","/index.html"})
    public String home() { return "forward:/static/index.html"; }

    @GetMapping({"/admin","/admin/","/admin.html"})
    public String admin() { return "forward:/static/admin.html"; }

    @GetMapping("/health")
    @ResponseBody
    public Map<String,Object> health() {
        return Map.of("service","locker-portal","database",healthDb.queryForObject("SELECT 1",Integer.class)==1);
    }

    @Bean
    BCryptPasswordEncoder passwords() { return new BCryptPasswordEncoder(); }

    @Bean
    ApplicationRunner seed(JdbcTemplate jdbc, TransactionTemplate transactions, BCryptPasswordEncoder passwords,
                           @Value("${LOCKER_ADMIN_PASSWORD:}") String initial) {
        return args -> transactions.executeWithoutResult(tx -> {
            boolean fresh=jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role='admin'", Integer.class)==0;
            if (fresh) {
                if (initial.length()<12) throw new IllegalStateException("首次建库请设置至少12位的 LOCKER_ADMIN_PASSWORD");
                jdbc.update("INSERT INTO users(name,password_hash,role) VALUES('admin',?,'admin')",passwords.encode(initial));
                jdbc.update("INSERT INTO settings VALUES('service_phone',''),('service_hours','')");
            }
            if (jdbc.queryForObject("SELECT COUNT(*) FROM settings WHERE setting_key='portal_content_v2'", Integer.class)>0) return;
            for (Article a : STARTER_CONTENT) {
                if (fresh) jdbc.update("INSERT INTO articles(kind,title,body) VALUES(?,?,?)",a.kind,a.title,a.body);
                else jdbc.update("""
                    UPDATE articles SET title=?,body=?,updated_at=UTC_TIMESTAMP(3)
                    WHERE kind=? AND title=? AND SHA2(body,256)=?
                    """,a.title,a.body,a.kind,a.oldTitle,a.oldBodyHash);
            }
            if (!fresh) {
                jdbc.update("""
                    UPDATE articles SET body=? WHERE kind='refund' AND title='退款规则' AND
                    SHA2(body,256)='c2ba18f6279dddb84d1fad432421efd128032746a4b525eccf27f61aa2ba9395'
                    """, REFUND_RULES);
            }
            jdbc.update("INSERT INTO settings VALUES('portal_content_v2','1')");
        });
    }

    private record Article(String kind,String title,String body,String oldTitle,String oldBodyHash) {}
    private static final String REFUND_RULES="提交申请后，相应金额从可用余额中冻结。驳回后金额返还钱包。微信充值按原支付订单退款，可在退款记录查看微信处理结果。线下收款由商户核实并办理退款，完成后登记付款凭据。";
    // Match the previous shipped values exactly so an operator's edited text survives an upgrade.
    private static final List<Article> STARTER_CONTENT=List.of(
        new Article("notice","订单与售后服务说明","登录个人中心，可查看订单、查询退款进度，或选择订单联系商户客服。","储物柜体验服务已开放","56863efa147ee335d0963c4d1d7b06a5019080d10da2ac03bce0d279ffeeae6a"),
        new Article("privacy","隐私政策","服务记录账号、订单、钱包流水，以及你主动提交的联系电话、问题描述和附件，用于查询订单、核对退款和处理工单。你可以通过客服中心联系运营方，咨询个人资料的使用与处理。","隐私政策","41aaa338871230b2011c78c57e1510b2ae8b8603c124e2efce1caf3577420c2c"),
        new Article("terms","服务协议","本服务提供个人订单查询、余额退款及客服反馈。订单由商户登记。请核对订单信息，妥善保管账号；如有异议，可以在订单详情中联系商户。","服务协议","ce4d7676e703304116ee1ee72a5020020e8765703f91b8623e190c6f5e16606d"),
        new Article("refund","退款规则",REFUND_RULES,"退款规则","d28039fe82685d83f32414165d77d3303a9190ef070dc6b9b4af3f8d4065312b"),
        new Article("faq","在哪里查看我的订单？","打开个人中心的「我的订单」即可查看商户登记的订单、金额和处理状态。","柜门打开后发现存他人物品？","9a1699c0f10e406b1580909a0d39fa4d75dcd9926f33418c48f1de40a46bc2cc"),
        new Article("faq","订单信息有误怎么办？","在订单详情选择联系客服，说明需要核对的内容。工单可以附上相关图片。","订单结束后忘记取物品？","028400a444e1d9ff416abe3c95e79984695cbcb5ce82107908c66c36d218443d"),
        new Article("faq","如何查看商户回复？","进入投诉反馈的记录列表，选择已提交的工单查看客服回复。","柜门无法打开？","8c4440b00571731491000709864b65b1e2622c667f5f26c7f6c3865ad8f60b30"),
        new Article("faq","如何退回预付费？","在我的钱包中申请退款，提交后可在退款记录查看审核进度和处理结果。","如何退回预付费？","d0b9e5b24a0aeb0b0bda93c22869fc4534c817d5c5c26ab347df0d6d7b6cda74")
    );
}
