package cn.locker;

import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.net.URI;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class Sessions {
    static final String COOKIE="locker_session";
    private final byte[] key;
    private final JdbcTemplate jdbc;
    Sessions(@Value("${LOCKER_JWT_SECRET}") String secret,JdbcTemplate jdbc) throws Exception {
        if(secret.getBytes(StandardCharsets.UTF_8).length<32) throw new IllegalArgumentException("LOCKER_JWT_SECRET 至少32字节");
        key=MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)); this.jdbc=jdbc;
    }

    String issue(long uid,HttpServletResponse response,boolean secure) {
        Instant start=Instant.now(),exp=start.plus(Duration.ofDays(7));
        String id=UUID.randomUUID().toString();
        var claims=new JWTClaimsSet.Builder().issuer("locker-portal").subject(Long.toString(uid)).jwtID(id)
                .issueTime(Date.from(start)).expirationTime(Date.from(exp)).build();
        var jwt=new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),claims);
        try { jwt.sign(new MACSigner(key)); } catch(JOSEException e) { throw new IllegalStateException(e); }
        jdbc.update("DELETE FROM sessions WHERE expires_at<=UTC_TIMESTAMP()");
        jdbc.update("INSERT INTO sessions(jti,user_id,expires_at) VALUES(?,?,?)", id,uid, LocalDateTime.ofInstant(exp,ZoneOffset.UTC));
        String token=jwt.serialize();
        response.addHeader("Set-Cookie",cookie(token,secure,Duration.ofDays(7)));
        return token;
    }
    private String cookie(String value,boolean secure,Duration age) {
        return ResponseCookie.from(COOKIE,value).httpOnly(true).sameSite("Lax").secure(secure).path("/").maxAge(age).build().toString();
    }
    void logout(HttpServletRequest request,HttpServletResponse response) {
        Object id=request.getAttribute("locker.jti");
        if(id!=null) jdbc.update("DELETE FROM sessions WHERE jti=?",id);
        response.addHeader("Set-Cookie",cookie("",request.isSecure(),Duration.ZERO));
    }
    private String token(HttpServletRequest r) {
        String auth=r.getHeader("Authorization");
        if(auth!=null) return auth.startsWith("Bearer ")?auth.substring(7):null;
        if(r.getCookies()!=null) for(var c:r.getCookies()) if(COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }
    private void authenticate(String token,HttpServletRequest r) {
        if(token==null || token.length()>4096) return;
        String id,subject;
        try {
            var jwt=SignedJWT.parse(token);
            if(!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(key))) return;
            var claims=jwt.getJWTClaimsSet();
            if(!"locker-portal".equals(claims.getIssuer()) || claims.getExpirationTime()==null || !claims.getExpirationTime().after(new Date())) return;
            id=claims.getJWTID(); subject=claims.getSubject();
            if(id==null || subject==null || !subject.matches("[0-9]{1,18}")) return;
        } catch(java.text.ParseException | JOSEException e) { return; }
        var roles=jdbc.queryForList("SELECT CASE WHEN u.demo THEN 'archive' ELSE u.role END FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.jti=? AND s.user_id=? AND s.expires_at>UTC_TIMESTAMP()",String.class,id,subject);
        if(roles.isEmpty()) return;
        var auth=new UsernamePasswordAuthenticationToken(subject,null,List.of(new SimpleGrantedAuthority("ROLE_"+roles.get(0))));
        SecurityContextHolder.getContext().setAuthentication(auth);
        r.setAttribute("locker.jti",id);
    }

    private void err(HttpServletResponse res,int status,String message) throws java.io.IOException {
        res.setStatus(status); res.setContentType("application/json;charset=UTF-8"); res.getWriter().write("{\"error\":\""+message+"\"}");
    }
    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        var filter=new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest r,HttpServletResponse res,FilterChain chain)
                    throws ServletException, java.io.IOException {
                if(r.getRequestURI().startsWith("/api/")) {
                    if(!Set.of("GET","HEAD","OPTIONS").contains(r.getMethod())) {
                        String origin=r.getHeader("Origin");
                        String expected=r.getScheme()+"://"+r.getHeader("Host");
                        if("cross-site".equals(r.getHeader("Sec-Fetch-Site")) || (origin!=null && !origin.equalsIgnoreCase(expected))) {
                            err(res,403,"不接受跨站操作"); return;
                        }
                    }
                    authenticate(token(r),r);
                }
                chain.doFilter(r,res);
            }
        };
        return http.csrf(c->c.disable()).formLogin(c->c.disable()).httpBasic(c->c.disable())
            .logout(c->c.disable()).requestCache(c->c.disable())
            .sessionManagement(c->c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class)
            .authorizeHttpRequests(c->c
                .dispatcherTypeMatchers(DispatcherType.FORWARD,DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/login","/api/register","/api/auth/wechat","/api/content").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/api/wechat-pay/notify/*").permitAll()
                .requestMatchers("/api/admin/**").hasRole("admin")
                .requestMatchers("/api/me","/api/logout","/api/images/**").authenticated()
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/api/orders","/api/wallet","/api/complaints").hasAnyRole("user","archive")
                .requestMatchers("/api/**").hasRole("user").anyRequest().permitAll())
            .exceptionHandling(c->c.authenticationEntryPoint((q,s,e)->err(s,401,"请先登录"))
                .accessDeniedHandler((q,s,e)->err(s,403,"此账号无权执行这项操作"))).build();
    }
}
