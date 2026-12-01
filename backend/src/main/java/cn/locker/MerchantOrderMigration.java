package cn.locker;

import java.sql.ResultSet;
import java.sql.Statement;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The original table and its foreign keys stay in place, including complaint-to-order references. */
@Component
@DependsOnDatabaseInitialization
class MerchantOrderMigration implements InitializingBean {
    private static final String LOCK = "CONCAT('locker_orders_',LEFT(SHA2(DATABASE(),256),32))";
    private final JdbcTemplate jdbc;

    MerchantOrderMigration(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void afterPropertiesSet() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (Statement sql = connection.createStatement()) {
                try (ResultSet result = sql.executeQuery("SELECT GET_LOCK(" + LOCK + ",45)")) {
                    result.next();
                    if (result.getInt(1) != 1) throw new IllegalStateException("订单表升级未取得数据库锁");
                }
                try {
                    boolean upgraded;
                    try (ResultSet result = sql.executeQuery("""
                        SELECT COUNT(*) FROM information_schema.columns
                        WHERE table_schema=DATABASE() AND table_name='orders' AND column_name='import_fingerprint'
                        """)) {
                        result.next();
                        upgraded = result.getInt(1) > 0;
                    }
                    // MySQL 8 commits this InnoDB DDL atomically. A retry sees either layout.
                    if (!upgraded) sql.executeUpdate("""
                        ALTER TABLE orders
                        MODIFY slot_id BIGINT NULL,
                        MODIFY status ENUM('active','completed','cancelled') NOT NULL,
                        ADD source ENUM('legacy','merchant') NOT NULL DEFAULT 'legacy',
                        ADD out_order_no VARCHAR(100) COLLATE utf8mb4_bin,
                        ADD site_name VARCHAR(160), ADD box_label VARCHAR(80), ADD note VARCHAR(1000),
                        ADD import_fingerprint CHAR(64), ADD registered_by BIGINT,
                        ADD closed_by BIGINT, ADD registered_at DATETIME(3),
                        ADD UNIQUE(out_order_no)
                        """);
                } finally {
                    sql.execute("SELECT RELEASE_LOCK(" + LOCK + ")");
                }
            }
            return null;
        });
    }
}
