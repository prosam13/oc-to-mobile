import socket, sys
from concurrent.futures import ThreadPoolExecutor

def probe(ip):
    s = socket.socket()
    s.settimeout(0.6)
    try:
        s.connect((ip, 5555))
        return ip
    except Exception:
        return None
    finally:
        s.close()

ips = [f"192.168.31.{i}" for i in range(1, 255)]
with ThreadPoolExecutor(max_workers=128) as ex:
    found = [r for r in ex.map(probe, ips) if r]
print("open 5555:", found)
