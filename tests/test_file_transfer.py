"""验证真正的 HTTP 数据传输和落盘逻辑，使用两个本地回环端点。"""
import base64
import hashlib
import http.client
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import zipfile
import uuid
from contextlib import ExitStack

PROJECT = Path(__file__).resolve().parents[1] / "windows"
APP = PROJECT / "bin/Release/net8.0/RemoteDock.exe"
BASE = "/api/localsend/v2/"
A, B = "127.0.0.1", "127.0.0.2"


def request(source, target, port, method, path, body=None, mime="application/json"):
    connection = http.client.HTTPConnection(target, port, source_address=(source, 0), timeout=5)
    try:
        connection.request(method, BASE + path, body, {"Content-Type": mime})
        response = connection.getresponse()
        return response.status, response.read()
    finally:
        connection.close()


def serve(stack, host, peer, inbox):
    with socket.socket() as ephemeral:
        ephemeral.bind((host, 0))
        port = ephemeral.getsockname()[1]
    proc = subprocess.Popen([APP, "receive", host, peer, inbox, str(port)])
    def cleanup():
        proc.terminate()
        proc.wait(timeout=10)
    stack.callback(cleanup)
    for _ in range(60):
        if proc.poll() is not None:
            raise RuntimeError("接收进程提前退出")
        try:
            if request(peer, host, port, "GET", "info")[0] == 200:
                return port
        except OSError:
            time.sleep(0.1)
    raise TimeoutError("接收进程启动超时")


def send(source, target, port, path):
    subprocess.run([APP, "send", source, target, path, str(port)], check=True, timeout=60)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_resume(port, inbox):
    payload = os.urandom(200000)
    transfer = uuid.uuid4().hex
    item = dict(id=transfer, fileName="续传.bin", size=len(payload),
                sha256=hashlib.sha256(payload).hexdigest(), fileType="application/octet-stream")
    def post(path, body=b""):
        return request(A, B, port, "POST", "resume/" + path, body)
    def status():
        code, data = post("start", json.dumps(item).encode())
        assert code == 200
        return json.loads(data)
    part = f"part?id={transfer}&offset="
    finish = f"finish?id={transfer}"
    assert status() == {"offset": 0, "done": False}
    assert post(part + "0", payload[:100000])[0] == 200
    assert post(part + "0", payload[:100000])[0] == 409
    # 下一个分块只送出一部分后断开 TCP，接收端应保留上一个完整分块。
    with socket.create_connection((B, port), source_address=(A, 0)) as conn:
        header = f"POST {BASE}resume/{part}100000 HTTP/1.1\r\nHost: {B}\r\nContent-Length: 100000\r\n\r\n"
        conn.sendall(header.encode() + payload[100000:112345])
    assert status()["offset"] == 100000
    assert post(finish)[0] == 409
    assert not (inbox / item["fileName"]).exists()
    assert post(part + "100000", payload[100000:])[0] == 200
    assert post(finish)[0] == 200
    assert post(finish)[0] == 200
    assert status() == {"offset": len(payload), "done": True}
    assert list(inbox.glob("续传*.bin")) == [inbox / item["fileName"]]
    assert (inbox / item["fileName"]).read_bytes() == payload


def main():
    subprocess.run(["dotnet", "build", PROJECT, "-c", "Release", "--nologo"], check=True)
    with tempfile.TemporaryDirectory() as scratch, ExitStack() as stack:
        work = Path(scratch)
        left, right = work / "甲", work / "乙"
        source = work / "示例"
        source.mkdir()
        port_a = serve(stack, A, B, left)
        port_b = serve(stack, B, A, right)
        (source / "示例.png").write_bytes(base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="))
        (source / "日志.txt").write_text("串口试验\n", encoding="utf-8")
        (source / "空文件").touch()
        with zipfile.ZipFile(source / "固件包.zip", "w") as archive:
            with archive.open("capture.bin", "w") as stream:
                for _ in range(64):
                    stream.write(os.urandom(1024 * 1024))
        for path in source.iterdir():
            send(A, B, port_b, path)
            send(B, A, port_a, right / path.name)
            assert digest(path) == digest(right / path.name) == digest(left / path.name)
        send(A, B, port_b, source / "日志.txt")
        assert (right / "日志 (1).txt").exists()
        assert request(B, B, port_b, "GET", "info")[0] == 403
        item = {"id": "x", "fileName": "异常.bin", "size": 3, "sha256": "0" * 64, "fileType":"application/octet-stream"}
        prepare = lambda: request(A, B, port_b, "POST", "prepare-upload", json.dumps({"files": {"x": item}}))
        status, reply = prepare()
        assert status == 200
        session = json.loads(reply)
        url = "upload?sessionId={}&fileId=x&token={}".format(session["sessionId"], session["files"]["x"])
        assert request(A, B, port_b, "POST", url, b"12", "application/octet-stream")[0] == 400
        assert request(A, B, port_b, "POST", url, b"123", "application/octet-stream")[0] == 422
        assert not (right / "异常.bin").exists() and not list(right.glob("*.part"))
        assert request(A, B, port_b, "POST", "cancel?sessionId=" + session["sessionId"], b"")[0] == 200
        assert request(A, B, port_b, "POST", url, b"123", "application/octet-stream")[0] == 403
        item["fileName"] = "../越界"
        assert prepare()[0] == 400
        check_resume(port_b, right)
        print("双向图片、文本、空文件、64 MiB ZIP 哈希校验通过；同名文件、来源限制、异常上传与取消检查通过。")


if __name__ == "__main__":
    main()
