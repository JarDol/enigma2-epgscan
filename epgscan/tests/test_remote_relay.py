import importlib.util
import os
import socket
import time
import unittest
from unittest.mock import patch


path = os.path.join(os.path.dirname(os.path.dirname(__file__)), "EPGScan", "remoterelay.py")
spec = importlib.util.spec_from_file_location("epgscan_remote_relay", path)
relay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(relay)


class RemoteRelayTests(unittest.TestCase):
	def tearDown(self):
		relay.stop_all()
		deadline = time.monotonic() + 3
		while relay._relays and time.monotonic() < deadline:
			time.sleep(0.01)
		self.assertFalse(relay._relays)

	def test_rejects_non_local_and_loopback_targets_and_other_ports(self):
		for address in ("127.0.0.1", "8.8.8.8", "169.254.1.2", "::1", "invalid"):
			with self.assertRaises(ValueError):
				relay.Relay(address, 6466, lambda _: None)
		with self.assertRaises(ValueError):
			relay.Relay("192.168.1.2", 22, lambda _: None)

	def test_relays_both_directions_only_after_secret(self):
		server = socket.socket()
		server.bind(("127.0.0.1", 0))
		server.listen(1)
		server.settimeout(3)
		self.addCleanup(server.close)
		target = server.getsockname()[1]
		with patch.object(relay, "PORTS", (target,)), patch.object(relay, "_client_ip", return_value="127.0.0.1"):
			info = relay.start("127.0.0.1", target, lambda _: None)
			with socket.create_connection(("127.0.0.1", info["port"]), timeout=3) as client:
				client.sendall((info["token"] + "\n").encode() + b"hello")
				with server.accept()[0] as upstream:
					upstream.settimeout(3)
					self.assertEqual(upstream.recv(5), b"hello")
					upstream.sendall(b"reply")
					self.assertEqual(client.recv(5), b"reply")

	def test_wrong_secret_never_connects_to_target(self):
		server = socket.socket()
		server.bind(("127.0.0.1", 0))
		server.listen(1)
		server.settimeout(0.3)
		self.addCleanup(server.close)
		target = server.getsockname()[1]
		with patch.object(relay, "PORTS", (target,)), patch.object(relay, "_client_ip", return_value="127.0.0.1"):
			info = relay.start("127.0.0.1", target, lambda _: None)
			with socket.create_connection(("127.0.0.1", info["port"]), timeout=3) as client:
				client.sendall(b"0" * 64 + b"\n")
				self.assertEqual(client.recv(1), b"")
			with self.assertRaises(socket.timeout):
				server.accept()

	def test_rejects_connection_from_a_different_address(self):
		with patch.object(relay, "CONNECT_TIMEOUT", 0.3):
			info = relay.start("192.168.1.2", 6466, lambda _: None)
			with socket.create_connection(("127.0.0.1", info["port"]), timeout=3) as client:
				client.sendall((info["token"] + "\n").encode())
				try:
					self.assertEqual(client.recv(1), b"")
				except ConnectionResetError:
					pass

	def test_limits_pending_relays_and_expires_unused(self):
		with patch.object(relay, "MAX_RELAYS", 1), patch.object(relay, "CONNECT_TIMEOUT", 0.2):
			relay.start("192.168.1.2", 6466, lambda _: None)
			with self.assertRaises(RuntimeError):
				relay.start("192.168.1.2", 6467, lambda _: None)
			deadline = time.monotonic() + 2
			while relay._relays and time.monotonic() < deadline:
				time.sleep(0.01)
			self.assertFalse(relay._relays)

	def test_stop_closes_open_connection(self):
		server = socket.socket()
		server.bind(("127.0.0.1", 0))
		server.listen(1)
		server.settimeout(3)
		self.addCleanup(server.close)
		target = server.getsockname()[1]
		with patch.object(relay, "PORTS", (target,)), patch.object(relay, "_client_ip", return_value="127.0.0.1"):
			info = relay.start("127.0.0.1", target, lambda _: None)
			with socket.create_connection(("127.0.0.1", info["port"]), timeout=3) as client:
				client.sendall((info["token"] + "\n").encode())
				with server.accept()[0] as upstream:
					relay.stop_all()
					self.assertEqual(upstream.recv(1), b"")


if __name__ == "__main__":
	unittest.main()
