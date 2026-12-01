# 储物柜会员服务中心

为储物柜运营商提供用户中心、订单查询、退款和客服工单。手机 H5、微信小程序和商户后台共用 Java 17 / Spring Boot 3 与 MySQL 8。用户注册后余额为零，订单来自商户登记，公告和协议由后台发布。

<img src="docs/images/user-center.png" alt="手机端会员个人中心" width="260">

[查看商户后台的订单管理界面](docs/images/admin-orders.png)

## 快速启动

**Docker Compose** 适用于安装了 Docker Compose v2、Git 和 Python 3 的电脑或服务器。

```sh
git clone https://github.com/aiyangdie/locker-service-portal.git
cd locker-service-portal
python3 tools/setup_env.py
docker compose up -d --build
```

打开 [用户中心](http://127.0.0.1:8791/) 或 [商户后台](http://127.0.0.1:8791/admin)。管理员账号为 `admin`，首次密码见项目生成的 `.env` 中的 `LOCKER_ADMIN_PASSWORD`。MySQL 数据和微信支付配置分别保存在持久卷 `mysql-data`、`merchant-config` 中。健康检查入口为 [health](http://127.0.0.1:8791/health)。

**Windows** 也可直接双击「启动储物柜.cmd」。此方式需要 Python 3.10+、JDK 17+、Maven 3.9+ 和 MySQL Server 8.0.16+。启动器创建独立 MySQL 实例，管理员密码位于 `.local/管理员登录.txt`，数据库位于 `.local/mysql`。通过 `LOCKER_JAVA_HOME`、`LOCKER_MYSQL_HOME` 可指定工具目录。

```powershell
python local_run.py start
python local_run.py status
python local_run.py stop
```

## 第一次使用

1. **注册会员。** 用户在 H5 注册并登录，个人中心展示会员编号。公告、隐私政策、服务协议点击即可阅读。
2. **登记订单。** 商户在「订单管理」选择会员，填写业务订单号、金额和时间，可选填网点、格口和备注。会员登录后能查到这笔订单并直接联系售后。重复导入同一原单不会产生第二笔订单。登记订单本身不发起收款。
3. **办理退款。** 对线下已收的预付费，管理员在「会员与余额」登记入账及原因。会员在钱包提交退款，批准后显示「待线下打款」。商户完成转账后登记真实付款凭据，会员可查看处理结果。申请冻结、驳回返还和付款登记均可追溯。
4. **处理客服工单。** 用户可关联本人订单，提交联系电话、最多 140 字的问题描述和最多 3 张图片。管理员在后台查看附件、回复问题，会员可在反馈记录里查看答复。商户也可设置电话、服务时间及常见问题。
5. **维护内容。** 公告支持草稿和发布。上线前可在后台替换初始隐私政策、服务协议及退款规则，填入运营主体的正式文本和联系方式。

## 微信登录与原路退款

- **小程序登录。** 在微信开发者工具导入 `miniprogram/`，填写自己的 AppID。在 `miniprogram/config.js` 中配置开发、体验及发布环境的 HTTPS API 地址（含 `/api`）。后端读取 `WECHAT_APP_ID` 与 `WECHAT_APP_SECRET`。在微信公众平台设置 request、uploadFile、downloadFile 合法域名。
- **商户身份。** 后台「微信退款」可添加普通商户，或添加服务商及其特约商户。它们可并存，并可切换默认配置。已核验充值单保留原收款商户和渠道身份。
- **密钥和回调。** 后台填写商户身份、商户证书序列号、微信支付公钥 ID、APIv3 密钥和公网 HTTPS 域名。商户私钥和微信支付公钥的 PEM 文件放在配置目录的 `certs/` 下，按相对路径填写。服务仅向管理员反馈是否已设置密钥。结构见 [配置示例](config/wechat-pay.example.json)。
- **原单核验。** 在后台关联微信用户并导入属于该用户、尚未登记且余额全额可用的人民币现金充值单。后端向微信核对付款身份、原商户、现金实付金额和支付状态。部分已使用的历史充值或优惠分摊需要运营方单独核对；本项目的原单导入适用于尚未纳入现有账务的完整充值。
- **退款结果。** 审核后按原充值单提交微信，可对多笔充值拆分退款。回调地址为 `https://你的域名/api/wechat-pay/notify/{配置标识}`。服务验签、解密并核对归属与金额，支持重试和主动查单。渠道确认成功后才显示微信退款成功。

Docker 方式的配置目录为容器内 `/var/lib/locker`。使用 `docker compose cp` 安装 PEM 后，将文件所有者设为容器的应用用户 `locker` 并限制读取权限。Windows 启动器的默认配置目录为 `.local`。公网部署时让 HTTPS 反向代理转发到应用，保留原始 Host 并覆盖 X-Forwarded-Proto，确保只有可信代理能访问该端口；此时可将 `LOCKER_FORWARD_HEADERS` 设为 `framework` 并重建应用容器。数据库可按标准 MySQL 流程备份，商户配置和密钥需单独保管。

## 源码

| 路径 | 内容 |
| --- | --- |
| [backend](backend) | Spring MVC、Spring Security、JWT、订单、退款、微信支付网关及回调 |
| [SQL](backend/src/main/resources) | MySQL 表结构、唯一约束、外键及线下结算记录 |
| [static](static) | H5 用户中心、商户后台 |
| [miniprogram](miniprogram) | 微信原生小程序与请求封装 |
| [tests](tests) | HTTP 业务回归、小程序编译和页面联调 |

升级旧实例前请备份数据库。系统保留旧订单和工单关联，历史账户的既有会话可查询原记录。正式账号的订单及钱包独立核算。

## 验证

GitHub Actions 从源码构建应用，用 MySQL 执行 HTTP 业务回归。Windows 可使用独立验收实例重跑；这些命令会在验收库创建订单及会员。

```powershell
python local_run.py start --data-root .local/qa --port 8792 --db-port 33392
python tests/test_local_flows.py
node tests/verify_miniprogram.cjs
python tests/run_payment_tests.py
python local_run.py stop --data-root .local/qa --port 8792 --db-port 33392
```

小程序检查需要 Node 和微信开发者工具，可通过 `WECHAT_DEVTOOLS_HOME` 指定工具目录。支付集成测试采用独立 MySQL 和微信测试应答。正式商户退款、真机授权及公网回调需要对应商户的凭据与域名。

## 许可

项目源码采用 [MIT License](LICENSE)。第三方运行依赖适用各自的许可证。
