#!/usr/bin/env python3
"""Downloads the vegeta 12.12.0 linux/amd64 binary into the current directory (loadgen pod)."""
import tarfile
import urllib.request

URL = "https://github.com/tsenart/vegeta/releases/download/v12.12.0/vegeta_12.12.0_linux_amd64.tar.gz"
urllib.request.urlretrieve(URL, "vegeta.tgz")
with tarfile.open("vegeta.tgz") as t:
    t.extract("vegeta", ".", filter="data")
