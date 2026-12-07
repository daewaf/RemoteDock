"""Forward the emulator's loopback UDP port to the private WSL test WireGuard socket."""
import os
import socket
import struct
import subprocess
import sys
import threading
from pathlib import Path

if os.name == "nt":
    udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    udp.bind(("127.0.0.1",51792))
    path = Path(__file__).resolve()
    linux = "/mnt/"+path.drive[0].lower()+path.as_posix()[2:]
    child = subprocess.Popen(["wsl","-d","Ubuntu-22.04","-u","root","--","python3","-u",linux],
                             stdin=subprocess.PIPE,stdout=subprocess.PIPE)
    reader,writer=child.stdout,child.stdin
    peer=None
else:
    udp=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
    # WSL mirrored networking routes 127.0.0.1 back to Windows. Use a WSL-only
    # loopback address so the datagrams cannot return to the Windows forwarder.
    udp.bind(("10.203.19.1",0))
    peer=("10.203.19.1",51792)
    reader,writer=sys.stdin.buffer,sys.stdout.buffer

def from_udp():
    global peer
    while True:
        data,address=udp.recvfrom(65535)
        if os.name=="nt":peer=address
        if address==peer:
            writer.write(struct.pack("!H",len(data))+data)
            writer.flush()

threading.Thread(target=from_udp,daemon=True).start()
while header:=reader.read(2):
    count=struct.unpack("!H",header)[0]
    data=reader.read(count)
    if len(data)!=count:break
    if peer:udp.sendto(data,peer)
