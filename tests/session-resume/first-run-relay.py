"""Temporary WSL WireGuard peer for the isolated emulator first-run test."""
import asyncio
from pathlib import Path
import os
import subprocess
import socket
import ctypes

ROOT = Path("/root/.cache/remotedock-first-run")
WG = ROOT / "usr/bin/wg"
IFACE = "rdverify020"
HOST = "10.203.17.2"
TABLET = "10.203.17.4"


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def prepare():
    os.umask(0o077)
    ROOT.mkdir(parents=True, exist_ok=True)
    os.chdir(ROOT)
    if not WG.exists():
        run("apt-get", "download", "wireguard-tools")
        run("dpkg-deb", "-x", next(ROOT.glob("wireguard-tools*.deb")), ROOT)
    for name in ["server", "tablet"]:
        key = ROOT / (name + ".key")
        if not key.exists():
            key.write_bytes(subprocess.check_output([WG, "genkey"]))
    def public(name):
        return subprocess.check_output([WG, "pubkey"], input=(ROOT / (name + ".key")).read_bytes()).decode().strip()
    run("ip", "link", "add", IFACE, "type", "wireguard")
    run("ip", "netns", "add", IFACE)
    run("ip", "link", "set", IFACE, "netns", IFACE)
    run("ip", "-n", IFACE, "addr", "add", HOST + "/32", "dev", IFACE)
    run("ip","netns","exec",IFACE,WG, "set", IFACE, "private-key", ROOT / "server.key", "listen-port", "51792",
        "peer", public("tablet"), "allowed-ips", TABLET + "/32")
    run("ip", "-n", IFACE, "link", "set", IFACE, "up")
    run("ip", "-n", IFACE, "route", "add", TABLET + "/32", "dev", IFACE)
    (ROOT / "tablet.conf").write_text(
        "[Interface]\nAddress = "+TABLET+"/32\nPrivateKey = "+(ROOT/"tablet.key").read_text().strip()+
        "\n[Peer]\nPublicKey = "+public("server")+"\nEndpoint = 10.0.2.2:51792\nAllowedIPs = "+HOST+"/32\nPersistentKeepalive = 5\n")


async def serve():
    parent=os.open("/proc/self/ns/net",os.O_RDONLY)
    test=os.open("/var/run/netns/"+IFACE,os.O_RDONLY)
    def enter(fd):
        if ctypes.CDLL(None,use_errno=True).setns(fd,0)!=0:
            raise OSError(ctypes.get_errno(),"setns")
    enter(test)
    async def bridge(reader, writer, port):
        try:
            if writer.get_extra_info("peername")[0] != TABLET:
                return
            enter(parent)
            try:
                upstream=socket.socket()
            finally:
                enter(test)
            upstream.setblocking(False)
            await asyncio.get_running_loop().sock_connect(upstream,("127.0.0.1",port))
            other, out = await asyncio.open_connection(sock=upstream)
            async def copy(src, dst):
                try:
                    while chunk := await src.read(65536):
                        dst.write(chunk)
                        await dst.drain()
                finally:
                    if dst.can_write_eof():
                        dst.write_eof()
            try:
                await asyncio.gather(copy(reader, out), copy(other, writer))
            finally:
                out.close()
        except (OSError, ConnectionError):
            pass
        finally:
            writer.close()
    listeners = []
    for incoming, target in [(47989,48989),(47984,48984),(48984,48984),(48010,49010),(49010,49010),(53317,53317)]:
        listeners.append(await asyncio.start_server(lambda r,w,p=target:bridge(r,w,p),HOST,incoming))
    print("isolated relay ready", flush=True)
    await asyncio.gather(*(server.serve_forever() for server in listeners))


if __name__ == "__main__":
    prepare()
    try:
        asyncio.run(serve())
    finally:
        run("ip", "netns", "delete", IFACE)
