package cn.locker;

import java.util.Map;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ApiError.class)
    ResponseEntity<?> problem(ApiError e) { return response(e.status,e.getMessage()); }
    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> conflict() { return response(409,"记录已经存在，请刷新后查看"); }
    @ExceptionHandler(CannotAcquireLockException.class)
    ResponseEntity<?> busy() { return response(409,"其他操作正在处理，请重试"); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> size() { return response(413,"图片太大，每张最多 3 MB"); }
    @ExceptionHandler({HttpMessageNotReadableException.class,MissingServletRequestParameterException.class,MissingServletRequestPartException.class})
    ResponseEntity<?> invalid() { return response(400,"请求内容不完整"); }
    private ResponseEntity<?> response(int status,String text) {
        return ResponseEntity.status(status).body(Map.of("error",text));
    }
}
