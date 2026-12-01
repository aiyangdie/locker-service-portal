package cn.locker;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class FeedbackController {
    private final JdbcTemplate jdbc;
    private final LockerData data;
    private final WalletMapper wallets;
    FeedbackController(JdbcTemplate jdbc,LockerData data,WalletMapper wallets) {
        this.jdbc=jdbc; this.data=data; this.wallets=wallets;
    }
    @GetMapping("/complaints")
    @Transactional(readOnly=true)
    public List<Map<String,Object>> list() { return data.complaints(data.userId()); }

    private byte[] photo(MultipartFile file) {
        if(file.isEmpty() || file.getSize()>3*1024*1024) throw new ApiError(400,"每张图片须在 3 MB 以内");
        try(var source=file.getInputStream(); var input=ImageIO.createImageInputStream(source)) {
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext()) throw new ApiError(400,"请上传 JPEG、PNG 或 WebP 图片");
            var reader=readers.next();
            try {
                if(!Set.of("jpeg","jpg","png","webp").contains(reader.getFormatName().toLowerCase(Locale.ROOT)))
                    throw new ApiError(400,"不支持该图片格式");
                reader.setInput(input,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1 || h<1 || (long)w*h>24_000_000) throw new ApiError(400,"图片尺寸过大");
                int sample=Math.max(1,(Math.max(w,h)+1919)/1920);
                var param=reader.getDefaultReadParam(); param.setSourceSubsampling(sample,sample,0,0);
                BufferedImage bitmap=reader.read(0,param);
                var rgb=new BufferedImage(bitmap.getWidth(),bitmap.getHeight(),BufferedImage.TYPE_INT_RGB);
                Graphics2D g=rgb.createGraphics(); g.setColor(Color.WHITE); g.fillRect(0,0,rgb.getWidth(),rgb.getHeight());
                g.drawImage(bitmap,0,0,null); g.dispose();
                var output=new ByteArrayOutputStream(); ImageIO.write(rgb,"jpeg",output); return output.toByteArray();
            } finally { reader.dispose(); }
        } catch(IOException | IllegalArgumentException e) { throw new ApiError(400,"图片无法读取，请重新选择"); }
    }

    @PostMapping("/uploads")
    @Transactional
    public Map<String,Object> upload(@RequestPart("file") MultipartFile file) {
        long uid=data.userId();
        byte[] image=photo(file);
        wallets.lockedBalance(uid);
        jdbc.update("DELETE FROM complaint_images WHERE complaint_id IS NULL AND created_at<UTC_TIMESTAMP()-INTERVAL 1 DAY");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM complaint_images WHERE user_id=? AND complaint_id IS NULL",Integer.class,uid)>=30)
            throw new ApiError(429,"待提交的图片过多，请先完成已有反馈");
        jdbc.update("INSERT INTO complaint_images(user_id,image) VALUES(?,?)",uid,image);
        return Map.of("id",jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
    }
    @PostMapping(value="/complaints",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public Map<String,Object> form(@RequestParam("phone") String phone,@RequestParam("body") String text,
                            @RequestParam(name="order_id",required=false) String order,
                            @RequestParam(name="files",required=false) List<MultipartFile> files) {
        if(files!=null && files.size()>3) throw new ApiError(400,"最多可上传三张图片");
        long uid=data.userId();
        String id=create(uid,phone,text,order);
        if(files!=null) for(var f:files) jdbc.update("INSERT INTO complaint_images(user_id,complaint_id,image) VALUES(?,?,?)",uid,id,photo(f));
        return Map.of("id",id);
    }
    @PostMapping(value="/complaints",consumes=MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public Map<String,Object> fromUploads(@RequestBody Map<String,Object> b) {
        Object value=b.getOrDefault("image_ids",List.of());
        if(!(value instanceof List<?> images) || images.size()>3) throw new ApiError(400,"最多可上传三张图片");
        long uid=data.userId();
        String id=create(uid,Inputs.text(b,"phone",20),Inputs.text(b,"body",140),Inputs.optional(b,"order_id",32));
        for(Object item:images) {
            if(item==null) throw new ApiError(400,"图片编号无效");
            long image=Inputs.integer(Map.of("id",item),"id",1,Long.MAX_VALUE);
            if(jdbc.update("UPDATE complaint_images SET complaint_id=? WHERE id=? AND user_id=? AND complaint_id IS NULL",id,image,uid)!=1)
                throw new ApiError(400,"未找到待提交的图片，请重新上传");
        }
        return Map.of("id",id);
    }
    private String create(long uid,String phone,String text,String order) {
        text=text.strip(); phone=phone.strip();
        if(!phone.matches("1[3-9][0-9]{9}")) throw new ApiError(400,"请输入有效的11位手机号");
        if(text.isEmpty() || text.codePointCount(0,text.length())>140) throw new ApiError(400,"请填写1至140字的反馈");
        if(order==null || order.isBlank()) order=null;
        if(order!=null && jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE id=? AND user_id=?",Integer.class,order,uid)==0)
            throw new ApiError(400,"关联订单无效");
        String id=Inputs.id("C");
        jdbc.update("INSERT INTO complaints(id,user_id,order_id,phone,body) VALUES(?,?,?,?,?)",id,uid,order,phone,text);
        return id;
    }
    @GetMapping("/images/{id}")
    public ResponseEntity<byte[]> image(@PathVariable long id) {
        long uid=data.userId();
        var photos=jdbc.queryForList("""
            SELECT image FROM complaint_images WHERE id=? AND
            (user_id=? OR (complaint_id IS NOT NULL AND EXISTS(SELECT 1 FROM users WHERE id=? AND role='admin')))
            """,byte[].class,id,uid,uid);
        if(photos.isEmpty()) throw new ApiError(404,"未找到图片");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore()).body(photos.get(0));
    }
}
