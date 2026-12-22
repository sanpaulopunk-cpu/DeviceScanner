"""Work with a disposable database and randomly assigned loopback port only."""
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(sys.argv[1]).resolve()))
from prime_server import Service

with tempfile.TemporaryDirectory() as temp:
    service=Service(Path(temp)/'temp.sqlite3',0)
    try:
        secret=secrets.token_urlsafe(24)
        service.setup(secret,secret)
        service.start()
        subprocess.run(['node',str(Path(__file__).with_name('verify.mjs')),service.store.origin],
                       check=True,env=dict(os.environ,TEST_ACCOUNT=secret),timeout=120)
    finally:
        service.close()
