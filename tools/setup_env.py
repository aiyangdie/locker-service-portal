"""Generate private Compose configuration once, preserving an existing installation."""
import os
import secrets
from pathlib import Path


def main():
    path = Path(__file__).resolve().parents[1] / ".env"
    try:
        fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    except FileExistsError:
        print("已有 .env，继续使用原配置。")
        return
    with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as file:
        for name in ("MYSQL_ROOT_PASSWORD","LOCKER_DB_PASSWORD","LOCKER_JWT_SECRET","LOCKER_ADMIN_PASSWORD"):
            file.write(f"{name}={secrets.token_urlsafe(36)}\n")
        file.write("WECHAT_APP_ID=\nWECHAT_APP_SECRET=\nLOCKER_FORWARD_HEADERS=none\n")
    print("已生成 .env。管理员账号为 admin，首次登录密码见文件中的 LOCKER_ADMIN_PASSWORD。")


if __name__ == "__main__":
    main()
