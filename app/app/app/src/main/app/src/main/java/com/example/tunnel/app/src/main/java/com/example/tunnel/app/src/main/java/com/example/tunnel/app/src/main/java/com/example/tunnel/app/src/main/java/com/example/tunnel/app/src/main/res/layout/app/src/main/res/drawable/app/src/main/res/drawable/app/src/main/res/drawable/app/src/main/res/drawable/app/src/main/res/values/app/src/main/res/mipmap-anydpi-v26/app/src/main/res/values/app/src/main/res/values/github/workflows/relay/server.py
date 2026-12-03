#!/usr/bin/env python3
# Relay UDP para el tunel. Ejecutar como root en un VPS Linux.
#   sudo python3 server.py
import fcntl
import os
import select
import socket
import struct
import subprocess
import sys

TUN = "tun0"
TUN_IP = "10.0.0.1"
CLIENT_IP = "10.0.0.2"
PORT = int(os.environ.get("PORT", "51820"))

def sh(cmd):
    subprocess.run(cmd, shell=True, check=False,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

iface = subprocess.check_output("ip route get 1.1.1.1", shell=True).decode().split()
iface = iface[iface.index("dev") + 1]

sh(f"ip tuntap add dev {TUN} mode tun")
sh(f"ip addr add {TUN_IP}/24 dev {TUN}")
sh(f"ip link set {TUN} up")
sh(f"ip route add {CLIENT_IP}/32 dev {TUN}")
sh("sysctl -w net.ipv4.ip_forward=1")
sh(f"iptables -t nat -A POSTROUTING -s 10.0.0.0/24 -o {iface} -j MASQUERADE")

TUNSETIFF = 0x400454ca
IFF_TUN = 0x0001
IFF_NO_PI = 0x1000

fd = os.open("/dev/net/tun", os.O_RDWR)
fcntl.ioctl(fd, TUNSETIFF, struct.pack("16sH", TUN.encode(), IFF_TUN | IFF_NO_PI))

sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(("0.0.0.0", PORT))
print(f"Relay escuchando en UDP {PORT}, interfaz {iface}")

client = None

while True:
    r, _, _ = select.select([fd, sock], [], [])
    if fd in r:
        pkt = os.read(fd, 65535)
        if client:
            sock.sendto(pkt, client)
    if sock in r:
        data, addr = sock.recvfrom(65535)
        client = addr
        os.write(fd, data)
