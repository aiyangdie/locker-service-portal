package cn.locker;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface WalletMapper {
    @Select("SELECT balance_cents FROM users WHERE id=#{id} FOR UPDATE")
    Long lockedBalance(long id);
    @Update("UPDATE users SET balance_cents=#{balance} WHERE id=#{id}")
    int setBalance(@Param("id") long id,@Param("balance") long balance);
}
