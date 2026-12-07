"""Pair only the loopback Sunshine test instance. Pin its generated certificate."""
import http.client
import json
import os
import re
import secrets
import ssl
import subprocess
import sys
import time
from base64 import b64encode
from pathlib import Path
from xml.etree import ElementTree


def main():
    directory = Path(sys.argv[1])
    cert = ssl.PEM_cert_to_DER_cert((directory / "cert.pem").read_text())
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    password_path = directory / "test-client-password"
    if not password_path.exists():
        password_path.write_text(secrets.token_urlsafe(32))
    password = password_path.read_text()
    headers = {"Content-Type": "application/json", "Origin": "https://localhost:48990",
               "Authorization": "Basic " + b64encode(("rd-acceptance:" + password).encode()).decode()}

    def request(method, path, body=None):
        conn = http.client.HTTPSConnection("127.0.0.1", 48990, context=context, timeout=8)
        try:
            conn.connect()
            if conn.sock.getpeercert(binary_form=True) != cert:
                raise ValueError("测试服务证书不匹配")
            conn.request(method, path, json.dumps(body) if body is not None else None, headers)
            response = conn.getresponse()
            data = response.read()
            if response.status >= 400:
                raise ValueError(f"测试服务返回 HTTP {response.status} {path}")
            return json.loads(data)
        finally:
            conn.close()

    if not (directory / "ui.json").exists():
        assert request("POST", "/api/password", {"newUsername":"rd-acceptance","newPassword":password,
                                                "confirmNewPassword":password})["status"]
        print("已设置独立测试主机的首次登录凭据", flush=True)
    if len(sys.argv)<3: return
    for _ in range(30):
        pending = request("GET","/api/pin").get("pairings", [])
        if len(pending) == 1:
            adb = [os.environ["ADB"],"-s","emulator-5580","shell"]
            subprocess.run(adb+["uiautomator","dump","/sdcard/rd-pin.xml"],check=True,capture_output=True)
            nodes = ElementTree.fromstring(subprocess.check_output(adb+["cat","/sdcard/rd-pin.xml"]))
            for node in nodes.iter("node"):
                pin = re.search(r"PIN 页面输入\s*(\d{4})", node.get("text",""))
                if pin:
                    assert request("POST","/api/pin",{"pairing_id":pending[0]["id"],"name":"RemoteDock-Test","pin":pin[1]})["status"]
                    print("独立 Sunshine 已接受平板显示的首次配对 PIN")
                    return
        time.sleep(1)
    raise RuntimeError("测试主机没有收到匹配的平板配对请求")


if __name__=="__main__":
    main()
