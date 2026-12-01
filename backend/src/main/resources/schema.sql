CREATE TABLE IF NOT EXISTS users (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(64) NOT NULL UNIQUE, password_hash VARCHAR(100),
 openid VARCHAR(64) COLLATE utf8mb4_bin UNIQUE, role ENUM('admin','user') NOT NULL DEFAULT 'user',
 demo BOOLEAN NOT NULL DEFAULT FALSE, balance_cents BIGINT NOT NULL DEFAULT 0 CHECK(balance_cents >= 0),
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS sessions (
 jti CHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, expires_at DATETIME NOT NULL, INDEX(expires_at),
 FOREIGN KEY(user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS cabinets (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, name VARCHAR(100) NOT NULL UNIQUE, address VARCHAR(255) NOT NULL,
 rate_cents BIGINT NOT NULL CHECK(rate_cents>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS slots (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, cabinet_id BIGINT NOT NULL, label VARCHAR(20) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE(cabinet_id,label), FOREIGN KEY(cabinet_id) REFERENCES cabinets(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS orders (
 id VARCHAR(32) PRIMARY KEY, user_id BIGINT NOT NULL, slot_id BIGINT,
 status ENUM('active','completed','cancelled') NOT NULL, started_at DATETIME(3) NOT NULL, ended_at DATETIME(3),
 rate_cents BIGINT NOT NULL, amount_cents BIGINT NOT NULL, request_id VARCHAR(80),
 source ENUM('legacy','merchant') NOT NULL DEFAULT 'legacy', out_order_no VARCHAR(100) COLLATE utf8mb4_bin,
 site_name VARCHAR(160), box_label VARCHAR(80), note VARCHAR(1000), import_fingerprint CHAR(64),
 registered_by BIGINT, closed_by BIGINT, registered_at DATETIME(3),
 active_slot BIGINT GENERATED ALWAYS AS (CASE WHEN status='active' THEN slot_id ELSE NULL END) STORED,
 UNIQUE(active_slot), UNIQUE(user_id,request_id), UNIQUE(out_order_no), INDEX(user_id,started_at),
 FOREIGN KEY(user_id) REFERENCES users(id), FOREIGN KEY(slot_id) REFERENCES slots(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS ledger (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL, amount_cents BIGINT NOT NULL,
 balance_before BIGINT NOT NULL, balance_after BIGINT NOT NULL, description VARCHAR(255) NOT NULL,
 source VARCHAR(32) NOT NULL, reference_id VARCHAR(128) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(source,reference_id), INDEX(user_id,id), FOREIGN KEY(user_id) REFERENCES users(id),
 CHECK(balance_after >= 0 AND balance_before+amount_cents=balance_after)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS refunds (
 id VARCHAR(32) PRIMARY KEY, user_id BIGINT NOT NULL, amount_cents BIGINT NOT NULL CHECK(amount_cents>0), request_id VARCHAR(80) NOT NULL,
 status ENUM('pending','approved','rejected','processing','success','closed','abnormal','partial') NOT NULL,
 channel ENUM('local','wechat') NOT NULL DEFAULT 'local', selected_receipt BIGINT, note VARCHAR(500) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), reviewed_at DATETIME(3), reviewer_id BIGINT,
 UNIQUE(user_id,request_id), INDEX(status,created_at), FOREIGN KEY(user_id) REFERENCES users(id), FOREIGN KEY(reviewer_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS complaints (
 id VARCHAR(32) PRIMARY KEY, user_id BIGINT NOT NULL, order_id VARCHAR(32), phone VARCHAR(20) NOT NULL, body VARCHAR(140) NOT NULL,
 status ENUM('open','resolved') NOT NULL DEFAULT 'open', reply VARCHAR(2000) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), replied_at DATETIME(3), reviewer_id BIGINT,
 INDEX(user_id,created_at), FOREIGN KEY(user_id) REFERENCES users(id), FOREIGN KEY(order_id) REFERENCES orders(id), FOREIGN KEY(reviewer_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS complaint_images (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL, complaint_id VARCHAR(32), image MEDIUMBLOB NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), INDEX(user_id,created_at),
 FOREIGN KEY(user_id) REFERENCES users(id), FOREIGN KEY(complaint_id) REFERENCES complaints(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS articles (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, kind ENUM('notice','faq','privacy','terms','refund') NOT NULL,
 title VARCHAR(200) NOT NULL, body MEDIUMTEXT NOT NULL, published BOOLEAN NOT NULL DEFAULT TRUE,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), INDEX(kind,published,updated_at),
 policy_key VARCHAR(20) GENERATED ALWAYS AS (CASE WHEN kind IN ('privacy','terms','refund') THEN kind ELSE NULL END) STORED,
 UNIQUE(policy_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS settings (setting_key VARCHAR(64) PRIMARY KEY, setting_value VARCHAR(255) NOT NULL)
 ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS payment_receipts (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL, profile_key VARCHAR(64) NOT NULL,
 mchid VARCHAR(32) NOT NULL, sub_mchid VARCHAR(32) NOT NULL DEFAULT '', appid VARCHAR(64) NOT NULL,
 out_trade_no VARCHAR(64) NOT NULL, transaction_id VARCHAR(64) NOT NULL UNIQUE,
 total_cents BIGINT NOT NULL, available_cents BIGINT NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(mchid,sub_mchid,out_trade_no), INDEX(user_id,id),
 FOREIGN KEY(user_id) REFERENCES users(id), CHECK(available_cents BETWEEN 0 AND total_cents)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS refund_parts (
 id VARCHAR(32) PRIMARY KEY, refund_id VARCHAR(32) NOT NULL, receipt_id BIGINT NOT NULL,
 amount_cents BIGINT NOT NULL CHECK(amount_cents>0), wx_refund_id VARCHAR(64), attempted BOOLEAN NOT NULL DEFAULT FALSE,
 status ENUM('reserved','processing','success','closed','abnormal','released') NOT NULL DEFAULT 'reserved',
 last_error VARCHAR(450) NOT NULL DEFAULT '', next_check_at DATETIME(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(refund_id,receipt_id), INDEX(next_check_at), FOREIGN KEY(refund_id) REFERENCES refunds(id), FOREIGN KEY(receipt_id) REFERENCES payment_receipts(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
