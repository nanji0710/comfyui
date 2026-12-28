"""局域网 / Tailscale 入口的自签 TLS 证书生成与轮换。

同一台服务器的身份由私钥决定：证书因局域网 IP / Tailscale IP / tls_hosts 变化需要
重签时，复用已有私钥，只重新签发包含最新 SAN 的证书。客户端按公钥（SPKI）固定
服务器身份，因此局域网地址变化不会让 Tailscale 等其它线路的证书信任失效。
"""

from __future__ import annotations

import ipaddress
import os
import shutil
import subprocess
from typing import Any


def _read_file(path: str) -> bytes | None:
    try:
        with open(path, "rb") as handle:
            return handle.read()
    except OSError:
        return None


def _write_file(path: str, data: bytes, mode: int = 0o600) -> None:
    with open(path, "wb") as handle:
        handle.write(data)
    try:
        os.chmod(path, mode)
    except OSError:
        pass


def _load_existing_key(key_path: str, serialization: Any) -> Any | None:
    data = _read_file(key_path)
    if not data:
        return None
    try:
        return serialization.load_pem_private_key(data, password=None)
    except Exception:  # noqa: BLE001 - 损坏/格式不兼容的私钥按不存在处理
        return None


def _openssl_key_valid(openssl: str, key_path: str) -> bool:
    if not os.path.isfile(key_path):
        return False
    try:
        result = subprocess.run(
            [openssl, "pkey", "-in", key_path, "-noout"],
            timeout=15,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.SubprocessError):
        return False
    return result.returncode == 0


def _write_with_cryptography(
    key_path: str,
    cert_tmp: str,
    key_tmp: str,
    dns: list[str],
    ips: list[str],
) -> bool:
    """用 cryptography 签发证书；返回是否新生成并写入了私钥。"""
    import datetime

    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.x509.oid import NameOID

    key = _load_existing_key(key_path, serialization)
    key_generated = key is None
    if key is None:
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    subject = issuer = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "ComfyUI Workbench")])
    now = datetime.datetime.now(datetime.timezone.utc)
    san: list[Any] = [x509.DNSName(item) for item in dns]
    for item in ips:
        try:
            san.append(x509.IPAddress(ipaddress.ip_address(item)))
        except ValueError:
            san.append(x509.DNSName(item))
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=3650))
        .add_extension(x509.SubjectAlternativeName(san), critical=False)
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )
    if key_generated:
        _write_file(
            key_tmp,
            key.private_bytes(
                encoding=serialization.Encoding.PEM,
                format=serialization.PrivateFormat.TraditionalOpenSSL,
                encryption_algorithm=serialization.NoEncryption(),
            ),
            0o600,
        )
    _write_file(cert_tmp, cert.public_bytes(serialization.Encoding.PEM), 0o600)
    return key_generated


def _write_with_openssl(
    key_path: str,
    cert_tmp: str,
    key_tmp: str,
    dns: list[str],
    ips: list[str],
) -> bool:
    """无 cryptography 时的 openssl 命令行回退；返回是否新生成并写入了私钥。"""
    openssl = shutil.which("openssl") or r"C:\Program Files\Git\mingw64\bin\openssl.exe"
    reuse_key = _openssl_key_valid(openssl, key_path)
    names = [f"IP:{item}" for item in ips] + [f"DNS:{item}" for item in dns]
    command = [openssl, "req", "-x509"]
    if reuse_key:
        command += ["-new", "-key", key_path]
    else:
        command += ["-newkey", "rsa:2048", "-nodes", "-keyout", key_tmp]
    command += [
        "-out", cert_tmp, "-days", "3650",
        "-subj", "/CN=ComfyUI Workbench",
        "-addext", "subjectAltName=" + ",".join(names),
    ]
    subprocess.run(
        command,
        check=True,
        timeout=30,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
    )
    return not reuse_key


def generate_self_signed_certificate(
    cert_path: str,
    key_path: str,
    dns: list[str],
    ips: list[str],
) -> None:
    os.makedirs(os.path.dirname(cert_path) or ".", exist_ok=True)
    os.makedirs(os.path.dirname(key_path) or ".", exist_ok=True)
    cert_tmp = cert_path + ".tmp"
    key_tmp = key_path + ".tmp"
    try:
        try:
            key_generated = _write_with_cryptography(key_path, cert_tmp, key_tmp, dns, ips)
        except ImportError:
            key_generated = _write_with_openssl(key_path, cert_tmp, key_tmp, dns, ips)
        if key_generated:
            os.replace(key_tmp, key_path)
            try:
                os.chmod(key_path, 0o600)
            except OSError:
                pass
        os.replace(cert_tmp, cert_path)
        try:
            os.chmod(cert_path, 0o600)
        except OSError:
            pass
    finally:
        for leftover in (cert_tmp, key_tmp):
            try:
                if os.path.exists(leftover):
                    os.remove(leftover)
            except OSError:
                pass
