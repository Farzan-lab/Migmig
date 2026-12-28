#!/usr/bin/env python3
"""MigMig server tool. Needs only Python 3.8+ and openssl (Debian 11+/Ubuntu 20.04+).

  sudo python3 migmig.py install [--name S1] [--sni HOST] [--cdn-domain HOST] [--update-url URL ...]
  sudo python3 migmig.py show                 print the invite code for the app
  sudo python3 migmig.py add CODE             merge another server's invite code into this one
  sudo python3 migmig.py publish [--app-version N --app-url URL --notes TEXT]
                                              write update.mig (encrypted + signed)
  python3 migmig.py appkey                    create the Android signing key for GitHub
"""
import argparse, base64, gzip, hashlib, ipaddress, json, os, pwd, re, secrets
import socket, ssl, subprocess, sys, tempfile, time, urllib.request, uuid
from pathlib import Path

XRAY_VERSION = "v26.11.9"  # keep equal to the version in .github/workflows/build.yml
STATE = Path(os.environ.get("MIGMIG_STATE", "/etc/migmig"))
XRAY_CONF = Path(os.environ.get("MIGMIG_XRAY_CONF", "/usr/local/etc/xray"))
SNI_CANDIDATES = ["www.amd.com", "www.samsung.com", "www.cisco.com"]
PREFIX = "migmig1."
TOOL_VERSION = 3
XRAY_BIN = "/usr/local/bin/xray"


def run(*cmd, data=None, check=True):
    p = subprocess.run(cmd, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and p.returncode:
        sys.exit(f"Command failed: {' '.join(cmd[:3])} ...\n{p.stderr.decode(errors='replace')}")
    return p.stdout


def b64u(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def x25519():
    """Raw base64url pair, the format Xray uses."""
    pem = run("openssl", "genpkey", "-algorithm", "X25519")
    priv = run("openssl", "pkey", "-outform", "DER", data=pem)[-32:]
    pub = run("openssl", "pkey", "-pubout", "-outform", "DER", data=pem)[-32:]
    return b64u(priv), b64u(pub)


def write_private(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data if isinstance(data, bytes) else data.encode())
    os.chmod(path, 0o600)


def load_state():
    try:
        return json.loads((STATE / "state.json").read_text())
    except FileNotFoundError:
        sys.exit("Not installed yet. Run: sudo python3 migmig.py install")


def save_state(s):
    write_private(STATE / "state.json", json.dumps(s, indent=1, ensure_ascii=False))


# ---------- invite codes and updates ----------

def profile(s):
    return {"v": 1, "rev": s["rev"], "routes": s["routes"], "direct": s.get("direct", []),
            "update": {"urls": s["update_urls"], "pub": s["pub"], "key": s["key"]},
            "app": s.get("app")}


def encode(p):
    raw = json.dumps(p, separators=(",", ":"), ensure_ascii=False).encode()
    return PREFIX + b64u(gzip.compress(raw, 9, mtime=0))


def decode(code):
    code = "".join(code.split())
    if not code.startswith(PREFIX):
        sys.exit("This is not a MigMig invite code.")
    body = code[len(PREFIX):]
    try:
        p = json.loads(gzip.decompress(base64.urlsafe_b64decode(body + "=" * (-len(body) % 4))))
        assert p["v"] == 1 and p["routes"]
        return p
    except Exception:
        sys.exit("The invite code is incomplete or damaged. Copy it again.")


def seal(p, key_hex, priv_pem):
    """AES-256-CBC, then an ECDSA P-256 signature over iv + ciphertext."""
    iv = secrets.token_hex(16)
    raw = json.dumps(p, separators=(",", ":"), ensure_ascii=False).encode()
    data = base64.b64encode(run("openssl", "enc", "-aes-256-cbc", "-K", key_hex, "-iv", iv, data=raw)).decode()
    with tempfile.NamedTemporaryFile() as f:
        f.write(priv_pem.encode())
        f.flush()
        sig = run("openssl", "dgst", "-sha256", "-sign", f.name, data=f"migmig-update:{iv}.{data}".encode())
    return json.dumps({"iv": iv, "data": data, "sig": base64.b64encode(sig).decode()})


# ---------- install ----------

def tls_ok(host):
    """REALITY needs a target that speaks TLS 1.3 and HTTP/2."""
    try:
        ctx = ssl.create_default_context()
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.set_alpn_protocols(["h2"])
        with socket.create_connection((host, 443), 5) as c, ctx.wrap_socket(c, server_hostname=host) as t:
            return t.selected_alpn_protocol() == "h2"
    except OSError:
        return False


def public_ip():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as u:
        try:
            u.connect(("1.1.1.1", 53))
            ip = u.getsockname()[0]
            if ipaddress.ip_address(ip).is_global:
                return ip
        except OSError:
            pass
    try:
        return urllib.request.urlopen("https://api.ipify.org", timeout=8).read().decode().strip()
    except OSError:
        sys.exit("Could not find this server's public IP. Run again with --ip YOUR_IP")


def build(name, ip, sni, cdn):
    """Create secrets, the Xray server config and the matching client routes."""
    uid, hy_auth, obfs = str(uuid.uuid4()), secrets.token_urlsafe(24), secrets.token_urlsafe(18)
    priv, pub = x25519()
    sid = secrets.token_hex(8)
    path = "/" + secrets.token_urlsafe(9)
    XRAY_CONF.mkdir(parents=True, exist_ok=True)
    crt, key = XRAY_CONF / "migmig.crt", XRAY_CONF / "migmig.key"
    run("openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
        "-days", "3650", "-subj", f"/CN={cdn or sni}", "-addext", f"subjectAltName=DNS:{cdn or sni}",
        "-keyout", str(key), "-out", str(crt))
    pin = hashlib.sha256(run("openssl", "x509", "-in", str(crt), "-outform", "DER")).hexdigest()
    cert = [{"certificateFile": str(crt), "keyFile": str(key)}]
    mask = {"udp": [{"type": "salamander", "settings": {"password": obfs}}]}

    inbounds = [
        {"tag": "reality", "port": 443, "protocol": "vless",
         "settings": {"users": [{"id": uid, "flow": "xtls-rprx-vision"}], "decryption": "none"},
         "streamSettings": {"network": "raw", "security": "reality", "realitySettings": {
             "target": f"{sni}:443", "serverNames": [sni], "privateKey": priv, "shortIds": [sid]}}},
        {"tag": "hysteria", "port": 443, "protocol": "hysteria",
         "settings": {"version": 2, "users": [{"auth": hy_auth}]},
         "streamSettings": {"network": "hysteria", "security": "tls",
                            "hysteriaSettings": {"version": 2, "auth": hy_auth},
                            "tlsSettings": {"alpn": ["h3"], "certificates": cert}, "finalmask": mask}},
    ]
    routes = [
        {"id": f"{name}-reality", "name": f"{name} · اصلی", "outbound": {
            "protocol": "vless",
            "settings": {"address": ip, "port": 443, "id": uid, "encryption": "none", "flow": "xtls-rprx-vision"},
            "streamSettings": {"network": "raw", "security": "reality", "realitySettings": {
                "serverName": sni, "fingerprint": "chrome", "password": pub, "shortId": sid, "spiderX": "/"}}}},
        {"id": f"{name}-hysteria", "name": f"{name} · سریع", "outbound": {
            "protocol": "hysteria", "settings": {"version": 2, "address": ip, "port": 443},
            "streamSettings": {"network": "hysteria", "security": "tls",
                               "hysteriaSettings": {"version": 2, "auth": hy_auth},
                               "tlsSettings": {"serverName": cdn or sni, "alpn": ["h3"], "pinnedPeerCertSha256": pin},
                               "finalmask": mask}}},
    ]
    if cdn:
        # Cloudflare connects to the origin on the same port, SSL mode "Full".
        inbounds.append(
            {"tag": "cdn", "port": 8443, "protocol": "vless",
             "settings": {"users": [{"id": uid}], "decryption": "none"},
             "streamSettings": {"network": "xhttp", "security": "tls", "xhttpSettings": {"path": path},
                                "tlsSettings": {"alpn": ["h2", "http/1.1"], "certificates": cert}}})
        routes.append(
            {"id": f"{name}-cdn", "name": f"{name} · پشتیبان", "outbound": {
                "protocol": "vless",
                "settings": {"address": cdn, "port": 8443, "id": uid, "encryption": "none"},
                "streamSettings": {"network": "xhttp", "security": "tls",
                                   "xhttpSettings": {"host": cdn, "path": path, "mode": "auto"},
                                   "tlsSettings": {"serverName": cdn, "fingerprint": "chrome"}}}})
    server = {
        # No access log: the server keeps no record of what anyone visits.
        "log": {"access": "none", "loglevel": "error"},
        "inbounds": inbounds,
        "outbounds": [{"tag": "direct", "protocol": "freedom"}, {"tag": "block", "protocol": "blackhole"}],
        "routing": {"rules": [{"network": "tcp", "port": "25", "outboundTag": "block"}]},
    }
    write_private(XRAY_CONF / "config.json", json.dumps(server, indent=2))
    return routes


def new_state(routes, urls):
    pem = run("openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256").decode()
    pub = base64.b64encode(run("openssl", "pkey", "-pubout", "-outform", "DER", data=pem.encode())).decode()
    return {"rev": 1, "routes": routes, "update_urls": urls or [], "priv": pem, "pub": pub, "key": secrets.token_hex(32)}


def xray_installed():
    if not Path(XRAY_BIN).exists():
        return False
    return run(XRAY_BIN, "version", check=False).decode().startswith("Xray " + XRAY_VERSION.lstrip("v") + " ")


def service_group():
    """The installer has used 'nobody' and 'xray' as service users, so ask systemd which one it is."""
    user = run("systemctl", "show", "xray", "-p", "User", "--value").decode().strip()
    return pwd.getpwnam(user or "root").pw_gid


def check_running():
    """systemctl restart succeeds even if Xray stops a moment later, so look again."""
    time.sleep(3)
    active = run("systemctl", "is-active", "xray", check=False).decode().strip() == "active"
    ports = run("ss", "-Hlntu", "sport = :443", check=False).decode()
    if not active or "tcp" not in ports or "udp" not in ports:
        log = run("journalctl", "-u", "xray", "-n", "15", "--no-pager", "-o", "cat", check=False).decode()
        sys.exit("Xray did not start. Send these lines for help:\n" + log + ports)


def cmd_install(a):
    if (STATE / "state.json").exists() and not a.force:
        sys.exit("Already installed. Use 'show'. ('install --force' creates new keys and breaks old invite codes.)")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,20}", a.name):
        sys.exit("--name may contain only English letters, digits, - and _")
    if not a.render_only:
        if os.geteuid() != 0:
            sys.exit("Run with sudo.")
        print(f"MigMig tool {TOOL_VERSION}\n[1/4] Installing Xray ...")
    if not a.render_only and not xray_installed():
        with tempfile.NamedTemporaryFile(suffix=".sh") as f:
            f.write(urllib.request.urlopen(
                "https://github.com/XTLS/Xray-install/raw/main/install-release.sh", timeout=30).read())
            f.flush()
            subprocess.run(["bash", f.name, "install", "--version", XRAY_VERSION], check=True)
    print("[2/4] Choosing a cover site ...")
    sni = a.sni or next((h for h in SNI_CANDIDATES if tls_ok(h)), None)
    if not sni:
        sys.exit("No cover site is reachable. Choose one with --sni HOST")
    print("[3/4] Creating keys and config ...")
    routes = build(a.name, a.ip or public_ip(), sni, a.cdn_domain)
    save_state(new_state(routes, a.update_url))
    if a.render_only:
        return
    gid = service_group()
    os.chmod(XRAY_CONF, 0o755)
    for f in ("config.json", "migmig.key", "migmig.crt"):
        os.chown(XRAY_CONF / f, 0, gid)
        os.chmod(XRAY_CONF / f, 0o640)
    print("[4/4] Starting ...")
    Path("/etc/sysctl.d/90-migmig.conf").write_text(
        "net.core.default_qdisc=fq\nnet.ipv4.tcp_congestion_control=bbr\n"
        "net.core.rmem_max=16777216\nnet.core.wmem_max=16777216\n"
        # Large windows and no slow restart: faster over long distances.
        "net.ipv4.tcp_rmem=4096 131072 16777216\nnet.ipv4.tcp_wmem=4096 65536 16777216\n"
        "net.ipv4.tcp_slow_start_after_idle=0\nnet.ipv4.tcp_notsent_lowat=131072\n")
    run("sysctl", "--system", check=False)
    if b"Status: active" in (run("ufw", "status", check=False) if Path("/usr/sbin/ufw").exists() else b""):
        for port in ["443/tcp", "443/udp"] + (["8443/tcp"] if a.cdn_domain else []):
            run("ufw", "allow", port)
    run(XRAY_BIN, "run", "-test", "-config", str(XRAY_CONF / "config.json"))
    run("systemctl", "enable", "xray")
    run("systemctl", "restart", "xray")
    check_running()
    print("\nServer is running: OK\nIf your provider has its own firewall panel, open 443 TCP and 443 UDP there"
          + (" and 8443 TCP." if a.cdn_domain else "."))
    print("\nThe invite code is saved. To see it: python3 migmig.py show\n"
          "Treat it like a password. Do not paste it in public or in a support chat.")


def cmd_show(_):
    print("\nInvite code (treat it like a password):\n\n" + encode(profile(load_state())) + "\n")


def cmd_add(a):
    s, other = load_state(), decode(a.code)
    ids = {r["id"] for r in other["routes"]}
    if any(r["id"] in ids for r in s["routes"]) and not a.replace:
        sys.exit("A server with the same name is already here. Install the other one with a different --name, "
                 "or use --replace.")
    s["routes"] = [r for r in s["routes"] if r["id"] not in ids] + other["routes"]
    s["rev"] += 1
    save_state(s)
    cmd_show(a)


def cmd_publish(a):
    s = load_state()
    if a.update_url:
        s["update_urls"] = a.update_url
    if a.app_version:
        if not (a.app_url or "").startswith("https://"):
            sys.exit("--app-version needs --app-url https://...")
        s["app"] = {"version": a.app_version, "url": a.app_url, "notes": a.notes}
    s["rev"] += 1
    save_state(s)
    write_private(Path(a.out), seal(profile(s), s["key"], s["priv"]))
    print(f"Wrote {a.out} (revision {s['rev']}). Upload it to:")
    print("\n".join(s["update_urls"]) or "  (no address yet: run again with --update-url URL, then send a new invite code)")


def cmd_appkey(a):
    out = Path(a.out)
    if out.exists():
        sys.exit(f"{out} already exists. Keep it: a new key cannot update installed apps.")
    pw = secrets.token_urlsafe(24)
    with tempfile.TemporaryDirectory() as d:
        run("openssl", "req", "-x509", "-newkey", "rsa:3072", "-nodes", "-days", "10950", "-subj", "/CN=MigMig",
            "-keyout", f"{d}/k", "-out", f"{d}/c")
        write_private(out, run("openssl", "pkcs12", "-export", "-name", "migmig", "-inkey", f"{d}/k", "-in", f"{d}/c",
                               "-passout", "stdin", data=(pw + "\n").encode()))
    print("Add these two secrets on GitHub (Settings > Secrets and variables > Actions):\n")
    print("KEYSTORE_PASSWORD\n" + pw + "\n\nKEYSTORE_BASE64\n" + base64.b64encode(out.read_bytes()).decode())
    print(f"\nKeep a private backup of {out} and the password. Without them you cannot update the app.")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("install")
    c.add_argument("--name", default="S1")
    c.add_argument("--ip")
    c.add_argument("--sni")
    c.add_argument("--cdn-domain")
    c.add_argument("--update-url", action="append")
    c.add_argument("--force", action="store_true")
    c.add_argument("--render-only", action="store_true", help=argparse.SUPPRESS)
    sub.add_parser("show")
    c = sub.add_parser("add")
    c.add_argument("code")
    c.add_argument("--replace", action="store_true")
    c = sub.add_parser("publish")
    c.add_argument("--update-url", action="append")
    c.add_argument("--app-version", type=int)
    c.add_argument("--app-url")
    c.add_argument("--notes", default="")
    c.add_argument("--out", default="update.mig")
    c = sub.add_parser("appkey")
    c.add_argument("--out", default="migmig.p12")
    a = p.parse_args()
    globals()["cmd_" + a.cmd](a)


if __name__ == "__main__":
    main()
