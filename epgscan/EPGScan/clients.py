# -*- coding: utf-8 -*-
# SPDX-License-Identifier: GPL-2.0-or-later
# EPG Scan - serwer dla klientow streamingu (aplikacja E2Stream na Android TV / tablet / telefon)
#
# API (HTTP, siec lokalna, domyslnie port 8770; opcjonalny token: naglowek X-E2S-Token albo ?token=):
#   GET  /api/info                      - wersja wtyczki, wersja API, model dekodera
#   GET  /api/bouquets                  - bukiety TV [{name, ref}]
#   GET  /api/services?bRef=<ref>       - kanaly bukietu z rozwiazanymi alternatywami i PID-ami z lamedb
#   GET  /api/sync/state?id=<id>[&old=<id>] - dane wspolne + plik odbiornika (old: dawna nazwa pliku - przenoszona)
#   POST /api/sync/push?id=<id>         - zmiany odbiornika; serwer scala (nowszy wpis wygrywa) i dopisuje
#                                         brakujace klucze do czesci wspolnej (PMT: nowszy wygrywa)
#   GET  /api/sync/devices              - profile wszystkich odbiornikow (przenoszenie ustawien)
#
# Dane: /etc/enigma2/epgscan/clients/common.json, device-<id>.json

import json
import os
import re
import time

from enigma import eServiceReference, eServiceCenter

from .common import cfg, log, VERSION, E2
from .i18n import _

API = 1
DIR = os.path.join(E2, "epgscan", "clients")
COMMON = os.path.join(DIR, "common.json")

_server = None      # port nasluchu (twisted)
_mdns_error = ""
_lamedb = {"mtime": None, "pids": {}}

# indeksy pamieci podrecznej PID-ow w lamedb (eDVBService::cacheID)
C_VPID, C_APID, C_TPID, C_PCR, C_AC3, C_VTYPE = 0, 1, 2, 3, 4, 5
C_DDP, C_AAC, C_LATM = 0x0c, 0x0d, 0x0f


# ---------------------------------------------------------------- pomocnicze

def _now_ms():
	return int(time.time() * 1000)


def _load(path, default=None):
	try:
		with open(path, encoding="utf-8") as f:
			return json.load(f)
	except Exception:
		return default


def _save(path, data):
	tmp = path + ".tmp"
	try:
		if not os.path.isdir(DIR):
			os.makedirs(DIR)
		with open(tmp, "w", encoding="utf-8") as f:
			json.dump(data, f, ensure_ascii=False, indent=1)
		os.replace(tmp, path)
	except Exception as e:
		try:
			if os.path.exists(tmp):
				os.unlink(tmp)
		except OSError as cleanup_error:
			log("Klienci: nie mozna usunac %s: %s" % (tmp, cleanup_error))
		log("Klienci: zapis %s nieudany: %s" % (path, e))
		raise


def _safe_id(s):
	return re.sub(r"[^A-Za-z0-9_-]", "_", s or "")[:64]


def _dev_path(dev_id):
	return os.path.join(DIR, "device-%s.json" % _safe_id(dev_id))


def svc_key(sid, tsid, onid, ns):
	return "%x:%x:%x:%x" % (sid, tsid, onid, ns)


def ref_key(ref):
	"""Klucz SID:TSID:ONID:NS z referencji 1:0:T:SID:TSID:ONID:NS:..."""
	try:
		p = ref.split(":")
		return svc_key(int(p[3], 16), int(p[4], 16), int(p[5], 16), int(p[6], 16))
	except Exception:
		return None


# ---------------------------------------------------------------- PID-y z lamedb

def lamedb_pids():
	"""{svc_key: {cache_id: wartosc}} - zapamietane przez Enigma2 PID-y kazdego serwisu."""
	path = None
	for p in ("lamedb5", "lamedb"):
		if os.path.exists(os.path.join(E2, p)):
			path = os.path.join(E2, p)
			break
	if path is None:
		return {}
	try:
		mt = os.path.getmtime(path)
	except Exception:
		mt = None
	if mt == _lamedb["mtime"]:
		return _lamedb["pids"]
	pids = {}

	def parse_cache(sid, ns, tsid, onid, extra):
		cache = {}
		for part in extra.split(","):
			if part.startswith("c:") and len(part) >= 8:
				try:
					cache[int(part[2:4], 16)] = int(part[4:8], 16)
				except Exception:
					pass
		if cache:
			try:
				pids[svc_key(int(sid, 16), int(tsid, 16), int(onid, 16), int(ns, 16))] = cache
			except Exception:
				pass

	try:
		with open(path, encoding="utf-8", errors="ignore") as f:
			lines = f.read().splitlines()
		if path.endswith("lamedb5"):
			for line in lines:
				if line.startswith("s:"):
					head, _, rest = line[2:].partition(",")
					p = head.split(":")
					if len(p) >= 5:
						# rest: "nazwa",p:...,c:...
						extra = rest.rsplit('"', 1)[-1] if '"' in rest else rest
						parse_cache(p[0], p[1], p[2], p[3], extra)
		else:
			i = lines.index("services") + 1
			while i + 2 < len(lines) and lines[i] != "end":
				p = lines[i].split(":")
				if len(p) >= 5:
					parse_cache(p[0], p[1], p[2], p[3], lines[i + 2])
				i += 3
	except Exception as e:
		log("Klienci: blad odczytu %s: %s" % (path, e))
	_lamedb["mtime"] = mt
	_lamedb["pids"] = pids
	return pids


def pid_info(ref):
	"""PID-y serwisu w postaci dla klienta (lub None)."""
	k = ref_key(ref)
	c = lamedb_pids().get(k) if k else None
	if not c:
		return None
	out = {}
	if C_VPID in c:
		out["video"] = c[C_VPID]
		out["vtype"] = c.get(C_VTYPE, 0)
	if C_PCR in c:
		out["pcr"] = c[C_PCR]
	audio = []
	if C_APID in c:
		audio.append({"pid": c[C_APID], "type": "mpeg"})
	if C_AC3 in c:
		audio.append({"pid": c[C_AC3], "type": "ac3"})
	if C_DDP in c:
		audio.append({"pid": c[C_DDP], "type": "eac3"})
	if C_AAC in c:
		audio.append({"pid": c[C_AAC], "type": "aac"})
	if C_LATM in c:
		audio.append({"pid": c[C_LATM], "type": "latm"})
	if audio:
		out["audio"] = audio
	if C_TPID in c:
		out["teletext"] = c[C_TPID]
	return out or None


# ---------------------------------------------------------------- bukiety i kanaly

def _list(ref_str):
	ref = eServiceReference(ref_str)
	lst = eServiceCenter.getInstance().list(ref)
	return lst.getContent("SN", True) if lst else []


def bouquets():
	out = []
	for ref, name in _list('1:7:1:0:0:0:0:0:0:0:FROM BOUQUET "bouquets.tv" ORDER BY bouquet'):
		out.append({"name": name, "ref": ref})
	return out


def services(bref):
	out = []
	n = 0
	for ref, name in _list(bref):
		try:
			flags = int(ref.split(":")[1])
		except Exception:
			flags = 0
		if flags & 64 or (flags & 1 and not flags & 128):   # znacznik / podkatalog
			continue
		n += 1
		play = ref
		if flags & 128:   # alternatywy - pierwsza grajaca
			for r2, _n2 in _list(ref):
				try:
					f2 = int(r2.split(":")[1])
				except Exception:
					f2 = 0
				if not f2 & (64 | 128 | 1):
					play = r2
					break
		item = {"num": n, "name": name, "ref": ref, "play": play}
		pi = pid_info(play)
		if pi:
			item["pids"] = pi
		out.append(item)
	return out


# ---------------------------------------------------------------- synchronizacja

def _is_pmt(k):
	return k.startswith("pmts_")


def rename_device(dev_id, old_id):
	"""Nowa, czytelna nazwa pliku odbiornika (np. device-android-MIBOX4-F532.json zamiast device-<ANDROID_ID>.json):
	stary plik przenoszony raz, gdy nowego jeszcze nie ma. Zwraca True, gdy przeniesiono."""
	if not old_id or _safe_id(old_id) == _safe_id(dev_id):
		return False
	old, new = _dev_path(old_id), _dev_path(dev_id)
	if not os.path.exists(old) or os.path.exists(new):
		return False
	os.rename(old, new)
	log("E2Stream: profil %s -> %s" % (os.path.basename(old), os.path.basename(new)))
	return True


def state(dev_id, old_id=None):
	try:
		rename_device(dev_id, old_id)
	except Exception as e:
		log("E2Stream: zmiana nazwy profilu %s nieudana: %s" % (old_id, e))
	common = _load(COMMON, {"data": {}}) or {"data": {}}
	cd = common.get("data") or {}
	common["data"] = dict((k, v) for k, v in cd.items() if k not in DEVICE_ONLY)
	return {"common": common, "device": _load(_dev_path(dev_id))}


# ustawienia zalezne od urzadzenia (silnik, obraz, bufory, wyglad) - nie trafiaja do czesci wspolnej,
# nowy odbiornik dostaje dla nich wartosci domyslne aplikacji, a nie ustawienia innego telewizora
# ustawienia usuniete z E2Stream - znikaja z plikow odbiornikow i czesci wspolnej przy najblizszej synchronizacji
REMOVED = set(["exoFps"])

DEVICE_ONLY = set([
	"engine", "tunneling", "vlcDeint", "vlcHw", "vlcHwMode", "vlcChroma",
	"uiListFont", "uiListIcon", "uiEpgFont", "uiBannerFont", "uiBannerIcon",
	"bufferMs", "rebufferMs", "cushionSlow", "afrMode", "stallSec", "dropRestart", "watchdog",
	"showStats", "saveTs", "tsRingMb", "tsFtp", "preferAc3", "discoverySubnet",
])


def push(dev_id, body):
	"""Scala plik odbiornika (nowszy wpis wygrywa) i uzupelnia czesc wspolna."""
	from .channelparamsstore import _read_json, apply_to_devices
	dev = body.get("device") or {}
	data = (dev.get("data") or {})
	path = _dev_path(dev_id)
	cur = _read_json(path)
	cdata = cur.get("data", {})
	common = _read_json(COMMON)
	cd = common.get("data", {})
	if not isinstance(cdata, dict) or not isinstance(cd, dict):
		raise ValueError("Nieprawidlowa sekcja data w profilu lub common.json")
	if any(_is_pmt(k) for k in cdata):
		message, _conflicts = apply_to_devices({}, [os.path.basename(path)], mode="missing")
		log("Czyszczenie starych PMT: %s" % message)
		cur = _read_json(path)
		cdata = cur.get("data", {})
	for k, e in data.items():
		if _is_pmt(k):
			continue
		if not isinstance(e, dict):
			continue
		old = cdata.get(k)
		if old is None or int(e.get("t", 0)) >= int(old.get("t", 0)):
			cdata[k] = e
	for k in [k for k in cdata if k in REMOVED]:
		del cdata[k]
	cur["data"] = cdata
	cur["device"] = dev.get("device") or cur.get("device") or {}
	backup = cur["device"].get("backup")
	if isinstance(backup, dict):
		for k in [k for k in backup if k in REMOVED]:
			del backup[k]
	cur["device"]["seen"] = _now_ms()
	_save(path, cur)

	changed = False
	for k, e in list(data.items()) + list((body.get("common_add") or {}).items()):
		if not isinstance(e, dict):
			continue
		if k in DEVICE_ONLY or k in REMOVED:
			continue
		old = cd.get(k)
		if _is_pmt(k):
			if old is None or int(e.get("t", 0)) > int(old.get("t", 0)):
				cd[k] = e
				changed = True
		elif old is None:
			cd[k] = e      # domyslne dla nowych odbiornikow
			changed = True
	for k in [k for k in cd if k in DEVICE_ONLY or k in REMOVED]:      # sprzatanie po starszych wersjach
		del cd[k]
		changed = True
	if changed or "data" not in common:
		common["data"] = cd
		common["updated"] = _now_ms()
		_save(COMMON, common)
	return {"common": common, "device": cur}


def devices():
	out = []
	try:
		for n in sorted(os.listdir(DIR)):
			if n.startswith("device-") and n.endswith(".json"):
				d = _load(os.path.join(DIR, n))
				if d:
					d["file"] = n
					out.append(d)
	except Exception:
		pass
	return out


# ---------------------------------------------------------------- HTTP

UPLOAD_MAX = 100 * 1024 * 1024


def upload(dirname, name, data):
	"""Log albo zrzut TS z aplikacji E2Stream (zamiast FTP). Tylko pliki e2stream-*.log i stall-*.ts,
	tylko w katalogach na nosnikach (/media, /hdd) albo /tmp."""
	name = os.path.basename(name or "")
	if not re.match(r"^(e2stream-[A-Za-z0-9_.-]+\.log|stall-[A-Za-z0-9_.-]+\.ts)$", name):
		return {"error": "niedozwolona nazwa pliku"}
	d = os.path.normpath(dirname or "/media/hdd/e2stream")
	if not (d.startswith("/media/") or d.startswith("/hdd/") or d.startswith("/tmp/")) or ".." in d:
		return {"error": "niedozwolony katalog"}
	if len(data) > UPLOAD_MAX:
		return {"error": "plik za duzy"}
	if not os.path.isdir(d):
		os.makedirs(d)
	tmp = os.path.join(d, "." + name + ".tmp")
	with open(tmp, "wb") as f:
		f.write(data)
	os.rename(tmp, os.path.join(d, name))
	return {"ok": True, "path": os.path.join(d, name), "size": len(data)}


def stream_eit():
	"""Ustawienie Enigma2 'Include EIT in http streams' (config.streaming.stream_eit); None, gdy obraz go nie ma."""
	try:
		from Components.config import config
		return bool(config.streaming.stream_eit.value)
	except Exception:
		return None


def _resource():
	from twisted.web import resource

	class Api(resource.Resource):
		isLeaf = True

		def _json(self, request, obj, code=200):
			request.setResponseCode(code)
			request.setHeader(b"Content-Type", b"application/json; charset=utf-8")
			request.setHeader(b"Access-Control-Allow-Origin", b"*")
			return json.dumps(obj, ensure_ascii=False).encode("utf-8")

		def _arg(self, request, name):
			v = request.args.get(name.encode())
			return v[0].decode("utf-8", "ignore") if v else ""

		def _auth(self, request):
			tok = cfg.cli_token.value.strip()
			if not tok:
				return True
			h = request.getHeader(b"X-E2S-Token") or request.getHeader("X-E2S-Token")
			if isinstance(h, bytes):
				h = h.decode("utf-8", "ignore")
			return h == tok or self._arg(request, "token") == tok

		def render(self, request):
			path = request.path.decode("utf-8", "ignore").rstrip("/")
			try:
				if not self._auth(request):
					return self._json(request, {"error": "token"}, 401)
				if path == "/api/info":
					try:
						from Components.SystemInfo import BoxInfo
						model = BoxInfo.getItem("displaymodel") or BoxInfo.getItem("model")
					except Exception:
						model = ""
					features = ["services", "pids", "sync", "pack", "upload", "stream_eit", "rename_device"]
					if "-beta." in VERSION:
						features.append("android_remote_relay")
					return self._json(request, {"name": "EPG Scan", "version": VERSION, "api": API,
						"features": features, "model": model,
						"time": int(time.time()), "stream_eit": stream_eit()})
				if path == "/api/remote-relay" and request.method == b"POST" and "-beta." in VERSION:
					from .remoterelay import start as start_relay
					try:
						port = int(self._arg(request, "port"))
						return self._json(request, start_relay(request.getClientIP(), port, log))
					except (ValueError, RuntimeError) as e:
						return self._json(request, {"error": str(e)}, 400)
					except OSError as e:
						log("Android TV Remote relay: %s" % type(e).__name__)
						return self._json(request, {"error": "relay unavailable"}, 503)
				if path == "/api/bouquets":
					return self._json(request, {"bouquets": bouquets()})
				if path == "/api/services":
					return self._json(request, {"services": services(self._arg(request, "bRef"))})
				if path == "/api/sync/state":
					return self._json(request, state(self._arg(request, "id"), self._arg(request, "old")))
				if path == "/api/sync/push" and request.method == b"POST":
					body = json.loads(request.content.read().decode("utf-8") or "{}")
					return self._json(request, push(self._arg(request, "id"), body))
				if path == "/api/sync/devices":
					return self._json(request, {"devices": devices()})
				if path == "/api/upload" and request.method == b"POST":
					return self._json(request, upload(self._arg(request, "dir"), self._arg(request, "name"), request.content.read()))
				if path == "/api/pack/info":
					from .clientpack import info as pack_info, running as pack_running
					return self._json(request, dict(pack_info(), building=pack_running()))
				if path.startswith("/api/pack/"):
					from .clientpack import file_path
					fp = file_path(path[len("/api/pack/"):])
					if not fp:
						return self._json(request, {"error": "brak paczki"}, 404)
					with open(fp, "rb") as f:
						data = f.read()
					request.setHeader(b"Content-Type", b"application/octet-stream")
					request.setHeader(b"Content-Length", str(len(data)).encode())
					return data
				return self._json(request, {"error": "not found"}, 404)
			except Exception as e:
				log("Klienci: blad %s: %s" % (path, e))
				return self._json(request, {"error": str(e)}, 500)

	return Api()


def _listen():
	global _server, _mdns_error
	if not cfg.cli_api.value:
		return
	try:
		from twisted.internet import reactor
		from twisted.web.server import Site
		_server = reactor.listenTCP(int(cfg.cli_port.value), Site(_resource()))
		log("Serwer dla klientow (E2Stream): port %d" % int(cfg.cli_port.value))
		try:
			from .mdns import publish
			_mdns_error = ""
			status = publish(int(cfg.cli_port.value))
			log(status)
		except Exception as e:
			_mdns_error = str(e)
			log("mDNS: ogloszenie nieudane: %s" % e)
	except Exception as e:
		_server = None
		log("Serwer dla klientow: start nieudany: %s" % e)


def start():
	"""Uruchamia serwer (przy starcie Enigma2 i po zmianie ustawien) - po zwolnieniu poprzedniego portu."""
	def restart(_result=None):
		try:
			from .channelparamsstore import apply_to_devices, device_profiles
			if os.path.isdir(DIR):
				profiles = device_profiles()
				if profiles:
					message, _conflicts = apply_to_devices({}, profiles, mode="missing")
					if " Usunieto " in message:
						log("Czyszczenie starych PMT: %s" % message)
		except Exception as e:
			log("Czyszczenie starych PMT z profili nieudane: %s" % e)
		_listen()
	d = stop()
	if d is not None:
		d.addBoth(restart)
	else:
		restart()


def stop():
	global _server, _mdns_error
	from .remoterelay import stop_all
	stop_all()
	try:
		from .mdns import unpublish
		unpublish()
		_mdns_error = ""
	except Exception as e:
		_mdns_error = str(e)
		log("mDNS: wycofanie ogloszenia nieudane: %s" % e)
	d = None
	if _server is not None:
		try:
			d = _server.stopListening()
		except Exception:
			d = None
		_server = None
	return d


def summary():
	n = len([x for x in devices()])
	c = (_load(COMMON, {}) or {}).get("data") or {}
	pmt = len([k for k in c if _is_pmt(k)])
	if not cfg.cli_api.value:
		return _("wylaczony")
	from .mdns import status
	mdns_status = (_("mDNS: blad: %s") % _mdns_error) if _mdns_error else _(status())
	return _("port %d, odbiornikow: %d, PMT kanalow: %d; %s") % (int(cfg.cli_port.value), n, pmt, mdns_status)
