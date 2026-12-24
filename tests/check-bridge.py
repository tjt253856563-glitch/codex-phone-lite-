"""Linux host tests for the Termux supervisor's framing and process lifecycle."""
import importlib.util
import json
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from unittest.mock import patch

path = Path(__file__).resolve().parents[1] / "assets/bridge.py"
spec = importlib.util.spec_from_file_location("phone_bridge", path)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

ECHO = """
import json, sys
for line in sys.stdin:
    request = json.loads(line)
    if request.get("method") == "exit":
        sys.exit(7)
    print(json.dumps({"id": request.get("id"), "result": {}}), flush=True)
"""


class BridgeTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        (self.root / "etc").mkdir()

    def test_dns_replaces_validated_payload_and_keeps_previous_server_on_empty_refresh(self):
        bridge.configure_dns(self.root, ["192.168.1.1", "fake\nnameserver 0.0.0.0", "2001:db8::1"])
        expected = "nameserver 192.168.1.1\nnameserver 2001:db8::1\noptions timeout:2 attempts:2\n"
        self.assertEqual((self.root / "etc/resolv.conf").read_text(), expected)
        bridge.configure_dns(self.root, [])
        self.assertEqual((self.root / "etc/resolv.conf").read_text(), expected)
        bridge.configure_dns(self.root, ["10.0.0.53"])
        self.assertIn("nameserver 10.0.0.53", (self.root / "etc/resolv.conf").read_text())

    def test_reconnect_repeats_unacknowledged_frame_but_never_repeats_worker_command(self):
        with socket.create_server(("127.0.0.1", 0)) as listener:
            listener.settimeout(6)
            wire = bridge.ControllerWire(str(listener.getsockname()[1]), "a" * 64)
            worker, relay = socket.socketpair()
            self.addCleanup(worker.close)
            self.addCleanup(relay.close)
            self.addCleanup(wire.close)
            worker.settimeout(6)
            faults = []

            def start_wire():
                try:
                    connection, reader, _ = wire.connect()
                    wire.relay(connection, reader, relay)
                except Exception as error:
                    faults.append(error)

            def accept(reply):
                peer, _ = listener.accept()
                peer.settimeout(5)
                reader = peer.makefile("rb")
                hello = wire.read(reader)
                nonce = hello["nonce"]
                self.assertEqual(hello["proof"], wire.proof("client", nonce))
                peer.sendall(bridge.frame({"proof": wire.proof("server", nonce), "setup": {"type": reply}}))
                return peer, reader

            child = threading.Thread(target=start_wire, daemon=True)
            child.start()
            command = {"rpc": {"id": 23, "method": "turn/start"}}
            message = {"event": "proof-of-work"}
            worker.sendall(bridge.frame(message))
            first, first_reader = accept("start")
            with first, first_reader:
                original = wire.read(first_reader)
                self.assertEqual(original["payload"], message)
                first.sendall(bridge.frame({"ack": 0, "seq": 1, "payload": command}))
                poll = wire.read(first_reader)
                self.assertEqual(poll["ack"], 1)
                self.assertEqual(poll["seq"], original["seq"])
                first.shutdown(socket.SHUT_RDWR)
            second, second_reader = accept("resume")
            with second, second_reader, worker.makefile("rb") as worker_reader:
                retry = wire.read(second_reader)
                self.assertEqual(retry, poll)
                second.sendall(bridge.frame({"ack": 1, "seq": 1, "payload": command}))
                self.assertEqual(wire.read(worker_reader), command)
                self.assertEqual(wire.read(worker_reader), {"type": "ping"})
                worker.shutdown(socket.SHUT_WR)
                while True:
                    follow = wire.read(second_reader)
                    second.sendall(bridge.frame({"ack": 1}))
                    if follow.get("finished"):
                        break
                child.join(3)
                self.assertFalse(child.is_alive())
                self.assertEqual(faults, [])
                self.assertEqual(worker_reader.read(), b"")

    @unittest.skipUnless(sys.platform.startswith("linux"), "Abstract Unix sockets require Linux")
    def test_controller_prefers_unix_and_uses_loopback_when_unavailable(self):
        address = f"codex-phone-lite-{uuid.uuid4().hex}"
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as loopback:
            loopback.bind(("127.0.0.1", 0))
            loopback.listen()
            endpoint = f"unix:{address}:{loopback.getsockname()[1]}"
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as local:
                local.bind("\0" + address)
                local.listen()
                with bridge.connect_controller(endpoint) as client:
                    self.assertEqual(client.family, socket.AF_UNIX)
                    peer, _ = local.accept()
                    peer.close()
            with bridge.connect_controller(endpoint) as client:
                self.assertEqual(client.family, socket.AF_INET)
                peer, _ = loopback.accept()
                peer.close()

    def worker(self, script=ECHO, send_buffer=None):
        left, right = socket.socketpair()
        if send_buffer is not None:
            left.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, send_buffer)
        self.addCleanup(left.close)
        self.addCleanup(right.close)
        right.settimeout(4)
        stream = right.makefile("rb")
        self.addCleanup(stream.close)
        process = subprocess.Popen([sys.executable, "-u", "-c", script], stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                   start_new_session=True)
        self.addCleanup(process.stdin.close)
        self.addCleanup(process.stdout.close)
        self.addCleanup(bridge.stop, process)
        def run():
            try:
                bridge.loop(left, process, self.root)
            finally:
                bridge.stop(process)
        thread = threading.Thread(target=run, daemon=True)
        thread.start()
        self.assertEqual(json.loads(stream.readline()), {"event": "heartbeat"})
        return right, stream, process, thread

    def test_stdio_forwarding_then_lease_disconnect_stops_worker(self):
        controller, stream, process, thread = self.worker()
        controller.sendall(bridge.frame({"rpc": {"id": 12, "method": "initialize"}}))
        self.assertEqual(json.loads(stream.readline()), {"rpc": {"id": 12, "result": {}}})
        controller.shutdown(socket.SHUT_RDWR)
        thread.join(4)
        self.assertFalse(thread.is_alive())
        self.assertIsNotNone(process.poll())

    def test_dns_refresh_failure_preserves_resolver_and_rpc(self):
        bridge.configure_dns(self.root, ["192.0.2.1"])
        resolver = self.root / "etc/resolv.conf"
        previous = resolver.read_bytes()
        resolver.with_suffix(".new").mkdir()
        controller, stream, _, _ = self.worker()
        controller.sendall(bridge.frame({"type": "dns", "dns": ["192.0.2.2"]}))
        self.assertEqual(json.loads(stream.readline()), {"event": "dns_update_failed"})
        self.assertEqual(resolver.read_bytes(), previous)
        controller.sendall(bridge.frame({"rpc": {"id": 15, "method": "ping"}}))
        self.assertEqual(json.loads(stream.readline()), {"rpc": {"id": 15, "result": {}}})

    def test_process_crash_is_reported_without_stderr(self):
        controller, stream, process, thread = self.worker()
        controller.sendall(bridge.frame({"rpc": {"method": "exit"}}))
        self.assertEqual(json.loads(stream.readline()), {"event": "exited", "code": 7})
        thread.join(4)
        self.assertFalse(thread.is_alive())
        self.assertEqual(process.returncode, 7)

    def test_blocked_codex_stdin_does_not_starve_heartbeat_or_truncate_rpc(self):
        with patch.object(bridge, "HEARTBEAT_INTERVAL", 0.10):
            controller, stream, process, thread = self.worker("import time\ntime.sleep(1.8)\n" + ECHO)
            started = time.monotonic()
            controller.sendall(bridge.frame({"rpc": {"method": "initialize", "id": 93, "params": {"text": "文" * 150_000}}}))
            self.assertEqual(json.loads(stream.readline()), {"event": "heartbeat"})
            self.assertLess(time.monotonic() - started, 1.3)
            while True:
                reply = json.loads(stream.readline())
                if "rpc" in reply:
                    break
            self.assertEqual(reply, {"rpc": {"id": 93, "result": {}}})
            controller.shutdown(socket.SHUT_RDWR)
            thread.join(4)
            self.assertIsNotNone(process.poll())

    def test_expired_controller_lease_reports_reason_and_stops_worker(self):
        with patch.object(bridge, "CONTROL_TIMEOUT", 0.25):
            controller, stream, process, thread = self.worker()
            self.assertEqual(json.loads(stream.readline()), {"event": "control_timeout"})
            thread.join(4)
            self.assertIsNotNone(process.poll())

    def test_full_android_output_buffer_keeps_stop_responsive(self):
        script = "import sys\nfor line in sys.stdin:\n print('{\"result\":\"' + 'x' * 800_000 + '\"}', flush=True)\n"
        controller, stream, process, thread = self.worker(script, send_buffer=4096)
        controller.sendall(bridge.frame({"rpc": {"id": 5}}))
        pending = stream.peek(1)
        self.assertTrue(pending.startswith(b'{"rpc":'))
        # Leave the rest of the model reply unread and issue a control message.
        controller.sendall(bridge.frame({"type": "stop"}))
        thread.join(2)
        self.assertFalse(thread.is_alive(), "the outbound frame must not block Android control messages")
        self.assertIsNotNone(process.poll())


if __name__ == "__main__":
    unittest.main(verbosity=2)
