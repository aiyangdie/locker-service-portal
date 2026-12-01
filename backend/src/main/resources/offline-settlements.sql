CREATE TABLE IF NOT EXISTS offline_refund_settlements (
 refund_id VARCHAR(32) PRIMARY KEY,
 reference_no VARCHAR(120) NOT NULL UNIQUE,
 operator_id BIGINT NOT NULL,
 settled_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(refund_id) REFERENCES refunds(id), FOREIGN KEY(operator_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
