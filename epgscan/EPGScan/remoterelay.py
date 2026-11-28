# -*- coding: utf-8 -*-
# SPDX-License-Identifier: GPL-2.0-or-later
"""Short-lived, end-to-end TLS relay back to the requesting Android device."""

import hmac
import ipaddress
import secrets
import select
import socket
import threading
import time

PORTS = (6466, 6467)
MAX_RELAYS = 4
CONNECT_TIMEOUT = 10
SESSION_TIMEOUT = 200
_lock = threading.Lock()
_relays = set()


def _client_ip(host):
	ip = ipaddress.ip_address(host)
	if ip.version != 4 or not ip.is_private or ip.is_loopback or ip.is_link_local:
		raise ValueError("Invalid relay client address")
	return str(ip)


class Relay:
	def __init__(self, host, port, logger):
		self.host = _client_ip(host)
		if port not in PORTS:
			raise ValueError("Invalid relay target port")
		self.port = port
		self.log = logger
		self.token = secrets.token_hex(32)
		self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
		try:
			self.listener.bind(("", 0))
			self.listener.listen(4)
			self.listener.settimeout(0.5)
		except OSError:
			self.listener.close()
			raise
		self.sockets = set()
		self.stopped = threading.Event()
		self.port_number = self.listener.getsockname()[1]

	def start(self):
		with _lock:
			if len(_relays) >= MAX_RELAYS:
				self.listener.close()
				raise RuntimeError("Too many remote relays")
			_relays.add(self)
		try:
			threading.Thread(target=self._run, daemon=True).start()
		except Exception:
			self.stop()
			with _lock:
				_relays.discard(self)
			raise
		return {"port": self.port_number, "token": self.token}

	def stop(self):
		self.stopped.set()
		with _lock:
			sockets = list(self.sockets)
		for sock in [self.listener] + sockets:
			try:
				sock.shutdown(socket.SHUT_RDWR)
			except OSError:
				pass
			sock.close()

	def _track(self, sock):
		with _lock:
			if self.stopped.is_set():
				sock.close()
				return False
			self.sockets.add(sock)
		return True

	def _run(self):
		client = None
		upstream = None
		try:
			deadline = time.monotonic() + CONNECT_TIMEOUT
			while not self.stopped.is_set() and time.monotonic() < deadline:
				try:
					client, address = self.listener.accept()
				except socket.timeout:
					continue
				if not self._track(client):
					return
				if address[0] != self.host:
					client.close()
					with _lock:
						self.sockets.discard(client)
					client = None
					continue
				client.settimeout(max(0.1, deadline - time.monotonic()))
				expected = (self.token + "\n").encode("ascii")
				received = bytearray()
				while len(received) < len(expected):
					remaining = deadline - time.monotonic()
					if remaining <= 0:
						raise socket.timeout("Relay authentication timed out")
					client.settimeout(remaining)
					part = client.recv(len(expected) - len(received))
					if not part:
						raise OSError("Relay authentication disconnected")
					received.extend(part)
				if not hmac.compare_digest(bytes(received), expected):
					raise OSError("Relay authentication failed")
				break
			if client is None or self.stopped.is_set():
				return
			self.listener.close()
			upstream = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
			if not self._track(upstream):
				return
			upstream.settimeout(CONNECT_TIMEOUT)
			upstream.connect((self.host, self.port))
			client.settimeout(CONNECT_TIMEOUT)
			upstream.settimeout(CONNECT_TIMEOUT)
			deadline = time.monotonic() + SESSION_TIMEOUT
			while not self.stopped.is_set() and time.monotonic() < deadline:
				ready, _, _ = select.select([client, upstream], [], [], 0.5)
				for source in ready:
					data = source.recv(65536)
					if not data:
						return
					(source is client and upstream or client).sendall(data)
		except (OSError, ValueError) as e:
			if not self.stopped.is_set():
				self.log("Android TV Remote relay: %s" % type(e).__name__)
		finally:
			self.stop()
			with _lock:
				_relays.discard(self)
				self.sockets.clear()


def start(host, port, logger):
	return Relay(host, port, logger).start()


def stop_all():
	with _lock:
		relays = list(_relays)
	for relay in relays:
		relay.stop()
