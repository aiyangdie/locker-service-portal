package cn.locker;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

final class Inputs {
    static String optional(Map<String,Object> body,String key,int max) {
        Object value=body.get(key);
        if(value==null) return "";
        if(!(value instanceof String s) || s.codePointCount(0,s.length())>max)
            throw new ApiError(400,"输入内容格式或长度不正确");
        return s.strip();
    }
    static String text(Map<String,Object> body,String key,int max) {
        String value=optional(body,key,max);
        if(value.isEmpty()) throw new ApiError(400,"请填写必填内容");
        return value;
    }
    static long integer(Map<String,Object> body,String key,long min,long max) {
        if(body.get(key) instanceof Number n) {
            try {
                long v=new BigDecimal(n.toString()).longValueExact();
                if(v>=min && v<=max) return v;
            } catch(ArithmeticException ignored) { }
        }
        throw new ApiError(400,"金额或编号超出允许范围");
    }
    static boolean bool(Map<String,Object> body,String key) {
        if(body.get(key) instanceof Boolean b) return b;
        throw new ApiError(400,"请选择有效状态");
    }
    static String requestId(Map<String,Object> body) {
        String key=text(body,"request_id",80);
        if(!key.matches("[A-Za-z0-9_-]+")) throw new ApiError(400,"请求编号格式不正确");
        return key;
    }
    static String id(String prefix) { return prefix+UUID.randomUUID().toString().replace("-","").substring(0,24); }
}
