"""Слайд Доска для Windows: принимает команды пульта и нажимает стрелки ← и →.

Программа ничего не показывает сама. Презентация открыта в другой программе
(PowerPoint, PDF, Google Slides и т. п.), а стрелки нажимаются в активном окне.
Протокол тот же, что у доски на Android (android/board):
  - пульт шлёт cmd:next / cmd:prev / cmd:hello через сервис ntfy;
  - доска отвечает state:<номер>;
  - напрямую по локальной сети: GET /api/cmd?code=КОД&c=next на порту 8765.
"""

import ctypes
import json
import os
import secrets
import socket
import sys
import threading
import time
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789"
CODE_LEN = 8
DEFAULT_SERVER = "https://ntfy.sh"
LAN_PORT = 8765
VK_LEFT = 0x25
VK_RIGHT = 0x27

# Цвета как в Android-приложении.
BG = "#0F172A"
TEXT = "#F1F5F9"
MUTED = "#94A3B8"
YELLOW = "#FACC15"
GREEN = "#4ADE80"
RED = "#F87171"


# ---------- Код и адреса ----------

def new_code():
    return "".join(secrets.choice(ALPHABET) for _ in range(CODE_LEN))


def normalize(text):
    return "".join(ch for ch in (text or "").upper() if ch.isascii() and ch.isalnum())


def is_valid(code):
    return len(code) == CODE_LEN and all(ch in ALPHABET for ch in code)


def display(code):
    return code[:4] + "-" + code[4:] if len(code) == CODE_LEN else code


def topic(code):
    return "slide-" + code.lower()


def pairing_text(code, lan_addresses):
    """Текст QR-кода: как у Android-доски, «slide:КОД» или «slide:КОД;lan=IP:порт»."""
    text = "slide:" + code
    if lan_addresses:
        text += ";lan=" + lan_addresses[0]
    return text


def lan_addresses():
    """Адреса этого компьютера в локальной сети (IP:порт). Частные 192.168.x.x идут первыми."""
    found = []
    try:
        infos = socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)
    except OSError:
        infos = []
    for info in infos:
        ip = info[4][0]
        if ip.startswith("127.") or ip.startswith("169.254.") or ip in found:
            continue
        found.append(ip)
    found.sort(key=lambda ip: 0 if ip.startswith("192.168.") else 1)
    return ["%s:%d" % (ip, LAN_PORT) for ip in found]


def config_dir():
    base = os.environ.get("APPDATA") or os.path.expanduser("~")
    return os.path.join(base, "SlideBoard")


def load_or_create_code(path=None):
    path = path or os.path.join(config_dir(), "code.txt")
    try:
        with open(path, encoding="utf-8") as f:
            code = normalize(f.read())
        if is_valid(code):
            return code
    except OSError:
        pass
    code = new_code()
    save_code(code, path)
    return code


def save_code(code, path=None):
    path = path or os.path.join(config_dir(), "code.txt")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(code)


# ---------- Нажатие стрелок (Windows, SendInput) ----------

class _KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", ctypes.c_ushort), ("wScan", ctypes.c_ushort),
                ("dwFlags", ctypes.c_ulong), ("time", ctypes.c_ulong),
                ("dwExtraInfo", ctypes.c_size_t)]


class _MOUSEINPUT(ctypes.Structure):
    _fields_ = [("dx", ctypes.c_long), ("dy", ctypes.c_long),
                ("mouseData", ctypes.c_ulong), ("dwFlags", ctypes.c_ulong),
                ("time", ctypes.c_ulong), ("dwExtraInfo", ctypes.c_size_t)]


class _HARDWAREINPUT(ctypes.Structure):
    _fields_ = [("uMsg", ctypes.c_ulong), ("wParamL", ctypes.c_ushort), ("wParamH", ctypes.c_ushort)]


class _INPUTUNION(ctypes.Union):
    _fields_ = [("ki", _KEYBDINPUT), ("mi", _MOUSEINPUT), ("hi", _HARDWAREINPUT)]


class _INPUT(ctypes.Structure):
    _fields_ = [("type", ctypes.c_ulong), ("u", _INPUTUNION)]


INPUT_KEYBOARD = 1
KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
_user32 = None


def windows_send_key(vk):
    """Нажимает и отпускает клавишу в активном окне. Стрелки — «расширенные» клавиши."""
    global _user32
    if _user32 is None:
        _user32 = ctypes.WinDLL("user32", use_last_error=True)
    extended = KEYEVENTF_EXTENDEDKEY if vk in (VK_LEFT, VK_RIGHT) else 0
    inputs = (_INPUT * 2)()
    inputs[0].type = INPUT_KEYBOARD
    inputs[0].u.ki = _KEYBDINPUT(vk, 0, extended, 0, 0)
    inputs[1].type = INPUT_KEYBOARD
    inputs[1].u.ki = _KEYBDINPUT(vk, 0, extended | KEYEVENTF_KEYUP, 0, 0)
    _user32.SendInput(2, ctypes.byref(inputs), ctypes.sizeof(_INPUT))


# ---------- Связь через ntfy ----------

def post_text(url, text, timeout=10):
    req = urllib.request.Request(url, data=text.encode("utf-8"), method="POST",
                                 headers={"Content-Type": "text/plain; charset=utf-8"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status // 100 != 2:
            raise OSError("HTTP %d" % resp.status)


def handle_sse_data(text, seen, board):
    try:
        obj = json.loads(text)
    except ValueError:
        return
    if not isinstance(obj, dict) or obj.get("event") != "message":
        return
    msg_id = obj.get("id", "")
    if msg_id in seen:
        return  # при переподключении ntfy присылает старые сообщения ещё раз
    seen.add(msg_id)
    if len(seen) > 500:
        seen.clear()
    board.on_relay_message(str(obj.get("message", "")))


def relay_loop(board, stop, base_url, reconnect_delay):
    since = int(time.time())
    seen = set()
    while not stop.is_set():
        try:
            req = urllib.request.Request("%s/sse?since=%d" % (base_url, since),
                                         headers={"Accept": "text/event-stream"})
            with urllib.request.urlopen(req, timeout=120) as resp:
                board.relay_ok = True
                for raw in resp:
                    if stop.is_set():
                        return
                    line = raw.decode("utf-8", "replace").strip()
                    if line.startswith("data:"):
                        handle_sse_data(line[5:].strip(), seen, board)
        except Exception:
            pass  # обрыв связи: переподключимся ниже
        board.relay_ok = False
        stop.wait(reconnect_delay)


# ---------- Локальная сеть (порт 8765) ----------

class LanHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        query = urllib.parse.parse_qs(url.query)
        code = query.get("code", [""])[0]
        if url.path == "/api/state":
            cmd = "state"
        elif url.path == "/api/cmd":
            cmd = query.get("c", [""])[0]
        else:
            self._send(404, {"error": "not found"})
            return
        result = self.server.board.lan_command(code, cmd)
        if result is None:
            self._send(403, {"error": "bad code"})
        else:
            self._send(200, result)

    def _send(self, status, obj):
        data = json.dumps(obj).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        # Программа без консоли: sys.stderr может отсутствовать, журнал не нужен.
        pass


def make_lan_server(board, host="0.0.0.0", port=LAN_PORT):
    httpd = ThreadingHTTPServer((host, port), LanHandler)
    httpd.board = board
    return httpd


# ---------- Доска ----------

class Board:
    def __init__(self, code, send_key, server=DEFAULT_SERVER, reconnect_delay=3.0):
        self.code = code
        self.send_key = send_key
        self.server = server.rstrip("/")
        self.reconnect_delay = reconnect_delay
        self.index = 0
        self.relay_ok = False
        self.lan_ok = False
        self.lan_error = ""
        self.last_event = "ждём команд с пульта"
        self._lock = threading.Lock()
        self._relay_stop = None
        self._httpd = None

    # Шаг презентации: стрелка в активное окно и номер слайда.
    def step(self, delta):
        with self._lock:
            self.index = max(0, self.index + delta)
            index = self.index
            self.last_event = "вперёд" if delta > 0 else "назад"
        self.send_key(VK_RIGHT if delta > 0 else VK_LEFT)
        return index

    def on_relay_message(self, msg):
        msg = msg.strip()
        if msg == "cmd:next":
            self.step(1)
            self.publish_state()
        elif msg == "cmd:prev":
            self.step(-1)
            self.publish_state()
        elif msg == "cmd:hello":
            self.publish_state()

    def lan_command(self, code, cmd):
        """Возвращает ответ или None, если код неверный."""
        if normalize(code) != self.code:
            return None
        if cmd == "next":
            self.step(1)
        elif cmd == "prev":
            self.step(-1)
        return {"index": self.index, "total": 0}

    def publish_state(self):
        msg = "state:%d" % self.index
        url = "%s/%s" % (self.server, topic(self.code))
        threading.Thread(target=self._publish, args=(url, msg), daemon=True).start()

    @staticmethod
    def _publish(url, msg):
        try:
            post_text(url, msg)
        except Exception:
            pass  # интернета может не быть; команды по локальной сети работают

    def start_relay(self):
        if self._relay_stop is not None:
            self._relay_stop.set()
        stop = threading.Event()
        self._relay_stop = stop
        base_url = "%s/%s" % (self.server, topic(self.code))
        threading.Thread(target=relay_loop, args=(self, stop, base_url, self.reconnect_delay),
                         daemon=True).start()

    def start_lan(self, port=LAN_PORT):
        try:
            httpd = make_lan_server(self, port=port)
        except OSError as e:
            self.lan_error = "порт %d занят или нет доступа: %s" % (port, e)
            return
        self._httpd = httpd
        self.lan_ok = True
        threading.Thread(target=httpd.serve_forever, daemon=True).start()

    def set_code(self, code):
        self.code = code
        self.index = 0
        self.start_relay()

    def stop(self):
        if self._relay_stop is not None:
            self._relay_stop.set()
        if self._httpd is not None:
            self._httpd.shutdown()
            self._httpd.server_close()
            self._httpd = None
            self.lan_ok = False


# ---------- Окно ----------

def make_qr_image(text, size=300):
    import qrcode
    qr = qrcode.QRCode(box_size=10, border=2)
    qr.add_data(text)
    qr.make(fit=True)
    return qr.make_image(fill_color="black", back_color="white").get_image().resize((size, size))


class BoardWindow:
    """Окно доски: QR для интернета всегда, QR для локальной сети по кнопке (как на Android)."""

    def __init__(self, board):
        import tkinter as tk
        from PIL import ImageTk

        self.tk = tk
        self.ImageTk = ImageTk
        self.board = board
        self._net_key = None
        self._photos = {}
        self._lan_text = ""
        self._lan_shown = False
        self._ticks = 0

        self.root = tk.Tk()
        self.root.title("Слайд Доска")
        self.root.configure(bg=BG)
        self.root.resizable(False, False)
        self.root.protocol("WM_DELETE_WINDOW", self.close)

        frame = tk.Frame(self.root, bg=BG, padx=24, pady=16)
        frame.pack()
        tk.Label(frame, text="Слайд Доска", font=("Segoe UI", 16, "bold"), fg=TEXT, bg=BG).pack()
        self.code_label = tk.Label(frame, text=display(board.code), font=("Consolas", 26, "bold"),
                                   fg=YELLOW, bg=BG)
        self.code_label.pack(pady=(2, 0))
        tk.Label(frame, text="Пульт: отсканируйте QR-код или введите код.\n"
                             "Потом кликните в окно презентации: стрелки уходят в активное окно.",
                 font=("Segoe UI", 10), fg=MUTED, bg=BG, justify="center").pack(pady=(6, 0))

        # Верхний QR: через интернет, только код.
        tk.Label(frame, text="QR для интернета", font=("Segoe UI", 10, "bold"), fg=TEXT, bg=BG).pack(pady=(10, 2))
        self.net_qr = tk.Label(frame, bg="white")
        self.net_qr.pack()

        # Нижний QR: локальная сеть, код и адрес. Показывается кнопкой.
        self.lan_frame = tk.Frame(frame, bg=BG)
        tk.Label(self.lan_frame, text="QR для локальной сети", font=("Segoe UI", 10, "bold"),
                 fg=TEXT, bg=BG).pack(pady=(10, 2))
        self.lan_qr = tk.Label(self.lan_frame, bg="white")
        self.lan_qr.pack()
        self.lan_hint = tk.Label(self.lan_frame, font=("Segoe UI", 10), fg=RED, bg=BG)
        self.lan_hint.pack()

        self.toggle_btn = tk.Button(frame, text="Показать QR для локальной сети", font=("Segoe UI", 10),
                                    command=self.toggle_lan)
        self.toggle_btn.pack(pady=(10, 0))

        self.status = tk.Label(frame, font=("Segoe UI", 11), fg=TEXT, bg=BG, justify="left")
        self.status.pack(pady=(10, 0), anchor="w")
        tk.Button(frame, text="Новый код", font=("Segoe UI", 10), command=self.new_code).pack(pady=(10, 0))

        self.refresh_qr()
        self.refresh()
        self.root.after(500, self.tick)

    def _set_qr(self, label, text):
        photo = self.ImageTk.PhotoImage(make_qr_image(text, 240))
        self._photos[label] = photo  # ссылку держим, иначе картинка исчезнет
        label.configure(image=photo)

    def refresh_qr(self):
        addrs = lan_addresses()
        self._lan_text = addrs[0] if addrs else ""
        key = (self.board.code, tuple(addrs))
        if key == self._net_key:
            return
        self._net_key = key
        self._set_qr(self.net_qr, pairing_text(self.board.code, []))
        if addrs:
            self._set_qr(self.lan_qr, pairing_text(self.board.code, addrs))
            self.lan_hint.configure(text="")
        else:
            self.lan_qr.configure(image="")
            self.lan_hint.configure(text="Локальной сети нет: подключите Wi-Fi или точку доступа")

    def toggle_lan(self):
        self._lan_shown = not self._lan_shown
        if self._lan_shown:
            self.lan_frame.pack(before=self.toggle_btn)
            self.toggle_btn.configure(text="Скрыть QR для локальной сети")
        else:
            self.lan_frame.pack_forget()
            self.toggle_btn.configure(text="Показать QR для локальной сети")

    def refresh(self):
        b = self.board
        self.code_label.configure(text=display(b.code))
        relay = "есть" if b.relay_ok else "нет"
        if not b.lan_ok:
            lan = b.lan_error or "не запущена"
        else:
            lan = self._lan_text or "сеть не найдена (подключите Wi-Fi или точку доступа)"
        lines = [
            "Интернет-связь: " + relay,
            "Локальная сеть: " + lan,
            "Слайд: %d" % (b.index + 1),
            "Последняя команда: " + b.last_event,
        ]
        self.status.configure(text="\n".join(lines))

    def tick(self):
        self._ticks += 1
        if self._ticks % 10 == 0:
            self.refresh_qr()
        self.refresh()
        self.root.after(500, self.tick)

    def new_code(self):
        code = new_code()
        save_code(code)
        self.board.set_code(code)
        self.code_label.configure(text=display(code))
        self.refresh_qr()

    def close(self):
        self.board.stop()
        self.root.destroy()

    def run(self):
        self.root.mainloop()


def log_error(exc):
    try:
        os.makedirs(config_dir(), exist_ok=True)
        with open(os.path.join(config_dir(), "error.log"), "a", encoding="utf-8") as f:
            f.write("%s\n" % exc)
    except OSError:
        pass


def main():
    if sys.platform == "win32":
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(1)  # чёткий текст при масштабе экрана
        except Exception:
            pass
    code = load_or_create_code()
    board = Board(code, send_key=windows_send_key)
    board.start_relay()
    board.start_lan()
    BoardWindow(board).run()


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # без консоли ошибку не увидеть: пишем в файл
        log_error(exc)
        raise
