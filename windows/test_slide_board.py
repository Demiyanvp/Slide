"""Тесты протокола Слайд Доска для Windows. Запуск: python -m unittest discover -s windows -v

Стрелки здесь не нажимаются: вместо SendInput передаётся список, в который пишутся коды клавиш.
"""

import json
import re
import threading
import time
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import slide_board as sb


def wait_for(predicate, timeout=5.0):
    end = time.time() + timeout
    while time.time() < end:
        if predicate():
            return True
        time.sleep(0.02)
    return predicate()


class FakeNtfy:
    """Минимальный сервер ntfy: SSE-поток с заданными сообщениями и приём публикаций."""

    def __init__(self, messages):
        self.messages = messages  # список (id, текст)
        self.published = []
        self.sse_hits = 0
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, fmt, *args):
                pass

            def do_GET(self):
                outer.sse_hits += 1
                body = b""
                for mid, text in outer.messages:
                    event = {"id": mid, "event": "message", "message": text}
                    body += ("data: %s\n\n" % json.dumps(event)).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                size = int(self.headers.get("Content-Length", 0))
                outer.published.append(self.rfile.read(size).decode("utf-8"))
                self.send_response(200)
                self.send_header("Content-Length", "0")
                self.end_headers()

        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.httpd.daemon_threads = True
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.url = "http://127.0.0.1:%d" % self.httpd.server_address[1]

    def close(self):
        self.httpd.shutdown()
        self.httpd.server_close()


class CodeTests(unittest.TestCase):
    def test_new_code_is_valid_and_random(self):
        a, b = sb.new_code(), sb.new_code()
        self.assertTrue(sb.is_valid(a))
        self.assertTrue(sb.is_valid(b))
        self.assertNotEqual(a, b)

    def test_normalize_and_display(self):
        self.assertEqual(sb.normalize("abcd-2345"), "ABCD2345")
        self.assertEqual(sb.normalize(" ab cd 23 45\n"), "ABCD2345")
        self.assertEqual(sb.display("ABCD2345"), "ABCD-2345")
        self.assertEqual(sb.topic("ABCD2345"), "slide-abcd2345")

    def test_invalid_codes(self):
        self.assertFalse(sb.is_valid("ABCD234"))      # короткий
        self.assertFalse(sb.is_valid("ABCD2340"))     # 0 нет в алфавите
        self.assertFalse(sb.is_valid("ABCD234I"))     # I нет в алфавите

    def test_pairing_text_matches_android_regex(self):
        pattern = re.compile(r"^slide:([A-Za-z0-9-]{8,9})(?:;lan=([A-Za-z0-9.\-]+:[0-9]{2,5}))?$")
        plain = sb.pairing_text("ABCD2345", [])
        with_lan = sb.pairing_text("ABCD2345", ["192.168.1.20:8765"])
        self.assertEqual(plain, "slide:ABCD2345")
        self.assertEqual(with_lan, "slide:ABCD2345;lan=192.168.1.20:8765")
        self.assertIsNotNone(pattern.match(plain))
        self.assertIsNotNone(pattern.match(with_lan))


class KeyTests(unittest.TestCase):
    def make_board(self, **kw):
        keys = []
        board = sb.Board("ABCD2345", send_key=keys.append, **kw)
        return board, keys

    def test_next_presses_right_and_prev_presses_left(self):
        board, keys = self.make_board()
        self.assertEqual(board.step(1), 1)
        self.assertEqual(board.step(1), 2)
        self.assertEqual(board.step(-1), 1)
        self.assertEqual(keys, [sb.VK_RIGHT, sb.VK_RIGHT, sb.VK_LEFT])

    def test_index_never_goes_below_zero(self):
        board, keys = self.make_board()
        self.assertEqual(board.step(-1), 0)
        self.assertEqual(board.index, 0)
        self.assertEqual(keys, [sb.VK_LEFT])


class LanTests(unittest.TestCase):
    def setUp(self):
        self.keys = []
        self.board = sb.Board("ABCD2345", send_key=self.keys.append)
        self.httpd = sb.make_lan_server(self.board, host="127.0.0.1", port=0)
        self.base = "http://127.0.0.1:%d" % self.httpd.server_address[1]
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()

    def get(self, path):
        try:
            with urllib.request.urlopen(self.base + path, timeout=5) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            return e.code, None

    def test_wrong_code_is_forbidden_and_sends_nothing(self):
        status, _ = self.get("/api/cmd?code=ZZZZ2345&c=next")
        self.assertEqual(status, 403)
        self.assertEqual(self.keys, [])

    def test_next_and_prev_with_dashed_code(self):
        status, body = self.get("/api/cmd?code=abcd-2345&c=next")
        self.assertEqual((status, body), (200, {"index": 1, "total": 0}))
        status, body = self.get("/api/cmd?code=ABCD2345&c=prev")
        self.assertEqual((status, body), (200, {"index": 0, "total": 0}))
        self.assertEqual(self.keys, [sb.VK_RIGHT, sb.VK_LEFT])

    def test_state_does_not_move_slides(self):
        status, body = self.get("/api/state?code=ABCD2345")
        self.assertEqual((status, body), (200, {"index": 0, "total": 0}))
        self.assertEqual(self.keys, [])

    def test_unknown_path_is_not_found(self):
        status, _ = self.get("/api/other?code=ABCD2345")
        self.assertEqual(status, 404)


class RelayTests(unittest.TestCase):
    def test_commands_from_ntfy_move_slides_once_even_after_reconnect(self):
        # Сообщения повторяются при каждом подключении: повторы не должны листать дважды.
        fake = FakeNtfy([("m1", "cmd:next"), ("m2", "cmd:next"),
                         ("m3", "cmd:prev"), ("m4", "cmd:hello")])
        keys = []
        board = sb.Board("ABCD2345", send_key=keys.append, server=fake.url, reconnect_delay=0.05)
        try:
            board.start_relay()
            self.assertTrue(wait_for(lambda: fake.sse_hits >= 2 and len(fake.published) >= 4))
            self.assertEqual(board.index, 1)
            self.assertEqual(keys, [sb.VK_RIGHT, sb.VK_RIGHT, sb.VK_LEFT])
            self.assertIn("state:1", fake.published)
            self.assertIn("state:2", fake.published)
        finally:
            board.stop()
            fake.close()

    def test_unknown_messages_are_ignored(self):
        fake = FakeNtfy([("x1", "state:5"), ("x2", "hello there")])
        keys = []
        board = sb.Board("ABCD2345", send_key=keys.append, server=fake.url, reconnect_delay=0.05)
        try:
            board.start_relay()
            self.assertTrue(wait_for(lambda: fake.sse_hits >= 1))
            time.sleep(0.2)
            self.assertEqual(keys, [])
            self.assertEqual(board.index, 0)
        finally:
            board.stop()
            fake.close()


class CodeFileTests(unittest.TestCase):
    def test_code_is_created_then_reused(self):
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "sub", "code.txt")
            first = sb.load_or_create_code(path)
            self.assertTrue(sb.is_valid(first))
            self.assertEqual(sb.load_or_create_code(path), first)

    def test_broken_file_gets_new_code(self):
        import os
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "code.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write("bad")
            self.assertTrue(sb.is_valid(sb.load_or_create_code(path)))


if __name__ == "__main__":
    unittest.main()
