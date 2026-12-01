"""Exercise the local QA HTTP service against real MySQL, using only synthetic accounts."""

import argparse
import concurrent.futures
import json
import os
from pathlib import Path
import secrets
import struct
import uuid
from urllib import error, parse, request
import zlib


PROJECT = Path(__file__).resolve().parents[1]


class Client:
    def __init__(self, base):
        self.base = base
        self.token = ""

    def call(self, path, body=None, *, status=200, content_type="application/json"):
        if isinstance(body, dict):
            body = json.dumps(body, ensure_ascii=False).encode()
        headers = {"Content-Type": content_type}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        req = request.Request(self.base + path, data=body, headers=headers)
        try:
            response = request.urlopen(req, timeout=15)
        except error.HTTPError as exc:
            response = exc
        with response:
            raw = response.read()
            actual = response.status
            payload = json.loads(raw) if response.headers.get_content_type() == "application/json" and raw else raw
        expected = status if isinstance(status, tuple) else (status,)
        if actual not in expected:
            message = payload.get("error", "") if isinstance(payload, dict) else ""
            raise AssertionError(f"{path} HTTP {actual}, expected {expected}. {message}")
        return payload

    def register(self, name):
        account = self.call("/api/register", {"name": name, "password": secrets.token_urlsafe(18)})
        self.token = account["token"]
        return account["id"]

    def wallet(self):
        return self.call("/api/wallet")

    def image(self):
        def chunk(kind, content):
            return struct.pack(">I", len(content)) + kind + content + struct.pack(">I", zlib.crc32(kind + content))
        # Encode an actual single-pixel PNG without third-party imaging libraries.
        png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)) +
               chunk(b"IDAT", zlib.compress(b"\x00\x2a\x6f\x53")) + chunk(b"IEND", b""))
        boundary = uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="qa.png"\r\n'
                'Content-Type: image/png\r\n\r\n').encode() + png + f"\r\n--{boundary}--\r\n".encode()
        return self.call("/api/uploads", body, content_type="multipart/form-data; boundary=" + boundary)["id"]


class Checks:
    def __init__(self):
        self.count = 0

    def check(self, description, result):
        if not result:
            raise AssertionError(description)
        self.count += 1
        print(f"{self.count:02} PASS  {description}", flush=True)


def run(base, password):
    if parse.urlsplit(base).hostname not in {"127.0.0.1", "localhost", "::1"}:
        raise ValueError("请指定本机隔离验收实例的地址")
    if parse.urlsplit(base).port == 8791:
        raise ValueError("8791 是交付实例，请使用单独的验收实例")
    checks = Checks()
    check = checks.check
    public, admin, owner, other = [Client(base.rstrip("/")) for _ in range(4)]
    suffix = uuid.uuid4().hex[:12]
    check("HTTP 健康检查连通数据库", public.call("/health") == {"database": True, "service": "locker-portal"})
    registry = admin.call("/api/login", {"name": "admin", "password": password})
    admin.token = registry["token"]
    check("运营登录后具有管理员身份", admin.call("/api/me")["role"] == "admin")
    owner_id = owner.register("QA会员A" + suffix)
    other_id = other.register("QA会员B" + suffix)
    check("两个新注册会员分配独立账户", owner_id != other_id and owner.call("/api/me")["id"] == owner_id)
    check("新会员钱包从零开始", owner.wallet()["balance_cents"] == other.wallet()["balance_cents"] == 0)
    check("用户角色的运营功能受限", bool(owner.call("/api/admin/state", status=403)["error"]))
    credit = {"user_id": owner_id, "amount_cents": 1200, "note": "QA本机入账", "request_id": uuid.uuid4().hex}
    admin.call("/api/admin/credits", credit)
    admin.call("/api/admin/credits", credit)
    wallet = owner.wallet()
    check("余额登记重试只入账一次", wallet["balance_cents"] == 1200 and len(wallet["transactions"]) == 1)
    check("其他会员钱包不出现该流水", other.wallet()["transactions"] == [])
    order_request = {"user_id": owner_id, "out_order_no": "QA-" + suffix, "site_name": "验收点位",
                     "box_label": "A-03", "amount_cents": 2280, "status": "active",
                     "started_at": "2026-01-15T11:10:05+08:00", "note": "QA商户单据"}
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        replies = list(pool.map(lambda _: admin.call("/api/admin/orders", order_request), range(2)))
    order_id = replies[0]["id"]
    listed = owner.call("/api/orders")
    check("并发导入同一单据只登记一笔", replies[1]["id"] == order_id and
          {reply["existing"] for reply in replies} == {True, False} and len(listed) == 1)
    order = listed[0]
    check("会员订单显示商户单号、原始金额、地点和备注", order["id"] == order_id and
          order["out_order_no"] == order_request["out_order_no"] and order["user_id"] == owner_id and
          order["source"] == "merchant" and order["amount_cents"] == 2280 and order["cabinet"] == "验收点位" and
          order["slot"] == "A-03" and order["note"] == "QA商户单据" and order["started_at"].startswith("2026-01-15T03:10:05"))
    check("商户登记金额不扣减钱包", owner.wallet()["balance_cents"] == 1200 and len(owner.wallet()["transactions"]) == 1)
    check("另一会员的订单页只显示自己的订单", other.call("/api/orders") == [])
    conflict = admin.call("/api/admin/orders", dict(order_request, amount_cents=2300), status=409)
    owner_conflict = admin.call("/api/admin/orders", dict(order_request, user_id=other_id), status=409)
    check("相同单号的金额或归属冲突均拒绝", bool(conflict.get("error") and owner_conflict.get("error")) and
          other.call("/api/orders") == [])
    owner.call("/api/orders", {}, status=410)
    owner.call("/api/orders/" + order_id + "/finish", {}, status=410)
    admin.call("/api/admin/cabinets", {}, status=410)
    admin.call("/api/admin/slots/1", {"enabled": False}, status=410)
    check("原模拟下单、取物、柜机与格口入口已停止写入", owner.call("/api/orders")[0]["status"] == "active")
    close_path = "/api/admin/orders/" + order_id + "/status"
    admin.call(close_path, {"status": "completed"})
    admin.call(close_path, {"status": "completed"})
    admin.call(close_path, {"status": "cancelled"}, status=409)
    replay = admin.call("/api/admin/orders", dict(order_request, started_at="2026-01-15T11:10:05"))
    check("商户重复完单和重导原单保留终态", replay["existing"] and replay["status"] == "completed" and
          owner.call("/api/orders")[0]["ended_at"] is not None)
    minimal = {"user_id": other_id, "out_order_no": "QA-MIN-" + suffix, "amount_cents": 0,
               "status": "active", "started_at": "2026-01-15T03:10:05Z"}
    second = admin.call("/api/admin/orders", minimal)["id"]
    admin.call("/api/admin/orders/" + second + "/status", {"status": "cancelled"})
    check("地点、格号、备注可留空且商户可取消订单", other.call("/api/orders")[0]["status"] == "cancelled" and
          other.call("/api/orders")[0]["cabinet"] == "")
    refund_req = {"amount_cents": 375, "request_id": uuid.uuid4().hex}
    refund_id = owner.call("/api/refunds", refund_req)["id"]
    second_try = owner.call("/api/refunds", refund_req)
    check("同笔退款只冻结一次", second_try["id"] == refund_id and owner.wallet()["balance_cents"] == 825)
    admin.call("/api/admin/refunds/" + refund_id, {"decision": "rejected", "note": "QA驳回"})
    check("驳回后完整返还冻结余额", owner.wallet()["balance_cents"] == 1200)
    admin.call("/api/admin/refunds/" + refund_id, {"decision": "rejected", "note": "QA重复操作"}, status=409)
    check("重复审核不会再次返还余额", owner.wallet()["balance_cents"] == 1200)
    approved = owner.call("/api/refunds", {"amount_cents": 125, "request_id": uuid.uuid4().hex})["id"]
    admin.call("/api/admin/refunds/" + approved, {"decision": "approved", "note": "QA本地退款批准"})
    after = owner.wallet()
    check("线下退款批准后待登记打款，钱包只扣一次", after["balance_cents"] == 1075 and
          any(r["id"] == approved and r["status"] == "approved" for r in after["refunds"]))
    settlement = {"reference": "QA-PAY-" + suffix}
    settle_path = "/api/admin/refunds/" + approved + "/settle"
    posted = admin.call(settle_path, settlement)
    replayed = admin.call(settle_path, settlement)
    admin.call(settle_path, {"reference":"QA-CONFLICT-" + suffix}, status=409)
    shown = [r for r in owner.wallet()["refunds"] if r["id"] == approved]
    check("线下实付凭据登记后会员可见付款状态与时间", posted["status"] == "offline_paid" and len(shown) == 1 and
          shown[0]["status"] == "offline_paid" and shown[0]["settled_at"] and shown[0]["settlement_reference"] == settlement["reference"])
    check("重复提交打款凭据不会增加退款流水", replayed == posted and owner.wallet()["transactions"] == after["transactions"])
    owner.call("/api/refunds", {"amount_cents": 9999, "request_id": uuid.uuid4().hex}, status=(400, 409))
    check("余额不足的退款保持账务完整", len(owner.wallet()["refunds"]) == 2 and owner.wallet()["balance_cents"] == 1075)
    check("其他会员没有该账户的退款记录", other.wallet()["refunds"] == [])
    transactions = list(reversed(after["transactions"]))
    balance = 0
    for row in transactions:
        if row["balance_before"] != balance or row["balance_after"] != balance + row["amount_cents"]:
            raise AssertionError("钱包流水前后余额不匹配")
        balance = row["balance_after"]
    check("每条资金流水首尾相接并与钱包余额一致", balance == after["balance_cents"])
    image_id = owner.image()
    complaint_id = owner.call("/api/complaints", {
        "phone": "13800000000", "order_id": order_id, "body": "QA 测试图片和柜机回复", "image_ids": [image_id]
    })["id"]
    cases = owner.call("/api/complaints")
    check("投诉关联本人订单和上传的图片", len(cases) == 1 and cases[0]["id"] == complaint_id and
          cases[0]["order_id"] == order_id and len(cases[0]["images"]) == 1)
    image_path = cases[0]["images"][0]
    check("本人和处理工单的管理员均能预览图片", owner.call(image_path).startswith(b"\xff\xd8") and
          admin.call(image_path).startswith(b"\xff\xd8"))
    check("另一会员的投诉页不显示该工单", other.call("/api/complaints") == [])
    admin.call("/api/admin/complaints/" + complaint_id, {"reply": "QA已核实并回复"})
    resolved = owner.call("/api/complaints")[0]
    check("管理员回复同步给提交会员", resolved["status"] == "resolved" and resolved["reply"] == "QA已核实并回复")
    title = "QA公告" + suffix
    draft = {"kind": "notice", "title": title, "body": "QA发布检查", "published": False}
    notice_id = admin.call("/api/admin/content", draft)["id"]
    check("草稿仅在运营管理台可见", any(n["id"] == notice_id for n in admin.call("/api/admin/state")["notices"]) and
          all(n["id"] != notice_id for n in public.call("/api/content")["notices"]))
    admin.call("/api/admin/content", dict(draft, id=notice_id, published=True))
    check("发布后用户端可读取公告", any(n["title"] == title for n in public.call("/api/content")["notices"]))
    owner.call("/api/logout", {})
    check("退出登录后原会员会话失效", bool(owner.call("/api/me", status=401)["error"]))
    print(f"\n通过 {checks.count}/{checks.count} 项本机真实 HTTP 检查。验收批次 {suffix}。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="在单独的本机 QA 实例创建测试账户和业务记录")
    parser.add_argument("--url", default="http://127.0.0.1:8792")
    parser.add_argument("--data-root", type=Path, default=PROJECT / ".local/qa")
    args = parser.parse_args()
    secret = os.getenv("LOCKER_QA_ADMIN_PASSWORD")
    if not secret:
        secret = json.loads((args.data_root / "secrets.json").read_text(encoding="utf-8"))["admin"]
    run(args.url, secret)
