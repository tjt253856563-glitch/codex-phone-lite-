"""Termux-side supervisor for the pinned official Codex app-server."""
import errno
import fcntl
import hmac
import ipaddress
from collections import deque
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import selectors
import secrets
import signal
import socket
import subprocess
import sys
import threading
import time

FRAME_LIMIT = 2 * 1024 * 1024
CONTROL_TIMEOUT = 75
HEARTBEAT_INTERVAL = 4
OUTPUT_LIMIT = 6 * 1024 * 1024
CA_PATH = "/etc/phone-ca.pem"
TOKEN = re.compile(r"[a-f0-9]{64}")


def socket_failure(error):
    if error.errno in (errno.ECONNRESET, errno.EPIPE):
        return "PHONE_BRIDGE_SOCKET_RESET"
    if error.errno == errno.ECONNABORTED:
        return "PHONE_BRIDGE_SOCKET_ABORTED"
    return "PHONE_BRIDGE_SOCKET_IO"


def frame(value):
    return (json.dumps(value, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def configure_dns(root, addresses):
    validated = []
    for address in addresses[:4]:
        try:
            validated.append(str(ipaddress.ip_address(address)))
        except ValueError:
            continue
    path = root / "etc/resolv.conf"
    text = "".join("nameserver " + address + "\n" for address in validated)
    if not text:
        return
    staged = path.with_suffix(".new")
    staged.write_text(text + "options timeout:2 attempts:2\n", encoding="ascii")
    staged.replace(path)


def launch(base, runtime, config):
    root = runtime / "root"
    prefix = Path(os.environ["PREFIX"])
    port = config.get("mcp_port")
    token = config.get("mcp_secret", "")
    if not isinstance(port, int) or not 1024 <= port <= 65535 or not TOKEN.fullmatch(token):
        raise ValueError("invalid endpoint")
    state = base / "state"
    if state.is_symlink():
        raise ValueError("invalid state directory")
    state.mkdir(mode=0o700, exist_ok=True)
    state.chmod(0o700)
    for name in ("workspace", "home", "registry"):
        child = state / name
        if child.is_symlink():
            raise ValueError("invalid state directory")
        child.mkdir(mode=0o700, exist_ok=True)
        child.chmod(0o700)
    configure_dns(root, config.get("dns", []))
    certs = prefix / "etc/tls/cert.pem"
    if not certs.is_file():
        certs = prefix / "etc/tls/certs/ca-certificates.crt"
    if not certs.is_file():
        raise FileNotFoundError("CA bundle")
    # Isolate the CLI configuration and remove API keys, auth overrides and proxy variables
    # inherited from a customized Termux environment.
    env = {
        "HOME": "/lite/home",
        "CODEX_HOME": "/lite/registry",
        "PATH": "/usr/local/bin:/usr/bin:/bin",
        "LANG": "C.UTF-8",
        "TERM": "dumb",
        "NO_COLOR": "1",
        "SSL_CERT_FILE": CA_PATH,
        "CODEX_CA_CERTIFICATE": CA_PATH,
        "PHONE_MCP_TOKEN": token,
        "PROOT_NO_SECCOMP": "1",
        "PROOT_TMP_DIR": os.environ.get("TMPDIR", str(base)),
        "LD_LIBRARY_PATH": str(prefix / "lib"),
    }
    overrides = (
        'cli_auth_credentials_store="file"',
        'forced_login_method="chatgpt"',
        'chatgpt_base_url="https://chatgpt.com/backend-api/"',
        'approval_policy="never"',
        'sandbox_mode="read-only"',
        'web_search="disabled"',
        'check_for_update_on_startup=false',
        'analytics.enabled=false',
        'features.shell_tool=false',
        'features.unified_exec=false',
        'features.apps=false',
        'features.mcp_2026_07_28=false',
        'mcp_servers.phone.url="http://127.0.0.1:%d/mcp"' % port,
        'mcp_servers.phone.bearer_token_env_var="PHONE_MCP_TOKEN"',
        # The local MCP server enforces Android approval for each mutation and screenshot.
        'mcp_servers.phone.default_tools_approval_mode="approve"',
        # Present the small phone tool set on the initial model request, even with tool search enabled.
        'mcp_servers.phone.omit_tools_from=["deferred","code_mode"]',
        'mcp_servers.phone.startup_timeout_sec=12',
        'mcp_servers.phone.tool_timeout_sec=78',
        'mcp_servers.phone.required=true',
    )
    args = [
        str(prefix / "bin/proot"), "--kill-on-exit", "-r", str(root), "-w", "/lite/workspace",
        "-b", str(state) + ":/lite", "-b", str(certs) + ":" + CA_PATH,
        "-b", "/dev/null", "-b", "/dev/urandom", "-b", "/proc",
        "/usr/local/bin/codex", "app-server", "--listen", "stdio://",
    ]
    for setting in overrides:
        args.extend(("-c", setting))
    return subprocess.Popen(args, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, start_new_session=True, bufsize=0)


def stop(process):
    if process is None:
        return
    if process.stdin is not None:
        process.stdin.close()
    try:
        process.wait(timeout=1.5)
        return
    except subprocess.TimeoutExpired:
        pass
    try:
        os.killpg(process.pid, signal.SIGTERM)
    except ProcessLookupError:
        return
    try:
        process.wait(timeout=1)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        process.wait(timeout=2)


def loop(sock, process, root):
    control_deadline = time.monotonic() + CONTROL_TIMEOUT
    next_heartbeat = 0.0
    to_codex = bytearray()
    to_android = deque()
    output_bytes = 0
    exit_deadline = None
    sock.setblocking(False)
    os.set_blocking(process.stdin.fileno(), False)
    with selectors.DefaultSelector() as mux:
        mux.register(sock, selectors.EVENT_READ, data="control")
        mux.register(process.stdout, selectors.EVENT_READ, data="codex")
        buffers = {"control": bytearray(), "codex": bytearray()}

        def emit(value):
            nonlocal output_bytes
            payload = frame(value)
            if len(payload) > FRAME_LIMIT or output_bytes + len(payload) > OUTPUT_LIMIT:
                raise ValueError("controller output backlog")
            to_android.append(memoryview(payload))
            output_bytes += len(payload)
            mux.modify(sock, selectors.EVENT_READ | selectors.EVENT_WRITE, data="control")

        def exit_after(value):
            nonlocal exit_deadline
            emit(value)
            exit_deadline = time.monotonic() + 2

        while True:
            now = time.monotonic()
            if exit_deadline is not None and (not to_android or now >= exit_deadline):
                return
            if exit_deadline is None and now > control_deadline:
                exit_after({"event": "control_timeout"})
            if exit_deadline is None and now >= next_heartbeat:
                emit({"event": "heartbeat"})
                next_heartbeat = now + HEARTBEAT_INTERVAL
            for key, events in mux.select(0.5 if exit_deadline is not None else min(0.5, max(0.0, next_heartbeat - now))):
                origin = key.data
                if origin == "control" and events & selectors.EVENT_WRITE:
                    pending = to_android[0]
                    try:
                        sent = sock.send(pending)
                    except BlockingIOError:
                        sent = 0
                    output_bytes -= sent
                    if sent == len(pending):
                        to_android.popleft()
                    elif sent:
                        to_android[0] = pending[sent:]
                    if not to_android:
                        mux.modify(sock, selectors.EVENT_READ, data="control")
                if not events & selectors.EVENT_READ and origin != "stdin":
                    continue
                if origin == "stdin":
                    try:
                        sent = os.write(key.fd, to_codex)
                    except BlockingIOError:
                        continue
                    except BrokenPipeError:
                        mux.unregister(process.stdin)
                        exit_after({"event": "stdin_closed"})
                        continue
                    del to_codex[:sent]
                    if not to_codex:
                        mux.unregister(process.stdin)
                    continue
                try:
                    part = sock.recv(16384) if origin == "control" else os.read(key.fd, 16384)
                except BlockingIOError:
                    continue
                if not part:
                    if origin == "codex":
                        mux.unregister(process.stdout)
                        try:
                            code = process.wait(timeout=0.25)
                        except subprocess.TimeoutExpired:
                            exit_after({"event": "stdout_closed"})
                        else:
                            exit_after({"event": "exited", "code": code})
                        continue
                    return "PHONE_BRIDGE_PEER_EOF"
                buffer = buffers[origin]
                buffer.extend(part)
                while True:
                    end = buffer.find(b"\n")
                    if end < 0:
                        if len(buffer) > FRAME_LIMIT:
                            raise ValueError("frame limit")
                        break
                    if end > FRAME_LIMIT:
                        raise ValueError("frame limit")
                    line = bytes(buffer[:end])
                    del buffer[:end + 1]
                    value = json.loads(line)
                    if not isinstance(value, dict):
                        raise ValueError("non-object message")
                    if origin == "codex":
                        emit({"rpc": value})
                        continue
                    control_deadline = time.monotonic() + CONTROL_TIMEOUT
                    if value.get("type") == "stop":
                        return
                    if value.get("type") == "dns":
                        try:
                            configure_dns(root, value.get("dns", []))
                        except OSError:
                            # Keep the last complete resolver file and the running app server.
                            emit({"event": "dns_update_failed"})
                    if "rpc" in value:
                        encoded = frame(value["rpc"])
                        if len(to_codex) + len(encoded) > FRAME_LIMIT:
                            exit_after({"event": "stdin_backlog"})
                            break
                        if not to_codex:
                            mux.register(process.stdin, selectors.EVENT_WRITE, data="stdin")
                        to_codex.extend(encoded)


def connect_controller(endpoint, prefer_standby=False):
    address = None
    if endpoint.startswith("unix:"):
        address, endpoint = endpoint[5:].rsplit(":", 1)
        if not re.fullmatch(r"codex-phone-lite-[a-f0-9]{32}", address):
            raise ValueError("invalid local endpoint")
    entries = endpoint.split(",")
    targets = [("127.0.0.1", int(entries[0]))]
    if len(entries) == 3 and entries[1] in ("v4", "v6"):
        targets.append(("::1" if entries[1] == "v6" else "127.0.0.1", int(entries[2])))
    elif len(entries) != 1:
        raise ValueError("invalid standby endpoint")
    if address and not prefer_standby:
        local = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            local.settimeout(0.45)
            local.connect("\0" + address)
            return local
        except OSError:
            local.close()
    if prefer_standby:
        targets.reverse()
    for target in targets:
        try:
            return socket.create_connection(target, timeout=1.2)
        except OSError as failure:
            last_error = failure
    raise last_error


class ControllerWire:
    """Carry one acknowledged frame per direction across replaceable local sockets."""

    def __init__(self, endpoint, secret):
        self.endpoint = endpoint
        self.secret = secret
        self.outgoing = 0
        self.incoming = 0
        self.pending = None
        self.stopped = threading.Event()
        self.active = None
        self.reason = None
        self.prefer_standby = False

    @staticmethod
    def read(stream, limit=FRAME_LIMIT):
        data = stream.readline(limit + 1)
        if not data:
            raise EOFError()
        if len(data) > limit or not data.endswith(b"\n"):
            raise ValueError("invalid controller frame")
        value = json.loads(data)
        if not isinstance(value, dict):
            raise ValueError("invalid controller message")
        return value

    def connect(self):
        sock = connect_controller(self.endpoint, self.prefer_standby)
        self.active = sock
        stream = None
        try:
            sock.settimeout(4)
            if sock.family in (socket.AF_INET, socket.AF_INET6):
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            nonce = secrets.token_hex(16)
            sock.sendall(frame({"nonce": nonce, "proof": self.proof("client", nonce)}))
            stream = sock.makefile("rb", buffering=16384)
            reply = self.read(stream, 8192)
            proof = reply.get("proof")
            start = reply.get("setup")
            if not isinstance(proof, str) or not hmac.compare_digest(proof, self.proof("server", nonce)):
                raise ValueError("controller authentication failed")
            if not isinstance(start, dict) or start.get("type") not in ("start", "resume"):
                raise ValueError("invalid start frame")
            if self.stopped.is_set():
                raise EOFError()
            return sock, stream, start
        except BaseException:
            if stream is not None:
                stream.close()
            sock.close()
            raise

    def proof(self, role, nonce):
        return hmac.digest(self.secret.encode("ascii"), f"phone-wire-v1:{role}:{nonce}".encode("ascii"), "sha256").hex()

    def exchange(self, sock, stream, pipe, finished):
        poll = {"type": "poll", "ack": self.incoming}
        if self.pending is not None:
            poll.update(seq=self.outgoing, payload=self.pending)
        elif finished:
            poll["finished"] = True
        sock.sendall(frame(poll))
        reply = self.read(stream)
        ack = reply.get("ack")
        if type(ack) != int or not 0 <= ack <= self.outgoing:
            raise ValueError("invalid acknowledgement")
        if ack == self.outgoing:
            self.pending = None
        if reply.get("stop") is True:
            if not finished:
                pipe.sendall(frame({"type": "stop"}))
            return "done"
        sequence = reply.get("seq", 0)
        payload = reply.get("payload")
        if type(sequence) != int or not 0 <= sequence <= self.incoming + 1 or (payload is None) != (sequence == 0):
            raise ValueError("invalid controller sequence")
        if sequence > self.incoming and not finished:
            # The local socketpair survives transport loss. Commit a sequence only after
            # the complete frame is in that pipe; repeat polls never re-apply it.
            try:
                pipe.sendall(frame(payload))
            except OSError as error:
                raise ValueError("worker pipe ended during delivery") from error
            self.incoming = sequence
        if poll.get("finished", False):
            return "done"
        return "rotate" if reply.get("rotate") is True else None

    def relay(self, sock, stream, pipe):
        buffer = bytearray()
        finished = False
        last_reply = time.monotonic()
        next_ping = last_reply
        pipe.settimeout(4)
        try:
            with selectors.DefaultSelector() as selector:
                selector.register(pipe, selectors.EVENT_READ)
                while not self.stopped.is_set():
                    if self.pending is None and (buffer or not finished):
                        while b"\n" not in buffer and not finished and len(buffer) <= FRAME_LIMIT and selector.select(0):
                            data = pipe.recv(65536)
                            finished = not data
                            buffer.extend(data)
                        end = buffer.find(b"\n")
                        if end >= 0:
                            if end > FRAME_LIMIT - 160:
                                raise ValueError("worker frame limit")
                            self.pending = json.loads(buffer[:end])
                            del buffer[:end + 1]
                            self.outgoing += 1
                        elif len(buffer) > FRAME_LIMIT - 160 or (finished and buffer):
                            raise ValueError("worker frame limit")
                    if sock is None:
                        if time.monotonic() - last_reply > 15:
                            self.reason = self.reason or "PHONE_BRIDGE_PEER_EOF"
                            return
                        try:
                            sock, stream, _ = self.connect()
                        except (OSError, EOFError):
                            self.stopped.wait(0.25)
                            continue
                    try:
                        result = self.exchange(sock, stream, pipe, finished)
                        last_reply = time.monotonic()
                        if result == "done":
                            return
                        if not finished and last_reply >= next_ping:
                            try:
                                pipe.sendall(frame({"type": "ping"}))
                            except OSError as error:
                                raise ValueError("worker pipe ended during heartbeat") from error
                            next_ping = last_reply + HEARTBEAT_INTERVAL
                        if result == "rotate":
                            self.prefer_standby = not self.prefer_standby
                            stream.close()
                            sock.close()
                            sock, stream = None, None
                    except (OSError, EOFError) as error:
                        self.reason = socket_failure(error) if isinstance(error, OSError) else "PHONE_BRIDGE_PEER_EOF"
                        self.prefer_standby = not self.prefer_standby
                        stream.close()
                        sock.close()
                        sock, stream = None, None
        except (ValueError, UnicodeError):
            self.reason = "PHONE_BRIDGE_PROTOCOL_ERROR"
        except OSError as error:
            self.reason = socket_failure(error)
        finally:
            if stream is not None:
                stream.close()
            if sock is not None:
                sock.close()
            pipe.close()

    def close(self):
        self.stopped.set()
        if self.active is not None:
            try:
                self.active.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


def run():
    base, runtime = (Path(arg) for arg in sys.argv[1:3])
    endpoint, secret = sys.argv[3], os.environ.pop("PHONE_LINK_SECRET")
    process = None
    lock_file = None
    ready = False
    wire = ControllerWire(endpoint, secret)
    try:
        sock, stream, config = wire.connect()
        with sock, stream, ExitStack() as stack:
            if config.get("type") != "start":
                raise ValueError("missing start frame")
            ready = True
            bridge_side, wire_side = socket.socketpair()
            stack.enter_context(bridge_side)
            stack.enter_context(wire_side)
            transport = threading.Thread(target=wire.relay, args=(sock, stream, wire_side), daemon=True)
            transport.start()
            try:
                # A new worker must not resume a durable conversation while the previous
                # Codex process still holds its rollout open.
                lock_file = os.open(base / "worker.lock", os.O_CREAT | os.O_CLOEXEC | os.O_NOFOLLOW | os.O_RDWR, 0o600)
                deadline = time.monotonic() + 22
                while True:
                    try:
                        fcntl.flock(lock_file, fcntl.LOCK_EX | fcntl.LOCK_NB)
                        break
                    except BlockingIOError:
                        if time.monotonic() >= deadline or not transport.is_alive():
                            raise TimeoutError("previous bridge still owns the worker")
                        time.sleep(0.15)
                process = launch(base, runtime, config)
            except (OSError, ValueError):
                bridge_side.sendall(frame({"event": "launch_error"}))
                return
            finally:
                if process is None:
                    bridge_side.shutdown(socket.SHUT_WR)
                    transport.join(2)
            result = loop(bridge_side, process, runtime / "root")
            bridge_side.shutdown(socket.SHUT_WR)
            transport.join(2)
            if result:
                print(wire.reason or result, flush=True)
                return 1
    except (OSError, EOFError) as error:
        if isinstance(error, EOFError):
            print("PHONE_BRIDGE_PEER_EOF", flush=True)
            return 1
        print(socket_failure(error) if ready else "PHONE_BRIDGE_CONNECT_IO", flush=True)
        return 1
    except (ValueError, UnicodeError, subprocess.SubprocessError):
        print("PHONE_BRIDGE_PROTOCOL_ERROR", flush=True)
        return 1
    finally:
        wire.close()
        try:
            stop(process)
        finally:
            if lock_file is not None:
                os.close(lock_file)


if __name__ == "__main__":
    sys.exit(run())
