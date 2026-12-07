"""Local TCP entry for the Windows acceptance client to reach the emulator's WireGuard IP."""
import os
import socket
import subprocess
import sys
import threading
from pathlib import Path

def pump(src,dst):
    try:
        while block:=os.read(src,65536):
            dst.write(block)
            dst.flush()
    except (OSError,BrokenPipeError):
        pass
    finally:
        dst.close()

if os.name=="nt":
    path=Path(__file__).resolve()
    linux="/mnt/"+path.drive[0].lower()+path.as_posix()[2:]
    def serve(conn):
        with conn,subprocess.Popen(["wsl","-d","Ubuntu-22.04","-u","root","--","ip","netns","exec","rdverify020",
                                    "python3","-u",linux],stdin=subprocess.PIPE,stdout=subprocess.PIPE) as child:
            def send():
                try:
                    while data:=conn.recv(65536):
                        child.stdin.write(data)
                        child.stdin.flush()
                finally:child.stdin.close()
            threading.Thread(target=send,daemon=True).start()
            while data:=os.read(child.stdout.fileno(),65536):
                conn.sendall(data)
    with socket.socket() as server:
        server.bind(("127.0.0.1",53427));server.listen()
        while True:
            conn,_=server.accept()
            threading.Thread(target=serve,args=(conn,),daemon=True).start()
else:
    with socket.create_connection(("10.203.17.4",53317)) as conn:
        threading.Thread(target=pump,args=(sys.stdin.fileno(),conn.makefile("wb")),daemon=True).start()
        while data:=conn.recv(65536):
            sys.stdout.buffer.write(data)
            sys.stdout.buffer.flush()
