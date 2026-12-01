package cn.locker;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Real MySQL transactions with a local test double for the upstream payment provider. */
@EnabledIfEnvironmentVariable(named="LOCKER_PAYMENT_TEST",matches="1")
@SpringBootTest(properties={"WECHAT_APP_ID=wxTestOnly","spring.datasource.url=${LOCKER_TEST_DB_URL}"})
class PaymentFlowTest {
    @Autowired PaymentAccounts accounts;
    @Autowired CustomerController customer;
    @Autowired WechatRefunds refunds;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean WechatGateway gateway;
    String tag;
    long uid,admin;

    @BeforeEach
    void setup() {
        assertEquals(System.getenv("LOCKER_TEST_DB_ID"),jdbc.queryForObject("SELECT @@server_uuid",String.class));
        assertEquals(33393,jdbc.queryForObject("SELECT @@port",Integer.class));
        tag=UUID.randomUUID().toString().replace("-","").substring(0,12);
        jdbc.update("INSERT INTO users(name,openid) VALUES(?,?)",tag,"payer"+tag);
        uid=jdbc.queryForObject("SELECT id FROM users WHERE name=?",Long.class,tag);
        admin=jdbc.queryForObject("SELECT id FROM users WHERE role='admin' LIMIT 1",Long.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(""+uid,null,List.of()));
        when(gateway.profiles()).thenReturn(List.of(
            Map.of("key","direct","mode","direct","configured",true,"mchid","1001","sub_mchid",""),
            Map.of("key","partner","mode","partner","configured",true,"mchid","1002","sub_mchid","2003")));
    }
    @AfterEach void clearIdentity() { SecurityContextHolder.clearContext(); }

    long credit(String profile,long value,String mch,String sub) {
        String order=profile+tag;
        when(gateway.lookupPayment(profile,order)).thenReturn(new WechatGateway.Payment(
                "wxTestOnly","payer"+tag,value,"CNY","TX"+order,order,mch,sub,"SUCCESS"));
        var first=accounts.importPaid(uid,profile,order);
        assertEquals(true,accounts.importPaid(uid,profile,order).get("existing"));
        return ((Number)first.get("id")).longValue();
    }
    String apply(int amount) {
        return (String)customer.refund(Map.of("amount_cents",amount,"request_id",UUID.randomUUID().toString())).get("id");
    }
    long balance() { return jdbc.queryForObject("SELECT balance_cents FROM users WHERE id=?",Long.class,uid); }
    String state(String id) { return jdbc.queryForObject("SELECT status FROM refunds WHERE id=?",String.class,id); }
    Map<String,Object> part(String id,String profile) {
        return jdbc.queryForMap("""
            SELECT w.id,w.amount_cents,p.transaction_id,p.total_cents,p.mchid,p.sub_mchid
            FROM refund_parts w JOIN payment_receipts p ON w.receipt_id=p.id WHERE w.refund_id=? AND p.profile_key=?
            """,id,profile);
    }
    WechatGateway.Refund reply(Map<String,Object> p,String status,long cents) {
        return new WechatGateway.Refund("wx"+p.get("id"),(String)p.get("id"),(String)p.get("transaction_id"),
            status,((Number)p.get("total_cents")).longValue(),cents,"CNY");
    }
    void notify(String profile,Map<String,Object> p,String status,long amount) {
        var h=new HttpHeaders(); byte[] body=new byte[]{1};
        when(gateway.verify(eq(profile),eq(h),same(body))).thenReturn(new WechatGateway.Notice(
                "event","REFUND."+status,(String)p.get("mchid"),(String)p.get("sub_mchid"),reply(p,status,amount)));
        refunds.notified(profile,h,body);
    }

    @Test void splitsAcrossOriginalMerchantsAndIgnoresDuplicateOrStaleNotifications() {
        credit("direct",1200,"1001","");
        credit("partner",800,"1002","2003");
        accounts.select("partner");
        String id=apply(1500);
        assertEquals(500,balance());
        var d=part(id,"direct"); var p=part(id,"partner");
        assertEquals(1200,((Number)d.get("amount_cents")).longValue());
        assertEquals(300,((Number)p.get("amount_cents")).longValue());
        when(gateway.submit("direct","TXdirect"+tag,(String)d.get("id"),1200,1200)).thenReturn(reply(d,"PROCESSING",1200));
        when(gateway.submit("partner","TXpartner"+tag,(String)p.get("id"),800,300)).thenReturn(reply(p,"PROCESSING",300));
        assertEquals("processing",refunds.review(id,"approved","",admin).get("status"));
        assertThrows(ApiError.class,()->notify("partner",p,"SUCCESS",299));
        notify("direct",d,"SUCCESS",1200);
        assertEquals("processing",state(id));
        notify("partner",p,"CLOSED",300); notify("partner",p,"CLOSED",300);
        notify("direct",d,"SUCCESS",1200);
        assertEquals("partial",state(id)); assertEquals(800,balance());
        assertEquals(800,jdbc.queryForObject("SELECT SUM(available_cents) FROM payment_receipts WHERE user_id=?",Long.class,uid));
        verify(gateway,times(2)).submit(anyString(),anyString(),anyString(),anyLong(),anyLong());
    }
    @Test void rejectsUnverifiedPayerAndUnfundedReceiptAndRestoresRejectedFunds() {
        String order="bad"+tag;
        when(gateway.lookupPayment("direct",order)).thenReturn(new WechatGateway.Payment(
            "wxTestOnly","other",10,"CNY","tx"+tag,order,"1001","","SUCCESS"));
        assertThrows(ApiError.class,()->accounts.importPaid(uid,"direct",order)); assertEquals(0,balance());
        long receipt=credit("partner",550,"1002","2003");
        assertThrows(ApiError.class,()->customer.refund(Map.of("amount_cents",200,"request_id",tag,"receipt_id",999999999)));
        assertEquals(550,balance());
        var request=Map.<String,Object>of("amount_cents",250,"request_id",tag,"receipt_id",receipt);
        String id=(String)customer.refund(request).get("id");
        assertEquals(id,customer.refund(request).get("id")); assertEquals(300,balance());
        assertEquals("rejected",refunds.review(id,"rejected","资料有误",admin).get("status"));
        assertEquals(550,balance());
        assertEquals(550,jdbc.queryForObject("SELECT available_cents FROM payment_receipts WHERE id=?",Long.class,receipt));
        verify(gateway,never()).submit(anyString(),anyString(),anyString(),anyLong(),anyLong());
    }
    @Test void retryAfterUncertainSubmissionReusesTheSavedMerchantRefundNumber() {
        credit("direct",400,"1001","");
        String id=apply(200);
        var p=part(id,"direct"); String number=(String)p.get("id");
        when(gateway.submit("direct","TXdirect"+tag,number,400,200)).thenThrow(new ApiError(502,"测试网络超时"))
                .thenReturn(reply(p,"SUCCESS",200));
        when(gateway.query("direct",number)).thenThrow(new ApiError(404,"已签名的分单不存在响应"));
        assertEquals("processing",refunds.review(id,"approved","",admin).get("status"));
        assertEquals("success",refunds.sync(id).get("status"));
        assertEquals(200,balance());
        verify(gateway,times(2)).submit("direct","TXdirect"+tag,number,400,200);
    }
}
