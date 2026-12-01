"""Run the channel-state integration tests on the project's dedicated local QA MySQL."""
import argparse
import configparser
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import local_run


def main():
    config = argparse.Namespace(data_root=ROOT / ".local/channel-test", db_port=33393, port=8793)
    runner = local_run.Runtime(config)
    with local_run.launcher_lock(runner.root):
        runner.start_db()
        try:
            return test(runner)
        finally:
            runner.stop()


def test(runner):
    env = runner.java_env()
    metadata=configparser.ConfigParser()
    metadata.read(runner.datadir / "auto.cnf",encoding="ascii")
    env.update(LOCKER_PAYMENT_TEST="1", LOCKER_TEST_DB_ID=metadata["auto"]["server-uuid"],
               LOCKER_TEST_DB_URL="jdbc:mysql://127.0.0.1:33393/locker_portal?connectionTimeZone=UTC",
               LOCKER_DB_PASSWORD=runner.secrets["app"], LOCKER_JWT_SECRET=runner.secrets["jwt"],
               LOCKER_ADMIN_PASSWORD=runner.secrets["admin"])
    return subprocess.call([shutil.which("mvn.cmd") or "mvn", "-B", "-ntp", "-Dtest=PaymentFlowTest", "test"],
                           cwd=ROOT / "backend", env=env)


if __name__ == "__main__":
    raise SystemExit(main())
