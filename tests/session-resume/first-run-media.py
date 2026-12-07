"""Forward Sunshine's negotiated UDP media ports inside the isolated WireGuard test."""
import asyncio
import ctypes
import os
import socket

async def main():
    default=os.open("/proc/self/ns/net",os.O_RDONLY)
    test=os.open("/var/run/netns/rdverify020",os.O_RDONLY)
    def endpoint(ns,address):
        if ctypes.CDLL(None,use_errno=True).setns(ns,0)!=0:
            raise OSError(ctypes.get_errno(),"setns")
        udp=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
        udp.bind(address)
        udp.setblocking(False)
        return udp
    async def relay(port,target):
        loop=asyncio.get_running_loop()
        client=None
        front=endpoint(test,("10.203.17.2",port))
        back=endpoint(default,("0.0.0.0",0))
        class Ingress(asyncio.DatagramProtocol):
            def datagram_received(self,data,peer):
                nonlocal client
                if peer[0]=="10.203.17.4":
                    client=peer
                    upstream.sendto(data,("127.0.0.1",target))
        class Egress(asyncio.DatagramProtocol):
            def datagram_received(self,data,peer):
                if client and peer[0]=="127.0.0.1":
                    downstream.sendto(data,client)
        upstream,_=await loop.create_datagram_endpoint(Egress,sock=back)
        downstream,_=await loop.create_datagram_endpoint(Ingress,sock=front)
        await asyncio.Future()
    await asyncio.gather(*(relay(p,base+1000) for base in (47998,47999,48000,48002,48010)
                           for p in (base,base+1000)))

if __name__=="__main__":
    asyncio.run(main())
