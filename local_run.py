"""Windows local launcher for this locker service and its isolated MySQL instance."""

import argparse
import configparser
import contextlib
import csv
import hashlib
import ctypes
from ctypes import wintypes
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import sys
import time
from urllib import error, request
import webbrowser


PROJECT = Path(__file__).resolve().parent
DATABASE = "locker_portal"
DB_USER = "locker_app"
ADMIN_NAME = "admin"
HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def quiet_run(args, **kwargs):
    return subprocess.run(args, creationflags=HIDDEN, **kwargs)


def write_json(path, value):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(temp, path)


def build_inputs():
    files = [PROJECT / "backend/pom.xml"]
    for folder in (PROJECT / "static", PROJECT / "backend/src/main"):
        files.extend(p for p in folder.rglob("*") if p.is_file())
    digest = hashlib.sha256()
    for path in sorted(files):
        digest.update(path.relative_to(PROJECT).as_posix().encode("utf-8") + b"\0")
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def process_token(pid):
    """A PID plus its kernel creation time identifies the exact child across restarts."""
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.GetProcessTimes.argtypes = [wintypes.HANDLE] + [ctypes.POINTER(wintypes.FILETIME)] * 4
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    handle = kernel.OpenProcess(0x1000, False, pid)
    if not handle:
        return None
    try:
        creation, exit_time, kernel_time, user_time = [wintypes.FILETIME() for _ in range(4)]
        code = wintypes.DWORD()
        if not kernel.GetExitCodeProcess(handle, ctypes.byref(code)) or code.value != 259:
            return None
        if not kernel.GetProcessTimes(handle, *[ctypes.byref(x) for x in (creation, exit_time, kernel_time, user_time)]):
            return None
        return (creation.dwHighDateTime << 32) | creation.dwLowDateTime
    finally:
        kernel.CloseHandle(handle)


def port_open(port):
    with socket.socket() as sock:
        sock.settimeout(0.3)
        return sock.connect_ex(("127.0.0.1", port)) == 0


def until(check, seconds, message, process=None):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if check():
            return
        if process is not None and process.poll() is not None:
            break
        time.sleep(0.5)
    raise RuntimeError(message)


def mysql_bin():
    candidates = [os.getenv("LOCKER_MYSQL_HOME"), Path(os.getenv("ProgramFiles", "C:/Program Files")) / "MySQL/MySQL Server 8.4"]
    command = shutil.which("mysqld")
    if command:
        candidates.append(Path(command).parent.parent)
    for candidate in candidates:
        if candidate and (Path(candidate) / "bin/mysqld.exe").is_file():
            return Path(candidate).resolve() / "bin"
    raise RuntimeError("未找到 MySQL Server 8.4。可用 LOCKER_MYSQL_HOME 指定已安装目录。")


def shortpath(path):
    buf = ctypes.create_unicode_buffer(32768)
    ok = ctypes.windll.kernel32.GetShortPathNameW(str(path), buf, len(buf))
    return (buf.value if ok else str(path)).replace("\\", "/")


@contextlib.contextmanager
def launcher_lock(root, name="launcher.lock"):
    import msvcrt
    with (root / name).open("a+b") as handle:
        if handle.seek(0, 2) == 0:
            handle.write(b"0")
            handle.flush()
        handle.seek(0)
        try:
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as exc:
            raise RuntimeError("本项目已有启动或停止任务正在运行。") from exc
        try:
            yield
        finally:
            handle.seek(0)
            msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)


def protect(root):
    identity = quiet_run(["whoami", "/user", "/fo", "csv", "/nh"], capture_output=True, check=True)
    fields = next(csv.reader([identity.stdout.decode("mbcs", errors="replace").strip()]))
    sid = fields[-1]
    if not re.fullmatch(r"S-1-[0-9-]+", sid):
        raise RuntimeError("无法识别本机账户，未生成本机密钥。")
    grants = ["*" + value + ":(OI)(CI)F" for value in (sid, "S-1-5-18", "S-1-5-32-544")]
    quiet_run(["icacls", str(root), "/inheritance:r", "/grant:r", *grants], check=True, capture_output=True)


class Runtime:
    def __init__(self, args):
        self.root = args.data_root.resolve()
        self.datadir = self.root / "mysql"
        self.db_port = args.db_port
        self.port = args.port
        self.jar = PROJECT / "backend/target/locker-service.jar"
        self.secret_file = self.root / "secrets.json"
        if self.root == Path(self.root.anchor) or self.root in PROJECT.parents or self.root == PROJECT:
            raise RuntimeError("请选择项目专用的数据子目录。")
        if self.root != PROJECT / ".local" and self.root.is_dir() and not self.secret_file.is_file():
            if any(item.name != "launcher.lock" for item in self.root.iterdir()):
                raise RuntimeError("自定义数据目录应为空或为本项目已初始化的数据目录。")
        self.root.mkdir(parents=True, exist_ok=True)
        self.secrets = None

    def initialize_secrets(self):
        if self.secret_file.exists():
            self.secrets = json.loads(self.secret_file.read_text(encoding="utf-8"))
        else:
            if self.datadir.exists() and any(self.datadir.iterdir()):
                raise RuntimeError("已有 MySQL 数据但缺少配套密钥，已保留原数据。")
            protect(self.root)
            self.secrets = {key: secrets.token_urlsafe(36) for key in ("root", "app", "jwt", "admin")}
            write_json(self.secret_file, self.secrets)
        (self.root / "管理员登录.txt").write_text(
            f"管理台 http://127.0.0.1:{self.port}/admin\n账号 {ADMIN_NAME}\n密码 {self.secrets['admin']}\n",
            encoding="utf-8-sig"
        )

    def running(self, service):
        path = self.root / (service + ".process.json")
        if not path.exists():
            return None
        record = json.loads(path.read_text(encoding="utf-8"))
        return record if record["token"] == process_token(record["pid"]) and record["token"] is not None else None

    def launch(self, service, args, log_path, env=None):
        with log_path.open("ab") as log:
            child = subprocess.Popen(args, cwd=self.root, env=env, stdin=subprocess.DEVNULL,
                                     stdout=log, stderr=subprocess.STDOUT, creationflags=HIDDEN, close_fds=True)
        token = process_token(child.pid)
        if token is None:
            raise RuntimeError(f"{service} 未启动，请查看 {log_path}")
        write_json(self.root / (service + ".process.json"),
                   {"pid": child.pid, "token": token, "port": self.db_port if service == "db" else self.port})
        return child

    def sql(self, statement):
        env = dict(os.environ, MYSQL_PWD=self.secrets["app"])
        args = [mysql_bin() / "mysql.exe", "--no-defaults", "--protocol=TCP", "--host=127.0.0.1",
                "--port=" + str(self.db_port), "--user=" + DB_USER, "--batch", "--skip-column-names",
                "--connect-timeout=2", "--default-character-set=utf8mb4", DATABASE]
        return quiet_run(args, env=env, input=statement.encode("utf-8"), capture_output=True, timeout=12)

    def db_ready(self):
        if not port_open(self.db_port):
            return False
        query = self.sql("SELECT @@port, @@server_uuid, DATABASE()")
        if query.returncode != 0:
            return False
        # Verify this specific data directory. Some Windows mysql clients corrupt
        # Chinese characters in @@datadir when writing redirected stdout.
        parts = query.stdout.decode("utf-8", errors="replace").strip().split("\t")
        if len(parts) != 3:
            return False
        try:
            cfg = configparser.ConfigParser()
            cfg.read(self.datadir / "auto.cnf", encoding="ascii")
            same = cfg.get("auto", "server-uuid") == parts[1]
        except (OSError, configparser.Error):
            return False
        return same and parts[0] == str(self.db_port) and parts[2] == DATABASE

    def start_db(self):
        self.initialize_secrets()
        if self.running("db"):
            if self.db_ready():
                (self.root / "mysql-provisioned").touch()
                print(f"MySQL 已连接 127.0.0.1:{self.db_port}/{DATABASE}", flush=True)
                return
            raise RuntimeError("已登记的 MySQL 进程仍在运行，但数据库或端口无法核对。请检查 mysql.log 和端口设置。")
        if port_open(self.db_port):
            raise RuntimeError(f"端口 {self.db_port} 已占用，请指定空闲的 --db-port。")
        bindir = mysql_bin()
        daemon = bindir / "mysqld.exe"
        self.datadir.mkdir(exist_ok=True)
        base = [daemon, "--no-defaults", "--basedir=" + shortpath(bindir.parent), "--datadir=" + shortpath(self.datadir),
                "--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci"]
        log_path = self.root / "mysql.log"
        if not (self.datadir / "mysql").is_dir():
            if any(self.datadir.iterdir()):
                raise RuntimeError(f"数据库目录尚未完成初始化。请查看 {log_path}，当前数据已保留。")
            print("正在初始化项目专用 MySQL…", flush=True)
            with log_path.open("ab") as log:
                init = quiet_run([*base, "--initialize-insecure", "--console"], stdout=log, stderr=subprocess.STDOUT)
            if init.returncode:
                raise RuntimeError(f"MySQL 初始化失败，请查看 {log_path}")
        # MySQL executes the bootstrap before accepting connections. Keep these private
        # credentials out of command lines, the console, SQL history and general logs.
        bootstrap = self.root / "mysql-bootstrap.sql"
        provisioned = self.root / "mysql-provisioned"
        extra = []
        if not provisioned.exists():
            bootstrap.write_text(
                "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + self.secrets["root"] + "';\n"
                "CREATE DATABASE IF NOT EXISTS locker_portal CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;\n"
                "CREATE USER IF NOT EXISTS 'locker_app'@'127.0.0.1' IDENTIFIED BY '" + self.secrets["app"] + "';\n"
                "GRANT ALL PRIVILEGES ON locker_portal.* TO 'locker_app'@'127.0.0.1';\n", encoding="ascii"
            )
            extra.append("--init-file=" + shortpath(bootstrap))
        try:
            child = self.launch("db", [*base, "--no-monitor", "--port=" + str(self.db_port), "--bind-address=127.0.0.1",
                                "--mysqlx=OFF", "--skip-name-resolve", "--innodb-buffer-pool-size=96M",
                                "--max-connections=50", "--console", *extra], log_path)
            until(self.db_ready, 55, f"MySQL 未就绪，请查看 {log_path}", child)
            provisioned.touch()
            print(f"MySQL 已连接 127.0.0.1:{self.db_port}/{DATABASE}", flush=True)
        finally:
            bootstrap.unlink(missing_ok=True)

    def java_env(self):
        candidates = [os.getenv("LOCKER_JAVA_HOME")]
        candidates += sorted((PROJECT / ".local/tools").glob("jdk*"), reverse=True)
        candidates += [os.getenv("JAVA_HOME")]
        candidates += sorted((Path(os.getenv("ProgramFiles", "C:/Program Files")) / "Eclipse Adoptium").glob("jdk*"), reverse=True)
        for candidate in candidates:
            if not candidate:
                continue
            directory = Path(candidate)
            compiler = directory / "bin/javac.exe"
            if not compiler.exists() or not (directory / "lib/modules").is_file():
                continue
            result = quiet_run([compiler, "-version"], capture_output=True, timeout=15)
            version = re.search(rb"javac (\d+)", result.stdout + result.stderr)
            if result.returncode == 0 and version and int(version[1]) >= 17:
                return dict(os.environ, JAVA_HOME=str(directory), PATH=str(directory / "bin") + ";" + os.environ["PATH"])
        raise RuntimeError("未找到可用的 JDK 17 或以上版本。可用 LOCKER_JAVA_HOME 指定完整 JDK。")

    def build(self, env):
        project_local = PROJECT / ".local"
        project_local.mkdir(exist_ok=True)
        with launcher_lock(project_local, "jar-build.lock"):
            source_hash = build_inputs()
            stamp = self.jar.with_suffix(".sources")
            if self.jar.is_file() and stamp.is_file() and stamp.read_text(encoding="ascii").strip() == source_hash:
                return
            mvn = shutil.which("mvn.cmd") or shutil.which("mvn")
            if not mvn:
                raise RuntimeError("首次构建需要 Maven 3.9。请将 mvn 加入 PATH。")
            log_path = self.root / "build.log"
            print("正在构建 Spring Boot 服务，首次构建可能需要下载依赖…", flush=True)
            with log_path.open("wb") as log:
                result = quiet_run([mvn, "-B", "-DskipTests", "clean", "package"],
                                   cwd=PROJECT / "backend", env=env, stdout=log, stderr=subprocess.STDOUT)
            if result.returncode or not self.jar.is_file():
                raise RuntimeError(f"服务构建失败，请查看 {log_path}")
            stamp.write_text(source_hash, encoding="ascii")

    def app_ready(self):
        try:
            with request.urlopen(f"http://127.0.0.1:{self.port}/health", timeout=2) as response:
                data = json.load(response)
            return data.get("service") == "locker-portal" and data.get("database") is True
        except (OSError, error.URLError, ValueError):
            return False

    def start(self):
        self.start_db()
        java_env = self.java_env()
        java_env.setdefault("LOCKER_WXPAY_PROFILES", str(self.root / "wechat-pay.json"))
        self.build(java_env)
        runtime_jar = self.root / "locker-service-runtime.jar"
        running = self.running("app")
        if running:
            if running.get("port", self.port) != self.port:
                raise RuntimeError("此目录已有其他端口的服务，请用原参数停止后再切换端口。")
            if runtime_jar.is_file() and runtime_jar.stat().st_mtime_ns == self.jar.stat().st_mtime_ns and self.app_ready():
                self.show_urls()
                return
            self.stop_app()
            until(lambda: not port_open(self.port), 10, "旧服务退出后端口仍被占用，请检查监听进程。")
        if port_open(self.port):
            raise RuntimeError(f"端口 {self.port} 已被其他服务占用，请指定 --port。")
        shutil.copy2(self.jar, runtime_jar)
        env = dict(java_env, LOCKER_DB_PASSWORD=self.secrets["app"], LOCKER_DB_USER=DB_USER,
                   LOCKER_DB_URL=f"jdbc:mysql://127.0.0.1:{self.db_port}/{DATABASE}?connectionTimeZone=UTC"
                   "&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8&allowPublicKeyRetrieval=true",
                   LOCKER_JWT_SECRET=self.secrets["jwt"], LOCKER_ADMIN_PASSWORD=self.secrets["admin"],
                   LOCKER_BIND="127.0.0.1", LOCKER_PORT=str(self.port))
        log = self.root / "service.log"
        child = self.launch("app", [Path(env["JAVA_HOME"]) / "bin/java.exe", "-Dfile.encoding=UTF-8",
                            "-jar", runtime_jar], log, env)
        def ready_for_login():
            if not self.app_ready():
                return False
            seeded = self.sql("SELECT EXISTS(SELECT 1 FROM users WHERE role='admin')")
            return seeded.returncode == 0 and seeded.stdout.strip() == b"1"
        until(ready_for_login, 90, f"Spring Boot 未就绪，请查看 {log}", child)
        self.show_urls()

    def show_urls(self):
        print(f"用户端 http://127.0.0.1:{self.port}/\n管理台 http://127.0.0.1:{self.port}/admin\n"
              f"管理员登录信息 {self.root / '管理员登录.txt'}", flush=True)

    def stop_app(self):
        record = self.running("app")
        if not record:
            return
        # Opening the handle ties the termination to one specific Windows process.
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        handle = kernel.OpenProcess(0x1001, False, record["pid"])
        if not handle:
            if self.running("app"):
                raise RuntimeError("无法停止已登记的本机服务进程。")
            return
        try:
            if process_token(record["pid"]) == record["token"] and not kernel.TerminateProcess(handle, 0):
                raise RuntimeError("本机服务进程未能停止。")
        finally:
            kernel.CloseHandle(handle)
        until(lambda: not self.running("app"), 15, "服务仍在退出，请稍后重试。")
        print("Spring Boot 已停止。", flush=True)

    def stop(self):
        self.stop_app()
        database_process = self.running("db")
        if database_process:
            self.secrets = json.loads(self.secret_file.read_text(encoding="utf-8"))
            if not self.db_ready():
                raise RuntimeError("当前数据库身份或端口无法核对，已保留运行中的 MySQL。")
            # The Windows 8.4 server creates this per-PID event in --no-monitor mode.
            # Triggering it follows mysqld's normal close-connections and flush procedure.
            kernel = ctypes.WinDLL("kernel32", use_last_error=True)
            kernel.OpenEventW.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.LPCWSTR]
            kernel.OpenEventW.restype = wintypes.HANDLE
            kernel.SetEvent.argtypes = [wintypes.HANDLE]
            kernel.CloseHandle.argtypes = [wintypes.HANDLE]
            event = kernel.OpenEventW(0x0002, False, "MYSQLShutdown" + str(database_process["pid"]))
            if not event:
                raise RuntimeError("无法取得该 MySQL 实例的正常关闭句柄。")
            try:
                if database_process != self.running("db") or not kernel.SetEvent(event):
                    raise RuntimeError("数据库进程已变更或未接受关闭请求。")
            finally:
                kernel.CloseHandle(event)
            until(lambda: not self.running("db"), 30, "MySQL 仍在退出，请稍后重试。")
            print("项目 MySQL 已停止。", flush=True)

    def status(self):
        self.secrets = json.loads(self.secret_file.read_text(encoding="utf-8")) if self.secret_file.exists() else None
        db_ok = bool(self.running("db") and self.secrets and self.db_ready())
        app_ok = bool(self.running("app") and self.app_ready())
        print(f"MySQL {self.db_port} {'已连接' if db_ok else '未就绪'}")
        print(f"Spring Boot {self.port} {'已连接' if app_ok else '未就绪'}")
        return app_ok and db_ok


def main():
    parser = argparse.ArgumentParser(description="启动或管理储物柜本机服务")
    parser.add_argument("action", choices=["start","db","status","stop"], nargs="?", default="start")
    parser.add_argument("--data-root", type=Path, default=PROJECT / ".local", help="使用独立的数据目录")
    parser.add_argument("--db-port", type=int, default=33391)
    parser.add_argument("--port", type=int, default=8791)
    parser.add_argument("--open", action="store_true", help="启动成功后打开用户端")
    args = parser.parse_args()
    if os.name != "nt":
        parser.error("此本机启动器适用于 Windows")
    if not all(1 <= n <= 65535 for n in (args.db_port, args.port)) or args.db_port == args.port:
        parser.error("请指定两个不同的有效端口")
    runtime = Runtime(args)
    with launcher_lock(runtime.root):
        if args.action == "db":
            runtime.start_db()
        elif args.action == "stop":
            runtime.stop()
        elif args.action == "status":
            return 0 if runtime.status() else 1
        else:
            runtime.start()
            if args.open:
                webbrowser.open(f"http://127.0.0.1:{args.port}/")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as exc:
        print("运行失败：" + str(exc), file=sys.stderr)
        sys.exit(1)
